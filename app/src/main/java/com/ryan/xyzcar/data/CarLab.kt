package com.ryan.xyzcar.data

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import com.ryan.xyzcar.BuildConfig
import com.ryan.xyzcar.BuildConfigInfo
import com.ryan.xyzcar.ui.readDisplayInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 启动时的车机适配，以及给开发者看的诊断报告 */
object CarLab {
    fun onAppStart(ctx: Context, store: LocalStore) {
        // 先补记上次怎么退出的，再记这次启动，日志读下来就是时间顺序
        runCatching { ExitLog.logNew(ctx, store) }
        DebugLog.kv("start", "process", "app" to BuildConfigInfo.VERSION, "pid" to android.os.Process.myPid())
        // 3 分屏常驻列表重启就丢，所以每次进程启动都加一次
        BydBridge.addPersistentSplitApp(ctx)
        if (store.labMusicRole && BydBridge.readSwitch(ctx, BydBridge.MUSIC_SWITCH).let { it != null && it != ctx.packageName }) {
            val res = BydBridge.takeMusicRole(ctx, store)
            DebugLog.kv("voice", "music_switch_reset_by_system", "reapply" to res.logReason, "confirmed" to res.confirmed, "pkg" to res.currentPkg)
        }
    }

    private fun device(ctx: Context): String = buildString {
        fun row(key: String, value: () -> Any?) {
            append(key).append(": ").append(runCatching { value().toString() }.getOrElse { "error=${it.javaClass.simpleName}" }).append('\n')
        }
        row("android") { "${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}, ${Build.DISPLAY}" }
        row("screen") {
            val d = readDisplayInfo(ctx)
            "${d.displayWidthPx}x${d.displayHeightPx}px, window ${d.windowWidthPx}x${d.windowHeightPx}px, " +
                "density ${"%.2f".format(Locale.US, d.systemDensity)} -> ${"%.2f".format(Locale.US, d.autoDensity)}, font ${d.fontScale}"
        }
        row("memory") {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val m = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
            // 系统不单独上报内存回收时，low_memory 会显示成 signaled status=9
            "ram ${m.availMem shr 20}/${m.totalMem shr 20}MB free, heap limit ${am.memoryClass}MB" +
                if (Build.VERSION.SDK_INT >= 30) ", low_memory reported ${ActivityManager.isLowMemoryKillReportSupported()}" else ""
        }
        row("car") { "split ${BydBridge.isSupportSplit(ctx.packageName, ctx)}, default music ${BydBridge.readSwitch(ctx, BydBridge.MUSIC_SWITCH)}, can install ${Updater.canInstall(ctx)}" }
        row("now") { RunState.summary() }
    }

    /** 先设备，再退出原因和崩溃，最后是操作时间线；不含系统属性和其他应用的信息 */
    fun report(ctx: Context): String = DebugLog.redact(buildString {
        append("# xyzcar report v3, app ").append(BuildConfigInfo.VERSION).append(" (").append(BuildConfig.VERSION_CODE).append("), ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        append("## device\n").append(device(ctx))
        append(ExitLog.report(ctx))
        append("## log\n").append(DebugLog.compact(DebugLog.read()))
    })

    fun reportFileName(): String = "xyzcar-report-" + SimpleDateFormat("MMdd-HHmmss", Locale.US).format(Date()) + ".txt"

    fun describe(activity: Activity, intent: Intent?, how: String): String {
        val from = runCatching { activity.referrer?.host }.getOrNull()
        return "$how from=$from action=${intent?.action?.substringAfterLast('.')} ${window(activity)}"
    }

    fun window(activity: Activity): String {
        val c = activity.resources.configuration
        return "${c.screenWidthDp}x${c.screenHeightDp}dp split=${activity.isInMultiWindowMode}"
    }
}
