package com.ryan.xyzcar.probe

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 检查并下载新版本。整个工具只有这个文件联网，而且只有 GET，不带任何检测内容。
 * 先 Gitee 后 GitHub；安装包必须和同时发布的 .sha256 一致，签名由系统安装器核对。
 */
object Update {
    /** [attachApi] 是按附件编号下载用的接口，只有 Gitee 用得上 */
    class Source(val api: String, val download: String, val attachApi: String? = null)

    class Ready(val version: String, val file: File)

    internal val SOURCES = listOf(
        // Gitee 是工具专用仓库；GitHub 和正式版共用，要从列表里挑
        Source("https://gitee.com/api/v5/repos/xiayuryan/xyzcar-probe/releases/latest", "https://gitee.com/xiayuryan/xyzcar-probe/releases/download",
            attachApi = "https://gitee.com/api/v5/repos/xiayuryan/xyzcar-probe/releases"),
        Source("https://api.github.com/repos/xiayu1996/xyzcar/releases?per_page=50", "https://github.com/xiayu1996/xyzcar/releases/download"),
    )
    private const val MAX_BYTES = 5 * 1024 * 1024
    private val TAG = Regex("\"tag_name\"\\s*:\\s*\"probe-v(\\d{1,4}\\.\\d{1,4}\\.\\d{1,4})\"")

    @Volatile var ready: Ready? = null
        private set
    private var running = false
    private var listener: (() -> Unit)? = null

    /** 在主线程调用；没有新版本或没网时不打扰，下次打开再试 */
    fun start(ctx: Context, onReady: () -> Unit) {
        // 界面重建后由新界面接收结果
        listener = onReady
        // 换包名的版本跟着主工具走，不自己更新
        if (running || ready != null || Identity.self != null) return
        running = true
        val dir = dir(ctx)
        Thread {
            var r: Ready? = null
            for (s in SOURCES) {
                try { r = fetch(s, dir, BuildConfig.VERSION_NAME); trail += if (r == null) "latest" else "ok"; break } catch (e: IOException) { note(e) /* 换下一个源 */ }
            }
            Handler(Looper.getMainLooper()).post {
                running = false
                ready = r
                if (r != null) listener?.invoke()
            }
        }.start()
    }

    fun dir(ctx: Context) = File(ctx.cacheDir, "update")

    /** 连不上就抛出，换下一个源；连上了但没有新版本返回 null，不再换源 */
    internal fun fetch(s: Source, dir: File, current: String): Ready? {
        val latest = newest(open(s.api) { String(read(it)) }) ?: throw IOException("no release")
        if (compare(latest, current) <= 0) {
            dir.deleteRecursively()
            return null
        }
        return Ready(latest, save(s, latest, "xyzcar-probe-$latest.apk", dir))
    }

    /** 下载 [version] 里的一个安装包。Gitee 下载页会单独限流（HTTP 429），不行就改走它的接口 */
    internal fun save(s: Source, version: String, name: String, dir: File): File {
        val base = "${s.download}/probe-v$version/$name"
        return try {
            save(base, "$base.sha256", name, dir)
        } catch (e: IOException) {
            val api = s.attachApi ?: throw e
            note(e)
            val id = releaseId(open("$api/tags/probe-v$version") { String(read(it)) }) ?: throw IOException("no release id")
            val list = open("$api/$id/attach_files?per_page=100") { String(read(it)) }
            fun url(n: String) = "$api/$id/attach_files/${attachmentId(list, n) ?: throw IOException("no file")}/download"
            save(url(name), url("$name.sha256"), name, dir)
        }
    }

    private fun save(url: String, shaUrl: String, name: String, dir: File): File {
        val expected = open(shaUrl) { parseSha(String(read(it))) } ?: throw IOException("bad sha256")
        val out = File(dir, name)
        if (!out.exists() || sha256(out.readBytes()) != expected) {
            val bytes = open(url, ::read)
            if (sha256(bytes) != expected) throw IOException("sha256 mismatch")
            dir.deleteRecursively()
            dir.mkdirs()
            out.writeBytes(bytes)
        }
        return out
    }

    /** 每条线路的结果，写进报告，用来看这台车机的更新为什么失败 */
    private val trail = java.util.Collections.synchronizedList(mutableListOf<String>())
    private fun note(e: IOException) { trail += e.message?.takeIf { it.startsWith("HTTP ") }?.removePrefix("HTTP ") ?: e.javaClass.simpleName }
    val history: String get() = synchronized(trail) { trail.joinToString("+") }.ifEmpty { "none" }

