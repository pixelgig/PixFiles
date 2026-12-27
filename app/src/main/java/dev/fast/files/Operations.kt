package dev.fast.files

import android.content.*
import android.content.pm.PackageManager
import android.system.Os
import androidx.core.content.FileProvider
import java.io.File
import java.net.URL
import java.nio.file.Files
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import org.json.*

data class UndoItem(
    val original: File,
    val current: File,
    val stamp: String,
    val time: Long,
    val trash: Boolean,
) {
    fun encode() = JSONArray(listOf(original.path, current.path, stamp, time, trash)).toString()
}

fun stamp(f: File) =
    Os.lstat(f.path).let { "${it.st_dev}:${it.st_ino}:${it.st_size}:${it.st_mtime}" }

class Journal(context: Context) {
    private val db = context.getSharedPreferences("undo", 0)

    fun entries() =
        db.all
            .mapNotNull { (key, s) ->
                runCatching {
                        val j = JSONArray(s as String)
                        key to
                            UndoItem(
                                File(j.getString(0)),
                                File(j.getString(1)),
                                j.getString(2),
                                j.getLong(3),
                                j.getBoolean(4),
                            )
                    }
                    .getOrNull()
            }
            .sortedByDescending { it.second.time }

    fun record(from: File, to: File, trash: Boolean = false) {
        val row = UndoItem(from, to, stamp(to), System.currentTimeMillis(), trash)
        check(db.edit().putString(UUID.randomUUID().toString(), row.encode()).commit()) {
            "Could not save undo information"
        }
    }

    fun rename(from: File, to: File, trash: Boolean = false) {
        check(
            !Files.isSymbolicLink(from.toPath()) &&
                !Files.exists(to.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
        ) {
            "Name unavailable"
        }
        Files.move(from.toPath(), to.toPath())
        try {
            record(from, to, trash)
        } catch (e: Exception) {
            Files.move(to.toPath(), from.toPath())
            throw e
        }
    }

    fun recycle(f: File) {
        val bin = File(f.parentFile, ".PixFilesTrash")
        check(
            !f.path.contains("/.PixFilesTrash") &&
                !Files.isSymbolicLink(bin.toPath()) &&
                (bin.isDirectory || bin.mkdir())
        ) {
            "Cannot use recycle bin here"
        }
        rename(f, File(bin, UUID.randomUUID().toString()), true)
    }

    fun restore(key: String, item: UndoItem) {
        check(item.stamp == stamp(item.current)) { "File changed since the operation" }
        restorePath(item.current, item.original)
        db.edit().remove(key).commit()
    }

    fun expire(days: Int) {
        if (days == 0) return
        entries().forEach { (key, item) ->
            if (System.currentTimeMillis() - item.time > days * 86400000L)
                runCatching {
                    if (item.trash) {
                        check(
                            item.current.parentFile?.name == ".PixFilesTrash" &&
                                stamp(item.current) == item.stamp
                        )
                        deleteTree(item.current.toPath())
                    }
                    db.edit().remove(key).commit()
                }
        }
    }
}

data class Upgrade(val version: String, val url: String)

private fun connection(url: String) =
    (URL(url).openConnection() as HttpsURLConnection).apply {
        connectTimeout = 12000
        readTimeout = 25000
        setRequestProperty("User-Agent", "PixFiles-Android")
    }

fun checkUpdate(c: Context): Upgrade? {
    val api = connection("https://api.github.com/repos/pixelgig/PixFiles/releases")
    val releases =
        try {
            api.inputStream.bufferedReader().use { JSONArray(it.readText()) }
        } finally {
            api.disconnect()
        }
    val current = c.packageManager.getPackageInfo(c.packageName, 0).versionName.orEmpty()
    for (i in 0 until releases.length()) {
        val r = releases.getJSONObject(i)
        val tag = r.getString("tag_name")
        if (r.optBoolean("draft") || r.optBoolean("prerelease") || rank(tag) <= rank(current))
            continue
        val assets = r.getJSONArray("assets")
        for (j in 0 until assets.length()) {
            val url = assets.getJSONObject(j).getString("browser_download_url")
            if (
                url.startsWith("https://github.com/pixelgig/PixFiles/releases/download/", true) &&
                    url.endsWith("-arm64.apk", true)
            )
                return Upgrade(tag, url)
        }
    }
    return null
}

fun fetchUpdate(c: Context, upgrade: Upgrade, expected: String = c.packageName): Intent {
    val conn = connection(upgrade.url)
    try {
        return conn.inputStream.use { prepareInstaller(c, expected, it) }
    } finally { conn.disconnect() }
}

internal fun prepareInstaller(c: Context, expected: String, input: java.io.InputStream): Intent {
    val file = File(File(c.cacheDir, "updates").apply { mkdirs() }, "$expected.apk")
    try {
            file.outputStream().use { out ->
                val buf = ByteArray(65536)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    check(total <= 150000000) { "APK exceeds size limit" }
                    out.write(buf, 0, n)
                }
            }
        val pm = c.packageManager
        val old = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val apk =
            pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: error("Invalid APK")
        check(
            apk.packageName == expected &&
                (expected != c.packageName || apk.longVersionCode > old.longVersionCode) &&
                apk.signingInfo!!.apkContentsSigners.toSet() ==
                    old.signingInfo!!.apkContentsSigners.toSet()
        ) {
            "Update identity or signature mismatch"
        }
        val uri = FileProvider.getUriForFile(c, c.packageName + ".files", file)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}
