package com.ryan.xyzcar

import com.ryan.xyzcar.data.DebugLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReportExportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        DebugLog.initForTest(null)
    }

    @Test fun compactMergesRepeatsAndKeepsTail() {
        val log = buildString {
            repeat(5) { append("11-11 10:00:0$it.000 [media] media_button from=com.byd.mediacenter key=85\n") }
            append("11-11 10:00:09.000 [start] process app=0.0.5\n")
            repeat(500) { append("11-11 10:01:00.000 [snap] k$it=v\n") }
        }
        val out = DebugLog.compact(log, maxLines = 400).trimEnd().lines()
        assertEquals(400, out.size)
        assertEquals("11-11 10:01:00.000 [snap] k499=v", out.last())
        val head = DebugLog.compact(log.lines().take(6).joinToString("\n")).trimEnd().lines()
        assertEquals(2, head.size)
        assertTrue(head[0].endsWith(" x5"))
    }

    @Test fun redactMasksSecrets() {
        val s = DebugLog.redact(
            "error=HTTP 401 x-jike-access-token: abc.def token=xyz123&a=1 phone=13800138000 " +
                "imei 860000000000001 jwt eyJhbGciOiJI.eyJzdWIiOiIx.sig " +
                "vin=LC0CE4CB8N0123456 mac=AA:BB:CC:DD:EE:FF lan=192.168.1.23 mail=test@example.com " +
                "ver=13.1.22.100 pkg=com.byd.mediacenter uid=1000",
        )
        assertFalse(s.contains("abc.def"))
        assertFalse(s.contains("xyz123"))
        assertFalse(s.contains("13800138000"))
        assertFalse(s.contains("860000000000001"))
        assertFalse(s.contains("eyJhbGciOiJI"))
        assertFalse(s.contains("LC0CE4CB8N0123456"))
        assertFalse(s.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse(s.contains("192.168.1.23"))
        assertFalse(s.contains("test@example.com"))
        assertTrue(s.contains("ver=13.1.22.100"))
        assertTrue(s.contains("pkg=com.byd.mediacenter uid=1000"))
    }

    @Test fun kvQuotesValuesWithSpaces() {
        assertEquals("a", DebugLog.fmtValue("a"))
        assertEquals("\"a b\"", DebugLog.fmtValue("a b"))
        assertEquals("\"\"", DebugLog.fmtValue(""))
        assertEquals("null", DebugLog.fmtValue(null))
    }

    @Test fun asyncLogPreservesFifoOrderAcrossConcurrentCallers() {
        val logFile = File(tempFolder.root, "fifo.log")
        DebugLog.initForTest(logFile)

        // Single-threaded strict FIFO
        repeat(60) { i -> DebugLog.log("seq", "single-$i") }
        val singleLines = DebugLog.read().trimEnd().lines()
        assertEquals(60, singleLines.size)
        singleLines.forEachIndexed { i, line ->
            assertTrue("Expected single-$i in $line", line.endsWith("[seq] single-$i"))
        }

        DebugLog.clear()

        // Multi-threaded concurrent callers: every thread's own entries stay strictly FIFO
        val threads = 4
        val perThread = 50
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { tid ->
                pool.execute {
                    startGate.await(5, TimeUnit.SECONDS)
                    repeat(perThread) { seq ->
                        DebugLog.log("mt", "t$tid-$seq")
                    }
                    doneGate.countDown()
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        val lines = DebugLog.read().trimEnd().lines()
        assertEquals(threads * perThread, lines.size)
        val seenPerThread = Array(threads) { mutableListOf<Int>() }
        for (line in lines) {
            val payload = line.substringAfter("[mt] ")
            val parts = payload.removePrefix("t").split('-')
            seenPerThread[parts[0].toInt()].add(parts[1].toInt())
        }
        val expectedSeq = (0 until perThread).toList()
        repeat(threads) { tid ->
            assertEquals("Thread $tid entries out of FIFO order", expectedSeq, seenPerThread[tid])
        }
    }

    @Test fun asyncLogRedactsSecretsBeforeWritingToDisk() {
        val logFile = File(tempFolder.root, "redact.log")
        DebugLog.initForTest(logFile)

        DebugLog.kv(
            "auth",
            "err",
            "header" to "x-jike-access-token: secret.tok",
            "phone" to "13800138000",
            "jwt" to "eyJhbGciOiJI.eyJzdWIiOiIx.sig",
            "mail" to "user@example.com",
            "pkg" to "com.ryan.xyzcar",
        )

        val content = DebugLog.read()
        assertFalse(content.contains("secret.tok"))
        assertFalse(content.contains("13800138000"))
        assertFalse(content.contains("eyJhbGciOiJI"))
        assertFalse(content.contains("user@example.com"))
        assertTrue(content.contains("pkg=com.ryan.xyzcar"))
        assertTrue(content.contains("phone=***"))
        assertTrue(content.contains("<jwt>"))
        assertTrue(content.contains("<email>"))
    }

    @Test fun asyncLogTrimsWhenExceeding200KB() {
        val logFile = File(tempFolder.root, "trim.log")
        DebugLog.initForTest(logFile)

        val padding = "k=val ".repeat(160)
        repeat(260) { i ->
            DebugLog.log("bulk", "idx=$i $padding")
        }

        assertTrue(DebugLog.flush())
        assertTrue("Expected log file <= 200_000 bytes, got ${logFile.length()}", logFile.length() <= 200_000L)
        assertTrue("Expected non-empty trimmed file", logFile.length() > 50_000L)

        val lines = DebugLog.read().trimEnd().lines()
        assertFalse("Oldest entry should have been trimmed", lines.any { it.contains("idx=0 ") })
        assertTrue("Newest entry should be retained", lines.last().contains("idx=259 "))
        assertTrue("First retained line should start on a clean timestamp boundary", lines.first().matches(Regex("\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} \\[bulk] .*")))
    }

    @Test fun clearAndReadStayOrderedWithPendingAppends() {
        val logFile = File(tempFolder.root, "clear.log")
        DebugLog.initForTest(logFile)

        repeat(20) { i -> DebugLog.log("pre", "before-$i") }
        DebugLog.clear()
        assertEquals("", DebugLog.read())

        repeat(10) { i -> DebugLog.log("pre2", "old-$i") }
        DebugLog.clear()
        repeat(10) { i -> DebugLog.log("post", "after-$i") }

        val lines = DebugLog.read().trimEnd().lines()
        assertEquals(10, lines.size)
        assertFalse(lines.any { it.contains("old-") })
        lines.forEachIndexed { i, line ->
            assertTrue("Expected after-$i in $line", line.endsWith("[post] after-$i"))
        }
    }

    @Test fun preInitCallsAreSafeAndSkipDiskIo() {
        DebugLog.initForTest(null)
        DebugLog.log("preinit", "token=abc123 message before init")
        DebugLog.clear()
        assertTrue(DebugLog.flush())
        assertEquals("", DebugLog.read())
    }

    @Test fun asyncLogCallerReturnsNonBlockingBelow50Microseconds() {
        val logFile = File(tempFolder.root, "bench.log")
        DebugLog.initForTest(logFile)

        // Warm up writer thread and JIT before timing
        repeat(100) { i -> DebugLog.log("warm", "warmup-$i") }
        assertTrue(DebugLog.flush())

        // 1. ~50 KB append scenario
        logFile.writeText("01-01 00:00:00.000 [seed] ${"a".repeat(90)}\n".repeat(450))
        val appendSamples = 200
        val appendTimesNs = LongArray(appendSamples)
        val sampleMsg = "event=media_button from=com.byd.mediacenter key=85 phone=13800138000 ip=192.168.1.23"
        for (i in 0 until appendSamples) {
            val t0 = System.nanoTime()
            DebugLog.log("bench", "$sampleMsg seq=$i")
            appendTimesNs[i] = System.nanoTime() - t0
        }
        assertTrue(DebugLog.flush())

        // 2. >200 KB trim scenario
        logFile.writeText("01-01 00:00:00.000 [seed] ${"b".repeat(950)}\n".repeat(210))
        val trimSamples = 50
        val trimTimesNs = LongArray(trimSamples)
        val trimMsg = "trim_trigger ${"k=val ".repeat(200)}token=secret123"
        for (i in 0 until trimSamples) {
            val t0 = System.nanoTime()
            DebugLog.log("trim", "$trimMsg seq=$i")
            trimTimesNs[i] = System.nanoTime() - t0
        }
        assertTrue(DebugLog.flush())
        assertTrue("Expected trimmed file <= 200_000 bytes", logFile.length() <= 200_000L)

        appendTimesNs.sort()
        trimTimesNs.sort()
        val appendMeanUs = appendTimesNs.average() / 1_000.0
        val appendP50Us = appendTimesNs[appendSamples / 2] / 1_000.0
        val appendP95Us = appendTimesNs[(appendSamples * 95) / 100] / 1_000.0
        val trimMeanUs = trimTimesNs.average() / 1_000.0
        val trimP50Us = trimTimesNs[trimSamples / 2] / 1_000.0
        val trimP95Us = trimTimesNs[(trimSamples * 95) / 100] / 1_000.0

        println(
            "DebugLog async caller latency: " +
                "append50KB mean=${"%.2f".format(appendMeanUs)}us p50=${"%.2f".format(appendP50Us)}us p95=${"%.2f".format(appendP95Us)}us; " +
                "trim200KB mean=${"%.2f".format(trimMeanUs)}us p50=${"%.2f".format(trimP50Us)}us p95=${"%.2f".format(trimP95Us)}us",
        )

        assertTrue("Expected ~50KB append caller p50 < 50us, got ${"%.2f".format(appendP50Us)}us", appendP50Us < 50.0)
        assertTrue("Expected >200KB trim caller p50 < 50us, got ${"%.2f".format(trimP50Us)}us", trimP50Us < 50.0)
    }
}
