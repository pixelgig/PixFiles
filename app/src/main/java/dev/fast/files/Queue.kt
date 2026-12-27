package dev.fast.files

import android.app.*
import android.content.*
import android.os.*
import androidx.room.*
import androidx.room.Entity
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import uniffi.fastfiles.*

@Entity
data class Batch(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sources: String,
    val dest: String,
    val moving: Boolean,
    val policy: String,
    val verify: Boolean,
    val position: Long = System.currentTimeMillis(),
    val next: Int = 0,
    val state: String = "Queued",
    val detail: String = "",
) {
    fun paths() = JSONArray(sources).let { a -> List(a.length()) { a.getString(it) } }
}

@Dao
interface Jobs {
    @Insert suspend fun add(job: Batch)

    @Update suspend fun save(job: Batch)

    @Query("SELECT * FROM Batch ORDER BY position,id") fun observe(): Flow<List<Batch>>

    @Query("SELECT * FROM Batch WHERE state='Queued' ORDER BY position,id LIMIT 1")
    suspend fun first(): Batch?

    @Query("DELETE FROM Batch WHERE state IN ('Completed','Cancelled')") suspend fun clear()

    @Query("UPDATE Batch SET state=:state WHERE id=:id AND state!='Running'")
    suspend fun change(id: Long, state: String)

    @Query(
        "UPDATE Batch SET position=(SELECT min(position) FROM Batch)-1 WHERE id=:id AND state='Queued'"
    )
    suspend fun prioritize(id: Long)

    @Query("UPDATE Batch SET state='Running' WHERE id=:id AND state='Queued'")
    suspend fun claim(id: Long): Int
}

@Database(entities = [Batch::class], version = 1, exportSchema = false)
abstract class QueueDb : RoomDatabase() {
    abstract fun jobs(): Jobs

    companion object {
        private var instance: QueueDb? = null

        @Synchronized
        fun get(c: Context): Jobs {
            if (instance == null)
                instance =
                    Room.databaseBuilder(c.applicationContext, QueueDb::class.java, "transfers.db")
                        .addCallback(
                            object : RoomDatabase.Callback() {
                                override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                                    db.execSQL(
                                        "UPDATE Batch SET state='Interrupted' WHERE state='Running'"
                                    )
                                }
                            }
                        )
                        .build()
            return instance!!.jobs()
        }
    }
}

data class Status(
    val id: Long,
    val title: String,
    val file: String = "",
    val fraction: Float = 0f,
    val info: String = "",
    val samples: List<Pair<Long, Double>> = emptyList(),
)

