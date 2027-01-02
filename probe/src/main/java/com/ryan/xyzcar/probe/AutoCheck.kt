package com.ryan.xyzcar.probe

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 一键检查。每项各自限时，一项出错或卡住不影响其他项 */
class AutoCheck(private val ctx: Context, private val onProgress: (String, Float) -> Unit) {
    @Volatile var cancelled = false
    private val report = Probe.report
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "probe").apply { isDaemon = true } }

    private class Step(val label: String, val key: String, val timeoutSec: Long, val fallback: String?, val run: () -> List<Row>)

    /** 阻塞执行，返回 false 表示中途停止 */
    fun run(): Boolean {
        val known = Probe.rows
        Probe.recheck()
        report.put("tool", BuildConfig.VERSION_NAME, 0)
        report.put("id", Identity.self?.key ?: "base", 0)
        val brand = Brand.detect(listOf(Build.BRAND, Build.MANUFACTURER, Build.MODEL, Build.PRODUCT, Build.DEVICE)) { version(it) != null }
        Probe.brand = brand
        val steps = buildList {
            add(Step("正在查看系统", "sys", 10, null) { system(brand); emptyList() })
            add(Step("正在检查播放", "media", 10, "声音播放", ::media))
            add(Step("正在查找音乐应用", "apps", 10, "音乐应用", ::apps))
            when (brand) {
                Brand.BYD -> {
                    add(Step("正在检查语音", "voice", 12, "语音登记", ::bydVoice))
                    add(Step("正在连接媒体中心", "mc", 8, "媒体中心", ::bydMedia))
                    add(Step("正在检查分屏", "split", 10, "分屏", ::bydSplit))
                    // 名单和包名无关，主工具查过就够了
                    // 名单写在系统应用里，系统没变就不用再花一分钟查
                    val scanned = known.filter { it.name == LIST || it.name == COSMOS }
                    if (scanned.any { it.name == COSMOS && it.mark != Mark.UNKNOWN }) add(Step("正在查找系统的音乐名单", "scan", 5, null) { scanned })
                    else if (Identity.self == null) add(Step("正在查找系统的音乐名单", "scan", 65, LIST, ::scan))
                }
                Brand.OTHER -> Unit
                else -> add(Step("正在查找媒体中心", "center", 12, "媒体中心", ::mediaCenter))
            }
        }
        val rows = mutableListOf<Row>()
        try {
            steps.forEachIndexed { i, s ->
                if (cancelled) return false
                base = i / steps.size.toFloat()
                span = 1f / steps.size
                label = s.label
                onProgress(s.label, base)
                val f = pool.submit<List<Row>> { s.run() }
                val got = try {
                    f.get(s.timeoutSec, TimeUnit.SECONDS)
                } catch (_: TimeoutException) {
                    f.cancel(true)
                    report.put("err.${s.key}", "timeout", 0)
                    listOfNotNull(s.fallback?.let { Row(Mark.UNKNOWN, it, "超时") })
                } catch (e: ExecutionException) {
                    report.put("err.${s.key}", describe(e.cause ?: e), 0)
                    listOfNotNull(s.fallback?.let { Row(Mark.UNKNOWN, it, "出错") })
                }
                rows += got
            }
        } finally {
            pool.shutdownNow()
        }
        if (cancelled) return false
        Probe.rows = rows
        return true
    }

    private var base = 0f
    private var span = 0f
    private var label = ""

    private fun version(pkg: String): String? = try {
        ctx.packageManager.getPackageInfo(pkg, 0).versionName ?: "?"
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun system(brand: Brand) {
        report.put("os", "${Build.VERSION.RELEASE}/${Build.VERSION.SDK_INT}", 0)
        report.put("brand", "${Build.BRAND}/${Build.MANUFACTURER}/${brand.name}", 0)
        report.put("model", Build.MODEL, 0)
        report.put("fw", Build.DISPLAY, 0)
        val d = displaySize(ctx)
        val dm = ctx.resources.displayMetrics
        report.put("disp", "${d.first}x${d.second}@${dm.densityDpi}", 0)
        report.put("font", ctx.resources.configuration.fontScale, 3)
        report.put("multiwin", ctx.packageManager.hasSystemFeature("android.software.freeform_window_management").let { "freeform:$it" }, 3)
        report.put("abi", Build.SUPPORTED_ABIS.firstOrNull(), 3)
        report.put("notif", ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled(), 2)
        report.put("boot", BootReceiver.state(ctx), 2)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        report.put("net", online, 2)
        val installer = try {
            if (Build.VERSION.SDK_INT >= 30) ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName
            else @Suppress("DEPRECATION") ctx.packageManager.getInstallerPackageName(ctx.packageName)
        } catch (_: Exception) {
            null
        }
        report.put("installer", installer, 3)
        // 实车正式版读到的是 false，但能不能装还要看系统安装器
        report.put("caninstall", if (Build.VERSION.SDK_INT >= 26) ctx.packageManager.canRequestPackageInstalls() else true, 2)
        report.put("applist", listPermission(ctx), 1)
        val am = ctx.getSystemService(AudioManager::class.java)
        report.put("audio", "mode:${am.mode},busy:${am.isMusicActive},rate:${am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)},out:" +
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.distinct().joinToString("+"), 2)
        val mem = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        report.put("mem", "${mem.totalMem shr 20}MB,low:${ctx.getSystemService(ActivityManager::class.java).isLowRamDevice}", 3)
    }

    /** 小迪走不通时，正式版可以改用应用内的语音搜索，前提是车机带语音识别 */
    private fun speech(): Row {
        val pm = ctx.packageManager
        val engines = pm.queryIntentServices(Intent("android.speech.RecognitionService"), 0).map { it.serviceInfo.packageName }.distinct()
        val screens = pm.queryIntentActivities(Intent("android.speech.action.RECOGNIZE_SPEECH"), 0).map { it.activityInfo.packageName }.distinct()
        report.put("asr", "svc:${engines.joinToString("+").ifEmpty { "none" }},ui:${screens.joinToString("+").ifEmpty { "none" }},mic:${pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)}", 0)
        val any = engines.isNotEmpty() || screens.isNotEmpty()
        return Row(if (any) Mark.OK else Mark.NO, "应用内语音识别", if (any) "有" else "没有")
    }

    private fun media(): List<Row> {
        val r = ToneService.selfTest(ctx)
        report.put("sess", r.session, 0)
        report.put("focus", r.focus, 0)
        report.put("sound", r.sound, 0)
        return listOf(
            Row(if (r.session == "ok") Mark.OK else Mark.NO, "媒体控制", if (r.session == "ok") "正常" else "不可用"),
            Row(if (r.focus && r.sound) Mark.OK else Mark.NO, "声音播放", if (!r.focus) "被占用" else if (r.sound) "正常" else "没有输出"),
        )
    }

    private fun apps(): List<Row> {
        val found = Known.MUSIC.filterKeys { it != ctx.packageName && version(it) != null }
        report.put("apps", found.values.joinToString(",").ifEmpty { "none" }, 1)
        report.put("xyzcar", version(Known.XYZCAR) ?: "none", 1)
        val handlers = ctx.packageManager.queryIntentActivities(Intent("android.media.action.MEDIA_PLAY_FROM_SEARCH"), 0).map { it.activityInfo.packageName }.distinct() - ctx.packageName
        report.put("playsearch", handlers.joinToString("+").ifEmpty { "none" }, 2)
        return listOf(Row(Mark.UNKNOWN, "音乐应用", "${found.size} 个"), speech())
    }

    private fun bydVoice(): List<Row> {
        val voice = BydVoice(ctx)
        val ver = version(voice.pkg)
        report.put("voice.pkg", voice.pkg + "/" + (ver ?: "none"), 0)
        listOf("com.byd.mediacenter", "com.byd.mediacontroller", "com.byd.launchermap").forEach { p ->
            report.put("ver.${p.substringAfterLast('.')}", version(p) ?: "none", 2)
        }
        val helper = Row(if (ver != null) Mark.OK else Mark.NO, "语音助手", if (ver != null) "已找到" else "没找到")
        // 和本工具声明了同样入口的应用，就是小迪认识的音乐应用
        val peers = ctx.packageManager.queryBroadcastReceivers(Intent(BydVoice.REGISTER), 0).map { it.activityInfo.packageName }.distinct()
        report.put("voice.peers", peers.joinToString("+") { if (it == ctx.packageName) "self" else it }.ifEmpty { "none" }, 0)
        listOf(voice.pkg, "com.byd.mediacenter", "com.byd.mediacontroller").forEach { p -> report.put("exp.${p.substringAfterLast('.')}", BydSettings.exported(ctx, p), 2, 300) }
        BydSettings.record(ctx, "pb")
        val res = voice.register(waitMs = 6000)
        report.put("voice.svc", res.service, 0)
        report.put("voice.reg", res.detail, 0)
        SystemClock.sleep(800) // 登记后系统会回传接口，稍等再注销
        report.put("voice.cb", voice.hasCallback, 0)
        BydSettings.record(ctx, "pb2")
        report.put("voice.unreg", voice.unregister(), 1)
        val reg = when {
            res.ok -> Row(Mark.OK, "语音登记", "成功")
            res.service == "none" -> Row(Mark.NO, "语音登记", "没有入口")
            res.detail == "timeout" -> Row(Mark.UNKNOWN, "语音登记", "超时")
            else -> Row(Mark.NO, "语音登记", "被拒绝")
        }
        return listOf(helper, reg)
    }

    private fun bydMedia(): List<Row> {
        val m = BydMedia(ctx)
        try {
            val r = m.open(waitMs = 4000)
            report.put("mc.link", r, 0)
            if (r == "ok") SystemClock.sleep(1200) // 连上后会推一次当前来源
            return listOf(Row(if (r == "ok") Mark.OK else Mark.NO, "媒体中心", if (r == "ok") "已连接" else "连不上"))
        } finally {
            m.close()
        }
    }

    private fun bydSplit(): List<Row> {
        val s = BydSplit.request(ctx.packageName)
        report.put("byd.split", s.supported ?: "unknown", 0)
        report.put("byd.persist", s.persisted, 0)
        val mark = when (s.supported) { null -> Mark.UNKNOWN; 0 -> Mark.NO; else -> Mark.OK }
        return listOf(Row(mark, "分屏", when (mark) { Mark.OK -> "支持"; Mark.NO -> "不支持"; Mark.UNKNOWN -> "未知" }))
    }

    private fun scan(): List<Row> {
        val r = NameListScan(ctx).run(deadlineMs = 60_000, cancelled = { cancelled || Thread.currentThread().isInterrupted }) { p ->
            onProgress(label, base + span * p)
        }
        report.put("scan", "apk:${r.scanned}/${r.total},unread:${r.unreadable},ms:${r.elapsedMs}", 0)
        r.hits.take(12).forEachIndexed { i, h -> report.put("hit${i + 1}", h.pkg + ":" + h.names.joinToString("+"), if (i < 6) 1 else 2) }
        if (r.hits.size > 12) report.put("hits", r.hits.size, 1)
        r.names.forEach { h -> report.put("names.${h.pkg}", h.names.joinToString("+"), 2, 480) }
        val cosmos = r.hits.any { "cosmos" in it.names }
        val missed = r.unreadable + r.total - r.scanned
        // 一个系统应用都没找到时等于没查，不能说「没有」
        val complete = r.total > 0 && missed == 0
        return listOf(
            Row(Mark.UNKNOWN, LIST, if (r.total == 0) "读不到" else "${r.hits.size} 处" + if (missed > 0) "，$missed 个没查完" else ""),
            when {
                cosmos -> Row(Mark.OK, COSMOS, "有")
                complete -> Row(Mark.NO, COSMOS, "没有")
                else -> Row(Mark.UNKNOWN, COSMOS, "未知")
            },
        )
    }

    /** 吉利系等：只看媒体中心在不在、能不能连上，不登记 */
    private fun mediaCenter(): List<Row> {
        val pkgs = listOf("com.zeekr.coreservice", "com.zeekr.mediacenter", "ecarx.xsf.mediacenter", "ecarx.launcher3", "com.xiaopeng.musicradio")
        val found = pkgs.mapNotNull { p -> version(p)?.let { p to it } }
        found.forEach { (p, v) -> report.put("pkg.$p", v, 1) }
        val service = Intent("ecarx.xsf.ZEEKR_MEDIA_CENTER_SERVICE").setPackage("com.zeekr.mediacenter")
        val link = if (found.any { it.first == "com.zeekr.mediacenter" }) Binding.peek(ctx, service, 4000) else "none"
        report.put("center.link", link, 0)
        val centers = found.filter { "center" in it.first || "coreservice" in it.first || "musicradio" in it.first }
        return listOf(
            Row(if (centers.isEmpty()) Mark.UNKNOWN else Mark.OK, "媒体中心", if (centers.isEmpty()) "没找到" else "已找到"),
        )
    }

    companion object {
        private const val LIST = "音乐名单"
        private const val COSMOS = "名单含小宇宙"
        const val LIST_PERMISSION = "com.android.permission.GET_INSTALLED_APPS"

        /** 国内系统另设的「读取应用列表」权限；没有这个权限的系统返回 none */
        fun listPermission(ctx: Context): String {
            try {
                ctx.packageManager.getPermissionInfo(LIST_PERMISSION, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return "none"
            }
            return if (ctx.checkSelfPermission(LIST_PERMISSION) == PackageManager.PERMISSION_GRANTED) "granted" else "denied"
        }

        fun describe(t: Throwable): String = t.javaClass.simpleName + (t.message?.let { ":" + it.take(60) } ?: "")

        /** 整块屏幕的像素，分屏时不变 */
        fun displaySize(ctx: Context): Pair<Int, Int> {
            val wm = ctx.getSystemService(WindowManager::class.java)
            return if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
            else android.graphics.Point().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(it) }.let { it.x to it.y }
        }
    }
}
