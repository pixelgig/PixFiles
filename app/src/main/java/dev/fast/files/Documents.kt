package dev.fast.files

import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import java.io.*
import java.util.zip.ZipFile
import kotlinx.coroutines.*

internal suspend fun <T> background(block: () -> T): Result<T> =
    withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

@Composable
internal fun Wait(label: String) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(18.dp))
        Sub(label)
    }
}

@Composable
internal fun Notice(title: String, detail: String) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Glyph("description", colors.primary, 48)
        Heading(title)
        Spacer(Modifier.height(12.dp))
        Text(detail, color = colors.onSurfaceVariant)
    }
}

// Local file providers normally expose seekable descriptors. Stream-only providers
// use a bounded private snapshot for formats requiring random access.
internal fun <T> archive(c: Context, u: Uri, block: (ZipFile) -> T): T {
    c.contentResolver.openFileDescriptor(u, "r")!!.use { fd ->
        val file = File("/proc/self/fd/" + fd.fd)
        val zip =
            if (fd.statSize >= 0)
                try {
                    ZipFile(file)
                } catch (_: IOException) {
                    null
                }
            else null
        if (zip != null) return zip.use(block)
    }
    val tmp = File.createTempFile("archive", ".zip", c.cacheDir)
    try {
        snapshot(c, u, tmp)
        return ZipFile(tmp).use(block)
    } finally {
        tmp.delete()
    }
}

private fun snapshot(c: Context, u: Uri, out: File) {
    c.contentResolver.openInputStream(u)!!.use { src ->
        out.outputStream().use { sink ->
            val buf = ByteArray(65536)
            var total = 0L
            while (true) {
                val n = src.read(buf)
                if (n < 0) break
                total += n
                require(total <= 512L * 1024 * 1024) {
                    "This provider requires a local copy larger than 512 MB"
                }
                sink.write(buf, 0, n)
            }
        }
    }
}

