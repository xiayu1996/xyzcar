package com.ryan.xyzcar.probe

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * 找出比亚迪系统应用里写着常见音乐应用包名的地方，用来判断播放条和语音是否按固定名单放行。
 * 只在车机上读，只记系统包名和命中了谁，不复制任何文件。
 */
class NameListScan(private val ctx: Context) {
    data class Hit(val pkg: String, val names: List<String>)
    data class Result(val total: Int, val scanned: Int, val unreadable: Int, val hits: List<Hit>, val elapsedMs: Long)

    fun run(deadlineMs: Long, cancelled: () -> Boolean, onProgress: (Float) -> Unit): Result {
        val start = SystemClock.elapsedRealtime()
        val apps = ctx.packageManager.getInstalledApplications(0)
            .filter { it.packageName.startsWith("com.byd.") }
            .sortedWith(compareBy({ rank(it.packageName) }, { it.packageName }))
        val hits = mutableListOf<Hit>()
        var scanned = 0
        var unreadable = 0
        val stop = { cancelled() || SystemClock.elapsedRealtime() - start > deadlineMs }
        for (app in apps) {
            if (stop()) break
            val finder = NameFinder(Known.MUSIC)
            var read = false
            for (path in listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()) {
                if (path != null) read = scanApk(File(path), finder, stop) || read
            }
            if (stop() && !finder.complete) break
            if (read) finder.found().takeIf { it.isNotEmpty() }?.let { hits += Hit(app.packageName.removePrefix("com.byd."), it) } else unreadable++
            scanned++
            onProgress(scanned / apps.size.toFloat())
        }
        return Result(apps.size, scanned, unreadable, hits, SystemClock.elapsedRealtime() - start)
    }

    /** 返回是否读到了代码；系统预装应用的代码可能被移到旁边的 vdex 里 */
    private fun scanApk(apk: File, finder: NameFinder, stop: () -> Boolean): Boolean {
        var code = false
        try {
            ZipFile(apk).use { zip ->
                for (e in zip.entries()) {
                    val dex = e.name.endsWith(".dex")
                    if (!dex && !(e.name.startsWith("assets/") && e.size < 4_000_000) && e.name != "resources.arsc") continue
                    if (stop()) return code
                    zip.getInputStream(e).use { finder.feed(it, stop) }
                    code = code || dex
                }
            }
        } catch (_: java.io.IOException) {
        }
        if (code) return true
        val oat = File(apk.parentFile, "oat").listFiles().orEmpty()
        for (v in oat.map { File(it, apk.nameWithoutExtension + ".vdex") }) {
            try {
                v.inputStream().use { finder.feed(it, stop) }
                return true
            } catch (_: java.io.IOException) {
            }
        }
        return false
    }

    private fun rank(pkg: String) = FIRST.indexOfFirst { pkg.startsWith(it) }.let { if (it < 0) FIRST.size else it }

    private companion object {
        val FIRST = listOf("com.byd.autovoice", "com.byd.mediacontroller", "com.byd.mediacenter", "com.byd.launcher", "com.byd.localmusic", "com.byd.systemui", "com.byd.ai")
    }
}

/** 在数据流里找一组名字，名字跨两次读取也能找到 */
class NameFinder(private val names: Map<String, String>) {
    private val left = LinkedHashMap(names)
    private val overlap = names.keys.maxOf { it.length } + 1

    val complete: Boolean get() = left.isEmpty()
    fun found(): List<String> = names.filterKeys { it !in left }.values.toList()

    fun feed(input: InputStream, stop: () -> Boolean = { false }) {
        val buf = ByteArray(256 * 1024 + overlap)
        var kept = 0
        while (left.isNotEmpty() && !stop()) {
            val n = input.read(buf, kept, buf.size - kept)
            val end = n < 0
            val len = if (end) kept else kept + n
            val text = String(buf, 0, len, Charsets.ISO_8859_1)
            left.keys.removeAll { contains(text, it, end) }
            if (end) return
            // 留下的尾巴要含一个完整名字加后面一个字符，才能判断名字是否在这里结束
            kept = minOf(overlap, len)
            System.arraycopy(buf, len - kept, buf, 0, kept)
        }
    }

    /** 后面还接着包名字符就不是这个应用，例如 com.netease.cloudmusic 与 com.netease.cloudmusic.iot */
    private fun contains(text: String, name: String, end: Boolean): Boolean {
        var i = text.indexOf(name)
        while (i >= 0) {
            val next = i + name.length
            if (next >= text.length) return end
            val c = text[next]
            if (!(c.isLetterOrDigit() && c.code < 128) && c != '.' && c != '_') return true
            i = text.indexOf(name, i + 1)
        }
        return false
    }
}
