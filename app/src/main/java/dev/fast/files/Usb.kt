package dev.fast.files

import android.app.PendingIntent
import android.content.*
import android.hardware.usb.*
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.nio.*
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.*
import uniffi.fastfiles.Blocks
import uniffi.fastfiles.Entry
import uniffi.fastfiles.usbRead

private fun little(data: ByteArray) = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

private fun mass(d: UsbDevice) =
    (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.interfaceClass == 8 }

private class Bot(val link: UsbDeviceConnection, val port: UsbInterface) : Blocks {
    private val pipes =
        (0 until port.endpointCount).map { port.getEndpoint(it) }.filter { it.type == 2 }
    private val input = pipes.single { it.direction == 128 }
    private val output = pipes.single { it.direction == 0 }
    private var sequence = 0
    private var sector = 512
    private var start = 0L
    private var count = 0L
    val size
        get() = count * sector

    private fun command(cdb: ByteArray, length: Int): ByteArray {
        val cbw =
            little(ByteArray(31))
                .putInt(0x43425355)
                .putInt(++sequence)
                .putInt(length)
                .put(128.toByte())
                .put(0)
                .put(cdb.size.toByte())
                .put(cdb)
                .array()
        check(link.bulkTransfer(output, cbw, 31, 4000) == 31) { "USB command failed" }
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = link.bulkTransfer(input, data, offset, minOf(16384, length - offset), 4000)
            check(n > 0) { "USB data unavailable" }
            offset += n
        }
        val status = ByteArray(13)
        check(link.bulkTransfer(input, status, 13, 4000) == 13)
        val b = little(status)
        check(b.int == 0x53425355 && b.int == sequence && b.int == 0 && b.get() == 0.toByte()) {
            "Drive rejected read"
        }
        return data
    }

    private fun read(lba: Long, n: Int): ByteArray {
        require(lba >= 0 && n in 1..256 && lba + n <= count)
        val cdb =
            ByteBuffer.allocate(10)
                .put(0x28)
                .put(0)
                .putInt((start + lba).toInt())
                .put(0)
                .putShort(n.toShort())
                .put(0)
        return command(cdb.array(), n * sector)
    }

    fun identify() {
        val cap = ByteBuffer.wrap(command(ByteArray(10).apply { this[0] = 0x25 }, 8))
        count = cap.int.toUInt().toLong() + 1
        sector = cap.int
        require(count < 4294967296L && sector in listOf(512, 1024, 2048, 4096)) {
            "Unsupported disk geometry"
        }
        val first = read(0, 1)
        fun known(a: ByteArray) =
            String(a, 3, 8, Charsets.US_ASCII) in listOf("NTFS    ", "EXFAT   ")
        if (known(first)) return
        require(first[510] == 0x55.toByte() && first[511] == 0xaa.toByte()) {
            "Unknown partition table"
        }
        val partitions = mutableListOf<Pair<Long, Long>>()
        if (first[450] == 0xee.toByte()) {
            val header = little(read(1, 1))
            require(String(header.array(), 0, 8, Charsets.US_ASCII) == "EFI PART")
            val width = header.getInt(84)
            require(width in listOf(128, 256, 512))
            for (i in 0 until header.getInt(80).coerceIn(0, 128)) {
                val row = little(read(header.getLong(72) + i * width / sector, 1))
                val pos = i * width % sector
                val from = row.getLong(pos + 32)
                if (from > 0) partitions.add(from to row.getLong(pos + 40) - from + 1)
            }
        } else
            for (i in 0..3) {
                val t = little(first)
                partitions.add(
                    t.getInt(454 + 16 * i).toUInt().toLong() to
                        t.getInt(458 + 16 * i).toUInt().toLong()
                )
            }
        for ((from, len) in partitions) {
            if (from in 1 until count && len in 1..count - from && known(read(from, 1))) {
                start = from
                count = len
                return
            }
        }
        error("No supported exFAT or NTFS partition")
    }

    override fun fetch(offset: Long, length: Int): ByteArray =
        runCatching {
                require(offset >= 0 && length in 1..65536 && offset <= size - length)
                val skip = (offset % sector).toInt()
                read(offset / sector, (length + skip + sector - 1) / sector)
                    .copyOfRange(skip, skip + length)
            }
            .getOrDefault(byteArrayOf())
}

