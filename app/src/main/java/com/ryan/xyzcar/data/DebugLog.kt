package com.ryan.xyzcar.data

/**
 * 调试日志已停用（正式包不再写 files/debug.log、也不再打 logcat）。
 *
 * 保留同名 API 只是为了不逐个改历史调用点：所有写入方法都是空实现，
 * 不会产生文件、不会产生 log 行、不会做字符串拼接。
 * 需要重新开调试时，把 [log] 的实现恢复即可（历史版本见 ui85 及更早的 APK）。
 */
object DebugLog {
    fun init(context: android.content.Context) = Unit

    fun log(tag: String, msg: String) = Unit

    fun kv(tag: String, event: String, vararg pairs: Pair<String, Any?>) = Unit

    /** 只给 AppProbe 的报告行用，不写盘 */
    fun fmtValue(v: Any?): String {
        val s = v.toString().replace('\n', ' ').replace('\r', ' ').take(600)
        return if (s.isEmpty() || s.any { it == ' ' || it == '"' }) "\"" + s.replace("\"", "'") + "\"" else s
    }
}
