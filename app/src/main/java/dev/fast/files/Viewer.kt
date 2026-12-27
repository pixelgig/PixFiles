package dev.fast.files

import android.content.*
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.*

private data class Document(
    val name: String,
    val mime: String,
    val length: Long,
    val mode: String,
    val snippet: String = "",
)

private fun Context.inspect(uri: Uri, hint: String?): Document {
    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "File"
    var length = -1L
    runCatching {
        contentResolver.query(uri, arrayOf("_display_name", "_size"), null, null, null)?.use {
            if (it.moveToFirst()) {
                name = it.getString(0) ?: name
                if (it.columnCount > 1 && !it.isNull(1)) length = it.getLong(1)
            }
        }
    }
    val ext = name.substringAfterLast('.', "").lowercase()
    val mime =
        contentResolver.getType(uri)?.takeUnless { it == "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: hint
            ?: "application/octet-stream"
    val head =
        contentResolver.openInputStream(uri)!!.use {
            val b = ByteArray(32)
            val n = it.read(b)
            b.copyOf(n.coerceAtLeast(0))
        }
    val sig = head.toString(Charsets.ISO_8859_1)
    val mode =
        when {
            sig.startsWith("%PDF-") || mime == "application/pdf" || ext == "pdf" -> "PDF"
            sig.startsWith("PK\u0003\u0004") || sig.startsWith("PK\u0005\u0006") ->
                when {
                    ext == "apk" || mime == "application/vnd.android.package-archive" -> "APK"
                    ext == "xlsx" || mime.endsWith("spreadsheetml.sheet") -> "XLSX"
                    ext == "zip" -> "ZIP"
                    else ->
                        runCatching {
                                archive(this, uri) {
                                    when {
                                        it.getEntry("xl/workbook.xml") != null -> "XLSX"
                                        it.getEntry("AndroidManifest.xml") != null &&
                                            it.getEntry("resources.arsc") != null -> "APK"
                                        else -> "ZIP"
                                    }
                                }
                            }
                            .getOrDefault("ZIP")
                }
            sig.startsWith("OggS") ||
                ext in listOf("ogg", "opus", "flac", "wav", "mp3", "m4a", "aac") ||
                mime.startsWith("audio/") -> "Audio"
            mime.startsWith("video/") || ext in listOf("mov", "mp4", "mkv", "avi", "webm", "3gp") ->
                "Video"
            mime.startsWith("image/") ||
                sig.startsWith("\u00ff\u00d8") ||
                sig.startsWith("\u0089PNG") ||
                sig.startsWith("GIF8") -> "Image"
            mime.startsWith("text/") ||
                ext in
                    listOf(
                        "txt",
                        "json",
                        "csv",
                        "kt",
                        "py",
                        "md",
                        "xml",
                        "yaml",
                        "log",
                        "java",
                        "js",
                        "rs",
                        "srt",
                        "ini",
                        "toml",
                        "css",
                    ) -> "Text"
            else -> "Details"
        }
    val text =
        when (mode) {
            "Text" ->
                contentResolver.openInputStream(uri)!!.bufferedReader().use { r ->
                    val buf = CharArray(262144)
                    var n = 0
                    while (n < buf.size) {
                        val len = r.read(buf, n, buf.size - n)
                        if (len <= 0) break
                        n += len
                    }
                    String(buf, 0, n) +
                        if (n == buf.size) "\n… Preview limited to 256K characters" else ""
                }
            "Details" ->
                when (ext) {
                    "exe" -> "Windows executable · Use a Windows PC."
                    "appimage" -> "Linux application bundle · Use a compatible Linux system."
                    "bin" -> "Binary data · The extension alone does not identify the application."
                    "xls" ->
                        "Legacy Excel spreadsheet · Save a copy as XLSX to read it in PixFiles."
                    else -> "No built-in renderer for this file yet."
                } + "\n\n" + head.joinToString(" ") { "%02X".format(it) }
            else -> ""
        }
    return Document(name, mime, length, mode, text)
}

internal object PreviewNeighbors {
    var files = emptyList<File>()
    var initial: Uri? = null
}

@Composable
internal fun HoldPreview(file: File) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val result by produceState<Result<Pair<Uri, Document>>?>(null, file) {
        value = background {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
            uri to context.inspect(uri, null)
        }
    }
    androidx.compose.ui.window.Popup(alignment = Alignment.Center) {
        Surface(Modifier.fillMaxWidth(.92f).fillMaxHeight(.66f), shape = MaterialTheme.shapes.extraLarge,
            shadowElevation = 12.dp) {
            Column(Modifier.padding(16.dp)) {
                Heading(file.name)
                val preview = result?.getOrNull()
                if (preview == null) {
                    if (result == null) Wait("Reading preview") else Sub("Preview unavailable")
                } else {
                    val (uri, info) = preview
                    Sub(info.mode + " · " + Formatter.formatShortFileSize(context, info.length.coerceAtLeast(0)))
                    when (info.mode) {
                        "Image" -> Photo(uri, info.name) {}
                        "PDF" -> PdfPages(uri) {}
                        "XLSX" -> Spreadsheet(uri)
                        "Text" -> Text(info.snippet.take(2000))
                        "ZIP" -> ZipBrowser(uri)
                        "APK" -> PackageCard(uri)
                        "Video", "Audio" -> Playback(uri, info.name, info.mode == "Audio", false) {}
                        else -> Text(info.snippet)
                    }
                }
            }
        }
    }
}

