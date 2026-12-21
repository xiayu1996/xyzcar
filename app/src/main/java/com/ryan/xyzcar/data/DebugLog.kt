package com.ryan.xyzcar.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 不记 token、手机号、IMEI、蓝牙名等私人信息；万一异常信息里带了，写入前由 [redact] 兜底打码 */
object DebugLog {
    private const val MAX_BYTES = 200_000L
    private const val MAX_QUEUE_SIZE = 1_024
    private const val READ_TIMEOUT_MS = 2_000L

    @Volatile
    private var file: File? = null

    private val fileLock = Any()

    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private val writer = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        LinkedBlockingQueue(MAX_QUEUE_SIZE),
        { r -> Thread(r, "DebugLog-Writer").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )

    fun init(context: Context) {
        file = File(context.filesDir, "debug.log")
    }

    internal fun initForTest(logFile: File?) {
        flush()
        file = logFile
    }

    internal fun enqueueForTest(task: Runnable): Boolean = try {
        writer.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private fun writeEntry(timestampMs: Long, tag: String, msg: String) {
        val redacted = redact(msg)
        runCatching { Log.i("XyzDebug", "$tag | $redacted") }
        val f = file ?: return
        synchronized(fileLock) {
            runCatching {
                f.appendText("${fmt.format(Date(timestampMs))} [$tag] $redacted\n")
                if (f.length() > MAX_BYTES) {
                    val text = f.readText()
                    f.writeText(text.substring(text.indexOf('\n', text.length / 2) + 1))
                }
            }
        }
    }

    private fun readFileText(): String = synchronized(fileLock) {
        runCatching { file?.readText() }.getOrNull().orEmpty()
    }

    private fun formatKv(event: String, pairs: Array<out Pair<String, Any?>>): String =
        (listOf(event) + pairs.map { (k, v) -> "$k=" + fmtValue(v) }).joinToString(" ")

    fun log(tag: String, msg: String) {
        val timestampMs = System.currentTimeMillis()
        try {
            writer.execute { writeEntry(timestampMs, tag, msg) }
        } catch (_: RejectedExecutionException) {
            // Bounded drop under queue saturation without blocking or throwing on caller.
        }
    }

    fun kv(tag: String, event: String, vararg pairs: Pair<String, Any?>) =
        log(tag, formatKv(event, pairs))

    /**
     * Enqueues a critical log entry and waits up to [timeoutMs] for it to flush through the writer.
     * If the queue is saturated or the wait times out before execution starts, falls back to writing
     * directly under [fileLock] so the entry is never silently dropped.
     * Returns `true` if flushed through the writer queue within [timeoutMs], `false` if fallback ran.
     */
    fun logAndFlush(tag: String, msg: String, timeoutMs: Long = 500L): Boolean {
        val timestampMs = System.currentTimeMillis()
        val future = try {
            writer.submit { writeEntry(timestampMs, tag, msg) }
        } catch (_: RejectedExecutionException) {
            writeEntry(timestampMs, tag, msg)
            return false
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            if (future.cancel(false)) writeEntry(timestampMs, tag, msg)
            false
        } catch (_: Exception) {
            if (future.cancel(false)) writeEntry(timestampMs, tag, msg)
            false
        }
    }

    fun kvAndFlush(
        tag: String,
        event: String,
        vararg pairs: Pair<String, Any?>,
        timeoutMs: Long = 500L,
    ): Boolean = logAndFlush(tag, formatKv(event, pairs), timeoutMs)

    fun fmtValue(v: Any?): String {
        val s = v.toString().replace('\n', ' ').replace('\r', ' ').take(600)
        return if (s.isEmpty() || s.any { it == ' ' || it == '"' }) "\"" + s.replace("\"", "'") + "\"" else s
    }

    private val SECRET_KV = Regex("(?i)((?:access|refresh)?_?token|authorization|x-jike-[a-z-]+|password|cookie|imei|iccid|serial|vin|mobile|phone)([\"']?\\s*[=:]\\s*[\"']?)[^\\s&,;\"']+")
    private val JWT = Regex("eyJ[\\w-]{8,}\\.[\\w-]{8,}\\.[\\w-]+")
    private val PHONE = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val MAC = Regex("(?i)\\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\\b")
    private val IPV4 = Regex("\\b(?:192\\.168\\.\\d{1,3}\\.\\d{1,3}|10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})\\b")
    private val VIN = Regex("\\b[A-HJ-NPR-Z0-9]{17}\\b")
    private val LONG_DIGITS = Regex("(?<![\\d.])\\d{14,20}(?![\\d.])")

    /** 兜底脱敏：token、JWT、手机号、邮箱、MAC、IP、VIN 车架号、14~20 位数字串（IMEI/ICCID） */
    fun redact(s: String): String = s
        .replace(SECRET_KV) { it.groupValues[1] + it.groupValues[2] + "***" }
        .replace(JWT, "<jwt>")
        .replace(PHONE, "<phone>")
        .replace(EMAIL, "<email>")
        .replace(MAC, "<mac>")
        .replace(IPV4, "<ip>")
        .replace(VIN) { m -> if (m.value.any { it.isDigit() } && m.value.any { it.isLetter() }) "<vin>" else m.value }
        .replace(LONG_DIGITS, "<digits>")

    /** 去掉时间戳后连续重复的行合并成一行，末尾加 `x次数` */
    fun compact(text: String, maxLines: Int = 400): String {
        val out = ArrayList<String>()
        var lastKey: String? = null
        var count = 0
        fun flush() { if (count > 1) out[out.lastIndex] = out.last() + " x$count" }
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val key = line.substringAfter(' ').substringAfter(' ')
            if (key == lastKey) { count++; continue }
            flush()
            out += line; lastKey = key; count = 1
        }
        flush()
        return out.takeLast(maxLines).joinToString("\n", postfix = if (out.isEmpty()) "" else "\n")
    }

    fun flush(timeoutMs: Long = 2_000L): Boolean {
        val future = try {
            writer.submit {}
        } catch (_: RejectedExecutionException) {
            return false
        }
        return runCatching {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
            true
        }.onFailure {
            if (it is InterruptedException) Thread.currentThread().interrupt()
            future.cancel(false)
        }.getOrDefault(false)
    }

    fun read(): String {
        val future = try {
            writer.submit(Callable { readFileText() })
        } catch (_: RejectedExecutionException) {
            return readFileText()
        }
        return runCatching {
            future.get(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.onFailure {
            if (it is InterruptedException) Thread.currentThread().interrupt()
            future.cancel(false)
        }.getOrElse { readFileText() }
    }

    internal fun clearForTest() {
        val task = Runnable {
            synchronized(fileLock) {
                runCatching { file?.writeText("") }
            }
        }
        try {
            writer.execute(task)
        } catch (_: RejectedExecutionException) {
            task.run()
        }
    }
}
