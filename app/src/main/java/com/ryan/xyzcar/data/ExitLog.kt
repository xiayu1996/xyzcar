package com.ryan.xyzcar.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * 系统记下的历次退出原因（Android 11+）与本应用存的崩溃堆栈。
 * 车机没有「应用已停止」弹窗：内存回收、无响应、原生崩溃看起来都是突然退出，只能靠这里区分。
 */
object ExitLog {
    private const val MAX_EXITS = 16
    private const val MAX_CRASH_FILES = 3
    private const val MAX_TRACE_BYTES = 8 * 1024 * 1024
    /** 同 RunningAppProcessInfo.IMPORTANCE_CACHED，常量本身要 API 26 */
    private const val CACHED = 400
    private const val CRASH_TS = "yyyyMMdd-HHmmss"

    /** [detail] 是出错位置或当时的状态，可能为空 */
    data class Recent(val time: Long, val label: String, val detail: String)

    private fun crashDir(ctx: Context) = File(ctx.filesDir, "crash")

    fun report(ctx: Context): String = buildString {
        append("## exits\n")
        if (Build.VERSION.SDK_INT < 30) append("unsupported\n")
        else append(runCatching { exits(ctx) }.getOrElse { "error=${it.javaClass.simpleName}\n" })
        append("## crashes\n").append(runCatching { crashes(crashDir(ctx)) }.getOrElse { "error=${it.javaClass.simpleName}\n" })
    }

