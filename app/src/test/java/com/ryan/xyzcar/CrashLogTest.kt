package com.ryan.xyzcar

import android.content.Context
import android.content.ContextWrapper
import com.ryan.xyzcar.data.DebugLog
import java.io.File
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
}