class Viewer : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialUri = intent.data
        if (initialUri == null || initialUri.scheme != "content" || intent.action != Intent.ACTION_VIEW) {
            finish()
            return
        }
        val neighbors = if (initialUri == PreviewNeighbors.initial) PreviewNeighbors.files else emptyList()
        setContent {
            var position by androidx.compose.runtime.saveable.rememberSaveable {
                mutableIntStateOf(intent.getIntExtra("position", -1))
            }
            val u = remember(position) {
                neighbors.getOrNull(position)?.let {
                    runCatching { androidx.core.content.FileProvider.getUriForFile(this, packageName + ".files", it) }.getOrNull()
                } ?: initialUri
            }
            key(u) {
            var info by remember { mutableStateOf<Result<Document>?>(null) }
            var immersive by remember { mutableStateOf(false) }
            var details by remember { mutableStateOf(false) }
            val doc = info?.getOrNull()
            val visual = doc?.mode in listOf("Audio", "Video", "Image")
            val dark = visual || isSystemInDarkTheme()
            LaunchedEffect(u) {
                info = background { inspect(u, if (u == initialUri) intent.type else null) }
                withContext(Dispatchers.IO) {
                    File(cacheDir, "previews")
                        .listFiles()
                        ?.filter { System.currentTimeMillis() - it.lastModified() > 86400000L }
                        ?.forEach { runCatching { deleteTree(it.toPath()) } }
                }
            }
            LaunchedEffect(immersive, dark) {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !dark
                bars.isAppearanceLightNavigationBars = !dark
                bars.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (immersive) bars.hide(WindowInsetsCompat.Type.systemBars())
                else bars.show(WindowInsetsCompat.Type.systemBars())
            }
            BackHandler(immersive) { immersive = false }
            PixTheme(dark) {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        if (immersive) Modifier.fillMaxSize() else Modifier.safeDrawingPadding()
                    ) {
                        if (!immersive)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Tool("arrow_back", "Back") { finish() }
                                Column(Modifier.weight(1f).pointerInput(position) {
                                    var distance = 0f
                                    detectHorizontalDragGestures(
                                        onDragStart = { distance = 0f },
                                        onDragEnd = {
                                            val target = position + if (distance < 0) 1 else -1
                                            if (kotlin.math.abs(distance) > 44.dp.toPx() && target in neighbors.indices)
                                                position = target
                                        }
                                    ) { _, dx -> distance += dx }
                                }) {
                                    if (position in neighbors.indices) Sub("Swipe here · ${position + 1} of ${neighbors.size}")
                                    Heading(doc?.name ?: "Preview", size = 17)
                                    doc?.let {
                                        Sub(
                                            it.mode +
                                                if (it.length >= 0)
                                                    "  ·  " +
                                                        Formatter.formatShortFileSize(
                                                            this@Viewer,
                                                            it.length,
                                                        )
                                                else ""
                                        )
                                    }
                                }
                                if (doc != null) {
                                    Tool("share", "Share") {
                                        runCatching {
                                                startActivity(
                                                    Intent.createChooser(
                                                        Intent(Intent.ACTION_SEND)
                                                            .setType(doc.mime)
                                                            .putExtra(Intent.EXTRA_STREAM, u)
                                                            .addFlags(
                                                                Intent
                                                                    .FLAG_GRANT_READ_URI_PERMISSION
                                                            ),
                                                        null,
                                                    )
                                                )
                                            }
                                            .onFailure {
                                                Toast.makeText(
                                                        this@Viewer,
                                                        "Sharing unavailable",
                                                        1,
                                                    )
                                                    .show()
                                            }
                                    }
                                    Tool("info", "Details") { details = true }
                                }
                            }
                        Box(Modifier.fillMaxWidth().weight(1f)) {
                            when (doc?.mode) {
                                null ->
                                    if (info == null) Wait("Opening file")
                                    else
                                        Notice(
                                            "File unavailable",
                                            info?.exceptionOrNull()?.message
                                                ?: "Check access to this file.",
                                        )
                                "APK" -> PackageCard(u)
                                "ZIP" -> ZipBrowser(u)
                                "XLSX" -> Spreadsheet(u)
                                "PDF" -> PdfPages(u) { immersive = !immersive }
                                "Audio",
                                "Video" ->
                                    Playback(u, doc.name, doc.mode == "Audio", immersive) {
                                        immersive = !immersive
                                    }
                                "Image" -> Photo(u, doc.name) { immersive = !immersive }
                                "Text" ->
                                    SelectionContainer {
                                        Text(
                                            doc.snippet,
                                            Modifier.fillMaxSize()
                                                .verticalScroll(rememberScrollState())
                                                .padding(18.dp),
                                            fontFamily =
                                                androidx.compose.ui.text.font.FontFamily.Monospace,
                                            fontSize = 14.sp,
                                        )
                                    }
                                else -> Notice(doc.name, doc.snippet)
                            }
                        }
                    }
                    if (details && doc != null)
                        AlertDialog(
                            onDismissRequest = { details = false },
                            title = { Text("File details") },
                            text = {
                                SelectionContainer {
                                    Text(
                                        doc.name +
                                            "\n\n" +
                                            doc.mime +
                                            if (doc.length >= 0) "\n${doc.length} bytes" else ""
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { details = false }) { Text("Done") }
                            },
                        )
                }
            }
            }
        }
    }
}

