package dev.fast.files

import java.io.File
import java.nio.file.Files

fun restorePath(current: File, original: File) {
    check(!Files.isSymbolicLink(current.toPath())) { "Link cannot be restored" }
    check(!Files.exists(original.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        "A file already occupies the original path"
    }
    Files.move(current.toPath(), original.toPath())
}

private fun parts(s: String) = s.removePrefix("v").split('.').take(3).map { it.toIntOrNull() ?: 0 }

fun rank(s: String) =
    parts(s).let {
        (it.getOrNull(0) ?: 0) * 1000000L + (it.getOrNull(1) ?: 0) * 1000L + (it.getOrNull(2) ?: 0)
    }

fun resolve(root: File, id: String, pin: String?): List<File> {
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
fun deleteTree(path: java.nio.file.Path) {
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
