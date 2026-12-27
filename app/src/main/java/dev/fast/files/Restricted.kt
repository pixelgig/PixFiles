package dev.fast.files

import android.content.*
import android.os.*
import androidx.compose.runtime.*
import java.io.*
import java.nio.file.Files
import kotlin.system.exitProcess
import rikka.shizuku.Shizuku
import uniffi.fastfiles.Entry

class RestrictedService : IRestricted.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun read(path: String, directory: Boolean): ParcelFileDescriptor {
        val file = File(path).canonicalFile
        require(
            Regex("/storage/emulated/[0-9]+/Android/(data|obb)/[a-zA-Z0-9_.]+(/.*)?")
                .matches(file.path)
        )
        if (!directory) {
            require(file.isFile)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val children =
            file.listFiles() ?: throw SecurityException("Shell cannot list this directory")
        val pipe = ParcelFileDescriptor.createReliablePipe()
        kotlin.concurrent.thread {
            runCatching {
                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).buffered())
                    .use { out ->
                        val entries = children.filterNot { Files.isSymbolicLink(it.toPath()) }
                        out.writeInt(entries.size)
                        for (child in entries) {
                            out.writeUTF(child.name)
                            out.writeBoolean(child.isDirectory)
                            out.writeLong(child.length())
                            out.writeLong(child.lastModified())
                        }
                    }
            }
        }
        return pipe[0]
    }
}

class RestrictedBridge(private val context: Context) : ServiceConnection {
    private val args =
        Shizuku.UserServiceArgs(ComponentName(context, RestrictedService::class.java))
            .daemon(false)
            .processNameSuffix("folders")
    @Volatile private var remote: IRestricted? = null
    var state by mutableStateOf("Shizuku disconnected")
    var connected by mutableStateOf(false)
    private val permission =
        Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == 31) {
                if (result == 0) connect() else state = "Permission denied"
            }
        }

    init {
        Shizuku.addRequestPermissionResultListener(permission)
    }

    fun handles(path: String) =
        Regex("/storage/emulated/[0-9]+/Android/(data|obb)/.*").matches(path)

    fun connect() {
        runCatching {
                check(Shizuku.pingBinder()) { "Start Shizuku first" }
                if (Shizuku.checkSelfPermission() != 0) Shizuku.requestPermission(31)
                else {
                    state = "Connecting"
                    Shizuku.bindUserService(args, this)
                }
            }
            .onFailure {
                state = it.message ?: "Shizuku unavailable"
                android.widget.Toast.makeText(context, state, 1).show()
            }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        remote = IRestricted.Stub.asInterface(binder)
        state = "Shizuku connected"
        connected = true
    }

    override fun onServiceDisconnected(name: ComponentName) {
        remote = null
        state = "Shizuku disconnected"
        connected = false
    }

    fun close() {
        Shizuku.removeRequestPermissionResultListener(permission)
        if (connected) runCatching { Shizuku.unbindUserService(args, this, true) }
    }

    private fun stream(path: String, dir: Boolean) =
        ParcelFileDescriptor.AutoCloseInputStream(
            (remote ?: error("Connect Shizuku to access restricted folders")).read(path, dir)
        )

    fun list(path: String): List<Entry> =
        DataInputStream(stream(path, true).buffered()).use { input ->
            List(input.readInt()) {
                Entry(
                    File(path, input.readUTF()).path,
                    input.readBoolean(),
                    input.readLong(),
                    input.readLong(),
                )
            }
        }

    fun export(path: String, dir: File) {
        val dest = File(dir, File(path).name)
        val tmp = File.createTempFile(".fast-", ".part", dir)
        try {
            stream(path, false).use { src ->
                tmp.outputStream().use { out ->
                    src.copyTo(out, 2 shl 20)
                    out.fd.sync()
                }
            }
            Files.move(tmp.toPath(), dest.toPath())
        } finally {
            tmp.delete()
        }
    }
}
