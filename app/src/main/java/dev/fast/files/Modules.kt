package dev.fast.files

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dalvik.system.InMemoryDexClassLoader
import java.io.File
import java.io.InputStream
import java.net.URL
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*

private val catalog = mapOf(
    "storage" to ("Storage review" to "Find duplicates, similar photos and large files in a folder you choose."),
    "archives" to ("Advanced archives" to "Preview and extract ZIP, encrypted 7z and split 7z archives.")
)
private const val origin = "https://raw.githubusercontent.com/pixelgig/PixFiles/modular-preview/modules/"
private const val key = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAwiA8AtUK/j1gQcToLDu0W0WSfPdkAscUlSBdhjX7mvuFSml0UsdKRB15a0jiXEGeHthw7oWxYk7FmLj3h3v6IaZImevQGbwJctnJUyyblk2IgRDbuUM7892zSOpuQTK6IwJp0ebERMa/cp9nccvnpa8pme+00DqeE7wcbVxZKN51Duo7nLgJotm+mpmk50r76qvOZH+atB8x+x8J48gkBJgYgLZbp9dyxGqX+OIGW4pJMNkX9grvpiJgRNSA9kTDZkvJBdSburR9wYIHuoKLpiNyLfNySlynCQm2oUae6TZgCcHyOiUNmIQgBivZGmTb/pZRIs3Es9eWdStVVm2SVuVDAKul3IZlX9QFPelNIt6yWjqjL0RmjTSjGy5NZBORQmSe6D7g9GZeqSyjdVtg9SaPCMCQsFsGHbbifem288FTllHC1Q1veZ6BhxZlm045f6hkAdzKR/CFLuiaXfPFJhDRHtt6ljOotupyiTCZKMhb6S+gEjlHgcBgDr4nmdwhAgMBAAE="
private const val limit = 24 * 1024 * 1024

private class Pack(val bytes: ByteArray) {
    val id: String
    val version: Int
    private val offset: Int
    init {
        require(bytes.size in 400..limit) { "Invalid module size" }
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(Base64.decode(key, Base64.DEFAULT))))
        verifier.update(bytes, 384, bytes.size - 384)
        require(verifier.verify(bytes, 0, 384)) { "Invalid PixFiles signature" }
        val header = String(bytes, 384, minOf(bytes.size - 384, 80), Charsets.US_ASCII)
        val fields = header.split('\n', limit = 4)
        require(fields.size == 4 && fields[0] == "PIX1" && fields[1] in catalog)
        id = fields[1]
        version = fields[2].toInt()
        require(version > 0)
        offset = 384 + fields.take(3).sumOf { it.length + 1 }
    }

    fun tool(context: Context): Class<out ModuleTool> {
        val dex = ByteBuffer.wrap(bytes, offset, bytes.size - offset).slice()
        return InMemoryDexClassLoader(dex, context.classLoader)
            .loadClass("com.pixelgig.pixfiles.$id.ToolActivity").asSubclass(ModuleTool::class.java)
    }
}

private fun Context.packFile(id: String): File {
    require(id in catalog)
    return File(noBackupFilesDir, "$id.pixmodule")
}

private fun readPack(input: InputStream): Pack = input.use {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(65536)
    while (true) {
        val count = it.read(buffer)
        if (count < 0) break
        require(out.size() + count <= limit) { "Module exceeds 24 MiB" }
        out.write(buffer, 0, count)
    }
    Pack(out.toByteArray())
}

@Synchronized
private fun installPack(context: Context, pack: Pack, expected: String = pack.id): String {
    require(pack.id == expected) { "Wrong module" }
    val target = context.packFile(pack.id)
    val versions = context.getSharedPreferences("module_versions", Context.MODE_PRIVATE)
    require(pack.version >= versions.getInt(pack.id, 0)) { "Older module version" }
    pack.tool(context).getConstructor(Activity::class.java)
    val temp = File.createTempFile("module", ".tmp", context.noBackupFilesDir)
    try {
        temp.outputStream().use { it.write(pack.bytes); it.fd.sync() }
        check(temp.renameTo(target)) { "Could not save module" }
        versions.edit().putInt(pack.id, pack.version).apply()
    } finally { temp.delete() }
    return "Installed " + catalog.getValue(pack.id).first + " v" + pack.version
}

class ModuleHost : Activity() {
    private var tool: ModuleTool? = null
    private val scope = MainScope()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(android.widget.ProgressBar(this))
        scope.launch {
            try {
                val id = requireNotNull(intent.getStringExtra("module"))
                val type = withContext(Dispatchers.IO) {
                    val pack = readPack(packFile(id).inputStream())
                    require(pack.id == id)
                    pack.tool(this@ModuleHost)
                }
                tool = type.getConstructor(Activity::class.java).newInstance(this@ModuleHost)
                tool!!.onCreate(state)
            } catch (e: Exception) {
                if (isActive) {
                    Toast.makeText(this@ModuleHost, "Unable to open module. Try reinstalling.", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        tool?.onActivityResult(request, result, data)
    }
    override fun onDestroy() {
        scope.cancel()
        tool?.onDestroy()
        super.onDestroy()
    }
}

@Composable
internal fun ModulePanel(revision: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var exportId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    fun work(task: () -> String) {
        busy = true
        message = ""
        scope.launch {
            try { message = withContext(Dispatchers.IO) { task() } }
            catch (e: Exception) { message = e.message ?: "Module operation failed" }
            finally { busy = false; refresh++ }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work {
            installPack(context, readPack(requireNotNull(context.contentResolver.openInputStream(uri))))
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) work {
            val pack = readPack(context.packFile(exportId).inputStream())
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(pack.bytes) }
            "Exported $exportId.pixmodule"
        }
    }
    TextButton(onClick = { expanded = !expanded }) { Text("Modules") }
    if (!expanded) return
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotBlank()) Text(message)
    for ((id, entry) in catalog) {
        val file = context.packFile(id)
        val installed by produceState<String?>(null, id, revision, refresh) {
            value = withContext(Dispatchers.IO) {
                if (!file.exists()) null else runCatching {
                    val pack = readPack(file.inputStream())
                    "v" + pack.version + " · " + android.text.format.Formatter.formatShortFileSize(context, file.length())
                }.getOrDefault("Damaged · reinstall")
            }
        }
        Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text(entry.first, style = MaterialTheme.typography.titleMedium)
                Text(entry.second)
                installed?.let { Sub(it) }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (installed != null) TextButton(enabled = !busy, onClick = {
                        context.startActivity(Intent(context, ModuleHost::class.java).putExtra("module", id))
                    }) { Text("Open") }
                    TextButton(enabled = !busy, onClick = { work {
                        val conn = URL(origin + id + ".pixmodule").openConnection() as HttpsURLConnection
                        conn.connectTimeout = 12000
                        conn.readTimeout = 25000
                        try {
                            check(conn.responseCode == 200) { "Download failed · HTTP " + conn.responseCode }
                            installPack(context, readPack(conn.inputStream), id)
                        } finally { conn.disconnect() }
                    } }) { Text(if (installed == null) "Download" else "Update") }
                    if (installed != null) {
                        TextButton(enabled = !busy, onClick = {
                            exportId = id
                            exporter.launch("$id.pixmodule")
                        }) { Text("Export") }
                        TextButton(enabled = !busy, onClick = { work {
                            check(file.delete()) { "Could not remove module" }
                            "Removed " + entry.first
                        } }) { Text("Remove") }
                    }
                }
            }
        }
    }
    TextButton(enabled = !busy, onClick = { importer.launch(arrayOf("*/*")) }) { Text("Import .pixmodule") }
}
