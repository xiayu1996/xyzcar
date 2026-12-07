package com.ryan.xyzcar.ui

/** 从 shownotes 文本里找出时间戳（mm:ss 或 h:mm:ss）及章节目录 */
object ShownotesParser {
    data class Stamp(val start: Int, val end: Int, val seconds: Int)
    data class Chapter(val seconds: Int, val label: String)

    private val regex = Regex("""(?<![\d:])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""")
    private val blockBreak = Regex("""<(?:br\s*/?|/p|/div|/li|/h[1-6])[^>]*>""", RegexOption.IGNORE_CASE)
    private val htmlTag = Regex("""<[^>]+>""")
    private val imgTag = Regex("""\[[^\]]*\.(png|jpe?g|gif|webp)]""", RegexOption.IGNORE_CASE)
    private val leadSep = Regex("""^[\s\-—–·•:：、.|/]+""")

    fun timestamps(text: String): List<Stamp> = regex.findAll(text).mapNotNull { m ->
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toInt()
        val s = m.groupValues[3].toInt()
        if (s >= 60 || (m.groupValues[1].isNotEmpty() && min >= 60)) null
        else Stamp(m.range.first, m.range.last + 1, h * 3600 + min * 60 + s)
    }.toList()

    /** 把 HTML 或纯文本 shownotes 转成简洁纯文本行 */
    fun plainText(raw: String): String = raw
        .replace(blockBreak, "\n")
        .replace(htmlTag, "")
        .replace(imgTag, "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

    /** 从 shownotes / description 提取带标题的时间戳章节，按时间升序去重 */
    fun chapters(raw: String): List<Chapter> {
        if (raw.isBlank()) return emptyList()
        val out = LinkedHashMap<Int, Chapter>()
        plainText(raw).lines().forEach { line ->
            val first = timestamps(line).firstOrNull() ?: return@forEach
            val after = line.substring(first.end).replace(leadSep, "").trim()
            val before = line.substring(0, first.start).trim().trimEnd('-', '—', '–', '·', ':', '：', ' ')
            val label = after.ifEmpty { before }
            if (label.isNotEmpty()) out.putIfAbsent(first.seconds, Chapter(first.seconds, label))
        }
        return out.values.sortedBy { it.seconds }
    }

    /** 当前播放时间对应的章节索引，未到第一章时返回 -1 */
    fun currentChapter(chapters: List<Chapter>, positionMs: Long): Int {
        val sec = (positionMs / 1000L).toInt()
        var ans = -1
        for (i in chapters.indices) {
            if (chapters[i].seconds <= sec) ans = i else break
        }
        return ans
    }
}
