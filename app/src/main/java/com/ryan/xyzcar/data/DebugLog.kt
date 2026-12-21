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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 不记 token、手机号、IMEI、蓝牙名等私人信息；万一异常信息里带了，写入前由 [redact] 兜底打码 */
object DebugLog {
    private const val MAX_BYTES = 200_000L
    private const val MAX_QUEUE_SIZE = 1_024
    private const val READ_TIMEOUT_MS = 2_000L

    @Volatile
    private var file: File? = null

    @Volatile
    internal var onLogAndFlushStartForTest: (() -> Unit)? = null

    @Volatile
    internal var onRedactForTest: (() -> Unit)? = null

    private val fileLock = ReentrantLock()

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
        onLogAndFlushStartForTest = null
        onRedactForTest = null
        flush()
        file = logFile
    }

    internal fun enqueueForTest(task: Runnable): Boolean = try {
        writer.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    internal fun holdFileLockForTest(block: () -> Unit) = fileLock.withLock(block)

    private fun remainingMs(deadlineNs: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime()).coerceAtLeast(0L)

    private fun acquireFileLock(timeoutMs: Long): Boolean {
        if (timeoutMs <= 0L) return fileLock.tryLock()
        return try {
            fileLock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun writeEntry(
        timestampMs: Long,
        tag: String,
        msg: String,
        lockTimeoutMs: Long? = null,
        alreadyRedacted: Boolean = false,
    ): Boolean {
        val redacted = if (alreadyRedacted) msg else redact(msg)
        runCatching { Log.i("XyzDebug", "$tag | $redacted") }
        val f = file ?: return true
        val acquired = if (lockTimeoutMs == null) {
            fileLock.lock()
            true
        } else {
            acquireFileLock(lockTimeoutMs)
        }
        if (!acquired) return false
        return try {
            runCatching {
                f.appendText("${fmt.format(Date(timestampMs))} [$tag] $redacted\n")
                if (f.length() > MAX_BYTES) {
                    val text = f.readText()
                    f.writeText(text.substring(text.indexOf('\n', text.length / 2) + 1))
                }
            }
            true
        } finally {
            fileLock.unlock()
        }
    }

    private fun readFileText(lockTimeoutMs: Long? = null): String {
        val acquired = if (lockTimeoutMs == null) {
            fileLock.lock()
            true
        } else {
            acquireFileLock(lockTimeoutMs)
        }
        if (!acquired) return ""
        return try {
            runCatching { file?.readText() }.getOrNull().orEmpty()
        } finally {
            fileLock.unlock()
        }
    }

    private fun snapshotPairs(pairs: Array<out Pair<String, Any?>>): Array<Pair<String, String?>> =
        Array(pairs.size) { idx -> pairs[idx].first to pairs[idx].second?.toString() }

    private fun formatKv(event: String, pairs: Array<Pair<String, String?>>): String =
        (
            listOf(redact(event)) + pairs.map { (k, v) ->
                val formatted = when {
                    v == null -> fmtValue(null)
                    SENSITIVE_KEY.containsMatchIn(k) -> "***"
                    else -> fmtValue(redact(v))
                }
                "$k=$formatted"
            }
            ).joinToString(" ")

    fun log(tag: String, msg: String) {
        val timestampMs = System.currentTimeMillis()
        try {
            writer.execute { writeEntry(timestampMs, tag, msg) }
        } catch (_: RejectedExecutionException) {
            // Bounded drop under queue saturation without blocking or throwing on caller.
        }
    }

    fun kv(tag: String, event: String, vararg pairs: Pair<String, Any?>) {
        val timestampMs = System.currentTimeMillis()
        val snapshot = snapshotPairs(pairs)
        try {
            writer.execute { writeEntry(timestampMs, tag, formatKv(event, snapshot), alreadyRedacted = true) }
        } catch (_: RejectedExecutionException) {
            // Bounded drop under queue saturation without blocking or throwing on caller.
        }
    }

    private fun logAndFlushInternal(
        tag: String,
        timeoutMs: Long,
        alreadyRedacted: Boolean = false,
        messageSupplier: () -> String,
    ): Boolean {
        val timestampMs = System.currentTimeMillis()
        val boundedTimeoutMs = timeoutMs.coerceAtLeast(0L)
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(boundedTimeoutMs)
        val claimed = AtomicBoolean(false)
        val future = try {
            writer.submit {
                if (claimed.compareAndSet(false, true)) {
                    onLogAndFlushStartForTest?.invoke()
                    writeEntry(timestampMs, tag, messageSupplier(), alreadyRedacted = alreadyRedacted)
                }
            }
        } catch (_: RejectedExecutionException) {
            if (claimed.compareAndSet(false, true)) {
                writeEntry(
                    timestampMs,
                    tag,
                    messageSupplier(),
                    lockTimeoutMs = remainingMs(deadlineNs),
                    alreadyRedacted = alreadyRedacted,
                )
            }
            return false
        }
        return try {
            future.get(boundedTimeoutMs, TimeUnit.MILLISECONDS)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(false)
            if (claimed.compareAndSet(false, true)) {
                writeEntry(timestampMs, tag, messageSupplier(), lockTimeoutMs = 0L, alreadyRedacted = alreadyRedacted)
            }
            false
        } catch (_: Exception) {
            future.cancel(false)
            if (claimed.compareAndSet(false, true)) {
                writeEntry(
                    timestampMs,
                    tag,
                    messageSupplier(),
                    lockTimeoutMs = remainingMs(deadlineNs),
                    alreadyRedacted = alreadyRedacted,
                )
            }
            false
        }
    }

    /**
     * Enqueues a critical log entry and waits up to [timeoutMs] for it to flush through the writer.
     * If the queue is saturated or the wait times out before execution starts, falls back to writing
     * directly under [fileLock] using a bounded `tryLock` so the entry is written at most once and
     * callers such as [com.ryan.xyzcar.CrashLog] never block indefinitely on slow disk I/O.
     * Returns `true` if flushed through the writer queue within [timeoutMs], `false` if fallback ran
     * or the wait timed out.
     */
    fun logAndFlush(tag: String, msg: String, timeoutMs: Long = 500L): Boolean =
        logAndFlushInternal(tag, timeoutMs, alreadyRedacted = false) { msg }

    fun kvAndFlush(
        tag: String,
        event: String,
        vararg pairs: Pair<String, Any?>,
        timeoutMs: Long = 500L,
    ): Boolean {
        val snapshot = snapshotPairs(pairs)
        return logAndFlushInternal(tag, timeoutMs, alreadyRedacted = true) { formatKv(event, snapshot) }
    }

    fun fmtValue(v: Any?): String {
        val s = v.toString().replace('\n', ' ').replace('\r', ' ').take(600)
        return if (s.isEmpty() || s.any { it == ' ' || it == '"' }) "\"" + s.replace("\"", "'") + "\"" else s
    }

    private val SENSITIVE_KEY = Regex(
        "(?i)(?:(?:access|refresh)?_?token|authorization|x-jike-[a-z-]+|password|(?:set-)?cookie|imei|iccid|serial|vin|mobile|phone)$",
    )
    private val AUTH_HEADER = Regex(
        "(?i)\\b(authorization)([\"']?[ \\t]*[=:][ \\t]*[\"']?)(?:(?:bearer|basic|digest|token)[ \\t]+)?[^\\s&,;\"'\\r\\n]+",
    )
    private val BEARER = Regex("(?i)\\b(bearer)([ \\t]+)[^\\s,;\"'\\r\\n]+")
    private val SECRET_KV = Regex("(?i)((?:access|refresh)?_?token|authorization|x-jike-[a-z-]+|password|\\b[a-z0-9_]+_cookie|imei|iccid|serial|vin|mobile|phone)([\"']?\\s*[=:]\\s*[\"']?)[^\\s&,;\"']+")
    private val JWT = Regex("eyJ[\\w-]{8,}\\.[\\w-]{8,}\\.[\\w-]+")
    private val PHONE = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val EMAIL = Regex("(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val MAC = Regex("(?i)\\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\\b")
    private val IPV4 = Regex("\\b(?:192\\.168\\.\\d{1,3}\\.\\d{1,3}|10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})\\b")
    private val VIN = Regex("\\b[A-HJ-NPR-Z0-9]{17}\\b")
    private val LONG_DIGITS = Regex("(?<![\\d.])\\d{14,20}(?![\\d.])")

    private fun isWordChar(c: Char): Boolean =
        (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '_'

    private fun isHorizontalSpace(c: Char): Boolean = c == ' ' || c == '\t'

    private fun isAnySpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\r' || c == '\n'

    private fun matchCookieKeyAt(s: String, start: Int): Int {
        if (start > 0 && isWordChar(s[start - 1])) return -1
        val keyLen = when {
            s.regionMatches(start, "set-cookie", 0, 10, ignoreCase = true) -> 10
            s.regionMatches(start, "cookie", 0, 6, ignoreCase = true) -> 6
            else -> return -1
        }
        val end = start + keyLen
        if (end < s.length && isWordChar(s[end])) return -1
        return end
    }

    private fun isDiagnosticBoundaryAt(s: String, start: Int, limit: Int): Boolean {
        if (start >= limit) return false
        if (s.regionMatches(start, "at ", 0, 3) ||
            s.regionMatches(start, "Caused by:", 0, 10) ||
            s.regionMatches(start, "Suppressed:", 0, 11) ||
            s.regionMatches(start, "... ", 0, 4)
        ) {
            return true
        }
        val first = s[start]
        if (first !in 'a'..'z' && first !in 'A'..'Z' && first != '_') return false
        var p = start + 1
        while (p < limit) {
            val ch = s[p]
            if (ch == '=') return p > start
            if (!isWordChar(ch) && ch != '.' && ch != '-') return false
            p++
        }
        return false
    }

    private fun findJsonArrayEnd(s: String, valStart: Int): Int {
        val len = s.length
        var depth = 0
        var inStr = '\u0000'
        var j = valStart
        while (j < len) {
            val ch = s[j]
            if (inStr != '\u0000') {
                if (ch == '\\' && j + 1 < len) {
                    j += 2
                    continue
                }
                if (ch == inStr) inStr = '\u0000'
                j++
                continue
            }
            when (ch) {
                '"', '\'' -> inStr = ch
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return j
                }
            }
            j++
        }
        return -1
    }

    private fun appendRedactedJsonArray(s: String, valStart: Int, arrayEnd: Int, sb: StringBuilder) {
        var j = valStart
        while (j < arrayEnd) {
            val ch = s[j]
            if (ch == '[' || ch == ']' || ch == '{' || ch == '}' || ch == ',' || ch == ':' || isAnySpace(ch)) {
                sb.append(ch)
                j++
                continue
            }
            if (ch == '"' || ch == '\'') {
                val quote = ch
                j++
                var closed = false
                while (j < arrayEnd) {
                    val c = s[j]
                    if (c == '\\' && j + 1 < arrayEnd) {
                        j += 2
                        continue
                    }
                    if (c == quote) {
                        closed = true
                        j++
                        break
                    }
                    j++
                }
                sb.append(quote).append("***")
                if (closed) sb.append(quote)
                continue
            }
            while (j < arrayEnd) {
                val c = s[j]
                if (c == '[' || c == ']' || c == '{' || c == '}' || c == ',' || c == ':' || c == '"' || c == '\'' || isAnySpace(c)) {
                    break
                }
                j++
            }
            sb.append("***")
        }
    }

    private fun countBackslashes(s: String, start: Int, end: Int): Int {
        var pos = start
        while (pos < end && s[pos] == '\\') pos++
        return pos - start
    }

    private fun isCookieQuoteOpener(s: String, pos: Int, valStart: Int, end: Int): Boolean {
        val ch = s[pos]
        if (ch != '"' && ch != '\'') return false
        if (pos == valStart) return true
        val prev = s[pos - 1]
        if (prev == '=' || prev == ':') return true
        if (!isHorizontalSpace(prev)) return false
        return !(ch == '"' && (pos + 1 == end || s[pos + 1] == ',' || s[pos + 1] == '}' || s[pos + 1] == ']'))
    }

    /**
     * Linear O(n) scanner for Cookie / Set-Cookie values (both quoted JSON/kv values and HTTP headers).
     * Avoids regex backtracking and JVM StackOverflowError on long quoted cookie strings.
     */
    private fun redactCookies(s: String): String {
        val len = s.length
        var out: StringBuilder? = null
        var copyFrom = 0
        var i = 0
        var cachedLineEnd = -1
        var cachedLineLastSemi = -1
        var cachedSemiEnd = -1
        var cachedSemiFound = false
        var semiTrackPos = -1
        var semiTrackQuote = '\u0000'
        var semiTrackEscapedQuote = false

        while (i < len) {
            val c = s[i]
            if (c != 'c' && c != 'C' && c != 's' && c != 'S') {
                i++
                continue
            }
            val keyEnd = matchCookieKeyAt(s, i)
            if (keyEnd < 0) {
                i++
                continue
            }

            val keyQuote = if (i > 0 && (s[i - 1] == '"' || s[i - 1] == '\'')) s[i - 1] else '\u0000'
            var p = keyEnd
            val hasClosingKeyQuote = keyQuote != '\u0000' && p < len && s[p] == keyQuote
            if (hasClosingKeyQuote) p++

            while (p < len && (if (hasClosingKeyQuote) isAnySpace(s[p]) else isHorizontalSpace(s[p]))) {
                p++
            }
            if (p >= len || (s[p] != ':' && s[p] != '=')) {
                i = keyEnd
                continue
            }
            val sep = s[p]
            p++

            while (p < len && isHorizontalSpace(s[p])) {
                p++
            }
            if (p >= len) {
                i = p
                continue
            }

            var valStart = p
            if (s[p] == '\r' || s[p] == '\n') {
                if (sep == ':' || hasClosingKeyQuote) {
                    var qPos = p
                    while (qPos < len && isAnySpace(s[qPos])) qPos++
                    if (qPos < len && (s[qPos] == '"' || s[qPos] == '\'' || s[qPos] == '[')) {
                        valStart = qPos
                    } else {
                        i = p
                        continue
                    }
                } else {
                    i = p
                    continue
                }
            }

            val firstChar = s[valStart]
            if (firstChar == '[') {
                val closedAt = findJsonArrayEnd(s, valStart)
                val isHeaderContinuation = if (closedAt >= 0) {
                    var afterWs = closedAt + 1
                    while (afterWs < len && isHorizontalSpace(s[afterWs])) afterWs++
                    afterWs < len && (s[afterWs] == ';' || s[afterWs] == '=')
                } else {
                    false
                }
                if (!isHeaderContinuation) {
                    val arrayEnd = if (closedAt >= 0) closedAt + 1 else len
                    val sb = out ?: StringBuilder(len).also { out = it }
                    sb.append(s, copyFrom, valStart)
                    appendRedactedJsonArray(s, valStart, arrayEnd, sb)
                    copyFrom = arrayEnd
                    i = copyFrom
                    continue
                }
            }

            if (firstChar == '"' || firstChar == '\'') {
                var j = valStart + 1
                var closedAt = -1
                while (j < len) {
                    val ch = s[j]
                    if (ch == '\\' && j + 1 < len && s[j + 1] != '\r' && s[j + 1] != '\n') {
                        j += 2
                        continue
                    }
                    if (ch == firstChar) {
                        closedAt = j
                        break
                    }
                    if (ch == '\r' || ch == '\n') break
                    j++
                }
                if (closedAt >= 0) {
                    var afterWs = closedAt + 1
                    while (afterWs < len && isHorizontalSpace(s[afterWs])) afterWs++
                    val isHeaderContinuation = afterWs < len && (s[afterWs] == ';' || s[afterWs] == '=')
                    val isStructuralEnd = !isHeaderContinuation && (
                        afterWs == len ||
                            s[afterWs] == ',' ||
                            s[afterWs] == '}' ||
                            s[afterWs] == ']' ||
                            s[afterWs] == '\r' ||
                            s[afterWs] == '\n' ||
                            afterWs > closedAt + 1
                        )
                    if (isStructuralEnd) {
                        val sb = out ?: StringBuilder(len).also { out = it }
                        sb.append(s, copyFrom, valStart)
                        sb.append(firstChar).append("***").append(firstChar)
                        copyFrom = closedAt + 1
                        i = copyFrom
                        continue
                    }
                }
            }

            if (cachedSemiEnd > valStart && semiTrackPos >= 0 && semiTrackPos <= valStart) {
                var gap = semiTrackPos
                var gQuote = semiTrackQuote
                var gEscaped = semiTrackEscapedQuote
                var gapInvalidated = false
                while (gap < valStart) {
                    val gc = s[gap]
                    if (gc == '\r' || gc == '\n') {
                        gapInvalidated = true
                        break
                    }
                    if (gQuote != '\u0000') {
                        if (gEscaped) {
                            if (gc == '\\') {
                                val bs = countBackslashes(s, gap, cachedLineEnd)
                                val after = gap + bs
                                if (after < cachedLineEnd && s[after] == gQuote) {
                                    if (bs % 2 == 0) {
                                        if (gQuote == '"') {
                                            gapInvalidated = true
                                            break
                                        }
                                        gap = after + 1
                                        continue
                                    }
                                    if (bs % 4 == 1) {
                                        gQuote = '\u0000'
                                        gEscaped = false
                                    }
                                    gap = after + 1
                                    continue
                                }
                                if (after < cachedLineEnd && bs % 2 == 0 && s[after] == '"') {
                                    gapInvalidated = true
                                    break
                                }
                                gap = if (after < cachedLineEnd && bs % 2 == 1) after + 1 else after
                                continue
                            }
                            if (gc == '"') {
                                gapInvalidated = true
                                break
                            }
                            gap++
                            continue
                        }
                        if (gc == '\\') {
                            val bs = countBackslashes(s, gap, cachedLineEnd)
                            val after = gap + bs
                            gap = if (after < cachedLineEnd && bs % 2 == 1) after + 1 else after
                            continue
                        }
                        if (gc == gQuote) gQuote = '\u0000'
                        gap++
                        continue
                    }
                    if (gc == '\\') {
                        val bs = countBackslashes(s, gap, cachedLineEnd)
                        val after = gap + bs
                        if (after < cachedLineEnd && bs % 2 == 1) {
                            val next = s[after]
                            if ((next == '"' || next == '\'') && bs % 4 == 1) {
                                gQuote = next
                                gEscaped = true
                            }
                            gap = after + 1
                        } else {
                            gap = after
                        }
                        continue
                    }
                    if (isCookieQuoteOpener(s, gap, -1, cachedLineEnd)) {
                        gQuote = gc
                        gEscaped = false
                        gap++
                        continue
                    }
                    if (gc == '"') {
                        gapInvalidated = true
                        break
                    }
                    gap++
                }
                if (gapInvalidated || gQuote != '\u0000') {
                    cachedSemiEnd = -1
                    semiTrackPos = -1
                } else {
                    semiTrackPos = valStart
                    semiTrackQuote = '\u0000'
                    semiTrackEscapedQuote = false
                }
            } else if (cachedSemiEnd <= valStart) {
                cachedSemiEnd = -1
                semiTrackPos = -1
            }

            var k = valStart
            var inQuote = '\u0000'
            var inEscapedQuote = false
            var valEnd = len
            while (k < len) {
                val ch = s[k]
                if (ch == '\r' || ch == '\n') {
                    valEnd = k
                    break
                }
                if (inQuote != '\u0000') {
                    if (inEscapedQuote) {
                        if (ch == '\\') {
                            val bs = countBackslashes(s, k, len)
                            val after = k + bs
                            if (after < len && s[after] == inQuote) {
                                if (bs % 2 == 0) {
                                    if (inQuote == '"') {
                                        valEnd = after
                                        break
                                    }
                                    k = after + 1
                                    continue
                                }
                                if (bs % 4 == 1) {
                                    inQuote = '\u0000'
                                    inEscapedQuote = false
                                }
                                k = after + 1
                                continue
                            }
                            if (after < len && bs % 2 == 0 && s[after] == '"') {
                                valEnd = after
                                break
                            }
                            k = if (after < len && bs % 2 == 1 && s[after] != '\r' && s[after] != '\n') {
                                after + 1
                            } else {
                                after
                            }
                            continue
                        }
                        if (ch == '"') {
                            valEnd = k
                            break
                        }
                        k++
                        continue
                    }
                    if (ch == '\\') {
                        val bs = countBackslashes(s, k, len)
                        val after = k + bs
                        k = if (after < len && bs % 2 == 1 && s[after] != '\r' && s[after] != '\n') {
                            after + 1
                        } else {
                            after
                        }
                        continue
                    }
                    if (ch == inQuote) {
                        inQuote = '\u0000'
                    }
                    k++
                    continue
                }
                if (ch == '\\') {
                    val bs = countBackslashes(s, k, len)
                    val after = k + bs
                    if (after < len && bs % 2 == 1 && s[after] != '\r' && s[after] != '\n') {
                        val next = s[after]
                        if ((next == '"' || next == '\'') && bs % 4 == 1) {
                            inQuote = next
                            inEscapedQuote = true
                        }
                        k = after + 1
                    } else {
                        k = after
                    }
                    continue
                }
                if (isCookieQuoteOpener(s, k, valStart, len)) {
                    inQuote = ch
                    inEscapedQuote = false
                    k++
                    continue
                }
                if (ch == '"' && k > valStart) {
                    valEnd = k
                    break
                }
                if (ch == '|' &&
                    k > valStart &&
                    isHorizontalSpace(s[k - 1]) &&
                    k + 1 < len &&
                    isHorizontalSpace(s[k + 1])
                ) {
                    if (k >= cachedLineEnd) {
                        var lineScan = k
                        var lastSemi = -1
                        while (lineScan < len) {
                            val lc = s[lineScan]
                            if (lc == '\r' || lc == '\n') break
                            if (lc == ';') lastSemi = lineScan
                            lineScan++
                        }
                        cachedLineEnd = lineScan
                        cachedLineLastSemi = lastSemi
                        cachedSemiEnd = -1
                        semiTrackPos = -1
                    }
                    val hasSemiAhead = when {
                        cachedLineLastSemi < k -> false
                        k < cachedSemiEnd -> cachedSemiFound
                        else -> {
                            var scan = k + 1
                            var scanQuote = '\u0000'
                            var scanEscapedQuote = false
                            var foundSemi = false
                            while (scan < cachedLineEnd) {
                                val sc = s[scan]
                                if (scanQuote != '\u0000') {
                                    if (scanEscapedQuote) {
                                        if (sc == '\\') {
                                            val bs = countBackslashes(s, scan, cachedLineEnd)
                                            val after = scan + bs
                                            if (after < cachedLineEnd && s[after] == scanQuote) {
                                                if (bs % 2 == 0) {
                                                    if (scanQuote == '"') {
                                                        scan = after
                                                        break
                                                    }
                                                    scan = after + 1
                                                    continue
                                                }
                                                if (bs % 4 == 1) {
                                                    scanQuote = '\u0000'
                                                    scanEscapedQuote = false
                                                }
                                                scan = after + 1
                                                continue
                                            }
                                            if (after < cachedLineEnd && bs % 2 == 0 && s[after] == '"') {
                                                scan = after
                                                break
                                            }
                                            scan = if (after < cachedLineEnd && bs % 2 == 1) after + 1 else after
                                            continue
                                        }
                                        if (sc == '"') break
                                        scan++
                                        continue
                                    }
                                    if (sc == '\\') {
                                        val bs = countBackslashes(s, scan, cachedLineEnd)
                                        val after = scan + bs
                                        scan = if (after < cachedLineEnd && bs % 2 == 1) after + 1 else after
                                        continue
                                    }
                                    if (sc == scanQuote) scanQuote = '\u0000'
                                    scan++
                                    continue
                                }
                                if (sc == '\\') {
                                    val bs = countBackslashes(s, scan, cachedLineEnd)
                                    val after = scan + bs
                                    if (after < cachedLineEnd && bs % 2 == 1) {
                                        val next = s[after]
                                        if ((next == '"' || next == '\'') && bs % 4 == 1) {
                                            scanQuote = next
                                            scanEscapedQuote = true
                                        }
                                        scan = after + 1
                                    } else {
                                        scan = after
                                    }
                                    continue
                                }
                                if (isCookieQuoteOpener(s, scan, -1, cachedLineEnd)) {
                                    scanQuote = sc
                                    scanEscapedQuote = false
                                    scan++
                                    continue
                                }
                                if (sc == '"') break
                                if (sc == ';') {
                                    foundSemi = true
                                    break
                                }
                                scan++
                            }
                            cachedSemiEnd = scan
                            cachedSemiFound = foundSemi
                            foundSemi
                        }
                    }
                    if (!hasSemiAhead) {
                        var afterPipe = k + 1
                        while (afterPipe < cachedLineEnd && isHorizontalSpace(s[afterPipe])) afterPipe++
                        if (isDiagnosticBoundaryAt(s, afterPipe, cachedLineEnd)) {
                            var trimEnd = k
                            while (trimEnd > valStart && isHorizontalSpace(s[trimEnd - 1])) {
                                trimEnd--
                            }
                            valEnd = trimEnd
                            break
                        }
                    }
                }
                k++
            }
            if (valEnd < cachedSemiEnd) {
                semiTrackPos = valEnd
                semiTrackQuote = '\u0000'
                semiTrackEscapedQuote = false
            } else {
                cachedSemiEnd = -1
                semiTrackPos = -1
            }
            if (valEnd > valStart) {
                val sb = out ?: StringBuilder(len).also { out = it }
                sb.append(s, copyFrom, valStart)
                sb.append("***")
                copyFrom = valEnd
                i = copyFrom
            } else {
                i = valStart
            }
        }

        val sb = out ?: return s
        sb.append(s, copyFrom, len)
        return sb.toString()
    }

    /** 兜底脱敏：token、Authorization/Bearer、Cookie、JWT、手机号、邮箱、MAC、IP、VIN 车架号、14~20 位数字串（IMEI/ICCID） */
    fun redact(s: String): String {
        onRedactForTest?.invoke()
        return redactCookies(
            s
                .replace(AUTH_HEADER) { it.groupValues[1] + it.groupValues[2] + "***" }
                .replace(BEARER) { it.groupValues[1] + it.groupValues[2] + "***" },
        )
            .replace(SECRET_KV) { it.groupValues[1] + it.groupValues[2] + "***" }
            .replace(JWT, "<jwt>")
            .replace(PHONE, "<phone>")
            .replace(EMAIL, "<email>")
            .replace(MAC, "<mac>")
            .replace(IPV4, "<ip>")
            .replace(VIN) { m -> if (m.value.any { it.isDigit() } && m.value.any { it.isLetter() }) "<vin>" else m.value }
            .replace(LONG_DIGITS, "<digits>")
    }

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
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READ_TIMEOUT_MS)
        val future = try {
            writer.submit(Callable { readFileText() })
        } catch (_: RejectedExecutionException) {
            return readFileText(remainingMs(deadlineNs))
        }
        return runCatching {
            future.get(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.onFailure {
            if (it is InterruptedException) Thread.currentThread().interrupt()
            future.cancel(false)
        }.getOrElse { err ->
            val lockBudgetMs = if (err is InterruptedException) 0L else remainingMs(deadlineNs)
            readFileText(lockBudgetMs)
        }
    }

    internal fun clearForTest() {
        val task = Runnable {
            fileLock.withLock {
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
