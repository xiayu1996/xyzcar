package com.ryan.xyzcar.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import com.ryan.xyzcar.BuildConfigInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 退出前在做什么：Android 11+ 由系统和退出记录存在一起，崩溃文件开头也写一份 */
object RunState {
    /** 系统上限，超过会抛异常 */
    private const val MAX_SUMMARY = 128
    private const val SAMPLE_MS = 5 * 60_000L

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val startedNs = System.nanoTime()

    @Volatile private var am: ActivityManager? = null
    @Volatile private var page = "none"
    @Volatile private var foreground = false
    @Volatile private var player = "off"
    @Volatile private var episode: String? = null
    @Volatile private var freeMb = -1L
    private var sampler: Job? = null

    fun init(ctx: Context) {
        am = ctx.getSystemService(ActivityManager::class.java)
        publish()
    }

    fun onPage(name: String) {
        if (name == page) return
        page = name
        changed("page=$name")
    }

    fun onForeground(value: Boolean) {
        if (value == foreground) return
        foreground = value
        changed(if (value) "foreground" else "background")
    }

    /** 只在主线程调用 */
    fun onPlayer(state: String, eid: String?) {
        val short = eid?.take(8)
        if (state == player && short == episode) return
        player = state
        episode = short
        changed("player=$state" + if (short == null) "" else " eid=$short")
        val busy = state == "playing" || state == "buffering"
        if (!busy) {
            sampler?.cancel()
            sampler = null
        } else if (sampler?.isActive != true) {
            sampler = scope.launch {
                while (isActive) {
                    delay(SAMPLE_MS)
                    publishNow()
                    DebugLog.log("mem", memory())
                }
            }
        }
    }

    fun onTrim(level: Int) = changed("trim=$level ${memory()}")

    private fun changed(msg: String) {
        DebugLog.log("state", msg)
        publish()
    }

    private fun publish() {
        scope.launch { publishNow() }
    }

    private fun publishNow() {
        runCatching {
            val m = am ?: return
            freeMb = ActivityManager.MemoryInfo().also(m::getMemoryInfo).availMem shr 20
            if (Build.VERSION.SDK_INT >= 30) m.setProcessStateSummary(summary().toByteArray())
        }
    }

    /** heap 和 native 是本应用占用，free 是整机剩余，单位 MB */
    private fun memory(): String {
        val rt = Runtime.getRuntime()
        return "heap=${(rt.totalMemory() - rt.freeMemory()) shr 20}/${rt.maxMemory() shr 20} " +
            "native=${Debug.getNativeHeapAllocatedSize() shr 20} free=$freeMb"
    }

    /** 崩溃时也会调用：只读已有的值，不访问系统服务 */
    fun summary(): String = format(
        version = BuildConfigInfo.VERSION,
        upMin = (System.nanoTime() - startedNs) / 60_000_000_000L,
        foreground = foreground,
        player = player,
        page = page,
        memory = memory(),
    )

    internal fun format(version: String, upMin: Long, foreground: Boolean, player: String, page: String, memory: String): String =
        "$version up=${upMin}m ${if (foreground) "fg" else "bg"} player=$player $memory page=$page"
            .filter { it.code in 32..126 }.take(MAX_SUMMARY)
}
