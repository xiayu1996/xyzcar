package com.ryan.xyzcar.probe

/** 工具本来就不采集号码类信息，这里再兜一层底：系统字符串里疑似号码的一律打码 */
object Redact {
    private val MAC = Regex("(?i)\\b[0-9a-f]{2}([:-][0-9a-f]{2}){5}\\b")
    private val IP = Regex("\\b(?:10|127|172|192)\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\b")
    private val VIN = Regex("(?<![A-Za-z0-9])(?=[A-HJ-NPR-Z0-9]*\\d)(?=[A-HJ-NPR-Z0-9]*[A-HJ-NPR-Z])[A-HJ-NPR-Z0-9]{17}(?![A-Za-z0-9])")
    private val DIGITS = Regex("\\d{8,}")
    /** 固件版本里常见的编译日期，不是号码 */
    private val DATE = Regex("20[2-4]\\d(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])(?:[01]\\d|2[0-3])?(?:[0-5]\\d){0,2}")

    fun clean(s: String): String = s
        .replace(MAC, "<mac>")
        .replace(IP, "<ip>")
        .replace(VIN, "<id>")
        .replace(DIGITS) { if (DATE.matches(it.value)) it.value else "<num>" }
}
