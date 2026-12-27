@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.fast.files

import android.content.Context
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.pointer.pointerInput
import android.provider.MediaStore
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import java.io.File

val outfit =
    FontFamily(
        Font(R.font.pix400),
        Font(R.font.pix500, FontWeight.Medium),
        Font(R.font.pix600, FontWeight.SemiBold),
    )
private val icons = FontFamily(Font(R.font.pixicons))
val colors
    @Composable get() = MaterialTheme.colorScheme

@Composable
fun PixTheme(dark: Boolean, oled: Boolean = true, body: @Composable () -> Unit) {
    val ink = if (dark) Color(0xfff5f5f5) else Color(0xff101216)
    val accent = if (dark) Color(0xff8ed8b5) else Color(0xff00654b)
    val base = if (dark && oled) Color.Black else if (dark) Color(0xff090a0b) else Color.White
    val panel = if (dark) Color(0xff121212) else Color(0xfff5f6f8)
    val raised = if (dark) Color(0xff1c1c1e) else Color(0xffe9ecf0)
    val palette =
        (if (dark) darkColorScheme() else lightColorScheme()).copy(
            background = base,
            onBackground = ink,
            surface = base,
            onSurface = ink,
            primary = accent,
            onPrimary = base,
            secondary = if (dark) Color(0xffb5adff) else Color(0xff584aa7),
            primaryContainer = if (dark) Color(0xff16382e) else Color(0xffd6f6e9),
            onPrimaryContainer = ink,
            surfaceContainer = panel,
            surfaceContainerHigh = raised,
            surfaceVariant = raised,
            onSurfaceVariant = if (dark) Color(0xffa7a7af) else Color(0xff575962),
        )
    val type = Typography()
    MaterialTheme(
        colorScheme = palette,
        typography =
            type.copy(
                bodyLarge = type.bodyLarge.copy(fontFamily = outfit),
                bodyMedium = type.bodyMedium.copy(fontFamily = outfit),
                labelLarge = type.labelLarge.copy(fontFamily = outfit),
                titleMedium = type.titleMedium.copy(fontFamily = outfit),
                headlineLarge = type.headlineLarge.copy(fontFamily = outfit),
            ),
        content = body,
    )
}

@Composable
fun Glyph(name: String, tint: Color = colors.onSurface, size: Int = 24) {
    Text(
        name,
        Modifier.clearAndSetSemantics {},
        color = tint,
        fontFamily = icons,
        fontSize = size.sp,
        lineHeight = (size + 2).sp,
        letterSpacing = 0.sp,
        style = TextStyle(fontFeatureSettings = "liga"),
        softWrap = false,
        maxLines = 1,
    )
}

@Composable
fun Tool(icon: String, label: String, action: () -> Unit) {
    IconButton(onClick = action, modifier = Modifier.semantics { contentDescription = label }) {
        Glyph(icon)
    }
}

