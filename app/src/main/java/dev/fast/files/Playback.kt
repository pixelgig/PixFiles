package dev.fast.files

import android.media.*
import android.net.Uri
import android.view.*
import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import coil.compose.AsyncImage
import kotlinx.coroutines.*

private fun clock(ms: Int): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600)
        "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}

@Composable
fun Playback(uri: Uri, name: String, audio: Boolean, immersive: Boolean, toggle: () -> Unit) {
    val context = LocalContext.current
    val player = remember(uri) { MediaPlayer() }
    val lifecycle = (androidx.activity.compose.LocalActivity.current as ComponentActivity).lifecycle
    val manager = remember { context.getSystemService(AudioManager::class.java) }
    val attributes = remember {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(
                if (audio) AudioAttributes.CONTENT_TYPE_MUSIC
                else AudioAttributes.CONTENT_TYPE_MOVIE
            )
            .build()
    }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var position by rememberSaveable { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var ratio by remember { mutableFloatStateOf(16f / 9) }
    var controls by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }
    var failure by remember { mutableStateOf("") }
    var dragging by remember { mutableFloatStateOf(-1f) }
    var artist by remember { mutableStateOf("") }
    var title by remember { mutableStateOf(name.substringBeforeLast('.')) }
    var artwork by remember { mutableStateOf<ByteArray?>(null) }
    var completed by remember { mutableStateOf(false) }
    val focus = remember {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                if (change < 0 && playing) {
                    runCatching { player.pause() }
                    playing = false
                    controls = true
                }
            }
            .build()
    }
    fun pause() {
        if (playing) runCatching { player.pause() }
        playing = false
        manager.abandonAudioFocusRequest(focus)
    }
    fun play() {
        if (!prepared || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        runCatching {
                if (completed) {
                    player.seekTo(0)
                    position = 0
                    completed = false
                }
                player.start()
                playing = true
            }
            .onFailure { failure = "Playback could not start." }
    }
    fun seek(to: Int) {
        if (prepared) {
            position = to.coerceIn(0, duration)
            completed = false
            player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST_SYNC)
        }
    }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) pause()
        }
        lifecycle.addObserver(observer)
        player.setAudioAttributes(attributes)
        player.setOnPreparedListener {
            prepared = true
            duration = it.duration.coerceAtLeast(0)
            if (position > 0) seek(position)
            play()
        }
        player.setOnVideoSizeChangedListener { _, w, h ->
            if (w > 0 && h > 0) ratio = w.toFloat() / h
        }
        player.setOnErrorListener { _, _, _ ->
            playing = false
            prepared = false
            failure =
                "This device cannot decode this stream. The file may be damaged or require a different codec."
            true
        }
        player.setOnCompletionListener {
            playing = false
            completed = true
            position = duration
            controls = true
            manager.abandonAudioFocusRequest(focus)
        }
        onDispose {
            lifecycle.removeObserver(observer)
            pause()
            player.setOnPreparedListener(null)
            player.release()
        }
    }
    LaunchedEffect(uri) {
        try {
            val fd =
                withContext(Dispatchers.IO) {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")!!
                }
            fd.use {
                if (it.declaredLength < 0) player.setDataSource(it.fileDescriptor)
                else player.setDataSource(it.fileDescriptor, it.startOffset, it.declaredLength)
            }
            player.prepareAsync()
        } catch (e: Exception) {
            failure = "Cannot open this media file."
        }
    }
    LaunchedEffect(uri, audio) {
        if (audio)
            background {
                    val meta = MediaMetadataRetriever()
                    try {
                        meta.setDataSource(context, uri)
                        Triple(
                            meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                            meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                            meta.embeddedPicture,
                        )
                    } finally {
                        meta.release()
                    }
                }
                .onSuccess { (t, a, picture) ->
                    title = t ?: title
                    artist = a.orEmpty()
                    artwork = picture
                }
    }
    LaunchedEffect(playing) {
        while (playing) {
            position = player.currentPosition
            delay(300)
        }
    }
    LaunchedEffect(controls, playing, dragging, immersive) {
        if (playing && controls && !audio && dragging < 0 && immersive) {
            delay(3000)
            controls = false
        }
    }
    if (failure != "") {
        Notice("Playback unavailable", failure)
        return
    }
    val transport: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth()
                .widthIn(max = 600.dp)
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Slider(
                value =
                    if (dragging < 0)
                        position.toFloat().coerceIn(0f, duration.coerceAtLeast(1).toFloat())
                    else dragging,
                onValueChange = { dragging = it },
                enabled = prepared && duration > 0,
                valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                onValueChangeFinished = {
                    if (dragging >= 0) seek(dragging.toInt())
                    dragging = -1f
                },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Sub(clock(if (dragging < 0) position else dragging.toInt()))
                Sub(clock(duration))
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                TextButton(
                    enabled = prepared,
                    onClick = {
                        val next =
                            when (speed) {
                                1f -> 1.25f
                                1.25f -> 1.5f
                                1.5f -> 2f
                                2f -> 0.75f
                                else -> 1f
                            }
                        runCatching {
                            player.playbackParams = player.playbackParams.setSpeed(next)
                            if (!playing) player.pause()
                            speed = next
                        }
                    },
                ) {
                    Text("$speed×")
                }
                Tool("replay_10", "Back ten seconds") { seek(position - 10000) }
                FilledIconButton(
                    onClick = { if (playing) pause() else play() },
                    enabled = prepared,
                    modifier = Modifier.size(64.dp),
                ) {
                    Glyph(if (playing) "pause" else "play_arrow", colors.onPrimary, 36)
                }
                Tool("forward_10", "Forward ten seconds") { seek(position + 10000) }
                if (audio) Tool("replay", "Restart") { seek(0) }
                else
                    Tool(if (immersive) "fullscreen_exit" else "fullscreen", "Full screen") {
                        controls = true
                        toggle()
                    }
            }
        }
    }
    if (audio) {
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .background(Brush.verticalGradient(listOf(colors.primaryContainer, Color.Black)))
        ) {
            val compact = maxHeight < 430.dp
            val cover = minOf(maxWidth * .68f, maxHeight * .39f)
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly,
            ) {
                if (!compact)
                    Box(
                        Modifier.size(cover)
                            .clip(RoundedCornerShape(32.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(colors.primary.copy(.24f), colors.secondary.copy(.36f))
                                )
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (artwork != null)
                            AsyncImage(
                                artwork,
                                title,
                                Modifier.fillMaxSize(),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            )
                        else
                            Box(
                                Modifier.fillMaxSize(.62f)
                                    .background(Color.Black.copy(.25f), CircleShape)
                                    .border(1.dp, colors.primary.copy(.45f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Glyph("music_note", colors.primary, 64)
                            }
                    }
                Column(
                    Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Heading(title, size = 23)
                    Sub(
                        artist.ifBlank {
                            name.substringAfterLast('.', "Audio").uppercase() + "  ·  Local audio"
                        }
                    )
                }
                transport()
            }
        }
    } else {
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable { controls = !controls },
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(
                            object : SurfaceHolder.Callback {
                                override fun surfaceCreated(h: SurfaceHolder) {
                                    runCatching { player.setDisplay(h) }
                                }

                                override fun surfaceChanged(
                                    h: SurfaceHolder,
                                    format: Int,
                                    w: Int,
                                    height: Int,
                                ) {}

                                override fun surfaceDestroyed(h: SurfaceHolder) {
                                    runCatching { player.setDisplay(null) }
                                }
                            }
                        )
                    }
                },
                modifier = Modifier.aspectRatio(ratio),
            )
            if (!prepared) CircularProgressIndicator()
            if (controls)
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(.95f))
                            )
                        )
                        .then(if (immersive) Modifier.navigationBarsPadding() else Modifier)
                ) {
                    transport()
                }
        }
    }
}
