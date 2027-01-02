package com.ryan.xyzcar.probe

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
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

    /** [names] 是几个关键应用里写着的、像音频应用的包名 */
    data class Result(val total: Int, val scanned: Int, val unreadable: Int, val hits: List<Hit>, val names: List<Hit>, val elapsedMs: Long)

    fun run(deadlineMs: Long, cancelled: () -> Boolean, onProgress: (Float) -> Unit): Result {
        val start = SystemClock.elapsedRealtime()
        val apps = systemApps().sortedWith(compareBy({ rank(it.packageName) }, { it.packageName }))
        val hits = mutableListOf<Hit>()
        val names = mutableListOf<Hit>()
        var scanned = 0
        var unreadable = 0
        val stop = { cancelled() || SystemClock.elapsedRealtime() - start > deadlineMs }
        for (app in apps) {
            if (stop()) break
            val key = rank(app.packageName) < FIRST.size
            val finder = NameFinder(Known.MUSIC, if (key) AudioNames() else null)
            var read = false
            for (path in listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()) {
                if (path != null) read = scanApk(File(path), finder, stop) || read
            }
            val short = app.packageName.removePrefix("com.byd.")
            finder.audio?.found?.takeIf { it.isNotEmpty() }?.let { names += Hit(short, it.toList()) }
            if (stop() && !finder.complete) break
            if (read) finder.found().takeIf { it.isNotEmpty() }?.let { hits += Hit(short, it) } else unreadable++
            scanned++
            onProgress(scanned / apps.size.toFloat())
        }
        return Result(apps.size, scanned, unreadable, hits, names, SystemClock.elapsedRealtime() - start)
    }

    /** 有的车机不给完整应用列表，但按名字能查到，所以几种办法一起用 */
    private fun systemApps(): List<ApplicationInfo> {
        val pm = ctx.packageManager
        val listed = pm.getInstalledApplications(0)
        val names = listed.map { it.packageName }.filterTo(linkedSetOf(), ::isByd)
        val fromList = names.size
        // 实车（海豹 08，Android 14）这里会抛 SecurityException，v0.1.2 因此整项扫描失败
        try { pm.getPackagesForUid(Process.SYSTEM_UID)?.filterTo(names, ::isByd) } catch (_: SecurityException) { Probe.report.put("pkgs.uid", "denied", 2) }
        for (i in listOf(Intent(Intent.ACTION_MAIN), Intent("android.media.browse.MediaBrowserService"), Intent(Intent.ACTION_BOOT_COMPLETED), Intent(Intent.ACTION_MEDIA_BUTTON), Intent(BydVoice.REGISTER))) {
            try {
                pm.queryIntentActivities(i, 0).mapTo(names) { it.activityInfo.packageName }
                pm.queryIntentServices(i, 0).mapTo(names) { it.serviceInfo.packageName }
                pm.queryBroadcastReceivers(i, 0).mapTo(names) { it.activityInfo.packageName }
            } catch (_: SecurityException) {
                // 少一种找法，不影响其他的
            }
        }
        names += GUESS
        val apps = names.filter(::isByd).mapNotNull { try { pm.getApplicationInfo(it, 0) } catch (_: PackageManager.NameNotFoundException) { null } }
        Probe.report.put("pkgs", "list:${listed.size},byd:$fromList,found:${apps.size}", 1)
        return apps
    }

    private fun isByd(p: String) = p.startsWith("com.byd.")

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
        val FIRST = listOf("com.byd.autovoice", "com.byd.mediacontroller", "com.byd.mediacenter", "com.byd.localmusic", "com.byd.launcher")
        val GUESS = listOf(
            "com.byd.autovoice", "com.byd.mediacontroller", "com.byd.mediacenter", "com.byd.localmusic", "com.byd.launchermap", "com.byd.launcher",
            "com.byd.carlauncher", "com.byd.systemui", "com.byd.ai", "com.byd.dishare", "com.byd.appstore", "com.byd.market", "com.byd.splitscreen",
        )
    }
}

/** 在数据流里找一组名字，名字跨两次读取也能找到 */
class NameFinder(private val names: Map<String, String>, val audio: AudioNames? = null) {
    private val left = LinkedHashMap(names)
    private val overlap = names.keys.maxOf { it.length } + 1

    val complete: Boolean get() = left.isEmpty()
    fun found(): List<String> = names.filterKeys { it !in left }.values.toList()

    fun feed(input: InputStream, stop: () -> Boolean = { false }) {
        val buf = ByteArray(256 * 1024 + overlap)
        var kept = 0
        while ((left.isNotEmpty() || audio != null) && !stop()) {
            val n = input.read(buf, kept, buf.size - kept)
            val end = n < 0
            val len = if (end) kept else kept + n
            val text = String(buf, 0, len, Charsets.ISO_8859_1)
            left.keys.removeAll { contains(text, it, end) }
            audio?.feed(text)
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

/** 找出写在代码里、看着像音频应用包名的文字，用来发现没想到的名单成员 */
class AudioNames(private val limit: Int = 24) {
    val found = linkedSetOf<String>()

    fun feed(text: String) {
        if (found.size >= limit) return
        for (m in PKG.findAll(text)) {
            val end = m.range.last + 1
            // 停在这块末尾的可能不完整，下一块会带着它再来一次
            if (end >= text.length) continue
            val s = m.value
            if (SKIP.none(s::startsWith) && WORDS.any { it in s }) found += s
            if (found.size >= limit) return
        }
    }

    private companion object {
        val PKG = Regex("(?<![A-Za-z0-9_.])(?:com|cn|fm|app|tv|net)\\.[a-z0-9_]{2,24}(?:\\.[a-z0-9_]{2,24}){1,4}(?![A-Za-z0-9_.])")
        val WORDS = listOf("music", "radio", "podcast", "audio", "fm", "ting", "kugou", "kuwo", "luna", "lizhi", "book")
        val SKIP = listOf("com.byd.", "com.android.", "com.google.", "com.bydsdk.")
    }
}
