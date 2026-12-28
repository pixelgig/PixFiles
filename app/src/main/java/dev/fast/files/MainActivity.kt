package dev.fast.files

import android.content.*
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.*
import android.os.storage.*
import android.provider.Settings
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import uniffi.fastfiles.*

private val Context.prefs by preferencesDataStore("settings")
private val themeKey = stringPreferencesKey("theme")
private val appIds = stringSetPreferencesKey("selectedApps")
private val retention = intPreferencesKey("retention")
private val favs = stringSetPreferencesKey("favorites")
private val checkKey = booleanPreferencesKey("verify")

data class Volume(val dir: File, val title: String, val detail: String, val used: Float)

private data class App(val info: ApplicationInfo, val label: String)

class MainActivity : ComponentActivity() {
    private var granted by mutableStateOf(false)
    private var revision by mutableIntStateOf(0)
    private val storage by lazy { getSystemService(StorageManager::class.java) }
    private val callback =
        object : StorageManager.StorageVolumeCallback() {
            override fun onStateChanged(volume: StorageVolume) {
                revision++
            }
        }

    private var returningFromPreview = false

    override fun onResume() {
        super.onResume()
        granted = Environment.isExternalStorageManager()
        if (!returningFromPreview) revision++
        returningFromPreview = false
    }

    override fun onDestroy() {
        storage.unregisterStorageVolumeCallback(callback)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        storage.registerStorageVolumeCallback(mainExecutor, callback)
        setContent {
            val prefs by prefs.data.collectAsState(initial = emptyPreferences())
            val mode = prefs[themeKey] ?: "System"
            val dark =
                mode == "OLED" || mode == "Dark" || (mode == "System" && isSystemInDarkTheme())
            PixTheme(dark, oled = mode == "OLED") {
                Surface(Modifier.fillMaxSize()) {
                    if (granted) Browser(prefs)
                    else
                        Column(
                            Modifier.safeDrawingPadding().padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text("PixFiles", style = MaterialTheme.typography.headlineLarge)
                            Text(
                                "Allow access to shared storage to browse folders and transfer files between your phone and mounted drives. Your files stay on this device.",
                                Modifier.padding(vertical = 20.dp),
                            )
                            Button(
                                onClick = {
                                    runCatching {
                                            startActivity(
                                                Intent(
                                                    Settings
                                                        .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                                    Uri.parse("package:$packageName"),
                                                )
                                            )
                                        }
                                        .onFailure {
                                            startActivity(
                                                Intent(
                                                    Settings
                                                        .ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
                                                )
                                            )
                                        }
                                }
                            ) {
                                Text("Allow file access")
                            }
                        }
                }
            }
        }
    }

