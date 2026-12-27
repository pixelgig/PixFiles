package dev.fast.files

import android.content.*
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import kotlinx.coroutines.*

class Viewer : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null || uri.scheme != "content" || intent.action != Intent.ACTION_VIEW) {
            finish()
            return
        }
        setContent {
            PixTheme(isSystemInDarkTheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                        var name by remember { mutableStateOf("Preview") }
                        var type by remember { mutableStateOf("") }
                        var info by remember { mutableStateOf("") }
                        var page by remember { mutableIntStateOf(0) }
                        var pages by remember { mutableIntStateOf(0) }
                        var bitmap by remember { mutableStateOf<Bitmap?>(null) }
                        LaunchedEffect(page) {
                            withContext(Dispatchers.IO) {
                                try {
                                    contentResolver
                                        .query(uri, arrayOf("_display_name"), null, null, null)
                                        ?.use {
                                            if (it.moveToFirst())
                                                name = it.getString(0) ?: "Preview"
                                        }
                                    type =
                                        contentResolver.getType(uri)
                                            ?: intent.type
                                            ?: "application/octet-stream"
                                    when {
                                        type == "application/pdf" ->
                                            contentResolver.openFileDescriptor(uri, "r")!!.use { fd
                                                ->
                                                PdfRenderer(fd).use { pdf ->
                                                    pages = pdf.pageCount
                                                    pdf.openPage(page).use { p ->
                                                        val scale = 1800f / maxOf(p.width, p.height)
                                                        val image =
                                                            Bitmap.createBitmap(
                                                                (p.width * scale)
                                                                    .toInt()
                                                                    .coerceAtLeast(1),
                                                                (p.height * scale)
                                                                    .toInt()
                                                                    .coerceAtLeast(1),
                                                                Bitmap.Config.ARGB_8888,
                                                            )
                                                        image.eraseColor(
                                                            android.graphics.Color.WHITE
                                                        )
                                                        p.render(
                                                            image,
                                                            null,
                                                            null,
                                                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                                                        )
                                                        bitmap = image
                                                    }
                                                }
                                            }
                                        type.startsWith("text/") || type == "application/json" ->
                                            contentResolver
                                                .openInputStream(uri)!!
                                                .bufferedReader()
                                                .use {
                                                    val buf = CharArray(262144)
                                                    var n = 0
                                                    while (n < buf.size) {
                                                        val read = it.read(buf, n, buf.size - n)
                                                        if (read <= 0) break
                                                        n += read
                                                    }
                                                    info =
                                                        String(buf, 0, n) +
                                                            if (n == buf.size)
                                                                "\n… Preview limited to 256K characters"
                                                            else ""
                                                }
                                        else ->
                                            info =
                                                when (name.substringAfterLast('.').lowercase()) {
                                                    "exe" ->
                                                        "Windows executable · Open on a compatible Windows PC."
                                                    "appimage" ->
                                                        "Linux application bundle · Open on a compatible Linux system."
                                                    "bin" ->
                                                        "Binary data · The extension alone cannot identify its application."
                                                    else -> "Preview unavailable for $type."
                                                }
                                    }
                                } catch (e: Exception) {
                                    info = e.message ?: "Cannot read this file"
                                    type = "unsupported"
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Tool("arrow_back", "Close") { finish() }
                            Heading(name, Modifier.weight(1f), 18)
                        }
                        when {
                            type.startsWith("image/") -> {
                                var failed by remember { mutableStateOf(false) }
                                if (failed) Text(info)
                                else
                                    AsyncImage(
                                        uri,
                                        name,
                                        Modifier.fillMaxSize(),
                                        onError = { failed = true },
                                    )
                            }
                            type.startsWith("video/") || type.startsWith("audio/") ->
                                AndroidView(
                                    factory = { context ->
                                        VideoView(context).apply {
                                            setMediaController(MediaController(context))
                                            setOnErrorListener { _, _, _ ->
                                                Toast.makeText(
                                                        context,
                                                        "Unsupported or unreadable media",
                                                        1,
                                                    )
                                                    .show()
                                                true
                                            }
                                            setVideoURI(uri)
                                            start()
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            type == "application/pdf" -> {
                                bitmap?.let {
                                    Image(
                                        it.asImageBitmap(),
                                        name,
                                        Modifier.weight(1f).fillMaxWidth(),
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(enabled = page > 0, onClick = { page-- }) {
                                        Text("Previous")
                                    }
                                    Text("${page+1} / $pages")
                                    TextButton(enabled = page + 1 < pages, onClick = { page++ }) {
                                        Text("Next")
                                    }
                                }
                            }
                            else ->
                                androidx.compose.foundation.text.selection.SelectionContainer {
                                    Text(info, Modifier.verticalScroll(rememberScrollState()))
                                }
                        }
                    }
                }
            }
        }
    }
}