@Composable
fun Heading(title: String, modifier: Modifier = Modifier, size: Int = 23) {
    Text(
        title,
        modifier,
        fontFamily = outfit,
        fontSize = size.sp,
        lineHeight = (size + 5).sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-.45).sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Sub(text: String) {
    Text(
        text,
        color = colors.onSurfaceVariant,
        fontFamily = outfit,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Dock(selected: Int, choose: (Int) -> Unit) {
    val tint = colors.primary
    Row(
        Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .heightIn(min = 70.dp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    listOf(
                        tint.copy(.19f),
                        colors.surfaceContainerHigh,
                        colors.surfaceContainerHigh,
                        colors.secondary.copy(.17f),
                    )
                )
            )
            .border(1.dp, tint.copy(.28f), CircleShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf("Browse" to "folder", "Apps" to "grid_view", "Transfers" to "swap_horiz")
            .forEachIndexed { i, (label, icon) ->
                Column(
                    Modifier.weight(1f).clickable { choose(i) }.padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(60.dp, 32.dp)
                            .background(
                                if (selected == i) tint else Color.Transparent,
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(icon, if (selected == i) colors.onPrimary else colors.onSurface, 23)
                    }
                    Text(label, fontFamily = outfit, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
    }
}

@Composable
fun Drive(v: Volume, index: Int, modifier: Modifier, open: () -> Unit) {
    val accent = if (index == 0) colors.primary else colors.secondary
    val shape =
        androidx.compose.foundation.shape.GenericShape { size, _ ->
            val w = size.width
            val h = size.height
            val r = minOf(w * .14f, h * .18f)
            moveTo(0f, r)
            quadraticTo(0f, 0f, r, 0f)
            lineTo(w * .36f, 0f)
            cubicTo(w * .46f, 0f, w * .46f, h * .095f, w * .56f, h * .095f)
            lineTo(w - r, h * .095f)
            quadraticTo(w, h * .095f, w, r + h * .095f)
            lineTo(w, h - r)
            quadraticTo(w, h, w - r, h)
            lineTo(r, h)
            quadraticTo(0f, h, 0f, h - r)
            close()
        }
    val shade = Brush.linearGradient(listOf(accent.copy(.30f), accent.copy(.09f)))
    Column(
        modifier
            .clip(shape)
            .background(shade)
            .border(1.dp, accent.copy(.2f), shape)
            .clickable(onClick = open)
            .padding(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Glyph(if (index == 0) "smartphone" else "usb", accent, 32)
            Glyph("north_east", colors.onSurface, 18)
        }
        Spacer(Modifier.height(9.dp))
        Heading(v.title, size = 17)
        Sub(v.detail)
        Spacer(Modifier.height(9.dp))
        LinearProgressIndicator(
            progress = { v.used },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
            color = accent,
            trackColor = accent.copy(.18f),
        )
    }
}

val categories = listOf("Images", "Videos", "Audio", "Documents", "Downloads", "APKs", "Archives")
val kinds =
    listOf("image", "movie", "music_note", "description", "download", "android", "folder_zip")
val shades =
    listOf(0xffed879c, 0xffad98fa, 0xffffa65c, 0xff71a9ff, 0xff56bbad, 0xff70bf80, 0xfff2bc59)

fun kind(f: File) =
    when (f.extension.lowercase()) {
        "jpg",
        "gif",
        "png",
        "jpeg",
        "webp",
        "heic",
        "bmp",
        "avif" -> 0
        "mp4",
        "mkv",
        "mov",
        "avi",
        "webm",
        "3gp" -> 1
        "mp3",
        "m4a",
        "wav",
        "ogg",
        "aac",
        "flac" -> 2
        "apk",
        "apks",
        "xapk" -> 5
        "zip",
        "rar",
        "7z",
        "tar",
        "gz" -> 6
        "pdf",
        "docx",
        "txt",
        "csv",
        "pptx",
        "xlsx",
        "odt",
        "doc",
        "md",
        "rtf" -> 3
        else -> -1
    }

@Composable
fun FileTile(
    file: File,
    folder: Boolean,
    detail: String,
    selected: Boolean = false,
    grid: Boolean = false,
    hold: () -> Unit,
    open: () -> Unit,
) {
    var peeking by remember(file) { mutableStateOf(false) }
    if (peeking) HoldPreview(file)
    val cat = kind(file)
    val mod =
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.primaryContainer else Color.Transparent)
            .combinedClickable(onLongClick = hold, onClick = open)
            .padding(vertical = 7.dp, horizontal = 3.dp)
    val art: @Composable () -> Unit = {
        Box(
            Modifier.size(if (grid) 68.dp else 42.dp).clip(RoundedCornerShape(10.dp))
                .then(if (folder || selected) Modifier else Modifier.pointerInput(file) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val press = awaitLongPressOrCancellation(down.id)
                        if (press != null) {
                            press.consume()
                            peeking = true
                            try {
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                            } finally { peeking = false }
                        }
                    }
                }),
            contentAlignment = Alignment.Center,
        ) {
            when {
                selected -> Glyph("check_circle", colors.primary, 32)
                folder -> Glyph("folder", Color(0xffffbf47), if (grid) 54 else 36)
                cat == 0 ->
                    AsyncImage(
                        file,
                        null,
                        Modifier.fillMaxSize(),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                else ->
                    Glyph(
                        if (cat >= 0) kinds[cat] else "draft",
                        if (cat >= 0) Color(shades[cat]) else colors.secondary,
                        34,
                    )
            }
        }
    }
    if (grid)
        Column(mod, horizontalAlignment = Alignment.CenterHorizontally) {
            art()
            Heading(file.name, size = 14)
            Sub(detail)
        }
    else
        Row(mod.heightIn(min = 47.dp), verticalAlignment = Alignment.CenterVertically) {
            art()
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    file.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium,
                )
                Sub(detail)
            }
            Tool("more_vert", "Actions for " + file.name, hold)
        }
}

data class PhotoIndex(
    val recent: List<File> = emptyList(),
    val counts: List<Int> = List(7) { 0 },
    val matches: List<File> = emptyList(),
)

fun index(c: Context): PhotoIndex {
    val recent = mutableListOf<File>()
    val hits = mutableListOf<File>()
    val counts = MutableList(7) { 0 }
    c.contentResolver
        .query(
            MediaStore.Files.getContentUri("external"),
            arrayOf("_data"),
            "_size > 0 AND mime_type IS NOT NULL",
            null,
            "date_modified DESC",
        )
        ?.use { cursor ->
            while (cursor.moveToNext()) {
                val f = File(cursor.getString(0) ?: continue)
                if (
                    !f.path.startsWith("/storage/") ||
                        f.path.contains("/.") ||
                        f.path.contains("/Android/data/")
                )
                    continue
                if (recent.size < 8) recent.add(f)
                val i = kind(f)
                val download = f.path.contains("/Download/")
                if (i >= 0) counts[i]++
                if (download) counts[4]++
                hits.add(f)
            }
        }
    return PhotoIndex(recent, counts, hits)
}

@Composable
fun RateChart(points: List<Pair<Long, Double>>) {
    if (points.size < 2) return
    val ink = colors.primary
    val peak = points.maxOf { it.second }.coerceAtLeast(1.0)
    Sub("Last 30 seconds")
    Canvas(Modifier.fillMaxWidth().height(86.dp).padding(vertical = 8.dp)) {
        val path = Path()
        points.forEachIndexed { i, (time, rate) ->
            val x = size.width * (1f - (points.last().first - time) / 30000f)
            val y = size.height * (1f - (rate / peak).toFloat())
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
    }
}