class CopyEngineService : Service() {
    companion object {
        val status = MutableStateFlow<Status?>(null)
        val refresh = MutableStateFlow(0)

        fun start(c: Context) {
            c.startForegroundService(Intent(c, CopyEngineService::class.java))
        }

        @Volatile private var active: Engine? = null
        @Volatile private var pause = false
        @Volatile private var cancel = false

        fun stopBatch(pausing: Boolean) {
            if (pausing) pause = true
            else {
                cancel = true
                active?.cancel()
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var worker: Job? = null
    private var lastId = 0

    private fun note(s: String): Notification {
        val open =
            PendingIntent.getActivity(
                this,
                1,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                2,
                Intent(this, CopyEngineService::class.java).setAction("cancel"),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return Notification.Builder(this, "copies")
            .setContentTitle("PixFiles")
            .setContentText(s)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Cancel", stop).build())
            .build()
    }

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        lastId = startId
        if (i?.action == "cancel") {
            stopBatch(false)
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }
        manager.createNotificationChannel(
            NotificationChannel("copies", "Transfers", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(4, note("Preparing transfer"))
        if (worker == null)
            worker =
                scope.launch {
                    val jobs = QueueDb.get(this@CopyEngineService)
                    val lock =
                        getSystemService(PowerManager::class.java)
                            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fast:files")
                    try {
                        lock.acquire()

                        while (isActive) {
                            val seen = lastId
                            val job = jobs.first()
                            if (job == null) {
                                if (seen == lastId) break else continue
                            }
                            if (jobs.claim(job.id) == 0) continue
                            pause = false
                            cancel = false
                            withContext(Dispatchers.IO) { execute(job, jobs) }
                            refresh.value++
                        }
                    } finally {
                        if (lock.isHeld) lock.release()
                        status.value = null
                        worker = null
                        stopSelfResult(lastId)
                    }
                }
        return START_NOT_STICKY
    }

    private suspend fun execute(batch: Batch, jobs: Jobs) {
        var job = batch.copy(state = "Running")
        val receipts = batch.detail.lines().drop(1).filter { it.isNotEmpty() }.take(batch.next).toMutableList()
        while (receipts.size < batch.next) receipts.add("Processed")
        var skipped = batch.detail.substringBefore(" ").toLongOrNull()
            ?: receipts.sumOf { it.substringAfterLast("· ").substringBefore(" ").toLongOrNull() ?: 0L }
        var lastNotification = 0L
        var samples = listOf<Pair<Long, Double>>()
        try {
            val paths = job.paths()
            for (index in job.next until paths.size) {
                if (pause || cancel) break
                val name = File(paths[index]).name
                status.value = Status(job.id, "Preparing", name)
                var start = SystemClock.elapsedRealtime()
                var previousBytes = 0L
                val engine = Engine()
                active = engine
                if (cancel) engine.cancel()
                val from = File(paths[index])
                val to = File(job.dest, from.name)
                val identity =
                    if (job.moving && !to.exists()) runCatching { stamp(from) }.getOrNull()
                    else null
                val report =
                    try {
                        engine.transfer(
                            listOf(paths[index]),
                            job.dest,
                            job.moving,
                            Conflict.valueOf(job.policy),
                            job.moving || job.verify,
                            object : Listener {
                                override fun progress(
                                    path: String,
                                    bytes: Long,
                                    total: Long,
                                    count: Long,
                                    finishing: Boolean,
                                ) {
                                    val tick = SystemClock.elapsedRealtime()
                                    val speed =
                                        (bytes - previousBytes).coerceAtLeast(0) * 1000.0 /
                                            (tick - start).coerceAtLeast(1)
                                    if (tick - start >= 100) {
                                        samples =
                                            samples.dropWhile { tick - it.first > 30000 } +
                                                (tick to speed)
                                        previousBytes = bytes
                                        start = tick
                                    }
                                    val info =
                                        "%.1f MB/s · %d s left · %d/%d"
                                            .format(
                                                speed / 1e6,
                                                ((total - bytes) / speed.coerceAtLeast(1.0))
                                                    .toLong(),
                                                index + 1,
                                                paths.size,
                                            )
                                    val title =
                                        if (finishing) "Finishing"
                                        else if (job.moving) "Moving" else "Copying"
                                    status.value =
                                        Status(
                                            job.id,
                                            title,
                                            File(path).name,
                                            ((index + bytes.toFloat() / total.coerceAtLeast(1)) /
                                                    paths.size)
                                                .coerceAtMost(.999f),
                                            info,
                                            samples,
                                        )
                                    val now = SystemClock.elapsedRealtime()
                                    if (now - lastNotification >= 1000) {
                                        lastNotification = now
                                        manager.notify(4, note("$title · $info"))
                                    }
                                }
                            },
                        )
                    } finally {
                        active = null
                        engine.close()
                    }
                if (report.errors.isNotEmpty()) error(report.errors.joinToString())
                if (identity != null && report.skipped == 0L && !from.exists())
                    runCatching {
                        if (stamp(to) == identity) Journal(this@CopyEngineService).record(from, to)
                    }
                skipped += report.skipped
                val action = if (job.moving) "Moved" else if (job.verify) "Verified copies" else "Copied"
                receipts.add("$action · ${report.completed} completed · ${report.skipped} skipped")
                job = job.copy(next = index + 1, detail = "$skipped skipped\n" + receipts.joinToString("\n"))
                jobs.save(job)
            }
            jobs.save(
                job.copy(
                    state =
                        when {
                            job.next == paths.size -> "Completed"
                            cancel -> "Cancelled"
                            else -> "Paused"
                        }
                )
            )
        } catch (e: Exception) {
            withContext(NonCancellable) {
                jobs.save(
                    job.copy(
                        state = if (cancel) "Cancelled" else "Failed",
                        detail = e.message.orEmpty().replace('\n', ' ') + "\n" + receipts.joinToString("\n"),
                    )
                )
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopBatch(false)
        stopSelf()
    }

    override fun onDestroy() {
        active?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