    @RequiresApi(30)
    private fun history(ctx: Context): List<ApplicationExitInfo> =
        ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, MAX_EXITS)

    @RequiresApi(30)
    private fun state(e: ApplicationExitInfo): String = e.processStateSummary?.toString(Charsets.UTF_8).orEmpty()

    @RequiresApi(30)
    private fun line(e: ApplicationExitInfo): String = buildString {
        append(reasonName(e.reason))
        if (e.status != 0) append(" status=").append(e.status)
        append(" was=").append(importanceName(e.importance))
        if (e.pss > 0) append(" pss=").append(e.pss shr 10)
        if (e.rss > 0) append(" rss=").append(e.rss shr 10)
        e.description?.takeIf { it.isNotBlank() }?.let { append(" desc=").append(DebugLog.fmtValue(it.take(160))) }
        state(e).takeIf { it.isNotEmpty() }?.let { append(" | ").append(it) }
    }

    @RequiresApi(30)
    private fun exits(ctx: Context): String = buildString {
        val list = history(ctx)
        if (list.isEmpty()) append("none\n")
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        list.forEach { append(fmt.format(Date(it.timestamp))).append(' ').append(line(it)).append('\n') }
        fun trace(reason: Int, title: String, read: (ByteArray) -> String) {
            val e = list.firstOrNull { it.reason == reason } ?: return
            val text = runCatching { e.traceInputStream?.use { read(readCapped(it)) } }.getOrElse { "unreadable=${it.javaClass.simpleName}" }
            if (!text.isNullOrEmpty()) append("### ").append(title).append(' ').append(fmt.format(Date(e.timestamp))).append('\n').append(text).append('\n')
        }
        trace(ApplicationExitInfo.REASON_ANR, "anr main thread") { mainThread(it.toString(Charsets.UTF_8).lineSequence()) }
        trace(ApplicationExitInfo.REASON_CRASH_NATIVE, "native crash") { Tombstone.summarize(it) }
    }

    private fun readCapped(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < MAX_TRACE_BYTES) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal fun mainThread(lines: Sequence<String>): String =
        StackText.trim(
            lines.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.filterNot { it.trimStart().startsWith("| ") },
            frames = 30,
        )

    private fun crashFiles(dir: File): List<File> =
        dir.listFiles()?.filter { it.name.startsWith("crash-") }?.sortedByDescending { it.name }.orEmpty()

    internal fun crashes(dir: File): String {
        val files = crashFiles(dir)
        if (files.isEmpty()) return "none\n"
        return files.take(MAX_CRASH_FILES).joinToString("") { f -> "### ${f.name}\n" + f.useLines { StackText.trim(it) } + "\n" }
    }

    private fun crashTime(f: File): Long =
        runCatching { SimpleDateFormat(CRASH_TS, Locale.US).parse(f.name.removePrefix("crash-").removeSuffix(".txt"))?.time }.getOrNull() ?: 0L

    /** 把上次启动以来新增的退出写进日志，和操作记录排在一条时间线上；系统只留最近 16 次 */
    fun logNew(ctx: Context, store: LocalStore) {
        if (Build.VERSION.SDK_INT < 30) return
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        val fresh = history(ctx).filter { it.timestamp > store.lastExitSeen }.sortedBy { it.timestamp }
        fresh.forEach { DebugLog.log("exit", "at=\"${fmt.format(Date(it.timestamp))}\" ${line(it)}") }
        fresh.lastOrNull()?.let { store.lastExitSeen = it.timestamp }
    }

    /** 给界面看的最近几次异常退出，不含正常关闭和闲置时的内存回收 */
    fun recent(ctx: Context, max: Int = 3): List<Recent> = runCatching {
        val files = crashFiles(crashDir(ctx)).map { crashTime(it) to it }
        fun cause(f: File) = StackText.headline(f.readText(), withMessage = false).orEmpty()
        if (Build.VERSION.SDK_INT < 30) return@runCatching files.take(max).map { (t, f) -> Recent(t, reasonLabel(4).orEmpty(), cause(f)) }
        history(ctx).filter { isAbnormal(it.reason, it.importance, state(it), it.description.orEmpty()) }.take(max).map { e ->
            val crash = if (e.reason == ApplicationExitInfo.REASON_CRASH) files.firstOrNull { abs(it.first - e.timestamp) < 15_000 } else null
            Recent(e.timestamp, reasonLabel(e.reason).orEmpty(), crash?.let { cause(it.second) } ?: stateLabel(state(e)))
        }
    }.getOrDefault(emptyList())

    /** 闲置在后台时被回收是系统的正常行为；被强行停止只有正在用的时候才算异常 */
    internal fun isAbnormal(reason: Int, importance: Int, state: String, desc: String = ""): Boolean = when (reason) {
        4, 5, 6, 7, 9 -> true
        2, 3, 13 -> importance < CACHED
        // 比亚迪熄火时会停掉所有应用（quickboot），不是异常
        10 -> "quickboot" !in desc && ("player=playing" in state || " fg " in state)
        else -> false
    }

    internal fun stateLabel(state: String): String = if (state.isEmpty()) "" else
        listOf(if ("player=playing" in state) "播放中" else "未播放", if (" fg " in state) "在前台" else "在后台").joinToString(" · ")

    internal fun reasonLabel(reason: Int): String? = when (reason) {
        2, 13 -> "被系统关闭"
        3 -> "内存不足，被系统关闭"
        4 -> "程序出错"
        5 -> "底层崩溃"
        6 -> "长时间无响应"
        7 -> "启动失败"
        9 -> "占用过高，被系统关闭"
        10 -> "被强行停止"
        else -> null
    }

    private fun importanceName(v: Int): String = when {
        v <= 100 -> "foreground"
        v <= 125 -> "foreground_service"
        v < CACHED -> "background($v)"
        else -> "cached"
    }

    internal fun reasonName(reason: Int): String = when (reason) {
        1 -> "exit_self"
        2 -> "signaled"
        3 -> "low_memory"
        4 -> "crash"
        5 -> "crash_native"
        6 -> "anr"
        7 -> "init_failure"
        8 -> "permission_change"
        9 -> "excessive_resource"
        10 -> "user_requested"
        11 -> "user_stopped"
        12 -> "dependency_died"
        13 -> "other"
        14 -> "freezer"
        15 -> "package_state_change"
        16 -> "package_updated"
        else -> "unknown_$reason"
    }
}
