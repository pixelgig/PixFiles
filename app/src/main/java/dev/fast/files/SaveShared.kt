package dev.fast.files

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.*
import java.io.InputStream

class SaveShared : ComponentActivity() {
    private data class Incoming(val name: String, val type: String, val open: () -> InputStream)

    @Suppress("DEPRECATION")
    private fun incoming(): List<Incoming> {
        val streams = when (intent.action) {
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            else -> error("Unsupported action")
        }
        if (streams.isEmpty()) {
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: error("No shared content")
            return listOf(Incoming("Note.txt", "text/plain") { text.byteInputStream() })
        }
        return streams.mapIndexed { i, uri ->
            require(uri.scheme == "content" && uri.authority != "$packageName.files")
            val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Shared-${i + 1}"
            Incoming(name, contentResolver.getType(uri) ?: "application/octet-stream") {
                requireNotNull(contentResolver.openInputStream(uri))
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = getSharedPreferences("save-targets", MODE_PRIVATE)
        setContent {
            val scope = rememberCoroutineScope()
            var items by remember { mutableStateOf(emptyList<Incoming>()) }
            var name by remember { mutableStateOf("") }
            var target by remember { mutableStateOf<Uri?>(null) }
            var busy by remember { mutableStateOf(false) }
            var status by remember { mutableStateOf("Reading selection…") }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) {
                    target = uri
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    }
                }
            }
            LaunchedEffect(Unit) {
                background { incoming() }.onSuccess {
                    items = it
                    name = it.first().name
                    status = "${it.size} items"
                }.onFailure { status = it.message.orEmpty() }
            }
            PixTheme(androidx.compose.foundation.isSystemInDarkTheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().padding(20.dp).verticalScroll(rememberScrollState())) {
                        Text("Save to PixFiles", style = MaterialTheme.typography.headlineSmall)
                        Text(status)
                        if (items.size == 1) OutlinedTextField(name, { name = it }, enabled = !busy, label = { Text("Filename") })
                        val pinned = prefs.getString("pinned", null)
                        val recent = prefs.getString("recent", "").orEmpty().lines().filter { it.isNotEmpty() }
                        for (path in (listOfNotNull(pinned) + recent).distinct()) {
                            TextButton(enabled = !busy, onClick = { target = Uri.parse(path) }) {
                                Text((if (path == pinned) "★ " else "") + Uri.parse(path).lastPathSegment.orEmpty())
                            }
                        }
                        TextButton(enabled = !busy, onClick = { picker.launch(target) }) { Text("Choose folder") }
                        val uri = target
                        if (uri != null) {
                            Text(uri.lastPathSegment.orEmpty())
                            TextButton(enabled = !busy, onClick = {
                                prefs.edit().putString("pinned", uri.toString()).apply()
                                status = "Folder pinned"
                            }) { Text("Pin folder") }
                            Button(enabled = !busy && items.isNotEmpty(), onClick = {
                                busy = true
                                val files = if (items.size == 1) listOf(items.first().copy(name = name)) else items
                                scope.launch {
                                    var saved = 0
                                    background {
                                        val folder = requireNotNull(DocumentFile.fromTreeUri(this@SaveShared, uri))
                                        for (item in files) {
                                            require(item.name.isNotBlank() && item.name !in listOf(".", "..") &&
                                                item.name.none { it == '/' || it == '\\' || it.isISOControl() }) { "Invalid filename" }
                                            check(folder.findFile(item.name) == null) { "Already exists · " + item.name }
                                            item.open().use { input ->
                                                val file = requireNotNull(folder.createFile(item.type, item.name))
                                                try {
                                                    requireNotNull(contentResolver.openOutputStream(file.uri)).use { input.copyTo(it) }
                                                } catch (e: Exception) {
                                                    file.delete()
                                                    throw e
                                                }
                                            }
                                            saved++
                                        }
                                    }.onSuccess {
                                        prefs.edit().putString("recent", (listOf(uri.toString()) + recent)
                                            .distinct().take(5).joinToString("\n")).apply()
                                        finish()
                                    }.onFailure {
                                        items = files.drop(saved)
                                        name = items.firstOrNull()?.name.orEmpty()
                                        status = "$saved saved · " + it.message
                                        busy = false
                                    }
                                }
                            }) { Text(if (busy) "Saving…" else "Save here") }
                        }
                    }
                }
            }
        }
    }
}