    /** 「换包名测试」用的安装包，和当前工具同一个版本；回调在主线程，失败时为 null */
    fun identity(ctx: Context, id: Identity, done: (Ready?) -> Unit) {
        val dir = File(ctx.cacheDir, "identity")
        val v = BuildConfig.VERSION_NAME
        Thread {
            var r: Ready? = null
            for (s in SOURCES) {
                try { r = Ready(v, save(s, v, id.fileName(v), dir)); trail += "${id.key}:ok"; break } catch (e: IOException) { note(e) }
            }
            Handler(Looper.getMainLooper()).post {
                offered = r
                done(r)
            }
        }.start()
    }

    /** 取出自带的播放条组件，不联网；不能在主线程调用 */
    fun component(ctx: Context): Ready? = try {
        val f = File(File(ctx.cacheDir, "component").apply { mkdirs() }, MapBar.ASSET)
        ctx.assets.open(MapBar.ASSET).use { i -> f.outputStream().use { i.copyTo(it) } }
        Ready(BuildConfig.VERSION_NAME, f).also { offered = it }
    } catch (_: IOException) {
        null
    }

    /** 正在请用户安装的换包名版本或组件 */
    @Volatile private var offered: Ready? = null
    internal fun file(name: String?): File? = listOfNotNull(ready, offered).map { it.file }.firstOrNull { it.name == name }

    private fun <T> open(url: String, block: (InputStream) -> T): T {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "xyzcar-probe")
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use(block)
        } finally {
            c.disconnect()
        }
    }

    private fun read(i: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = i.read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > MAX_BYTES) throw IOException("too large")
        }
    }

    /** 返回内容里最新的工具版本；正式版的标签不算 */
    internal fun newest(json: String): String? = TAG.findAll(json).map { it.groupValues[1] }.maxWithOrNull(::compare)

    internal fun releaseId(json: String): String? = Regex("^\\s*\\{\\s*\"id\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)

    /** 附件列表里每项以编号和文件名开头 */
    internal fun attachmentId(json: String, name: String): String? =
        Regex("\"id\"\\s*:\\s*(\\d+)\\s*,\\s*\"name\"\\s*:\\s*\"${Regex.escape(name)}\"").find(json)?.groupValues?.get(1)

    internal fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        return (0 until maxOf(x.size, y.size)).map { x.getOrElse(it) { 0 }.compareTo(y.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0
    }

    internal fun parseSha(text: String): String? = Regex("^[0-9a-fA-F]{64}(?![0-9a-fA-F])").find(text.trim())?.value?.lowercase()

    internal fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** 直接打开系统安装界面；车机不允许时存到下载目录，返回给用户看的提示 */
    fun install(a: Activity, r: Ready): String? {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://${a.packageName}.update/${r.file.name}"), APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            a.startActivity(view)
            return null
        } catch (_: RuntimeException) {
            // 没有安装器，或系统拒绝第三方应用调起
        }
        return if (saveToDownloads(a, r.file)) "安装包已存到“下载/xyzcar”，请用文件管理安装。" else "这台车机不允许应用内更新，请到下载页手动安装。"
    }

    private fun saveToDownloads(ctx: Context, f: File): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val dir = "${Environment.DIRECTORY_DOWNLOADS}/xyzcar"
        val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val cr = ctx.contentResolver
        return try {
            // 只会删到自己以前存的
            cr.delete(coll, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?", arrayOf("xyzcar-probe-%.apk", "$dir/"))
            val uri = cr.insert(
                coll,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, APK_MIME)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                },
            ) ?: return false
            val out = cr.openOutputStream(uri) ?: return false
            out.use { o -> f.inputStream().use { it.copyTo(o) } }
            true
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    const val APK_MIME = "application/vnd.android.package-archive"
}

/** 只把已下载并校验过的安装包交给系统安装器 */
class ApkProvider : ContentProvider() {
    private fun file(uri: Uri): File = Update.file(uri.lastPathSegment) ?: throw FileNotFoundException()

    override fun onCreate() = true
    override fun getType(uri: Uri) = Update.APK_MIME
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val f = file(uri)
        val cols = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(cols.toTypedArray(), 1).apply { addRow(cols.map { if (it == OpenableColumns.SIZE) f.length() else f.name }) }
    }

    override fun insert(uri: Uri, values: ContentValues?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = throw UnsupportedOperationException()
}
