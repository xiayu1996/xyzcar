package com.ryan.xyzcar.probe

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

enum class Mark { OK, NO, UNKNOWN }

data class Row(val mark: Mark, val name: String, val value: String)

/** 动手测试的结论；勾表示能用，不是「做过了」 */
data class Outcome(val mark: Mark, val text: String)

/** [rev] 在测法变了、旧结果不能再用时加一，只有这一项需要重测 */
enum class HandsOn(val label: String, val key: String, val rev: Int = 1) {
    VOICE("语音控制", "voice"),
    SEARCH("语音点播", "search"),
    WHEEL("方向盘", "wheel"),
    BAR("地图播放条", "bar"),
    COMPONENT("播放条组件", "comp"),
    SPLIT("分屏", "split"),
    RIVAL("对比其他应用", "rival"),
    IDENTITY("换包名测试", "identity");

    companion object {
        /** 换包名的版本只是被测对象，不再套一层；没有已知名单的车也不需要换，组件同理 */
        fun available(brand: Brand, identity: String): List<HandsOn> =
            entries.filter { (it != IDENTITY && it != COMPONENT) || (brand == Brand.BYD && identity.isEmpty()) }
    }
}

/** 从系统收到的一次操作；[from] 是发送方包名，[query] 表示只是系统来询问状态；[text] 是点播指令里的文字，只在点播测试里用 */
data class Event(val channel: String, val action: String, val from: String? = null, val named: Boolean = false, val query: Boolean = false, val shape: String? = null, val text: String? = null)

/** 进程内唯一的检测状态，界面重建后还在 */
object Probe {
    val report = Report()
    @Volatile var brand = Brand.OTHER
    @Volatile var rows: List<Row> = emptyList()
    val outcomes = java.util.concurrent.ConcurrentHashMap<HandsOn, Outcome>()

    /** 只在主线程回调 */
    var listener: ((Event) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    private var key: String? = null
    private var trace: Trace? = null

    /** 开始记录一段过程，写进报告的 [name] 项；null 表示停止记录 */
    @Synchronized
    fun scene(name: String?) {
        key = name
        trace = name?.let { Trace { SystemClock.elapsedRealtime() } }
        name?.let { report.put(it, trace, 0, Report.MAX_TRACE) }
    }

    @Synchronized
    fun note(what: String) {
        val t = trace ?: return
        t.add(what)
        key?.let { report.put(it, t, 0, Report.MAX_TRACE) }
    }

    @Synchronized
    fun noted(prefix: String): Boolean = trace?.has(prefix) == true

    fun emit(e: Event) {
        note((if (e.query) "ask" else e.channel) + ":" + e.action + (e.shape?.let { "[$it]" } ?: if (e.named) "(named)" else "") + e.from?.takeIf { e.channel == "media" || e.channel == MapBar.CHANNEL }?.let { "<$it" }.orEmpty())
        main.post { listener?.invoke(e) }
    }

    /** 重跑自动检查；动手测试的结果留着，要重测就点那一项 */
    fun recheck() {
        scene(null)
        report.remove { it.startsWith("err.") }
    }
}
