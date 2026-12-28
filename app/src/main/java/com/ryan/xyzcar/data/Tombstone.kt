package com.ryan.xyzcar.data

/** 系统给的原生崩溃记录是 protobuf（AOSP debuggerd/proto/tombstone.proto），只取信号、中止原因和崩溃线程的调用栈 */
internal object Tombstone {
    private class Field(val no: Int, val num: Long, val bytes: ByteArray?) {
        val text get() = bytes?.toString(Charsets.UTF_8).orEmpty()
    }

    private fun fields(b: ByteArray): Sequence<Field> = sequence {
        var p = 0
        fun varint(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                val v = b[p++].toInt()
                r = r or ((v and 0x7f).toLong() shl shift)
                if (v and 0x80 == 0) return r
                shift += 7
                require(shift < 64) { "bad varint" }
            }
        }
        while (p < b.size) {
            val key = varint()
            val no = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> yield(Field(no, varint(), null))
                1 -> p += 8
                2 -> {
                    val len = varint().toInt()
                    require(len in 0..b.size - p) { "bad length" }
                    yield(Field(no, 0, b.copyOfRange(p, p + len)))
                    p += len
                }
                5 -> p += 4
                else -> error("bad wire type")
            }
        }
    }

    fun summarize(b: ByteArray, maxFrames: Int = 16): String {
        var tid = 0L
        var signal = ""
        var abort = ""
        val threads = HashMap<Long, ByteArray>()
        // 后面的内存映射和系统日志又大又没用，读到线程为止
        for (f in fields(b)) when (f.no) {
            6 -> tid = f.num
            10 -> signal = fields(f.bytes ?: continue).filter { it.no == 2 || it.no == 4 }.joinToString(" ") { it.text }
            14 -> abort = f.text
            16 -> {
                val kv = fields(f.bytes ?: continue).toList()
                kv.firstOrNull { it.no == 2 }?.bytes?.let { threads[kv.firstOrNull { k -> k.no == 1 }?.num ?: 0L] = it }
            }
        }
        val thread = threads[tid]?.let { fields(it).toList() }.orEmpty()
        return buildString {
            append("signal=").append(signal.ifEmpty { "?" })
            append(" thread=").append(thread.firstOrNull { it.no == 2 }?.text ?: "?")
            if (abort.isNotEmpty()) append(" abort=").append(DebugLog.fmtValue(abort.take(300)))
            thread.filter { it.no == 4 }.take(maxFrames).forEachIndexed { i, frame ->
                val fr = fields(frame.bytes ?: return@forEachIndexed).toList()
                val lib = fr.firstOrNull { it.no == 6 }?.text.orEmpty().substringAfterLast('/')
                val pc = fr.firstOrNull { it.no == 1 }?.num ?: 0L
                append("\n  #").append(i).append(' ').append(lib.ifEmpty { "?" }).append(" pc=").append(java.lang.Long.toHexString(pc))
                fr.firstOrNull { it.no == 4 }?.text?.takeIf { it.isNotEmpty() }?.let { append(' ').append(it.take(120)) }
            }
        }
    }
}
