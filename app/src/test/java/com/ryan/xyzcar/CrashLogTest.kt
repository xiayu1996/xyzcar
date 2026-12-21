package com.ryan.xyzcar

import android.content.Context
import android.content.ContextWrapper
import com.ryan.xyzcar.data.DebugLog
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashLogTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private var originalHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        originalHandler = Thread.getDefaultUncaughtExceptionHandler()
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(originalHandler)
        CrashLog.resetForTest()
        DebugLog.initForTest(null)
    }

    private fun stubContext(
        internalDir: File,
        externalDir: File? = null,
        throwOnExternal: Boolean = false,
    ): Context = object : ContextWrapper(null) {
        override fun getFilesDir(): File = internalDir
        override fun getExternalFilesDir(type: String?): File? {
            if (throwOnExternal) throw SecurityException("external storage unavailable")
            return externalDir
        }
    }

    @Test
    fun uncaughtExceptionWritesRedactedCrashToInternalStorageAndForwards() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")
        val ctx = stubContext(internalDir, externalDir)

        var forwardedThread: Thread? = null
        var forwardedError: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            forwardedThread = t
            forwardedError = e
        }

        DebugLog.init(ctx)
        CrashLog.install(ctx)

        val sensitiveThread = Thread("worker-phone=13800138000")
        val error = RuntimeException("x-jike-access-token=TEST_TOKEN_MARKER phone=13800138000")
        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(sensitiveThread, error)

        assertSame(sensitiveThread, forwardedThread)
        assertSame(error, forwardedError)

        val internalCrashDir = File(internalDir, "crash")
        val externalCrashDir = File(externalDir, "crash")
        assertFalse("External crash dir should not be created", externalCrashDir.exists())

        val crashFiles = internalCrashDir.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") }
            .orEmpty()
        assertEquals("Expected one crash file in internal filesDir/crash", 1, crashFiles.size)

        val content = crashFiles.single().readText()
        assertFalse("Crash file leaked token marker: $content", content.contains("TEST_TOKEN_MARKER"))
        assertFalse("Crash file leaked phone marker: $content", content.contains("13800138000"))
        assertTrue("Crash file should redact thread name: $content", content.contains("thread=worker-phone=***"))
        assertTrue("Crash file should redact token kv: $content", content.contains("x-jike-access-token=***"))
        assertTrue("Crash file should redact phone kv: $content", content.contains("phone=***"))

        val debugLogContent = DebugLog.read()
        assertFalse("DebugLog leaked token marker: $debugLogContent", debugLogContent.contains("TEST_TOKEN_MARKER"))
        assertFalse("DebugLog leaked phone marker: $debugLogContent", debugLogContent.contains("13800138000"))
    }

    @Test
    fun installRemovesLegacyExternalCrashFiles() {
        val internalDir = tempFolder.newFolder("internal-legacy")
        val externalDir = tempFolder.newFolder("external-legacy")
        val legacyCrashDir = File(externalDir, "crash").apply { mkdirs() }
        val legacyFile = File(legacyCrashDir, "crash-20260101-000000.txt").apply {
            writeText("x-jike-access-token=OLD_RAW_TOKEN")
        }
        assertTrue(legacyFile.exists())

        val ctx = stubContext(internalDir, externalDir)
        CrashLog.install(ctx)

        assertFalse("Legacy external crash file should be removed on install", legacyFile.exists())
        assertFalse("Legacy external crash directory should be removed on install", legacyCrashDir.exists())
        assertTrue("Internal crash directory should exist", File(internalDir, "crash").isDirectory)
    }

    @Test
    fun installSurvivesUnavailableExternalStorage() {
        val internalDir = tempFolder.newFolder("internal-no-ext")
        val ctx = stubContext(internalDir, externalDir = null, throwOnExternal = true)

        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        CrashLog.install(ctx)

        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(
            Thread.currentThread(),
            RuntimeException("x-jike-access-token=TEST_TOKEN_MARKER"),
        )

        val crashFiles = File(internalDir, "crash").listFiles().orEmpty()
        assertEquals(1, crashFiles.size)
        assertFalse(crashFiles.single().readText().contains("TEST_TOKEN_MARKER"))
    }

    @Test
    fun retainsAtMostTwentyCrashFiles() {
        val internalDir = tempFolder.newFolder("internal-retention")
        val crashDir = File(internalDir, "crash").apply { mkdirs() }
        repeat(22) { i ->
            File(crashDir, "crash-20200101-0000%02d.txt".format(i)).writeText("old-$i")
        }

        val ctx = stubContext(internalDir, externalDir = null)
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        CrashLog.install(ctx)

        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(
            Thread.currentThread(),
            RuntimeException("retention-check"),
        )

        val remaining = crashDir.listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(20, remaining.size)
        assertFalse("Oldest crash file should have been pruned", remaining.contains("crash-20200101-000000.txt"))
        assertFalse("Second oldest crash file should have been pruned", remaining.contains("crash-20200101-000001.txt"))
        assertFalse("Third oldest crash file should have been pruned", remaining.contains("crash-20200101-000002.txt"))
    }

    @Test
    fun redactsBearerCookiesNestedCauseSuppressedAndThreadName() {
        val internalDir = tempFolder.newFolder("internal-auth-cookie")
        val ctx = stubContext(internalDir, externalDir = null)

        var forwardedThread: Thread? = null
        var forwardedError: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            forwardedThread = t
            forwardedError = e
        }

        DebugLog.init(ctx)
        CrashLog.install(ctx)

        val rootCause = IllegalStateException(
            "Authorization: Bearer NESTED_BEARER_SECRET_999\n" +
                "Set-Cookie: sid=SET_COOKIE_SID_111; Path=/; HttpOnly; Secure\n" +
                "Host: api.example.com",
        )
        val error = RuntimeException(
            "HTTP 401 Authorization: Bearer TOP_BEARER_SECRET_123 " +
                "fallback Bearer STANDALONE_BEARER_SECRET_456\n" +
                "Cookie: sid=COOKIE_SID_AAA; auth=COOKIE_AUTH_BBB; pref=COOKIE_PREF_CCC\n" +
                "\"Cookie\": \"quoted_sid=QUOTED_COOKIE_DDD; quoted_auth=QUOTED_COOKIE_EEE\", \"Host\": \"safe.example.com\"",
            rootCause,
        )
        error.addSuppressed(
            IOException(
                "suppressed Cookie: s_sid=SUPPRESSED_SID_777; s_tok=SUPPRESSED_TOK_888",
            ),
        )
        val sensitiveThread = Thread("sync-Authorization: Bearer THREAD_BEARER_SECRET_000")

        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(sensitiveThread, error)

        assertSame(sensitiveThread, forwardedThread)
        assertSame(error, forwardedError)

        val crashFile = File(internalDir, "crash").listFiles().orEmpty().single()
        val content = crashFile.readText()
        val leakedSecrets = listOf(
            "TOP_BEARER_SECRET_123",
            "STANDALONE_BEARER_SECRET_456",
            "NESTED_BEARER_SECRET_999",
            "THREAD_BEARER_SECRET_000",
            "COOKIE_SID_AAA",
            "COOKIE_AUTH_BBB",
            "COOKIE_PREF_CCC",
            "QUOTED_COOKIE_DDD",
            "QUOTED_COOKIE_EEE",
            "SET_COOKIE_SID_111",
            "SUPPRESSED_SID_777",
            "SUPPRESSED_TOK_888",
        )
        for (secret in leakedSecrets) {
            assertFalse("Crash file leaked $secret:\n$content", content.contains(secret))
        }
        assertTrue("Non-sensitive host line should be preserved:\n$content", content.contains("Host: api.example.com"))
        assertTrue("Non-sensitive JSON field should be preserved:\n$content", content.contains("\"Host\": \"safe.example.com\""))
        assertTrue("Nested cause marker should be present:\n$content", content.contains("Caused by:"))
        assertTrue("Suppressed marker should be present:\n$content", content.contains("Suppressed:"))

        val debugLogContent = DebugLog.read()
        for (secret in leakedSecrets) {
            assertFalse("DebugLog leaked $secret:\n$debugLogContent", debugLogContent.contains(secret))
        }
    }

    @Test
    fun redactsQuotedAndPipeContainingCookiesInCrashFileAndDebugLog() {
        val internalDir = tempFolder.newFolder("internal-cookie-edge")
        val ctx = stubContext(internalDir, externalDir = null)

        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        DebugLog.init(ctx)
        CrashLog.install(ctx)

        val cause = IllegalStateException(
            "Set-Cookie: sid=\"SET_QUOTED_A\"; Path=/; HttpOnly\n" +
                "Set-Cookie: sid=SET_PIPE_1|SET_PIPE_2; auth=SET_PIPE_3|SET_PIPE_4; HttpOnly\n" +
                "Host: cause.example.com",
        )
        val error = RuntimeException(
            "Cookie: sid=\"QUOTED_VAL_A\"; auth=QUOTED_VAL_B\n" +
                "Cookie: sid='SINGLE_QUOTED_A'; auth=SINGLE_QUOTED_B\n" +
                "Cookie: sid=PIPE_SEG_1|PIPE_SEG_2; auth=PIPE_SEG_3|PIPE_SEG_4\n" +
                "\"Cookie\": \"sid=\\\"JSON_ESC_A\\\"; auth=JSON_ESC_B|JSON_ESC_C\", \"Host\": \"json.example.com\"\n" +
                "cookies=[sid, auth]",
            cause,
        )

        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(Thread("cookie-edge-worker"), error)

        val crashFile = File(internalDir, "crash").listFiles().orEmpty().single()
        val crashContent = crashFile.readText()
        val debugLogContent = DebugLog.read()

        val secrets = listOf(
            "QUOTED_VAL_A",
            "QUOTED_VAL_B",
            "SINGLE_QUOTED_A",
            "SINGLE_QUOTED_B",
            "PIPE_SEG_1",
            "PIPE_SEG_2",
            "PIPE_SEG_3",
            "PIPE_SEG_4",
            "SET_QUOTED_A",
            "SET_PIPE_1",
            "SET_PIPE_2",
            "SET_PIPE_3",
            "SET_PIPE_4",
            "JSON_ESC_A",
            "JSON_ESC_B",
            "JSON_ESC_C",
        )
        for (secret in secrets) {
            assertFalse("Crash file leaked $secret:\n$crashContent", crashContent.contains(secret))
            assertFalse("DebugLog leaked $secret:\n$debugLogContent", debugLogContent.contains(secret))
        }
        assertTrue("Non-sensitive host line should be preserved:\n$crashContent", crashContent.contains("Host: cause.example.com"))
        assertTrue("Non-sensitive JSON field should be preserved:\n$crashContent", crashContent.contains("\"Host\": \"json.example.com\""))
        assertTrue("Non-sensitive cookie name list should be preserved:\n$crashContent", crashContent.contains("cookies=[sid, auth]"))

        // Direct DebugLog.redact exact-shape checks
        assertEquals("Cookie: ***", DebugLog.redact("Cookie: sid=\"MARKER_A\"; auth=MARKER_B"))
        assertEquals("Set-Cookie: ***", DebugLog.redact("Set-Cookie: sid=\"MARKER_A\"; HttpOnly"))
        assertEquals("Cookie: ***", DebugLog.redact("Cookie: sid=PART_1|PART_2; auth=PART_3|PART_4"))
        assertEquals("Set-Cookie: ***", DebugLog.redact("Set-Cookie: sid=PART_1|PART_2; HttpOnly"))
        assertEquals("Cookie: ***", DebugLog.redact("Cookie: \"MARKER_A\"; auth=MARKER_B"))
        assertEquals("Cookie: ***", DebugLog.redact("Cookie: \"A\"  ; auth=B"))
        assertEquals("Cookie: *** | stack=ok", DebugLog.redact("Cookie: sid=A | stack=ok"))
        assertEquals("{\"cookie\":\"***\"}", DebugLog.redact("{\"cookie\":\"sid=A'}; auth=B\"}"))
        assertEquals("\"cookie\":\n  \"***\"", DebugLog.redact("\"cookie\":\n  \"sid=A; auth=B\""))
        assertEquals(
            "\"Cookie\": \"***\", \"Host\": \"safe.example.com\"",
            DebugLog.redact("\"Cookie\": \"sid=\\\"MARKER_A\\\"; auth=MARKER_B\", \"Host\": \"safe.example.com\""),
        )
    }

    @Test
    fun redactsDoubleSpaceSingleQuoteMultilineAnd32KbCookiesInBothOutputs() {
        val internalDir = tempFolder.newFolder("internal-cookie-r3")
        val ctx = stubContext(internalDir, externalDir = null)

        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        DebugLog.init(ctx)
        CrashLog.install(ctx)

        val longPayload = "A".repeat(32_768)
        val longJsonCookie = "\"Cookie\": \"sid=$longPayload; auth=LONG_JSON_SECRET\", \"Host\": \"long-json.example.com\""
        val longHeaderCookie = "Cookie: \"$longPayload\"  ; auth=LONG_HEADER_SECRET"

        val error = RuntimeException(
            "Cookie: \"DBL_SPACE_A\"  ; auth=DBL_SPACE_B\n" +
                "{\"cookie\":\"sid=JSON_SQUOTE_A'}; auth=JSON_SQUOTE_B\"}\n" +
                "\"cookie\":\n  \"sid=MULTILINE_A; auth=MULTILINE_B\"\n" +
                "Cookie: sid=DIAG_SECRET | stack=ok\n" +
                "$longJsonCookie\n" +
                longHeaderCookie,
        )

        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(Thread("cookie-r3-worker"), error)

        // Also exercise direct DebugLog.kv path where fmtValue() runs on raw field values.
        DebugLog.kv(
            "net",
            "cookie_edge",
            "dbl" to "Cookie: \"KV_DBL_A\"  ; auth=KV_DBL_B",
            "squote" to "{\"cookie\":\"sid=KV_SQUOTE_A'}; auth=KV_SQUOTE_B\"}",
            "multiline" to "\"cookie\":\n  \"sid=KV_MULTI_A; auth=KV_MULTI_B\"",
            "diag" to "Cookie: sid=KV_DIAG_SECRET | stack=ok",
            "longJson" to "\"Cookie\": \"sid=$longPayload; auth=KV_LONG_SECRET\", \"Host\": \"kv-long.example.com\"",
        )
        assertTrue(DebugLog.flush())

        val crashFile = File(internalDir, "crash").listFiles().orEmpty().single()
        val crashContent = crashFile.readText()
        val debugLogContent = DebugLog.read()

        val crashSecrets = listOf(
            "DBL_SPACE_A",
            "DBL_SPACE_B",
            "JSON_SQUOTE_A",
            "JSON_SQUOTE_B",
            "MULTILINE_A",
            "MULTILINE_B",
            "DIAG_SECRET",
            "LONG_JSON_SECRET",
            "LONG_HEADER_SECRET",
            "AAAAAAAAAAAA",
        )
        for (secret in crashSecrets) {
            assertFalse("Crash file leaked $secret:\n$crashContent", crashContent.contains(secret))
            assertFalse("DebugLog leaked $secret:\n$debugLogContent", debugLogContent.contains(secret))
        }

        val kvSecrets = listOf(
            "KV_DBL_A",
            "KV_DBL_B",
            "KV_SQUOTE_A",
            "KV_SQUOTE_B",
            "KV_MULTI_A",
            "KV_MULTI_B",
            "KV_DIAG_SECRET",
            "KV_LONG_SECRET",
        )
        for (secret in kvSecrets) {
            assertFalse("DebugLog.kv leaked $secret:\n$debugLogContent", debugLogContent.contains(secret))
        }

        assertTrue("Crash file should preserve trailing diagnostic field:\n$crashContent", crashContent.contains("Cookie: *** | stack=ok"))
        assertTrue("Crash file should preserve Host after 32KB JSON cookie:\n$crashContent", crashContent.contains("\"Host\": \"long-json.example.com\""))
        assertTrue("DebugLog should preserve trailing diagnostic field:\n$debugLogContent", debugLogContent.contains("Cookie: *** | stack=ok"))
        assertTrue("DebugLog.kv should preserve Host after 32KB JSON cookie:\n$debugLogContent", debugLogContent.contains("'Host': 'kv-long.example.com'"))
    }

    @Test
    fun writeFailureStillForwardsToPreviousHandlerAndLogsToDebugLog() {
        val internalDir = tempFolder.newFolder("internal-write-fail")
        // Place a regular file where the crash directory should be so crash file writes fail naturally.
        val blockingFile = File(internalDir, "crash").apply { writeText("not-a-directory") }
        assertTrue(blockingFile.isFile)

        val ctx = stubContext(internalDir, externalDir = null)

        var forwardedThread: Thread? = null
        var forwardedError: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            forwardedThread = t
            forwardedError = e
        }

        DebugLog.init(ctx)
        CrashLog.install(ctx)

        val thread = Thread("write-fail-worker")
        val error = RuntimeException("boom Authorization: Bearer WRITE_FAIL_SECRET_123")
        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(thread, error)

        assertSame("Previous handler must still be invoked when crash file write fails", thread, forwardedThread)
        assertSame(error, forwardedError)

        val debugLogContent = DebugLog.read()
        assertTrue("DebugLog should still record the crash entry", debugLogContent.contains("uncaught"))
        assertFalse("DebugLog must still redact secrets on write failure", debugLogContent.contains("WRITE_FAIL_SECRET_123"))
    }

    @Test
    fun stalledCrashWriteTimesOutAndForwardsToPreviousHandler() {
        val internalDir = tempFolder.newFolder("internal-stall")
        val ctx = stubContext(internalDir, externalDir = null)

        val writeStarted = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        CrashLog.timeoutMsForTest = 100L
        CrashLog.writeFileForTest = { _, _ ->
            writeStarted.countDown()
            releaseWrite.await(10, TimeUnit.SECONDS)
        }

        var forwardedThread: Thread? = null
        var forwardedError: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            forwardedThread = t
            forwardedError = e
        }

        CrashLog.install(ctx)
        val thread = Thread("stall-worker")
        val error = RuntimeException("slow-storage-crash")

        try {
            Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(thread, error)
            assertTrue("Expected stalled writer to start", writeStarted.await(2, TimeUnit.SECONDS))
            // Assert forwarding completed BEFORE releaseWrite is unblocked.
            assertSame("Previous handler must be invoked after timeout even while write is stalled", thread, forwardedThread)
            assertSame(error, forwardedError)
        } finally {
            releaseWrite.countDown()
        }
    }
}
