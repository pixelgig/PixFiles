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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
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
private val darkKey = booleanPreferencesKey("oled")
private val checkKey = booleanPreferencesKey("verify")

private data class Volume(val dir: File, val title: String, val detail: String)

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

    override fun onResume() {
        super.onResume()
        granted = Environment.isExternalStorageManager()
        revision++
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
            val dark = isSystemInDarkTheme() || prefs[darkKey] == true
            val colors =
                when {
                    Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                    Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                    dark -> darkColorScheme()
                    else -> lightColorScheme()
                }
            MaterialTheme(
                colorScheme =
                    if (prefs[darkKey] == true)
                        colors.copy(background = Color.Black, surface = Color.Black)
                    else colors
            ) {
                Surface(Modifier.fillMaxSize()) {
                    if (granted) Browser(prefs)
                    else
                        Column(
                            Modifier.safeDrawingPadding().padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text("My Fast Files", style = MaterialTheme.typography.headlineLarge)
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

    private fun pretty(n: Long) = Formatter.formatShortFileSize(this, n)

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun openFile(f: File, share: Boolean) {
        runCatching {
                val u = FileProvider.getUriForFile(this, "$packageName.files", f)
                val mime =
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
                        ?: "application/octet-stream"
                val i =
                    if (share)
                        Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, u)
                    else Intent(Intent.ACTION_VIEW).setDataAndType(u, mime)
                startActivity(
                    Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
                )
            }
            .onFailure { message(it.message.orEmpty()) }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun Browser(settings: Preferences) {
        val scope = rememberCoroutineScope()
        val jobs = remember { QueueDb.get(this) }
        val queue by remember { jobs.observe() }.collectAsState(emptyList())
        val active by CopyEngineService.status.collectAsState()
        val refresh by CopyEngineService.refresh.collectAsState()
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var path by rememberSaveable { mutableStateOf("") }
        var query by rememberSaveable { mutableStateOf("") }
        var hidden by rememberSaveable { mutableStateOf(false) }
        var system by rememberSaveable { mutableStateOf(false) }
        var sort by rememberSaveable { mutableIntStateOf(0) }
        var dialog by remember { mutableStateOf("") }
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
            path = p
            tab = 0
            query = ""
            selection = emptySet()
            dialog = ""
        }
        fun back() {
            when {
                selection.isNotEmpty() -> selection = emptySet()
                query.isNotEmpty() -> query = ""
                tab != 0 -> go(path)
                path.isNotEmpty() ->
                    go(if (root == null || path == root.path) "" else File(path).parent.orEmpty())
                else -> pin = ""
            }
        }
        BackHandler(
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
                    verify = settings[checkKey] == true,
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
            val engine = Engine()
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
                                            if (entries.size == 256 && now - last >= 250) {
                                                last = now
                                                val partial =
                                                    collected.filter {
                                                        includeHidden ||
                                                            !File(it.path).name.startsWith(".")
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
                            all.filter { hidden || !File(it.path).name.startsWith(".") }
                                .sortedWith(
                                    compareByDescending<Entry> { it.folder }
                                        .thenByDescending {
                                            when (sort) {
                                                1 -> it.size
                                                2 -> it.modified
                                                else -> 0L
                                            }
                                        }
                                        .thenBy { File(it.path).name.lowercase() }
                                )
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
        LaunchedEffect(tab, system, revision) {
            if (tab == 1)
                apps =
                    withContext(Dispatchers.IO) {
                        packageManager
                            .getInstalledApplications(0)
                            .filter { system || it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
                            .map { App(it, it.loadLabel(packageManager).toString()) }
                            .sortedBy { it.label.lowercase() }
                    }
        }
        val visible =
            remember(entries, query) { entries.filter { File(it.path).name.contains(query, true) } }
        Scaffold(
            topBar = {
                Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (tab == 0 && path != "")
                            TextButton(onClick = { back() }) { Text("‹ Back") }
                        Text(
                            listOf("Files", "Apps", "Transfers", "Settings")[tab],
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        if (tab == 0 && path != "" && !restricted)
                            TextButton(
                                onClick = {
                                    input = ""
                                    dialog = "New folder"
                                }
                            ) {
                                Text("+ Folder")
                            }
                        if (tab == 1)
                            TextButton(onClick = { system = !system }) {
                                Text(if (system) "Hide system" else "Show system")
                            }
                    }
                    if (tab == 0 && path != "") {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(onClick = { go("") }) { Text("Storage") }
                            generateSequence(File(path)) { if (it == root) null else it.parentFile }
                                .toList()
                                .asReversed()
                                .filter { root != null }
                                .forEach { f ->
                                    TextButton(onClick = { go(f.path) }) {
                                        Text("› " + if (f == root) "Root" else f.name)
                                    }
                                }
                        }
                    }
                    if (tab == 1 || tab == 0 && path != "")
                        OutlinedTextField(
                            query,
                            { query = it },
                            Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = {
                                Text(if (tab == 0) "Search this folder" else "Search apps")
                            },
                        )
                    if (tab == 0 && path != "")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(onClick = { sort = (sort + 1) % 3 }) {
                                Text("Sort · " + listOf("Name", "Size", "Date")[sort])
                            }
                            TextButton(onClick = { hidden = !hidden }) {
                                Text(if (hidden) "Hide dotfiles" else "Show hidden")
                            }
                            if (!restricted)
                                TextButton(
                                    onClick = { selection = visible.map { it.path }.toSet() }
                                ) {
                                    Text("Select all")
                                }
                        }
                }
            },
            bottomBar = {
                Column(Modifier.navigationBarsPadding()) {
                    if (tab == 0) {
                        if (selection.isNotEmpty())
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                TextButton(onClick = { selection = emptySet() }) {
                                    Text("× ${selection.size}")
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
                                    TextButton(onClick = { openFile(f, true) }) { Text("Share") }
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
                                    onClick = { dialog = "Paste" },
                                ) {
                                    Text(if (move) "Move here" else "Copy here")
                                }
                                TextButton(onClick = { clip = emptyList() }) { Text("Cancel") }
                            }
                    }
                    active?.let { s ->
                        ElevatedCard(
                            onClick = { expanded = !expanded },
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(s.title + "  " + s.info)
                                LinearProgressIndicator(
                                    progress = { s.fraction },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (expanded) {
                                    Text(s.file)
                                    Text(queue.find { it.id == s.id }?.dest.orEmpty())
                                    Row {
                                        TextButton(
                                            onClick = { CopyEngineService.stopBatch(true) }
                                        ) {
                                            Text("Pause after item")
                                        }
                                        TextButton(
                                            onClick = { CopyEngineService.stopBatch(false) }
                                        ) {
                                            Text("Cancel")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        listOf("Files", "Apps", "Queue", "Settings").forEachIndexed { i, label ->
                            TextButton(
                                onClick = {
                                    tab = i
                                    selection = emptySet()
                                    query = ""
                                }
                            ) {
                                Text(
                                    label,
                                    color =
                                        if (tab == i) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
        ) { padding ->
            val body = Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)
            when (tab) {
                0 ->
                    if (path == "")
                        Column(body.verticalScroll(rememberScrollState())) {
                            Text(
                                "Storage",
                                Modifier.padding(vertical = 16.dp),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            volumes.forEach { v ->
                                ElevatedCard(
                                    onClick = { go(v.dir.path) },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                ) {
                                    Column(Modifier.padding(20.dp)) {
                                        Text(v.title, style = MaterialTheme.typography.titleLarge)
                                        Text(v.detail)
                                    }
                                }
                            }
                            UsbPanel(active == null)
                        }
                    else
                        key(path) {
                            LazyColumn(body) {
                                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                else if (problem != "")
                                    item {
                                        Text(problem)
                                        if (restricted)
                                            Button(onClick = { bridge.connect() }) {
                                                Text("Connect Shizuku")
                                            }
                                    }
                                else if (visible.isEmpty()) item { Text("No entries") }
                                items(visible, key = { it.path }) { e ->
                                    val f = File(e.path)
                                    fun toggle() {
                                        selection =
                                            if (e.path in selection) selection - e.path
                                            else selection + e.path
                                    }
                                    ListItem(
                                        headlineContent = {
                                            Text(
                                                f.name,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        leadingContent = {
                                            Text(
                                                if (e.path in selection) "✓"
                                                else if (e.folder) "▸" else "·",
                                                style = MaterialTheme.typography.headlineSmall,
                                            )
                                        },
                                        supportingContent = {
                                            Text(
                                                (if (e.folder) "Folder" else pretty(e.size)) +
                                                    " · " +
                                                    java.text.DateFormat.getDateInstance()
                                                        .format(java.util.Date(e.modified))
                                            )
                                        },
                                        modifier =
                                            Modifier.combinedClickable(
                                                onLongClick = { if (!restricted) toggle() },
                                                onClick = {
                                                    when {
                                                        selection.isNotEmpty() -> toggle()
                                                        e.folder -> go(e.path)
                                                        restricted -> dialog = "Export"
                                                        else -> openFile(f, false)
                                                    }
                                                    if (restricted && !e.folder) input = e.path
                                                },
                                            ),
                                    )
                                }
                            }
                        }
                1 ->
                    LazyVerticalGrid(GridCells.Adaptive(88.dp), body) {
                        items(
                            apps.filter { it.label.contains(query, true) },
                            key = { it.info.packageName },
                        ) { app ->
                            val id = app.info.packageName
                            val icon by
                                produceState<android.graphics.drawable.Drawable?>(null, id) {
                                    value =
                                        withContext(Dispatchers.IO) {
                                            app.info.loadIcon(packageManager)
                                        }
                                }
                            Column(
                                Modifier.combinedClickable(
                                        onLongClick = {
                                            choices = emptyList()
                                            pkg = id
                                            dialog = "App"
                                        },
                                        onClick = {
                                            pkg = id
                                            scope.launch {
                                                val pinned = settings[stringPreferencesKey(id)]
                                                choices =
                                                    withContext(Dispatchers.IO) {
                                                        resolve(primary, id, pinned)
                                                    }
                                                if (choices.size == 1) go(choices.first().path)
                                                else dialog = "App"
                                            }
                                        },
                                    )
                                    .padding(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                AsyncImage(icon, null, Modifier.size(48.dp))
                                Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                            Text(b.detail)
                            Row {
                                if (b.state == "Queued")
                                    TextButton(
                                        onClick = { scope.launch { jobs.prioritize(b.id) } }
                                    ) {
                                        Text("Move first")
                                    }
                                if (b.state in listOf("Failed", "Interrupted", "Paused", "Queued"))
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
                else ->
                    Column(body) {
                        listOf("True black" to darkKey, "Verify file contents" to checkKey)
                            .forEach { (label, k) ->
                                ListItem(
                                    headlineContent = { Text(label) },
                                    trailingContent = {
                                        Switch(
                                            settings[k] == true,
                                            { v -> scope.launch { prefs.edit { it[k] = v } } },
                                        )
                                    },
                                )
                            }
                        Text(bridge.state)
                        Button(onClick = { bridge.connect() }) { Text("Connect Shizuku") }
                        Text(
                            "Long-press an app to pin a folder or browse its Android/data and obb locations.",
                            Modifier.padding(vertical = 16.dp),
                        )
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
                                Text(
                                    "Permanently delete ${selection.size} selected items and their contents?"
                                )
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
                                        "Delete" ->
                                            targets.forEach { deleteTree(File(it).toPath()) }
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
                                                java.nio.file.Files.move(
                                                    File(targets.single()).toPath(),
                                                    dest.toPath(),
                                                )
                                            else check(dest.mkdir()) { "Cannot create folder" }
                                        }
                                    }
                                    "Done"
                                }
                            }
                        ) {
                            Text("Confirm")
                        }
                },
            )
    }
}

private fun resolve(root: File, id: String, pin: String?): List<File> {
    if (pin != null && File(pin).isDirectory) return listOf(File(pin))
    val folders =
        when (id) {
            "com.whatsapp" -> listOf("Android/media/com.whatsapp/WhatsApp/Media", "WhatsApp/Media")
            "org.telegram.messenger" -> listOf("Android/media/$id/Telegram", "Telegram")
            "com.instagram.android" -> listOf("Pictures/Instagram", "Movies/Instagram")
            "com.android.chrome",
            "com.android.providers.downloads.ui" -> listOf("Download")
            else ->
                when {
                    id.contains("camera", true) -> listOf("DCIM/Camera")
                    id.contains("screenshot", true) ->
                        listOf("Pictures/Screenshots", "DCIM/Screenshots")
                    else -> emptyList()
                }
        }
    return (folders + "Android/media/$id").map { File(root, it) }.filter { it.isDirectory }
}

// Do not follow links while traversing a selected directory.
private fun deleteTree(path: java.nio.file.Path) {
    java.nio.file.Files.walkFileTree(
        path,
        object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            override fun visitFile(
                file: java.nio.file.Path,
                attrs: java.nio.file.attribute.BasicFileAttributes,
            ): java.nio.file.FileVisitResult {
                java.nio.file.Files.delete(file)
                return java.nio.file.FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(
                dir: java.nio.file.Path,
                error: java.io.IOException?,
            ): java.nio.file.FileVisitResult {
                if (error != null) throw error
                java.nio.file.Files.delete(dir)
                return java.nio.file.FileVisitResult.CONTINUE
            }
        },
    )
}