@Composable
fun Spreadsheet(uri: Uri) {
    val c = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var names by remember { mutableStateOf(listOf<String>()) }
    var result by remember { mutableStateOf<Result<Table>?>(null) }
    LaunchedEffect(uri, tab) {
        result = null
        val selection = tab
        val loaded = background {
            archive(c, uri) { zip ->
                val book = Workbook(zip)
                book.sheets.map { it.name } to book.read(selection)
            }
        }
        loaded.onSuccess { names = it.first }
        result = loaded.map { it.second }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            names.forEachIndexed { i, label -> FilterChip(tab == i, { tab = i }, { Text(label) }) }
        }
        val data = result
        when {
            data == null -> Wait("Reading workbook")
            data.isFailure ->
                Notice(
                    "Cannot read this workbook",
                    data.exceptionOrNull()?.message ?: "The file may be encrypted or damaged.",
                )
            else ->
                key(tab) {
                    val t = data.getOrThrow()
                    if (t.rows.isEmpty()) {
                        Notice("Empty worksheet", "No populated cells were found.")
                    } else {
                        val scroll = rememberScrollState()
                        val rows = rememberLazyListState()
                        val scope = rememberCoroutineScope()
                        val cellWidth = with(LocalDensity.current) { 142.dp.roundToPx() }
                        var term by remember { mutableStateOf("") }
                        var header by remember { mutableIntStateOf(0) }
                        var card by remember { mutableIntStateOf(-1) }
                        var status by remember { mutableStateOf("") }
                        var cursor by remember { mutableIntStateOf(-1) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(term, { term = it; cursor = -1; status = "" },
                                Modifier.weight(1f), singleLine = true,
                                label = { Text("Find text or jump to #B12") })
                            TextButton(enabled = term.isNotBlank(), onClick = {
                                val needle = term.trim()
                                scope.launch {
                                    val match = withContext(Dispatchers.Default) {
                                        val address = Regex("#([A-Z]+)([0-9]+)").matchEntire(needle.uppercase())
                                        if (address != null) {
                                            val col = (0 until t.width).indexOfFirst { letters(it) == address.groupValues[1] }
                                            val row = t.rows.indexOfFirst { it.first == address.groupValues[2].toIntOrNull() }
                                            if (row >= 0 && col >= 0) row to col else null
                                        } else {
                                            val hits = t.rows.asSequence().flatMapIndexed { i, r ->
                                                r.second.entries.sortedBy { it.key }.asSequence()
                                                    .filter { it.value.contains(needle, true) }
                                                    .map { i to it.key }
                                            }
                                            hits.firstOrNull { it.first * t.width + it.second > cursor } ?: hits.firstOrNull()
                                        }
                                    }
                                    if (term.trim() != needle) return@launch
                                    if (match == null) status = "No match in preview"
                                    else {
                                        val (i, col) = match
                                        cursor = i * t.width + col
                                        rows.scrollToItem(i)
                                        scroll.scrollTo(col * cellWidth)
                                        status = letters(col) + t.rows[i].first + "  " + t.rows[i].second[col].orEmpty()
                                    }
                                }
                            }) { Text("Find next") }
                        }
                        Text(status.ifEmpty { "Tap a row number for row view" }, maxLines = 2)
                        if (card >= 0) {
                            val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = card) { t.rows.size }
                            AlertDialog(onDismissRequest = { card = -1 },
                                title = { Text("Row " + t.rows[pager.currentPage].first) },
                                text = {
                                    androidx.compose.foundation.pager.HorizontalPager(pager, Modifier.height(360.dp)) { index ->
                                        val row = t.rows[index].second
                                        LazyColumn(Modifier.fillMaxSize()) {
                                            items(row.keys.sorted()) { col ->
                                                Text(t.rows[header].second[col].orEmpty().ifBlank { letters(col) },
                                                    color = colors.primary)
                                                androidx.compose.foundation.text.selection.SelectionContainer {
                                                    Text(row[col].orEmpty(), Modifier.padding(vertical = 8.dp))
                                                }
                                                HorizontalDivider()
                                            }
                                        }
                                    }
                                },
                                dismissButton = { TextButton(onClick = { header = pager.currentPage }) { Text("Use as headers") } },
                                confirmButton = { TextButton(onClick = {
                                    val i = pager.currentPage
                                    val text = (0 until t.width).joinToString("\t") { t.rows[i].second[it].orEmpty() }
                                    c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Row", text))
                                    card = -1
                                }) { Text("Copy row") } })
                        }
                        Row(Modifier.fillMaxWidth().background(colors.primaryContainer)) {
                            Cell("#", true)
                            SheetCells(scroll, t.width) { letters(it) }
                        }
                        LazyColumn(Modifier.weight(1f), state = rows) {
                            itemsIndexed(t.rows) { i, row ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(
                                            if (i % 2 == 0) colors.surface
                                            else colors.surfaceContainer
                                        )
                                ) {
                                    Cell(row.first.toString(), true) { card = i }
                                    SheetCells(scroll, t.width) { row.second[it].orEmpty() }
                                }
                            }
                        }
                        Sub(
                            if (t.clipped) "Large sheet · Partial preview"
                            else "${t.rows.size} populated rows · ${t.width} columns"
                        )
                    }
                }
        }
    }
}

// Compose only the columns around the shared horizontal viewport.
@Composable
private fun RowScope.SheetCells(scroll: ScrollState, width: Int, value: (Int) -> String) {
    val px = with(LocalDensity.current) { 142.dp.roundToPx() }
    val first by
        remember(scroll, px) { derivedStateOf { (scroll.value / px - 1).coerceAtLeast(0) } }
    val last = minOf(width, first + 4 + scroll.viewportSize / px)
    Row(Modifier.weight(1f).horizontalScroll(scroll)) {
        Spacer(Modifier.width(142.dp * first))
        for (i in first until last) key(i) { Cell(value(i)) }
        Spacer(Modifier.width(142.dp * (width - last)))
    }
}