@Composable
private fun ZoomCanvas(
    tap: () -> Unit,
    onZoom: (Boolean) -> Unit = {},
    body: @Composable () -> Unit,
) {
    var factor by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val currentTap by rememberUpdatedState(tap)
    val zoomChanged by rememberUpdatedState(onZoom)
    val transform = rememberTransformableState { delta, pan, _ ->
        factor = (factor * delta).coerceIn(1f, 6f)
        offset = if (factor <= 1f) Offset.Zero else offset + pan
        zoomChanged(factor > 1f)
    }
    Box(
        Modifier.fillMaxSize()
            .clipToBounds()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { currentTap() },
                    onDoubleTap = {
                        factor = if (factor == 1f) 2.5f else 1f
                        offset =
                            if (factor == 1f) Offset.Zero
                            else (Offset(size.width / 2f, size.height / 2f) - it) * (factor - 1f)
                        zoomChanged(factor > 1f)
                    },
                )
            }
            .transformable(state = transform, canPan = { factor > 1f })
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = factor
                scaleY = factor
                val x = size.width * (factor - 1f) / 2
                val y = size.height * (factor - 1f) / 2
                translationX = offset.x.coerceIn(-x, x)
                translationY = offset.y.coerceIn(-y, y)
            }
        ) {
            body()
        }
    }
}

