package com.ryan.xyzcar.probe

import com.google.zxing.common.BitMatrix

/** 一行一项的 key=value 报告，写入时统一打码；放不下时先丢 [Entry.priority] 大的 */
class Report {
    private class Entry(val value: String, val priority: Int)

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun put(key: String, value: Any?, priority: Int = 1) {
        val clean = Redact.clean(value?.toString().orEmpty().replace(Regex("\\s+"), "_")).take(MAX_VALUE)
        entries[key] = Entry(clean.ifEmpty { "-" }, priority)
    }

    @Synchronized
    operator fun get(key: String): String? = entries[key]?.value

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    private fun snapshot(): List<Pair<String, Entry>> = entries.map { it.key to it.value }

    class Code(val text: String, val payload: String, val matrix: BitMatrix)

    /** 裁到二维码边长不超过 [maxModules] 格 */
    fun encode(maxModules: Int = MAX_MODULES): Code {
        val kept = snapshot().toMutableList()
        var dropped = 0
        while (true) {
            val text = buildString {
                kept.forEach { (k, e) -> append(k).append('=').append(e.value).append('\n') }
                if (dropped > 0) append("dropped=").append(dropped).append('\n')
            }
            val payload = Codec.pack(text)
            val matrix = Codec.matrix(payload)
            val fits = text.toByteArray().size <= MAX_BYTES && matrix != null && matrix.width <= maxModules
            if (matrix != null && (fits || kept.isEmpty())) return Code(text, payload, matrix)
            val worst = kept.maxOf { it.second.priority }
            kept.removeAt(kept.indexOfLast { it.second.priority == worst })
            dropped++
        }
    }

    companion object {
        const val MAX_BYTES = 1600
        const val MAX_VALUE = 120
        /** 模拟拍照实测：101 格、每格 6 像素能稳定还原 */
        const val MAX_MODULES = 101
        /** 比这更小就装不下关键项，改为提示切到全屏 */
        const val MIN_MODULES = 69
        const val MIN_MODULE_PX = 6
        const val QUIET = 4

        /** 这么宽的位置最多能放多少格；放不下返回 null */
        fun modulesFor(availablePx: Int): Int? =
            (availablePx / MIN_MODULE_PX - QUIET * 2).coerceAtMost(MAX_MODULES).takeIf { it >= MIN_MODULES }
    }
}
