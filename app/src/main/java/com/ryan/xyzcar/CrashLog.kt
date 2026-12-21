package com.ryan.xyzcar

import android.content.Context
import com.ryan.xyzcar.data.DebugLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object CrashLog {
    private const val DEFAULT_TIMEOUT_MS = 500L

    @Volatile
    internal var timeoutMsForTest: Long = DEFAULT_TIMEOUT_MS

    @Volatile
    internal var writeFileForTest: ((File, String) -> Unit)? = null

    internal fun resetForTest() {
        timeoutMsForTest = DEFAULT_TIMEOUT_MS
        writeFileForTest = null
    }

    private fun remainingMs(deadlineNs: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime()).coerceAtLeast(0L)

    private fun persistCrash(dir: File, t: Thread, e: Throwable, deadlineNs: Long) {
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val redactedThread = DebugLog.redact(t.name)
        val redactedStack = DebugLog.redact(e.stackTraceToString())
        val report = "thread=$redactedThread\n$redactedStack"
        runCatching {
            val file = File(dir, "crash-$ts.txt")
            val customWriter = writeFileForTest
            if (customWriter != null) {
                customWriter(file, report)
            } else {
                file.writeText(report)
            }
        }
        runCatching {
            DebugLog.kvAndFlush(
                "crash",
                "uncaught",
                "thread" to redactedThread,
                "stack" to redactedStack.lines().take(12).joinToString(" | ") { it.trim() },
                timeoutMs = remainingMs(deadlineNs),
            )
        }
        runCatching {
            dir.listFiles()?.sortedBy { it.name }?.dropLast(20)?.forEach { it.delete() }
        }
    }

    fun install(context: Context) {
        val dir = File(context.filesDir, "crash").apply { runCatching { mkdirs() } }
        runCatching {
            val legacyDir = context.getExternalFilesDir(null)?.let { File(it, "crash") }
            if (legacyDir != null && legacyDir.exists() && legacyDir.canonicalFile != dir.canonicalFile) {
                legacyDir.deleteRecursively()
            }
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val timeoutMs = timeoutMsForTest.coerceAtLeast(0L)
                val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                val done = CountDownLatch(1)
                val worker = Thread(
                    {
                        try {
                            persistCrash(dir, t, e, deadlineNs)
                        } finally {
                            done.countDown()
                        }
                    },
                    "CrashLog-Writer",
                ).apply { isDaemon = true }
                worker.start()
                val completed = try {
                    done.await(timeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
                if (!completed) {
                    worker.interrupt()
                }
            }
            previous?.uncaughtException(t, e)
        }
    }
}