@Composable
private fun Cell(value: String, small: Boolean = false, action: (() -> Unit)? = null) {
    var show by remember { mutableStateOf(false) }
    Text(
        value,
        Modifier.width(if (small) 56.dp else 142.dp)
            .height(42.dp)
            .border(.5.dp, colors.onSurfaceVariant.copy(.18f))
            .clickable(enabled = value.isNotBlank()) { if (action != null) action() else show = true }
            .padding(10.dp),
        fontSize = 14.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    if (show)
        AlertDialog(
            onDismissRequest = { show = false },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(value, Modifier.verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = { TextButton(onClick = { show = false }) { Text("Close") } },
        )
}

private data class Member(val path: String, val directory: Boolean, val bytes: Long)

@Composable
fun ZipBrowser(uri: Uri) {
    val c = LocalContext.current
    var prefix by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<Member>?>(null) }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Member?>(null) }
    val extract =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { dest ->
            val entry = selected
            if (dest != null && entry != null)
                scope.launch {
                    loading = true
                    error = ""
                    background {
                            archive(c, uri) { zip ->
                                val data = zip.readBounded(entry.path, 32 * 1024 * 1024)
                                c.contentResolver.openOutputStream(dest, "wt")!!.use {
                                    it.write(data)
                                }
                            }
                        }
                        .onSuccess { android.widget.Toast.makeText(c, "File extracted", 0).show() }
                        .onFailure { error = it.message ?: "Could not extract file" }
                    loading = false
                }
        }
    androidx.activity.compose.BackHandler(prefix.isNotEmpty()) {
        prefix =
            prefix.dropLast(1).substringBeforeLast('/', "").let { if (it == "") "" else "$it/" }
    }
    LaunchedEffect(prefix) {
        entries = null
        error = ""
        val folder = prefix
        background {
                archive(c, uri) { z ->
                    require(z.size() <= 100000) { "Archive too large for preview" }
                    val list = linkedMapOf<String, Member>()
                    for (item in z.entries()) {
                        val n = item.name
                        if (!safeMember(n) || !n.startsWith(folder) || n == folder) continue
                        val rest = n.removePrefix(folder)
                        val dir = '/' in rest
                        val path = folder + rest.substringBefore('/') + if (dir) "/" else ""
                        list[path] = Member(path, dir, item.size)
                    }
                    list.values.sortedWith(
                        compareByDescending<Member> { it.directory }.thenBy { it.path.lowercase() }
                    )
                }
            }
            .onSuccess { entries = it }
            .onFailure { error = it.message ?: "Cannot open archive" }
    }
    if (entries == null) {
        if (error != "") Notice("Cannot open ZIP", error) else Wait("Reading archive")
        return
    }
    Column(Modifier.padding(horizontal = 18.dp)) {
        TextButton(onClick = { prefix = "" }) { Text("Archive  /  " + prefix) }
        Sub("${entries!!.size} items · Tap a file to preview")
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error != "") Text(error, color = colors.error)
        LazyColumn {
            items(entries!!, key = { it.path }) { entry ->
                ListItem(
                    headlineContent = {
                        Text(
                            entry.path.removePrefix(prefix).trimEnd('/'),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingContent = {
                        Glyph(if (entry.directory) "folder" else "description", colors.primary)
                    },
                    trailingContent = {
                        if (!entry.directory)
                            Tool("download", "Extract file") {
                                if (!loading) {
                                    if (entry.bytes !in 0L..33554432L)
                                        error = "Extraction is limited to 32 MB per file"
                                    else {
                                        selected = entry
                                        extract.launch(entry.path.substringAfterLast('/'))
                                    }
                                }
                            }
                    },
                    supportingContent = {
                        Sub(
                            if (entry.directory) "Folder"
                            else Formatter.formatShortFileSize(c, entry.bytes)
                        )
                    },
                    modifier =
                        Modifier.clickable(enabled = !loading) {
                            if (entry.directory) prefix = entry.path
                            else
                                scope.launch {
                                    loading = true
                                    error = ""
                                    background {
                                            val folder =
                                                File(c.cacheDir, "previews").apply { mkdirs() }
                                            val name = entry.path.substringAfterLast('/')
                                            val out =
                                                File(
                                                    java.nio.file.Files.createTempDirectory(
                                                            folder.toPath(),
                                                            "entry",
                                                        )
                                                        .toFile(),
                                                    name,
                                                )
                                            archive(c, uri) { zip ->
                                                out.writeBytes(
                                                    zip.readBounded(entry.path, 32 * 1024 * 1024)
                                                )
                                            }
                                            FileProvider.getUriForFile(
                                                c,
                                                c.packageName + ".files",
                                                out,
                                            )
                                        }
                                        .onSuccess {
                                            c.startActivity(
                                                Intent(c, Viewer::class.java)
                                                    .setAction(Intent.ACTION_VIEW)
                                                    .setData(it)
                                            )
                                        }
                                        .onFailure {
                                            error = it.message ?: "Unable to preview member"
                                        }
                                    loading = false
                                }
                        },
                )
            }
        }
    }
}

@Composable
fun PackageCard(uri: Uri) {
    val context = LocalContext.current
    val pm = context.packageManager
    var result by remember {
        mutableStateOf<Result<Pair<File, android.content.pm.PackageInfo>>?>(null)
    }
    LaunchedEffect(uri) {
        result = background {
            val folder = File(context.cacheDir, "previews").apply { mkdirs() }
            val file = File.createTempFile("installer", ".apk", folder)
            try {
                snapshot(context, uri, file)
                val info =
                    pm.getPackageArchiveInfo(
                        file.path,
                        PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES,
                    ) ?: error("Android could not parse this APK.")
                info.applicationInfo?.apply {
                    sourceDir = file.path
                    publicSourceDir = file.path
                }
                file to info
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
    }
    val state = result
    if (state == null) {
        Wait("Reading Android package")
        return
    }
    if (state.isFailure) {
        Notice("Cannot read package", state.exceptionOrNull()?.message.orEmpty())
        return
    }
    val (file, info) = state.getOrThrow()
    val app = info.applicationInfo
    val icon by
        produceState<android.graphics.drawable.Drawable?>(null, file) {
            value = background { app?.loadIcon(pm) }.getOrNull()
        }
    val label by
        produceState(info.packageName, file) {
            value =
                background { app?.loadLabel(pm)?.toString() ?: info.packageName }
                    .getOrDefault(info.packageName)
        }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AsyncImage(icon, null, Modifier.size(88.dp))
        Spacer(Modifier.height(16.dp))
        Heading(label, size = 28)
        Sub(info.packageName)
        Spacer(Modifier.height(22.dp))
        Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer) {
            Column(
                Modifier.fillMaxWidth().padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Sub("ANDROID PACKAGE")
                Text("Version ${info.versionName}  ·  Build ${info.longVersionCode}")
                Text(Formatter.formatFileSize(context, file.length()))
                Text("Minimum SDK ${app?.minSdkVersion}  ·  Target ${app?.targetSdkVersion}")
                val permissions = info.requestedPermissions.orEmpty()
                var show by remember { mutableStateOf(false) }
                TextButton(onClick = { show = !show }) {
                    Text("${permissions.size} permissions requested  " + if (show) "−" else "+")
                }
                if (show) permissions.forEach { Text(it, fontSize = 13.sp) }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "Only install apps from sources you trust. Android will ask for confirmation.",
            color = colors.onSurfaceVariant,
        )
        Button(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            onClick = {
                val u = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW)
                                .setDataAndType(u, "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    }
                    .onFailure {
                        android.widget.Toast.makeText(context, "No package installer available", 1)
                            .show()
                    }
            },
        ) {
            Text("Open Android installer")
        }
    }
}
