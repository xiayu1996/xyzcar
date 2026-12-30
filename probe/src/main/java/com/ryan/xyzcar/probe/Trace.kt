package com.ryan.xyzcar.probe

/** 一次测试里按先后发生的事，写成 `事件@秒`，连续重复的合并成 `事件@秒x次数` */
class Trace(private val limit: Int = 16, private val now: () -> Long) {
    private class Item(val what: String, val at: Long) { var count = 1 }

    private val start = now()
    private val items = mutableListOf<Item>()
    private var more = 0

    fun add(what: String) {
        val last = items.lastOrNull()
        when {
            last?.what == what -> last.count++
            items.size < limit -> items += Item(what, now() - start)
            else -> more++
        }
    }

    fun has(prefix: String) = items.any { it.what.startsWith(prefix) }

    override fun toString(): String =
        items.joinToString("|") { "${it.what}@${it.at / 1000}.${it.at % 1000 / 100}" + if (it.count > 1) "x${it.count}" else "" }.ifEmpty { "none" } +
            if (more > 0) "|+$more" else ""
}
