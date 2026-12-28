package com.ryan.xyzcar.data

/** 把堆栈压到能一眼看完：每一层原因都保留，层内只留开头几帧和本应用的帧 */
internal object StackText {
    private const val OWN = "com.ryan.xyzcar"
    private const val MAX_LINES = 120
    private const val MAX_WIDTH = 300
    private val HEAD = Regex("^(?:Caused by: )?((?:[\\w$]+\\.)+[\\w$]+)(?::\\s*(.*))?$")
    private val PLACE = Regex("\\(([^()]+:\\d+)\\)")

    private fun isFrame(line: String) = line.trimStart().let { it.startsWith("at ") || it.startsWith("... ") || it.startsWith("- ") || it.startsWith("native: ") }

    fun trim(lines: Sequence<String>, frames: Int = 12): String {
        val out = ArrayList<String>()
        var kept = 0
        var skipped = 0
        fun flush() {
            if (skipped > 0) out += "\t... $skipped skipped"
            skipped = 0
        }
        for (line in lines) {
            if (line.isBlank()) continue
            if (!isFrame(line)) {
                flush()
                kept = 0
                out += line.take(MAX_WIDTH)
            } else if (kept < frames || OWN in line) {
                flush()
                kept++
                out += line.take(MAX_WIDTH)
            } else {
                skipped++
            }
        }
        flush()
        return out.take(MAX_LINES).joinToString("\n")
    }

    /** 最里层的原因和第一处本应用代码，如 `IllegalArgumentException: Key was already used @ Screens.kt:460` */
    fun headline(text: String, withMessage: Boolean = true): String? {
        val lines = text.lines()
        val at = lines.indexOfLast { it.startsWith("Caused by: ") }.takeIf { it >= 0 }
            ?: lines.indexOfFirst { HEAD.matches(it) }.takeIf { it >= 0 } ?: return null
        val m = HEAD.find(lines[at]) ?: return null
        val what = m.groupValues[1].substringAfterLast('.') +
            m.groupValues[2].takeIf { withMessage && it.isNotEmpty() }?.let { ": " + it.take(160) }.orEmpty()
        val own = lines.drop(at).firstOrNull { isFrame(it) && OWN in it } ?: lines.firstOrNull { isFrame(it) && OWN in it }
        val place = own?.let { PLACE.find(it)?.groupValues?.get(1) }
        return if (place == null) what else "$what @ $place"
    }
}
