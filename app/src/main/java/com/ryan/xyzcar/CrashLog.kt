package com.ryan.xyzcar

import android.content.Context
import com.ryan.xyzcar.data.DebugLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLog {
    fun install(context: Context) {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "crash").apply { mkdirs() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                File(dir, "crash-$ts.txt").writeText("thread=${t.name}\n" + e.stackTraceToString())
                DebugLog.kvAndFlush(
                    "crash",
                    "uncaught",
                    "thread" to t.name,
                    "stack" to e.stackTraceToString().lines().take(12).joinToString(" | ") { it.trim() },
                    timeoutMs = 500L,
                )
                dir.listFiles()?.sortedBy { it.name }?.dropLast(20)?.forEach { it.delete() }
            }
            previous?.uncaughtException(t, e)
        }
    }
}
