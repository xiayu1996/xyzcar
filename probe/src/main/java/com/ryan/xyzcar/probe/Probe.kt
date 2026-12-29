package com.ryan.xyzcar.probe

import android.os.Handler
import android.os.Looper

enum class Mark { OK, NO, UNKNOWN }

data class Row(val mark: Mark, val name: String, val value: String)

enum class HandsOn(val label: String, val key: String) {
    VOICE("语音点播", "voice"),
    WHEEL("方向盘", "wheel"),
    BAR("地图播放条", "bar"),
    SPLIT("分屏", "split"),
}

/** 从系统收到的一次操作；[from] 是发送方包名，[query] 表示只是系统来询问状态 */
data class Event(val channel: String, val action: String, val from: String? = null, val named: Boolean = false, val query: Boolean = false)

/** 进程内唯一的检测状态，界面重建后还在 */
object Probe {
    val report = Report()
    @Volatile var brand = Brand.OTHER
    @Volatile var rows: List<Row> = emptyList()
    val outcomes = java.util.concurrent.ConcurrentHashMap<HandsOn, String>()

    /** 只在主线程回调 */
    var listener: ((Event) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    fun emit(e: Event) {
        main.post { listener?.invoke(e) }
    }

    fun reset() {
        report.clear()
        rows = emptyList()
        outcomes.clear()
    }
}
