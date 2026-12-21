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

        DebugLog.clearForTest()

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
        DebugLog.clearForTest()
        assertEquals("", DebugLog.read())

        repeat(10) { i -> DebugLog.log("pre2", "old-$i") }
        DebugLog.clearForTest()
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
        DebugLog.clearForTest()
        assertTrue(DebugLog.flush())
        assertEquals("", DebugLog.read())
    }

    @Test fun saturatedQueueFailsFastForFlushAndReadAndPersistsCrashEntry() {
        val logFile = File(tempFolder.root, "saturated.log")
        DebugLog.initForTest(logFile)

        DebugLog.log("seed", "existing-diagnostic-entry")
        assertTrue(DebugLog.flush())

        val writerBlocked = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        assertTrue(
            DebugLog.enqueueForTest {
                writerBlocked.countDown()
                releaseWriter.await(5, TimeUnit.SECONDS)
            },
        )
        assertTrue("Writer thread did not start blocking task", writerBlocked.await(2, TimeUnit.SECONDS))

        try {
            // Fill the entire 1,024-entry queue plus overflow calls (must drop cleanly without throwing)
            repeat(1_050) { i -> DebugLog.log("flood", "msg-$i") }

            // flush() must fail fast with false instead of hanging until timeoutMs
            val flushStartNs = System.nanoTime()
            assertFalse(DebugLog.flush(timeoutMs = 5_000L))
            val flushElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - flushStartNs)
            assertTrue("flush() hung on saturated queue: ${flushElapsedMs}ms", flushElapsedMs < 1_000L)

            // read() must fail fast and fall back to on-disk logs instead of hanging 2s and returning ""
            val readStartNs = System.nanoTime()
            val content = DebugLog.read()
            val readElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - readStartNs)
            assertTrue("read() hung on saturated queue: ${readElapsedMs}ms", readElapsedMs < 1_000L)
            assertTrue("read() lost on-disk log under saturation: $content", content.contains("existing-diagnostic-entry"))

            // kvAndFlush() must persist redacted crash entries immediately even on a saturated queue
            val crashStartNs = System.nanoTime()
            assertFalse(
                DebugLog.kvAndFlush(
                    "crash",
                    "uncaught",
                    "thread" to "main",
                    "token" to "secret_crash_tok",
                    timeoutMs = 5_000L,
                ),
            )
            val crashElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - crashStartNs)
            assertTrue("kvAndFlush() hung on saturated queue: ${crashElapsedMs}ms", crashElapsedMs < 1_000L)

            val onDisk = logFile.readText()
            assertTrue("Crash entry was not persisted on saturated queue", onDisk.contains("[crash] uncaught thread=main token=***"))
            assertFalse("Crash entry leaked secret", onDisk.contains("secret_crash_tok"))
        } finally {
            releaseWriter.countDown()
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var drained = false
            while (!drained && System.nanoTime() < deadlineNs) {
                drained = DebugLog.flush(timeoutMs = 1_000L)
                if (!drained) Thread.sleep(5)
            }
            assertTrue("Writer failed to drain after release", drained)
        }
    }

    @Test fun kvAndFlushHandlesNormalPathAndWriterTimeoutWithoutDuplication() {
        val logFile = File(tempFolder.root, "crash-timeout.log")
        DebugLog.initForTest(logFile)

        // Normal path: flushed through writer in FIFO order and returns true
        DebugLog.log("app", "before-crash")
        assertTrue(DebugLog.kvAndFlush("crash", "uncaught", "thread" to "worker-1", timeoutMs = 500L))
        val normalLines = logFile.readText().trimEnd().lines()
        assertEquals(2, normalLines.size)
        assertTrue(normalLines[0].endsWith("[app] before-crash"))
        assertTrue(normalLines[1].endsWith("[crash] uncaught thread=worker-1"))

        // Timeout path: writer is stalled (queue NOT full), kvAndFlush times out, cancels queued task,
        // writes directly once, and does not duplicate when writer unblocks
        val writerBlocked = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        assertTrue(
            DebugLog.enqueueForTest {
                writerBlocked.countDown()
                releaseWriter.await(5, TimeUnit.SECONDS)
            },
        )
        assertTrue(writerBlocked.await(2, TimeUnit.SECONDS))
        try {
            assertFalse(DebugLog.kvAndFlush("crash", "uncaught", "thread" to "stalled-main", timeoutMs = 50L))
            val immediate = logFile.readText()
            assertEquals(1, immediate.lines().count { it.contains("thread=stalled-main") })
        } finally {
            releaseWriter.countDown()
            assertTrue(DebugLog.flush())
        }

        val afterDrain = logFile.readText()
        assertEquals(
            "Timed-out crash entry should not be duplicated after writer drains",
            1,
            afterDrain.lines().count { it.contains("thread=stalled-main") },
        )
    }

    @Test fun kvAndFlushAlreadyStartedTaskHittingTimeoutWritesStrictlyOnce() {
        val logFile = File(tempFolder.root, "crash-in-flight.log")
        DebugLog.initForTest(logFile)

        val taskStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        DebugLog.onLogAndFlushStartForTest = {
            taskStarted.countDown()
            allowFinish.await(5, TimeUnit.SECONDS)
        }
        try {
            // Writer thread starts running the task immediately and pauses inside it while future.get() times out.
            // Even though FutureTask.cancel(false) can return true while run() is in progress, the shared
            // AtomicBoolean ensures the caller fallback does NOT write a duplicate entry.
            assertFalse(DebugLog.kvAndFlush("crash", "uncaught", "thread" to "in-flight", timeoutMs = 50L))
            assertTrue("Writer task should have started before timeout", taskStarted.await(2, TimeUnit.SECONDS))
            // Before the in-flight writer task resumes, caller must NOT have written a duplicate.
            val beforeResume = if (logFile.exists()) logFile.readText() else ""
            assertEquals(0, beforeResume.lines().count { it.contains("thread=in-flight") })
        } finally {
            allowFinish.countDown()
            DebugLog.onLogAndFlushStartForTest = null
            assertTrue(DebugLog.flush())
        }

        val afterDrain = logFile.readText()
        assertEquals(
            "In-flight timed-out crash entry must be written strictly once",
            1,
            afterDrain.lines().count { it.contains("thread=in-flight") },
        )
    }

    @Test fun kvAndFlushHonorsBoundedTimeoutWhenFileLockIsHeldBySlowDiskIo() {
        val logFile = File(tempFolder.root, "crash-stuck-lock.log")
        DebugLog.initForTest(logFile)

        val lockHeld = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        assertTrue(
            DebugLog.enqueueForTest {
                DebugLog.holdFileLockForTest {
                    lockHeld.countDown()
                    releaseLock.await(5, TimeUnit.SECONDS)
                }
            },
        )
        assertTrue("Writer did not acquire fileLock", lockHeld.await(2, TimeUnit.SECONDS))

        try {
            // 1. Writer stuck holding fileLock (queue NOT saturated): kvAndFlush must return false promptly
            //    without deadlocking/blocking on fileLock until releaseLock is counted down.
            assertFalse(DebugLog.kvAndFlush("crash", "uncaught", "thread" to "stuck-io-timeout", timeoutMs = 60L))

            // 2. Queue ALSO saturated while writer holds fileLock: fallback tryLock(remainingMs) must stay bounded
            //    and return false promptly without waiting for releaseLock.
            repeat(1_050) { i -> DebugLog.log("flood", "stuck-$i") }
            assertFalse(DebugLog.kvAndFlush("crash", "uncaught", "thread" to "stuck-io-saturated", timeoutMs = 60L))

            // If either call had blocked on synchronized(fileLock), releaseLock.countDown() below would not be reached
            // until the 5s latch timeout. Assert releaseLock is still unreleased right here.
            assertEquals(1L, releaseLock.count)
        } finally {
            releaseLock.countDown()
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var drained = false
            while (!drained && System.nanoTime() < deadlineNs) {
                drained = DebugLog.flush(timeoutMs = 1_000L)
                if (!drained) Thread.sleep(5)
            }
            assertTrue("Writer failed to drain after releasing fileLock", drained)
        }
    }

    @Test fun asyncLogCallerIsNonBlockingAndFast() {
        val logFile = File(tempFolder.root, "bench.log")
        DebugLog.initForTest(logFile)

        // Deterministic proof: DebugLog.log() returns immediately even while the writer thread is blocked
        // holding fileLock (proving callers never wait on the writer thread or fileLock).
        val writerBlocked = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        assertTrue(
            DebugLog.enqueueForTest {
                DebugLog.holdFileLockForTest {
                    writerBlocked.countDown()
                    releaseWriter.await(5, TimeUnit.SECONDS)
                }
            },
        )
        assertTrue(writerBlocked.await(2, TimeUnit.SECONDS))
        try {
            DebugLog.log("nonblocking", "queued-while-writer-and-lock-held")
            assertEquals("log() returned before writer/lock was released", 1L, releaseWriter.count)
        } finally {
            releaseWriter.countDown()
            assertTrue(DebugLog.flush())
        }
        assertTrue(logFile.readText().contains("queued-while-writer-and-lock-held"))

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

        assertTrue("Expected ~50KB append caller p50 < 500us, got ${"%.2f".format(appendP50Us)}us", appendP50Us < 500.0)
        assertTrue("Expected >200KB trim caller p50 < 500us, got ${"%.2f".format(trimP50Us)}us", trimP50Us < 500.0)
    }
}