@Composable
private fun Photo(uri: Uri, name: String, tap: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        ZoomCanvas(tap) {
            AsyncImage(
                uri,
                name,
                Modifier.fillMaxSize(),
                onSuccess = { loading = false },
                onError = {
                    loading = false
                    failed = true
                },
            )
        }
        if (loading) Wait("Loading image")
        if (failed)
            Notice("Cannot decode image", "The image may be damaged or use an unsupported format.")
    }
}

@Composable
private fun PdfPages(uri: Uri, tap: () -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    var pdf by remember { mutableStateOf<PdfRenderer?>(null) }
    var issue by remember { mutableStateOf("") }
    LaunchedEffect(uri) {
        val opened = background {
            val fd = c.contentResolver.openFileDescriptor(uri, "r")!!
            try {
                PdfRenderer(fd)
            } catch (e: Exception) {
                fd.close()
                throw e
            }
        }
        opened.onFailure {
            issue = "Check whether this PDF is password-protected, damaged or inaccessible."
        }
        val renderer = opened.getOrNull() ?: return@LaunchedEffect
        try {
            if (renderer.pageCount == 0) {
                issue = "This PDF contains no pages."
                return@LaunchedEffect
            }
            pdf = renderer
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                synchronized(renderer) { renderer.close() }
            }
        }
    }
    val renderer = pdf
    if (renderer == null) {
        if (issue.isBlank()) Wait("Loading PDF") else Notice("Unable to open PDF", issue)
        return
    }
    val pager = rememberPagerState(pageCount = { renderer.pageCount })
    val scope = rememberCoroutineScope()
    var zoomed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(colors.surfaceContainerHigh)) {
        HorizontalPager(pager, Modifier.weight(1f), userScrollEnabled = !zoomed) { i ->
            var image by remember { mutableStateOf<Result<Bitmap>?>(null) }
            LaunchedEffect(i) {
                image = background {
                    synchronized(renderer) {
                        renderer.openPage(i).use { p ->
                            val scale = 2200f / maxOf(p.width, p.height)
                            val bitmap =
                                Bitmap.createBitmap(
                                    (p.width * scale).toInt().coerceAtLeast(1),
                                    (p.height * scale).toInt().coerceAtLeast(1),
                                    Bitmap.Config.ARGB_8888,
                                )
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bitmap
                        }
                    }
                }
            }
            val bitmap = image?.getOrNull()
            if (bitmap == null) {
                if (image == null) Wait("Rendering page")
                else Notice("Page unavailable", "Swipe to continue.")
            } else
                ZoomCanvas(tap, { zoomed = it }) {
                    Image(bitmap.asImageBitmap(), "Page " + (i + 1), Modifier.fillMaxSize())
                }
        }
        if (!zoomed)
            Surface {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Tool("chevron_left", "Previous page") {
                        scope.launch {
                            pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0))
                        }
                    }
                    Text("${pager.currentPage+1} / ${pager.pageCount}")
                    var pending by remember { mutableFloatStateOf(-1f) }
                    Slider(
                        if (pending < 0) pager.currentPage.toFloat() else pending,
                        { pending = it },
                        Modifier.weight(1f).padding(horizontal = 10.dp),
                        enabled = pager.pageCount > 1,
                        valueRange = 0f..(pager.pageCount - 1).coerceAtLeast(1).toFloat(),
                        onValueChangeFinished = {
                            val pos = pending.toInt()
                            pending = -1f
                            if (pos >= 0) scope.launch { pager.scrollToPage(pos) }
                        },
                    )
                    Tool("chevron_right", "Next page") {
                        scope.launch {
                            pager.animateScrollToPage(
                                (pager.currentPage + 1).coerceAtMost(pager.pageCount - 1)
                            )
                        }
                    }
                }
            }
    }
}