@Composable
fun UsbPanel(idle: Boolean) {
    val c = LocalContext.current
    val usb = c.getSystemService(UsbManager::class.java)
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(listOf<Entry>()) }
    var path by remember { mutableStateOf(listOf<String>()) }
    var device by remember { mutableStateOf<UsbDevice?>(null) }
    var devices by remember { mutableStateOf(usb.deviceList.values.filter { mass(it) != null }) }
    fun browse(d: UsbDevice, dirs: List<String>, name: String? = null) {
        if (!usb.hasPermission(d)) {
            usb.requestPermission(
                d,
                PendingIntent.getBroadcast(
                    c,
                    5,
                    Intent("dev.fast.files.USB").setPackage(c.packageName),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            note = "Grant USB permission, then tap the drive again."
            return
        }
        reading = true
        note = "Reading…"
        scope.launch {
            try {
                val result =
                    withContext(Dispatchers.IO) {
                        check(
                            c.getSystemService(StorageManager::class.java).storageVolumes.none {
                                it.isRemovable && it.directory != null
                            }
                        ) {
                            "Use the mounted volume above. Raw access is disabled while removable storage is mounted."
                        }
                        val port = mass(d) ?: error("Drive disconnected")
                        require(port.interfaceProtocol == 80 && port.interfaceSubclass == 6) {
                            "Only SCSI Bulk-Only drives are supported"
                        }
                        val link = usb.openDevice(d) ?: error("Cannot open drive")
                        try {
                            check(link.claimInterface(port, false)) { "USB interface in use" }
                            val bot = Bot(link, port)
                            bot.identify()
                            if (name == null) usbRead(bot, bot.size, dirs, null)
                            else {
                                require(File(name).name == name && name != "." && name != "..")
                                val downloads =
                                    android.os.Environment.getExternalStoragePublicDirectory(
                                        "Download"
                                    )
                                val tmp = File(downloads, ".fast-${UUID.randomUUID()}.part")
                                try {
                                    usbRead(bot, bot.size, dirs + name, tmp.path)
                                    Files.move(tmp.toPath(), File(downloads, name).toPath())
                                } finally {
                                    tmp.delete()
                                }
                                emptyList()
                            }
                        } finally {
                            link.releaseInterface(port)
                            link.close()
                        }
                    }
                if (name == null) {
                    path = dirs
                    files = result
                    device = d
                    note = "Read only · /" + path.joinToString("/")
                } else note = "Copied to Downloads"
            } catch (e: Exception) {
                note = e.message ?: "USB read failed"
            } finally {
                reading = false
            }
        }
    }
    TextButton(
        enabled = idle && !reading,
        onClick = {
            runCatching { c.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }
                .onFailure { note = "Use Android storage settings to eject" }
        },
    ) {
        Text("Eject mounted drive in Settings")
    }
    TextButton(
        enabled = !reading,
        onClick = {
            devices = usb.deviceList.values.filter { mass(it) != null }
            device = null
            files = emptyList()
            note = if (devices.isEmpty()) "No USB drives detected" else ""
        },
    ) {
        Text("Refresh USB devices")
    }
    for (d in devices) TextButton(
        enabled = idle && !reading,
        onClick = { browse(d, emptyList()) },
    ) {
        Text("Browse unmounted USB · " + d.deviceName)
    }
    Text(note)
    device?.let { d ->
        if (path.isNotEmpty())
            TextButton(enabled = !reading, onClick = { browse(d, path.dropLast(1)) }) { Text("Up") }
        files.forEach { e ->
            TextButton(
                enabled = !reading && idle,
                onClick = { if (e.folder) browse(d, path + e.path) else browse(d, path, e.path) },
            ) {
                Text((if (e.folder) "› " else "Download · ") + e.path)
            }
        }
    }
}