    private fun exportApk(id: String): String {
        val app = packageManager.getApplicationInfo(id, 0)
        val splits = app.splitSourceDirs.orEmpty()
        val target =
            File(
                Environment.getExternalStoragePublicDirectory("Download"),
                id + if (splits.isEmpty()) ".apk" else ".apks",
            )
        val tmp = File.createTempFile(".export", ".part", target.parentFile)
        try {
            if (splits.isEmpty())
                File(app.sourceDir).inputStream().use { src ->
                    tmp.outputStream().use { src.copyTo(it) }
                }
            else
                java.util.zip.ZipOutputStream(tmp.outputStream()).use { zip ->
                    (listOf(app.sourceDir) + splits).forEach { p ->
                        zip.putNextEntry(java.util.zip.ZipEntry(File(p).name))
                        File(p).inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            java.nio.file.Files.move(tmp.toPath(), target.toPath())
            return "Exported to " + target.path
        } finally {
            tmp.delete()
        }
    }

    private fun pretty(n: Long) = Formatter.formatShortFileSize(this, n)

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun openFile(f: File, share: Boolean, neighbors: List<File> = emptyList()) {
        runCatching {
                val u = FileProvider.getUriForFile(this, "$packageName.files", f)
                val mime =
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
                        ?: "application/octet-stream"
                val i =
                    if (share)
                        Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, u)
                    else
                        Intent(this, Viewer::class.java)
                            .setAction(Intent.ACTION_VIEW)
                            .setDataAndType(u, mime)
                if (!share) {
                    PreviewNeighbors.files = neighbors
                    PreviewNeighbors.initial = u
                    i.putExtra("position", neighbors.indexOf(f))
                }
                startActivity(
                    if (share)
                        Intent.createChooser(
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            null,
                        )
                    else i
                )
                returningFromPreview = !share
            }
            .onFailure { message(it.message.orEmpty()) }
    }

    @OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
    @Composable
    private fun Browser(settings: Preferences) {
        val scope = rememberCoroutineScope()
        val jobs = remember { QueueDb.get(this) }
        val queue by remember { jobs.observe() }.collectAsState(emptyList())
        val active by CopyEngineService.status.collectAsState()
        val refresh by CopyEngineService.refresh.collectAsState()
        var category by rememberSaveable { mutableIntStateOf(-1) }
        var more by rememberSaveable { mutableStateOf(false) }
        var search by rememberSaveable { mutableStateOf(false) }
        var picker by rememberSaveable { mutableStateOf(false) }
        var grid by rememberSaveable { mutableStateOf(false) }
        var appRoot by rememberSaveable { mutableStateOf("") }
        var appTitle by rememberSaveable { mutableStateOf("") }
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var path by rememberSaveable { mutableStateOf("") }
        var query by rememberSaveable { mutableStateOf("") }
        var hidden by rememberSaveable { mutableStateOf(false) }
        var system by rememberSaveable { mutableStateOf(false) }
        var sort by rememberSaveable { mutableIntStateOf(0) }
        var dialog by remember { mutableStateOf("") }
        var destination by rememberSaveable { mutableStateOf("") }
        var priorSearch by rememberSaveable { mutableStateOf<String?>(null) }
        var reveal by rememberSaveable { mutableStateOf("") }
        var choices by remember { mutableStateOf(listOf<File>()) }
        var pin by remember { mutableStateOf("") }
        var pkg by remember { mutableStateOf("") }
        var input by remember { mutableStateOf("") }
        var selection by remember { mutableStateOf(setOf<String>()) }
        var clip by remember { mutableStateOf(listOf<String>()) }
        var move by remember { mutableStateOf(false) }
        var expanded by remember { mutableStateOf(false) }
        var volumes by remember { mutableStateOf(listOf<Volume>()) }
        var apps by remember { mutableStateOf(listOf<App>()) }
        var entries by remember { mutableStateOf(listOf<Entry>()) }
        var problem by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val primary = Environment.getExternalStorageDirectory()
        val root =
            volumes.firstOrNull { path == it.dir.path || path.startsWith(it.dir.path + "/") }?.dir
        val bridge = remember { RestrictedBridge(this) }
        DisposableEffect(Unit) { onDispose { bridge.close() } }
        val restricted = bridge.handles(path)
        fun go(p: String) {
            search = false
            category = -1
            picker = false
            path = p
            tab = 0
            query = ""
            selection = emptySet()
            dialog = ""
        }
        fun back() {
            when {
                selection.isNotEmpty() -> selection = emptySet()
                priorSearch != null && path.isNotEmpty() -> {
                    val previous = priorSearch.orEmpty()
                    priorSearch = null
                    go("")
                    query = previous
                    search = true
                }
                query.isNotEmpty() -> query = ""
                picker -> picker = false
                search || category >= 0 -> {
                    search = false
                    category = -1
                }
                tab >= 4 -> tab = 3
                tab != 0 -> go(path)
                path == appRoot && path != "" -> {
                    go("")
                    tab = 1
                    appRoot = ""
                }
                path.isNotEmpty() ->
                    go(if (root == null || path == root.path) "" else File(path).parent.orEmpty())
                else -> pin = ""
            }
        }
        BackHandler(
            search ||
                category >= 0 ||
                tab != 0 ||
                path.isNotEmpty() ||
                selection.isNotEmpty() ||
                query.isNotEmpty() ||
                pin != ""
        ) {
            back()
        }
        fun io(action: () -> String) {
            scope.launch {
                val result = runCatching { withContext(Dispatchers.IO) { action() } }
                message(result.getOrElse { it.message ?: "Operation failed" })
                revision++
            }
        }
        fun enqueue(policy: Conflict) {
            val batch =
                Batch(
                    sources = JSONArray(clip).toString(),
                    dest = path,
                    moving = move,
                    policy = policy.name,
                    verify = move || settings[checkKey] == true,
                )
            scope.launch {
                jobs.add(batch)
                CopyEngineService.start(this@MainActivity)
            }
            clip = emptyList()
            dialog = ""
            if (
                Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != 0
            )
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 42)
        }
        LaunchedEffect(revision, refresh) {
            volumes =
                withContext(Dispatchers.IO) {
                    storage.storageVolumes.mapNotNull { v ->
                        v.directory?.let {
                            Volume(
                                it,
                                v.getDescription(this@MainActivity),
                                pretty(it.usableSpace) + " free of " + pretty(it.totalSpace),
                                1f - it.usableSpace.toFloat() / it.totalSpace.coerceAtLeast(1),
                            )
                        }
                    }
                }
        }
        fun publishPartial(page: List<Entry>) {
            entries = page
        }
        LaunchedEffect(path, revision, refresh, hidden, sort, bridge.connected) {
            entries = emptyList()
            problem = ""
            if (path == "") return@LaunchedEffect
            busy = true
            val engine = withContext(Dispatchers.IO) { Engine() }
            val task =
                launch(Dispatchers.IO) {
                    try {
                        val all =
                            if (restricted) bridge.list(path)
                            else {
                                val collected = ArrayList<Entry>()
                                var last = 0L
                                val includeHidden = hidden
                                val owner = this
                                engine.scan(
                                    path,
                                    object : PageListener {
                                        override fun page(entries: List<Entry>) {
                                            collected.addAll(entries)
                                            val now = SystemClock.elapsedRealtime()
                                            if (entries.size == 256 && last == 0L) {
                                                last = now
                                                val partial =
                                                    collected.filter {
                                                        File(it.path).name != ".PixFilesTrash" &&
                                                            (includeHidden ||
                                                                !File(it.path).name.startsWith("."))
                                                    }
                                                owner.launch(Dispatchers.Main) {
                                                    publishPartial(partial)
                                                }
                                            }
                                        }
                                    },
                                )
                                collected
                            }
                        val result =
                            all.filter {
                                    File(it.path).name != ".PixFilesTrash" &&
                                        (hidden || !File(it.path).name.startsWith("."))
                                }
                                .let { files ->
                                    val keys =
                                        files.associate {
                                            it.path to it.path.substringAfterLast('/').lowercase()
                                        }
                                    files.sortedWith(
                                        compareByDescending<Entry> { it.folder }
                                            .thenByDescending {
                                                when (sort) {
                                                    1 -> it.size
                                                    2 -> it.modified
                                                    else -> 0L
                                                }
                                            }
                                            .thenBy { keys[it.path] }
                                    )
                                }
                        withContext(Dispatchers.Main) { entries = result }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            problem = e.message ?: "Cannot open directory"
                        }
                    }
                }
            try {
                task.join()
                busy = false
            } finally {
                engine.cancel()
                engine.close()
            }
        }
        LaunchedEffect(tab, system, revision, picker, if (picker) null else settings[appIds]) {
            if (tab == 1)
                apps =
                    withContext(Dispatchers.IO) {
                        (if (picker) packageManager.getInstalledApplications(0)
                            else
                                settings[appIds].orEmpty().mapNotNull {
                                    runCatching { packageManager.getApplicationInfo(it, 0) }
                                        .getOrNull()
                                })
                            .filter {
                                !picker || system || it.flags and ApplicationInfo.FLAG_SYSTEM == 0
                            }
                            .map { App(it, it.loadLabel(packageManager).toString()) }
                            .sortedBy { it.label.lowercase() }
                    }
        }
        val sizes by
            produceState(initialValue = mapOf<String, Long>(), path, entries, busy) {
                value = emptyMap()
                if (path.isNotBlank() && path == appRoot && !busy) {
                    val engine = withContext(Dispatchers.IO) { Engine() }
                    val snapshot = entries
                    val compute =
                        launch(Dispatchers.IO) {
                            val found = mutableMapOf<String, Long>()
                            for (e in snapshot) {
                                ensureActive()
                                val bytes =
                                    if (e.folder)
                                        runCatching { engine.size(e.path) }.getOrNull() ?: continue
                                    else e.size
                                found[e.path] = bytes
                                withContext(Dispatchers.Main) { value = found.toMap() }
                            }
                        }
                    try {
                        compute.join()
                    } finally {
                        engine.cancel()
                        engine.close()
                    }
                }
            }
        val filtered by
            produceState(emptyList<Entry>(), entries, query) {
                value = emptyList()
                val term = query
                val source = entries
                if (term.isNotEmpty())
                    value =
                        withContext(Dispatchers.Default) {
                            source.filter { it.path.substringAfterLast('/').contains(term, true) }
                        }
            }
        val visible = if (query.isEmpty()) entries else filtered
        val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 720
        val selectedApps = settings[appIds].orEmpty()
        val journal = remember { Journal(this) }
        val history by
            produceState(initialValue = listOf<Pair<String, UndoItem>>(), revision, refresh) {
                value = withContext(Dispatchers.IO) { journal.entries() }
            }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) { journal.expire(prefs.data.first()[retention] ?: 30) }
        }
        var media by remember { mutableStateOf(PhotoIndex()) }
        var update by remember { mutableStateOf<Upgrade?>(null) }
        var checking by remember { mutableStateOf(false) }
        var library by remember { mutableStateOf(PhotoIndex()) }
        LaunchedEffect(revision, refresh) {
            library =
                withContext(Dispatchers.IO) {
                    runCatching { index(this@MainActivity) }.getOrDefault(PhotoIndex())
                }
        }
        LaunchedEffect(library, category, query) {
            if (category < 0 && query.isBlank()) media = library.copy(matches = emptyList())
            else {
                delay(120)
                val snapshot = library
                val filter = category
                val term = query
                media =
                    withContext(Dispatchers.Default) {
                        snapshot.copy(
                            matches =
                                snapshot.matches.filterIndexed { i, f ->
                                    if (i % 512 == 0) ensureActive()
                                    (filter < 0 ||
                                        kind(f) == filter ||
                                        filter == 4 && f.path.contains("/Download/")) &&
                                        f.name.contains(term, true)
                                }
                        )
                    }
            }
        }
        fun switch(i: Int) {
            if (i == 0 && tab == 0) go("")
            tab = i
            query = ""
            selection = emptySet()
            picker = false
            search = false
            category = -1
        }
        fun appOpen(app: App, long: Boolean) {
            val id = app.info.packageName
            scope.launch {
                val dirs =
                    withContext(Dispatchers.IO) {
                        val pinPath = settings[stringPreferencesKey(id)]
                        val primaryDirs = resolve(primary, id, pinPath)
                        if (long)
                            (primaryDirs +
                                    resolve(primary, id, null) +
                                    volumes
                                        .filter { it.dir != primary }
                                        .flatMap { resolve(it.dir, id, null) })
                                .distinct()
                        else primaryDirs
                    }
                pkg = id
                choices = dirs
                if (long) dialog = "App"
                else if (dirs.isEmpty())
                    message("No accessible media found. Long-press to associate a folder.")
                else {
                    go(dirs.first().path)
                    appRoot = path
                    appTitle = app.label
                }
            }
        }
        Row(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (wide)
                Column(
                    Modifier.width(230.dp).padding(18.dp).verticalScroll(rememberScrollState())
                ) {
                    Heading("PixFiles", size = 32)
                    listOf("Browse", "Apps", "Transfers", "Settings").forEachIndexed { i, t ->
                        TextButton(onClick = { switch(i) }) { Text(t) }
                    }
                    volumes.forEachIndexed { i, v ->
                        Drive(v, i, Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                            go(v.dir.path)
                        }
                    }
                }
            if (wide && tab == 0 && destination.isNotBlank() && destination != path) {
                Column(Modifier.weight(0.7f).padding(12.dp)) {
                    Text("Destination", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { go(destination) }) { Text(destination) }
                    val children by
                        produceState(emptyList<File>(), destination, refresh, revision) {
                            value =
                                withContext(Dispatchers.IO) {
                                    File(destination).listFiles().orEmpty().sortedBy { it.name }
                                }
                        }
                    LazyColumn {
                        items(children) { child ->
                            TextButton(
                                onClick = {
                                    if (child.isDirectory) destination = child.path
                                    else openFile(child, false)
                                }
                            ) {
                                Text(child.name)
                            }
                        }
                    }
                }
            }
            Scaffold(
                Modifier.weight(1f),
                contentWindowInsets = WindowInsets(0),
                topBar = {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        val explorer = tab == 0 && path != ""
                        val home = tab == 0 && !explorer && category == -1 && !search
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (explorer || tab >= 3 || picker || tab == 0 && !home)
                                Tool("arrow_back", "Back") { back() }
                            val title =
                                when {
                                    selection.isNotEmpty() -> "${selection.size} selected"
                                    picker -> "Add apps"
                                    tab == 1 -> "Apps"
                                    tab == 2 -> "Transfers"
                                    tab == 3 -> "Settings"
                                    tab == 6 -> "Module Store"
                                    tab == 4 -> "Permissions"
                                    tab == 5 -> "Undo & recycle bin"
                                    category >= 0 -> categories[category]
                                    search && !explorer -> "Search"
                                    explorer ->
                                        if (path == appRoot) appTitle
                                        else
                                            volumes.find { it.dir.path == path }?.title
                                                ?: File(path).name
                                    else -> "PixFiles"
                                }
                            Heading(
                                title,
                                Modifier.weight(1f),
                                if (explorer || selection.isNotEmpty() || tab >= 4) 20
                                else if (home) 39 else 34,
                            )
                            if (explorer) {
                                Tool("search", "Search") {
                                    search = !search
                                    query = ""
                                }
                                if (!restricted)
                                    Tool("create_new_folder", "New folder") {
                                        input = ""
                                        dialog = "New folder"
                                    }
                            }
                            if (tab == 1)
                                Tool(
                                    if (picker) "check" else "add",
                                    if (picker) "Done" else "Add apps",
                                ) {
                                    picker = !picker
                                    query = ""
                                }
                            if (tab < 3 && !explorer) Tool("settings", "Settings") { switch(3) }
                        }
                        if (explorer) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(CircleShape)
                                    .background(colors.surfaceContainer)
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = { go("") }) { Text("Storage") }
                                generateSequence(File(path)) {
                                        if (it == root) null else it.parentFile
                                    }
                                    .toList()
                                    .asReversed()
                                    .filter { root != null }
                                    .forEach { f ->
                                        Glyph("chevron_right", colors.onSurfaceVariant, 16)
                                        TextButton(onClick = { go(f.path) }) {
                                            Text(
                                                if (f == root) "Internal / USB" else f.name,
                                                color =
                                                    if (f.path == path) colors.primary
                                                    else colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { sort = (sort + 1) % 3 }) {
                                    Glyph("sort", colors.primary, 20)
                                    Text("  " + listOf("Name", "Size", "Date modified")[sort])
                                }
                                Spacer(Modifier.weight(1f))
                                if (!restricted)
                                    Tool("select_all", "Select all") {
                                        selection = visible.map { it.path }.toSet()
                                    }
                                Tool(if (grid) "view_list" else "grid_view", "Toggle grid") {
                                    grid = !grid
                                }
                            }
                        }
                        if (explorer && !restricted) {
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                TextButton(
                                    onClick = {
                                        destination = if (destination == path) "" else path
                                    }
                                ) {
                                    Text(
                                        if (destination == path) "Unpin destination"
                                        else "Pin destination"
                                    )
                                }
                                if (destination != "" && destination != path)
                                    TextButton(onClick = { go(destination) }) {
                                        Text("Go to " + File(destination).name)
                                    }
                            }
                        }
                        if (home || tab == 1 || search || category >= 0)
                            TextField(
                                query,
                                {
                                    query = it
                                    if (home) search = true
                                },
                                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                singleLine = true,
                                shape = CircleShape,
                                leadingIcon = { Glyph("search") },
                                placeholder = {
                                    Text(if (tab == 1) "Search apps" else "Search files")
                                },
                                colors =
                                    TextFieldDefaults.colors(
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                        unfocusedContainerColor = colors.surfaceContainerHigh,
                                        focusedContainerColor = colors.surfaceContainerHigh,
                                    ),
                            )
                    }
                },
                bottomBar = {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (tab == 0) {
                            if (selection.isNotEmpty())
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    TextButton(onClick = { selection = emptySet() }) {
                                        Text("× ${selection.size}")
                                    }
                                    if (destination.isNotEmpty() && destination != path) {
                                        TextButton(
                                            onClick = {
                                                clip = selection.toList()
                                                move = false
                                                go(destination)
                                                dialog = "Paste"
                                            }
                                        ) {
                                            Text("Copy to " + File(destination).name)
                                        }
                                    }
                                    listOf("Copy", "Move").forEach { label ->
                                        TextButton(
                                            onClick = {
                                                move = label == "Move"
                                                clip = selection.toList()
                                                selection = emptySet()
                                            }
                                        ) {
                                            Text(label)
                                        }
                                    }
                                    if (selection.size == 1) {
                                        val f = File(selection.first())
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    prefs.edit {
                                                        it[favs] = it[favs].orEmpty() + f.path
                                                    }
                                                }
                                                selection = emptySet()
                                            }
                                        ) {
                                            Text("Favorite")
                                        }
                                        TextButton(
                                            onClick = {
                                                input = f.name
                                                dialog = "Rename"
                                            }
                                        ) {
                                            Text("Rename")
                                        }
                                        TextButton(
                                            onClick = {
                                                io {
                                                    Engine().use {
                                                        f.name +
                                                            " · " +
                                                            pretty(it.size(f.path)) +
                                                            " · " +
                                                            java.util.Date(f.lastModified())
                                                    }
                                                }
                                            }
                                        ) {
                                            Text("Details")
                                        }
                                        TextButton(onClick = { openFile(f, true) }) {
                                            Text("Share")
                                        }
                                    }
                                    TextButton(onClick = { dialog = "Delete" }) { Text("Delete") }
                                }
                            else if (pin != "")
                                Row {
                                    Button(
                                        enabled = path != "" && !restricted,
                                        onClick = {
                                            val key = stringPreferencesKey(pin)
                                            val target = path
                                            scope.launch { prefs.edit { it[key] = target } }
                                            pin = ""
                                            tab = 1
                                        },
                                    ) {
                                        Text("Pin this folder")
                                    }
                                    TextButton(onClick = { pin = "" }) { Text("Cancel") }
                                }
                            else if (clip.isNotEmpty())
                                Row {
                                    Button(
                                        enabled = path != "" && !restricted,
                                        onClick = {
                                            val dest = path
                                            val sources = clip
                                            scope.launch {
                                                val conflict =
                                                    withContext(Dispatchers.IO) {
                                                        sources.any {
                                                            File(dest, File(it).name).exists()
                                                        }
                                                    }
                                                if (path == dest && sources == clip) {
                                                    if (conflict) dialog = "Paste"
                                                    else enqueue(Conflict.SKIP)
                                                }
                                            }
                                        },
                                    ) {
                                        Text(if (move) "Move here" else "Copy here")
                                    }
                                    TextButton(onClick = { clip = emptyList() }) { Text("Cancel") }
                                }
                        }
                        active?.let { s ->
                            Surface(
                                onClick = { expanded = true },
                                shape = CircleShape,
                                color = colors.primaryContainer,
                                modifier = Modifier.padding(6.dp),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        progress = { s.fraction },
                                        modifier = Modifier.size(26.dp),
                                    )
                                    Text(
                                        "  " +
                                            s.info.substringBefore(" ·").ifEmpty { s.title } +
                                            "   " +
                                            (s.fraction * 100).toInt() +
                                            "%  "
                                    )
                                    Glyph("expand_less")
                                }
                            }
                            if (expanded)
                                ModalBottomSheet(onDismissRequest = { expanded = false }) {
                                    Column(Modifier.padding(24.dp)) {
                                        Heading(s.title)
                                        Heading(s.info.substringBefore(" ·"), size = 34)
                                        Text(s.file)
                                        LinearProgressIndicator(
                                            progress = { s.fraction },
                                            modifier =
                                                Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                        )
                                        Sub(s.info)
                                        RateChart(s.samples)
                                        Text(queue.find { it.id == s.id }?.dest.orEmpty())
                                        Row {
                                            TextButton(
                                                onClick = {
                                                    CopyEngineService.stopBatch(false)
                                                    expanded = false
                                                }
                                            ) {
                                                Text("Cancel")
                                            }
                                            Button(
                                                onClick = {
                                                    CopyEngineService.stopBatch(true)
                                                    expanded = false
                                                }
                                            ) {
                                                Text("Pause after item")
                                            }
                                        }
                                    }
                                }
                        }
                        if (!wide && selection.isEmpty() && clip.isEmpty() && pin == "" && tab < 3)
                            Dock(tab, ::switch)
                    }
                },
            ) { padding ->
                val body = Modifier.padding(padding).fillMaxSize().padding(horizontal = 20.dp)
                when (tab) {
                    0 ->
                        if (path == "")
                            LazyColumn(body, contentPadding = PaddingValues(bottom = 16.dp)) {
                                val browsing = category < 0 && !search
                                if (browsing) {
                                    item {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            volumes.take(2).forEachIndexed { i, v ->
                                                Drive(v, i, Modifier.weight(1f)) { go(v.dir.path) }
                                            }
                                        }
                                    }
                                    items(volumes.drop(2)) { v ->
                                        Drive(v, 1, Modifier.fillMaxWidth()) { go(v.dir.path) }
                                    }
                                    item {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Heading(
                                                "Categories",
                                                Modifier.weight(1f).padding(vertical = 18.dp),
                                            )
                                            TextButton(onClick = { more = !more }) {
                                                Text(if (more) "Less" else "See all  ›")
                                            }
                                        }
                                    }
                                    items(categories.indices.take(if (more) 7 else 4).chunked(2)) {
                                        pair ->
                                        Row(
                                            Modifier.padding(bottom = 10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            pair.forEach { i ->
                                                Row(
                                                    Modifier.weight(1f)
                                                        .clip(RoundedCornerShape(18.dp))
                                                        .background(colors.surfaceContainerHigh)
                                                        .clickable { category = i }
                                                        .padding(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Box(
                                                        Modifier.size(38.dp)
                                                            .background(
                                                                Color(shades[i]).copy(.18f),
                                                                RoundedCornerShape(12.dp),
                                                            ),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Glyph(kinds[i], Color(shades[i]))
                                                    }
                                                    Spacer(Modifier.width(8.dp))
                                                    Column {
                                                        Heading(categories[i], size = 15)
                                                        Sub("${media.counts[i]} files")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item {
                                        Heading("Recent files", Modifier.padding(vertical = 12.dp))
                                    }
                                }
                                val list = if (browsing) media.recent else media.matches
                                if (list.isEmpty()) item { Sub("No matching indexed files") }
                                items(list) { f ->
                                    FileTile(
                                        f,
                                        false,
                                        f.parentFile?.name.orEmpty(),
                                        selected = f.path in selection,
                                        hold = {
                                            selection =
                                                if (f.path in selection) selection - f.path
                                                else selection + f.path
                                        },
                                    ) {
                                        if (selection.isEmpty()) openFile(f, false, list)
                                        else
                                            selection =
                                                if (f.path in selection) selection - f.path
                                                else selection + f.path
                                    }
                                    if (!browsing)
                                        TextButton(
                                            onClick = {
                                                priorSearch = query
                                                reveal = f.path
                                                go(f.parent.orEmpty())
                                            }
                                        ) {
                                            Text("Show in folder")
                                        }
                                }
                                if (browsing) {
                                    item {
                                        Heading("Favorites", Modifier.padding(vertical = 12.dp))
                                    }
                                    items(settings[favs].orEmpty().sorted()) { p ->
                                        val folder by
                                            produceState(true, p) {
                                                value =
                                                    withContext(Dispatchers.IO) {
                                                        File(p).isDirectory
                                                    }
                                            }
                                        FileTile(
                                            File(p),
                                            folder,
                                            p,
                                            hold = {
                                                scope.launch {
                                                    prefs.edit { it[favs] = it[favs].orEmpty() - p }
                                                }
                                            },
                                        ) {
                                            if (folder) go(p) else openFile(File(p), false)
                                        }
                                    }
                                    item {
                                        TextButton(onClick = { switch(5) }) {
                                            Text("Undo & recycle bin")
                                        }
                                        UsbPanel(active == null)
                                    }
                                }
                            }
                        else
                            key(path, grid) {
                                val gridState = rememberLazyGridState()
                                LaunchedEffect(reveal, visible, busy) {
                                    if (!busy && reveal.isNotEmpty()) {
                                        val i = visible.indexOfFirst { it.path == reveal }
                                        if (i >= 0) {
                                            gridState.scrollToItem(
                                                i + if (sizes.isNotEmpty() && !grid) 1 else 0
                                            )
                                            delay(1800)
                                            reveal = ""
                                        }
                                    }
                                }
                                LazyVerticalGrid(
                                    if (grid) GridCells.Adaptive(106.dp) else GridCells.Fixed(1),
                                    body,
                                    state = gridState,
                                ) {
                                    if (sizes.isNotEmpty() && !grid)
                                        item {
                                            Sub(
                                                "Accessible storage · " + pretty(sizes.values.sum())
                                            )
                                        }
                                    if (busy) item { LinearProgressIndicator() }
                                    if (problem != "")
                                        item {
                                            Column {
                                                Text(problem)
                                                if (restricted)
                                                    Button(onClick = { bridge.connect() }) {
                                                        Text("Connect Shizuku")
                                                    }
                                            }
                                        }
                                    if (!busy && problem == "" && visible.isEmpty())
                                        item { Sub("No entries") }
                                    items(visible, key = { it.path }) { e ->
                                        val f = File(e.path)
                                        fun toggle() {
                                            selection =
                                                if (e.path in selection) selection - e.path
                                                else selection + e.path
                                        }
                                        val desc =
                                            if (e.folder && e.path in sizes)
                                                pretty(sizes.getValue(e.path))
                                            else if (grid)
                                                if (e.folder) "Folder" else pretty(e.size)
                                            else
                                                (if (e.folder) "Folder" else pretty(e.size)) +
                                                    " · " +
                                                    android.text.format.DateFormat.format(
                                                        "d MMM yyyy",
                                                        e.modified,
                                                    )
                                        FileTile(
                                            f,
                                            e.folder,
                                            if (e.path == reveal) "Found · $desc" else desc,
                                            e.path in selection,
                                            grid,
                                            hold = {
                                                if (!restricted) toggle()
                                                else if (!e.folder) {
                                                    input = e.path
                                                    dialog = "Export"
                                                }
                                            },
                                        ) {
                                            when {
                                                selection.isNotEmpty() -> toggle()
                                                e.folder -> go(e.path)
                                                restricted -> {
                                                    input = e.path
                                                    dialog = "Export"
                                                }
                                                else ->
                                                    openFile(
                                                        f,
                                                        false,
                                                        visible
                                                            .filterNot { it.folder }
                                                            .map { File(it.path) },
                                                    )
                                            }
                                        }
                                    }
                                }
                            }
                    1 ->
                        Column(body) {
                            if (picker)
                                FilterChip(
                                    selected = system,
                                    onClick = { system = !system },
                                    label = { Text("Include system apps") },
                                )
                            if (!picker && selectedApps.isEmpty())
                                Button(onClick = { picker = true }) {
                                    Text("+ Add your favorite apps")
                                }
                            LazyVerticalGrid(GridCells.Adaptive(84.dp), Modifier.fillMaxSize()) {
                                items(
                                    apps.filter {
                                        (picker || it.info.packageName in selectedApps) &&
                                            it.label.contains(query, true)
                                    },
                                    key = { it.info.packageName },
                                ) { app ->
                                    val id = app.info.packageName
                                    val icon by
                                        produceState<android.graphics.drawable.Drawable?>(
                                            null,
                                            id,
                                        ) {
                                            value =
                                                withContext(Dispatchers.IO) {
                                                    app.info.loadIcon(packageManager)
                                                }
                                        }
                                    Column(
                                        Modifier.combinedClickable(
                                                onLongClick = { appOpen(app, true) },
                                                onClick = {
                                                    if (picker)
                                                        scope.launch {
                                                            prefs.edit {
                                                                val set = it[appIds].orEmpty()
                                                                it[appIds] =
                                                                    if (id in set) set - id
                                                                    else set + id
                                                            }
                                                        }
                                                    else appOpen(app, false)
                                                },
                                            )
                                            .padding(vertical = 14.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        AsyncImage(icon, null, Modifier.size(50.dp))
                                        Sub(
                                            (if (picker && id in selectedApps) "✓ " else "") +
                                                app.label
                                        )
                                    }
                                }
                            }
                        }
                    2 ->
                        LazyColumn(body) {
                            item {
                                TextButton(onClick = { scope.launch { jobs.clear() } }) {
                                    Text("Clear finished")
                                }
                            }
                            items(queue, key = { it.id }) { b ->
                                Text(
                                    "#${b.id} · ${b.state} · ${b.next}/${b.paths().size}",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(b.dest)
                                Text(b.detail.substringBefore("\n"))
                                var receipt by remember { mutableStateOf(false) }
                                TextButton(onClick = { receipt = true }) {
                                    Text("Transfer receipt")
                                }
                                if (receipt)
                                    AlertDialog(
                                        onDismissRequest = { receipt = false },
                                        title = { Text("Transfer #${b.id}") },
                                        text = {
                                            val lines =
                                                remember(b.detail) { b.detail.lines().drop(1) }
                                            LazyColumn {
                                                item { Text("To " + b.dest + "\n" + b.policy) }
                                                itemsIndexed(b.paths()) { i, source ->
                                                    val result =
                                                        when {
                                                            i < b.next ->
                                                                lines.getOrNull(i) ?: "Processed"
                                                            i == b.next && b.state == "Failed" ->
                                                                b.detail.substringBefore("\n")
                                                            else -> "Unfinished"
                                                        }
                                                    Text(
                                                        source + "\n" + result,
                                                        Modifier.padding(vertical = 8.dp),
                                                    )
                                                }
                                            }
                                        },
                                        confirmButton = {
                                            TextButton(onClick = { receipt = false }) {
                                                Text("Close")
                                            }
                                        },
                                    )
                                Row {
                                    if (b.state == "Queued")
                                        TextButton(
                                            onClick = { scope.launch { jobs.prioritize(b.id) } }
                                        ) {
                                            Text("Move first")
                                        }
                                    if (
                                        b.state in
                                            listOf("Failed", "Interrupted", "Paused", "Queued")
                                    )
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    jobs.change(b.id, "Queued")
                                                    CopyEngineService.start(this@MainActivity)
                                                }
                                            }
                                        ) {
                                            Text("Resume")
                                        }
                                    if (b.state == "Queued" || b.state == "Paused")
                                        TextButton(
                                            onClick = {
                                                scope.launch { jobs.change(b.id, "Cancelled") }
                                            }
                                        ) {
                                            Text("Cancel")
                                        }
                                }
                                HorizontalDivider()
                            }
                        }
                    4 ->
                        Column(body.verticalScroll(rememberScrollState())) {
                            Sub("Manage access for this device. Changes open Android settings.")
                            listOf(
                                    Triple(
                                        "All files access",
                                        Environment.isExternalStorageManager(),
                                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    ),
                                    Triple(
                                        "Transfer notifications",
                                        getSystemService(
                                                android.app.NotificationManager::class.java
                                            )
                                            .areNotificationsEnabled(),
                                        Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                                    ),
                                    Triple(
                                        "Install updates",
                                        packageManager.canRequestPackageInstalls(),
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    ),
                                )
                                .forEach { (label, allowed, screen) ->
                                    Panel(
                                        when (screen) {
                                            Settings.ACTION_APP_NOTIFICATION_SETTINGS ->
                                                "notifications"
                                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES -> "download"
                                            else -> "folder"
                                        },
                                        label,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                if (allowed) "●  Allowed" else "○  Not granted",
                                                Modifier.weight(1f),
                                                color =
                                                    if (allowed) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Tool("open_in_new", "Manage $label") {
                                                runCatching {
                                                        startActivity(
                                                            if (
                                                                screen ==
                                                                    Settings
                                                                        .ACTION_APP_NOTIFICATION_SETTINGS
                                                            )
                                                                Intent(screen)
                                                                    .putExtra(
                                                                        Settings.EXTRA_APP_PACKAGE,
                                                                        packageName,
                                                                    )
                                                            else
                                                                Intent(
                                                                    screen,
                                                                    Uri.parse(
                                                                        "package:$packageName"
                                                                    ),
                                                                )
                                                        )
                                                    }
                                                    .onFailure { message("Open system settings") }
                                            }
                                        }
                                        Sub(
                                            when (screen) {
                                                Settings.ACTION_APP_NOTIFICATION_SETTINGS ->
                                                    "Show transfer progress and completion alerts."
                                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES ->
                                                    "Allow Android to install PixFiles updates."
                                                else ->
                                                    "Browse shared folders and analyze mounted drives."
                                            }
                                        )
                                    }
                                }
                            Panel("settings", "Shizuku") {
                                Text(bridge.state)
                                Button(onClick = { bridge.connect() }) { Text("Connect Shizuku") }
                            }
                        }
                    6 ->
                        Column(body.verticalScroll(rememberScrollState())) { ModulePanel(revision) }
                    5 ->
                        LazyColumn(body) {
                            if (history.isEmpty()) item { Text("Nothing to restore") }
                            items(history, key = { it.first }) { (key, item) ->
                                ListItem(
                                    headlineContent = { Text(item.original.name) },
                                    supportingContent = { Sub(item.original.parent.orEmpty()) },
                                    trailingContent = {
                                        TextButton(
                                            onClick = {
                                                io {
                                                    journal.restore(key, item)
                                                    "Restored"
                                                }
                                            }
                                        ) {
                                            Text(if (item.trash) "Restore" else "Undo")
                                        }
                                    },
                                )
                            }
                        }
                    else ->
                        Column(body.verticalScroll(rememberScrollState())) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                listOf("Module Store" to 6, "Permissions" to 4).forEach {
                                    (title, route) ->
                                    val accent =
                                        if (route == 6) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.tertiaryContainer
                                    Surface(
                                        onClick = { switch(route) },
                                        modifier = Modifier.weight(1f),
                                        color = accent,
                                        shape = RoundedCornerShape(24.dp),
                                    ) {
                                        Column(
                                            Modifier.padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Glyph(
                                                if (route == 6) "apps" else "lock",
                                                LocalContentColor.current,
                                                28,
                                            )
                                            Text(
                                                title,
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                        }
                                    }
                                }
                            }
                            Panel("palette", "Appearance") {
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    listOf("System", "Light", "Dark", "OLED").forEach { mode ->
                                        FilterChip(
                                            selected = (settings[themeKey] ?: "System") == mode,
                                            onClick = {
                                                scope.launch { prefs.edit { it[themeKey] = mode } }
                                            },
                                            label = { Text(mode) },
                                        )
                                    }
                                }
                            }
                            Panel("folder", "File management") {
                                ListItem(
                                    colors =
                                        ListItemDefaults.colors(containerColor = Color.Transparent),
                                    headlineContent = { Text("Show hidden files") },
                                    trailingContent = { Switch(hidden, { hidden = it }) },
                                )
                                ListItem(
                                    colors =
                                        ListItemDefaults.colors(containerColor = Color.Transparent),
                                    headlineContent = { Text("Verify copied files") },
                                    trailingContent = {
                                        Switch(
                                            settings[checkKey] == true,
                                            { v ->
                                                scope.launch { prefs.edit { it[checkKey] = v } }
                                            },
                                        )
                                    },
                                )
                            }
                            Panel("delete", "Recycle bin") {
                                TextButton(onClick = { switch(5) }) { Text("Undo & recycle bin") }
                                Sub("Keep deleted files for")
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    listOf(7, 30, 90, 0).forEach { days ->
                                        FilterChip(
                                            selected = (settings[retention] ?: 30) == days,
                                            onClick = {
                                                scope.launch { prefs.edit { it[retention] = days } }
                                            },
                                            label = {
                                                Text(if (days == 0) "Forever" else "$days days")
                                            },
                                        )
                                    }
                                }
                            }
                            Panel(
                                "info",
                                "PixFiles " +
                                    packageManager.getPackageInfo(packageName, 0).versionName,
                            ) {
                                Button(
                                    enabled = !checking,
                                    onClick = {
                                        scope.launch {
                                            checking = true
                                            runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        checkUpdate(this@MainActivity)
                                                    }
                                                }
                                                .onSuccess {
                                                    update = it
                                                    if (it == null)
                                                        message("No newer stable APK available")
                                                }
                                                .onFailure {
                                                    message("Could not check GitHub releases")
                                                }
                                            checking = false
                                        }
                                    },
                                ) {
                                    Text(
                                        if (checking) "Please wait…" else "Check GitHub for updates"
                                    )
                                }
                                update?.let { candidate ->
                                    Button(
                                        enabled = !checking,
                                        onClick = {
                                            scope.launch {
                                                checking = true
                                                runCatching {
                                                        val intent =
                                                            withContext(Dispatchers.IO) {
                                                                fetchUpdate(
                                                                    this@MainActivity,
                                                                    candidate,
                                                                )
                                                            }
                                                        startActivity(intent)
                                                    }
                                                    .onFailure { message(it.message.orEmpty()) }
                                                checking = false
                                            }
                                        },
                                    ) {
                                        Text("Download & install " + candidate.version)
                                    }
                                }
                            }
                        }
                }
            }
        }
        if (dialog != "")
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = {
                    Text(
                        when (dialog) {
                            "Paste" -> "If names match"
                            "App" -> pkg
                            "Export" -> "Copy to Downloads?"
                            else -> dialog
                        }
                    )
                },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        when (dialog) {
                            "Paste" -> {
                                Text(
                                    "Apply one choice to all ${clip.size} selected items. Replace merges folders and overwrites matching files."
                                )
                                listOf(
                                        "Skip" to Conflict.SKIP,
                                        "Keep both" to Conflict.BOTH,
                                        "Replace" to Conflict.REPLACE,
                                    )
                                    .forEach { (label, p) ->
                                        TextButton(onClick = { enqueue(p) }) { Text(label) }
                                    }
                            }
                            "App" -> {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            prefs.edit { it[appIds] = it[appIds].orEmpty() - pkg }
                                        }
                                        dialog = ""
                                    }
                                ) {
                                    Text("Remove from Apps")
                                }
                                TextButton(
                                    onClick = {
                                        val id = pkg
                                        dialog = ""
                                        io { exportApk(id) }
                                    }
                                ) {
                                    Text("Export APK")
                                }
                                choices.forEach { f ->
                                    TextButton(onClick = { go(f.path) }) { Text(f.path) }
                                }
                                for (dir in listOf("data", "obb")) TextButton(
                                    onClick = { go(File(primary, "Android/$dir/$pkg").path) }
                                ) {
                                    Text("Android/$dir")
                                }
                                TextButton(
                                    onClick = {
                                        pin = pkg
                                        go("")
                                    }
                                ) {
                                    Text("Pin folder")
                                }
                                TextButton(
                                    onClick = {
                                        val k = stringPreferencesKey(pkg)
                                        scope.launch { prefs.edit { it.remove(k) } }
                                        dialog = ""
                                    }
                                ) {
                                    Text("Remove pin")
                                }
                                TextButton(
                                    onClick = {
                                        startActivity(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.parse("package:$pkg"),
                                            )
                                        )
                                    }
                                ) {
                                    Text("App info")
                                }
                            }
                            "Delete" ->
                                Text("Move ${selection.size} selected items to the recycle bin?")
                            "Export" -> Text(input)
                            else -> OutlinedTextField(input, { input = it }, singleLine = true)
                        }
                    }
                },
                dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Cancel") } },
                confirmButton = {
                    if (dialog != "Paste" && dialog != "App")
                        Button(
                            onClick = {
                                val action = dialog
                                val targets = selection
                                val name = input
                                val dir = File(path)
                                dialog = ""
                                selection = emptySet()
                                io {
                                    when (action) {
                                        "Export" -> bridge.export(name, File(primary, "Download"))
                                        "Delete" -> targets.forEach { journal.recycle(File(it)) }
                                        else -> {
                                            require(
                                                name.isNotBlank() &&
                                                    name != "." &&
                                                    name != ".." &&
                                                    !name.contains('/') &&
                                                    !name.contains('\u0000')
                                            ) {
                                                "Invalid name"
                                            }
                                            val dest = File(dir, name)
                                            if (action == "Rename")
                                                journal.rename(File(targets.single()), dest)
                                            else check(dest.mkdir()) { "Cannot create folder" }
                                        }
                                    }
                                    if (action == "Delete" || action == "Rename")
                                        "Done · Restore in Undo & recycle bin"
                                    else "Done"
                                }
                            }
                        ) {
                            Text("Confirm")
                        }
                },
            )
    }
}
