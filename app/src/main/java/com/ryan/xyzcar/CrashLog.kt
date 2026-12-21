package com.ryan.xyzcar

import android.content.Context
import com.ryan.xyzcar.data.DebugLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLog {
    fun install(context: Context) {
        val dir = File(context.filesDir, "crash").apply { mkdirs() }
        runCatching {
            val legacyDir = context.getExternalFilesDir(null)?.let { File(it, "crash") }
            if (legacyDir != null && legacyDir.exists() && legacyDir.canonicalFile != dir.canonicalFile) {
                legacyDir.deleteRecursively()
            }
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val stack = e.stackTraceToString()
                val report = DebugLog.redact("thread=${t.name}\n$stack")
                File(dir, "crash-$ts.txt").writeText(report)
                DebugLog.kvAndFlush(
                    "crash",
                    "uncaught",
                    "thread" to t.name,
                    "stack" to stack.lines().take(12).joinToString(" | ") { it.trim() },
                    timeoutMs = 500L,
                )
                dir.listFiles()?.sortedBy { it.name }?.dropLast(20)?.forEach { it.delete() }
            }
            previous?.uncaughtException(t, e)
        }
    }
}
