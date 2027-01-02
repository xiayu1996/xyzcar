package com.ryan.xyzcar.probe

import com.google.zxing.common.BitMatrix

/** 一行一项的 key=value 报告，写入时统一打码。一张二维码放不下就分页，重要的（[Entry.priority] 小）排在前面 */
class Report {
    /** [fresh] 表示这次打开后才测的；以前存下来的排在后面 */
    private class Entry(val value: String, val priority: Int, val fresh: Boolean = true)

    data class Saved(val key: String, val value: String, val priority: Int)

    private val entries = LinkedHashMap<String, Entry>()

    /** 同一次检测的几张二维码带相同编号，方便对上 */
    private var run = newRun()

    @Synchronized
    fun put(key: String, value: Any?, priority: Int = 1, max: Int = MAX_VALUE) {
        val clean = Redact.clean(value?.toString().orEmpty().replace(Regex("\\s+"), "_")).take(max)
        entries[key] = Entry(clean.ifEmpty { "-" }, priority)
    }

    @Synchronized
    operator fun get(key: String): String? = entries[key]?.value

    @Synchronized
    fun remove(match: (String) -> Boolean) {
        entries.keys.removeAll(match)
    }

    @Synchronized
    fun saved(): List<Saved> = entries.map { Saved(it.key, it.value.value, it.value.priority) }

    /** 放回以前存的结果，不覆盖这次已经写入的 */
    @Synchronized
    fun restore(old: List<Saved>) {
        for (s in old) if (s.key !in entries) entries[s.key] = Entry(Redact.clean(s.value), s.priority, fresh = false)
    }

    /** 这次测的在前，以前的键名前面加 `~` 排在后面 */
    @Synchronized
    private fun snapshot(fresh: Boolean): List<String> =
        entries.entries.filter { (it.value.fresh || it.key in ALWAYS) == fresh }.sortedBy { it.value.priority }
            .map { "${if (fresh) "" else "~"}${it.key}=${it.value.value}\n" }

    @Synchronized
    private fun measured() = entries.any { it.value.fresh && it.key !in ALWAYS && it.key !in NOISE }

    class Code(val text: String, val payload: String, val matrix: BitMatrix)

    /** 分成最多 [maxPages] 张，每张边长不超过 [maxModules] 格；还放不下就从最不重要的丢起，并写明丢了几项 */
    fun pages(maxModules: Int = MAX_MODULES, maxPages: Int = MAX_PAGES): List<Code> {
        val new = snapshot(true)
        val old = snapshot(false)
        // 以前的结果多半已经拍过，只用来填满这次的最后一张，不为它多拍；这次什么都没测时才全部列出
        if (old.isEmpty() || !measured()) return split(new + old, maxModules, maxPages)
        return split(new + old, maxModules, split(new, maxModules, maxPages).size)
    }

    private fun split(lines: List<String>, maxModules: Int, maxPages: Int): List<Code> {
        val capacity = Codec.capacity(maxModules)
        val whole = lines.joinToString("")
        if (Codec.pack(whole).length <= capacity) return listOf(code(whole))
        val chunks = mutableListOf<List<String>>()
        var from = 0
        while (from < lines.size && chunks.size < maxPages) {
            var ok = 1
            var over = lines.size - from + 1
            while (over - ok > 1) {
                val mid = (ok + over) / 2
                if (Codec.pack(head(9, 9, 999) + lines.subList(from, from + mid).joinToString("")).length <= capacity - MARGIN) ok = mid else over = mid
            }
            chunks += lines.subList(from, from + ok)
            from += ok
        }
        return chunks.mapIndexed { i, c -> code(head(i + 1, chunks.size, if (i == chunks.lastIndex) lines.size - from else 0) + c.joinToString("")) }
    }

    private fun head(page: Int, of: Int, dropped: Int) = "run=$run\npage=$page/$of\n" + if (dropped > 0) "dropped=$dropped\n" else ""

    private fun code(text: String): Code = Codec.pack(text).let { Code(text, it, checkNotNull(Codec.matrix(it))) }

    companion object {
        const val MAX_VALUE = 120
        /** 认出是哪台车、哪一版工具要靠这几项，每次都带上 */
        private val ALWAYS = setOf("tool", "id", "model", "fw")
        /** 每次打开都会写，不算测了东西 */
        private val NOISE = setOf("open", "upd", "voice.unreg")
        const val MAX_TRACE = 360
        const val MAX_PAGES = 4
        /** 内容变几个字，压缩后的长度可能多几个字符 */
        private const val MARGIN = 12
        /** 模拟拍照实测：101 格、每格 6 像素能稳定还原 */
        const val MAX_MODULES = 101
        /** 比这更小就装不下关键项，改为提示切到全屏 */
        const val MIN_MODULES = 69
        const val MIN_MODULE_PX = 6
        const val QUIET = 4

        /** 这么宽的位置最多能放多少格；放不下返回 null */
        fun modulesFor(availablePx: Int): Int? =
            (availablePx / MIN_MODULE_PX - QUIET * 2).coerceAtMost(MAX_MODULES).takeIf { it >= MIN_MODULES }

        private fun newRun() = (1..3).map { "abcdefghjkmnpqrstuvwxyz".random() }.joinToString("")
    }
}
