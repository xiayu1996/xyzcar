package com.ryan.xyzcar

import android.content.Context
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.RunState
import com.ryan.xyzcar.data.StackText
import kotlinx.coroutines.CoroutineExceptionHandler
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object CrashLog {
    /** 反正要退出了，宁可多等一会儿也要写完 */
    private const val DEFAULT_TIMEOUT_MS = 2_000L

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
        val state = runCatching { RunState.summary() }.getOrDefault("?")
        val report = "thread=$redactedThread\nstate=$state\n$redactedStack"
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
                "what" to (StackText.headline(redactedStack) ?: e.javaClass.simpleName),
                "file" to "crash-$ts.txt",
                timeoutMs = remainingMs(deadlineNs),
            )
        }
        runCatching {
            dir.listFiles()?.sortedBy { it.name }?.dropLast(20)?.forEach { it.delete() }
        }
    }

    /**
     * 后台任务漏接的错误只记日志、不退出 App：车上正在播放，少同步一次远好过闪退。
     * 内存耗尽这类 Error 照常崩溃，硬撑下去状态不可信。
     */
    fun guard(where: String): CoroutineExceptionHandler = CoroutineExceptionHandler { _, e ->
        if (e is Exception) {
            val stack = e.stackTraceToString()
            DebugLog.kv(
                "error", "unhandled", "where" to where, "what" to (StackText.headline(stack) ?: e.javaClass.simpleName),
                "stack" to e.stackTrace.take(5).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" },
            )
        } else {
            val t = Thread.currentThread()
            t.uncaughtExceptionHandler?.uncaughtException(t, e)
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
