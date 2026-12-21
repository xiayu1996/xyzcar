package com.ryan.xyzcar

import com.ryan.xyzcar.data.BydBridge
import com.ryan.xyzcar.ui.screens.CarLabMusicRoleState
import com.ryan.xyzcar.ui.screens.applyMusicRoleResult
import com.ryan.xyzcar.ui.screens.executeMusicRoleChange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BydBridgeMusicRoleTest {
    private val selfPkg = "com.ryan.xyzcar"
    private val mediaCenterPkg = "com.byd.mediacenter"
    private val labels = mapOf(
        selfPkg to "小宇宙车机版",
        mediaCenterPkg to "媒体中心",
        "com.tencent.qqmusiccar" to "QQ音乐车机版",
    )

    private fun labelOf(pkg: String): String = labels[pkg] ?: BydBridge.fallbackAppLabel(pkg, selfPkg)

    @Test fun takeMusicRoleSucceedsWithHumanReadableMessageAndSavesOriginal() {
        var savedOrig = ""
        var written: Pair<String, String>? = null
        val logs = mutableListOf<Pair<String, List<Pair<String, Any?>>>>()

        val res = BydBridge.takeMusicRoleInternal(
            selfPkg = selfPkg,
            read = { mediaCenterPkg },
            write = { expected, value -> written = expected to value; true },
            resolveLabel = ::labelOf,
            saveOriginal = { savedOrig = it },
            log = { reason, extra -> logs += reason to extra },
        )

        assertTrue(res.confirmed)
        assertTrue(res.isSelf)
        assertEquals(selfPkg, res.currentPkg)
        assertEquals("小宇宙车机版", res.currentLabel)
        assertEquals(mediaCenterPkg, savedOrig)
        assertEquals(mediaCenterPkg to selfPkg, written)
        assertTrue(res.message.contains("小宇宙车机版"))
        assertTrue(res.message.contains("媒体中心"))
        assertFalse("UI message must not contain raw package IDs", res.message.contains("com."))
        // Debug logs keep raw package IDs
        assertEquals("ok", logs.single().first)
        assertTrue(logs.single().second.contains("from" to mediaCenterPkg))
        assertTrue(logs.single().second.contains("to" to selfPkg))
    }

    @Test fun takeMusicRoleAlreadySelfIsConfirmedWithoutWrite() {
        var writeCalled = false
        val res = BydBridge.takeMusicRoleInternal(
            selfPkg = selfPkg,
            read = { selfPkg },
            write = { _, _ -> writeCalled = true; true },
            resolveLabel = ::labelOf,
            saveOriginal = {},
        )

        assertTrue(res.confirmed)
        assertTrue(res.isSelf)
        assertFalse(writeCalled)
        assertEquals("already", res.logReason)
        assertFalse(res.message.contains("com."))
    }

    @Test fun takeMusicRoleWriteFailureIsUnconfirmedAndOmitsRawPackageIds() {
        val res = BydBridge.takeMusicRoleInternal(
            selfPkg = selfPkg,
            read = { mediaCenterPkg },
            write = { _, _ -> false },
            resolveLabel = ::labelOf,
            saveOriginal = {},
        )

        assertFalse(res.confirmed)
        assertFalse(res.isSelf)
        assertEquals(mediaCenterPkg, res.currentPkg)
        assertEquals("媒体中心", res.currentLabel)
        assertEquals("write_failed", res.logReason)
        assertFalse("Error message must not contain raw package IDs", res.message.contains("com."))
    }

    @Test fun takeMusicRoleReadFailureIsUnconfirmed() {
        val res = BydBridge.takeMusicRoleInternal(
            selfPkg = selfPkg,
            read = { null },
            write = { _, _ -> true },
            resolveLabel = ::labelOf,
            saveOriginal = {},
        )

        assertFalse(res.confirmed)
        assertNull(res.currentPkg)
        assertNull(res.currentLabel)
        assertEquals("read_failed", res.logReason)
        assertFalse(res.message.contains("com."))
    }

    @Test fun restoreMusicRoleSucceedsWithHumanReadableMessage() {
        var written: Pair<String, String>? = null
        val res = BydBridge.restoreMusicRoleInternal(
            selfPkg = selfPkg,
            read = { selfPkg },
            write = { expected, value -> written = expected to value; true },
            resolveLabel = ::labelOf,
            getOriginal = { "com.tencent.qqmusiccar" },
        )

        assertTrue(res.confirmed)
        assertFalse(res.isSelf)
        assertEquals("com.tencent.qqmusiccar", res.currentPkg)
        assertEquals("QQ音乐车机版", res.currentLabel)
        assertEquals(selfPkg to "com.tencent.qqmusiccar", written)
        assertTrue(res.message.contains("QQ音乐车机版"))
        assertFalse(res.message.contains("com."))
    }

    @Test fun restoreMusicRoleSkipsWhenAlreadyAnotherAppAndConfirmsNotSelf() {
        var writeCalled = false
        val res = BydBridge.restoreMusicRoleInternal(
            selfPkg = selfPkg,
            read = { mediaCenterPkg },
            write = { _, _ -> writeCalled = true; true },
            resolveLabel = ::labelOf,
            getOriginal = { mediaCenterPkg },
        )

        assertTrue(res.confirmed)
        assertFalse(res.isSelf)
        assertFalse(writeCalled)
        assertEquals("skip", res.logReason)
        assertTrue(res.message.contains("媒体中心"))
        assertFalse(res.message.contains("com."))
    }

    @Test fun restoreMusicRoleWriteFailureIsUnconfirmedAndOmitsRawPackageIds() {
        val res = BydBridge.restoreMusicRoleInternal(
            selfPkg = selfPkg,
            read = { selfPkg },
            write = { _, _ -> false },
            resolveLabel = ::labelOf,
            getOriginal = { mediaCenterPkg },
        )

        assertFalse(res.confirmed)
        assertTrue(res.isSelf)
        assertEquals(selfPkg, res.currentPkg)
        assertEquals("write_failed", res.logReason)
        assertFalse(res.message.contains("com."))
    }

    @Test fun executeMusicRoleChangePersistsOnlyWhenConfirmedAndUpdatesUiState() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val initial = CarLabMusicRoleState(
                loading = false,
                busy = true,
                currentPkg = mediaCenterPkg,
                currentLabel = "媒体中心",
                isSelf = false,
            )
            var persisted: Boolean? = null

            val failed = BydBridge.MusicRoleResult(
                confirmed = false,
                isSelf = false,
                currentPkg = mediaCenterPkg,
                currentLabel = "媒体中心",
                message = "设置失败（系统未接受写入）",
                logReason = "write_failed",
            )
            val failRes = executeMusicRoleChange(
                prevState = initial,
                ioScope = ioScope,
                execute = { failed },
                persistRole = { persisted = it },
            )
            val afterFail = applyMusicRoleResult(initial, failRes)
            assertNull("store.labMusicRole must not be modified on failure", persisted)
            assertFalse(afterFail.busy)
            assertFalse(afterFail.isSelf)
            assertEquals("媒体中心", afterFail.currentLabel)
            assertTrue(afterFail.isError)
            assertEquals("设置失败（系统未接受写入）", afterFail.feedback)

            val succeeded = BydBridge.MusicRoleResult(
                confirmed = true,
                isSelf = true,
                currentPkg = selfPkg,
                currentLabel = "小宇宙车机版",
                message = "已设为小宇宙车机版（原来是 媒体中心）",
                logReason = "ok",
            )
            val okRes = executeMusicRoleChange(
                prevState = afterFail.copy(busy = true),
                ioScope = ioScope,
                execute = { succeeded },
                persistRole = { persisted = it },
            )
            val afterSuccess = applyMusicRoleResult(afterFail.copy(busy = true), okRes)
            assertEquals(true, persisted)
            assertFalse(afterSuccess.busy)
            assertTrue(afterSuccess.isSelf)
            assertEquals("小宇宙车机版", afterSuccess.currentLabel)
            assertFalse(afterSuccess.isError)
        } finally {
            ioScope.cancel()
        }
    }

    @Test fun executeMusicRoleChangePersistsEvenWhenCallerScopeIsCancelled() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val started = CountDownLatch(1)
            val allowFinish = CountDownLatch(1)
            val persisted = CompletableDeferred<Boolean>()
            val initial = CarLabMusicRoleState(
                loading = false,
                busy = true,
                currentPkg = selfPkg,
                currentLabel = "小宇宙车机版",
                isSelf = true,
            )

            val job = uiScope.launch {
                executeMusicRoleChange(
                    prevState = initial,
                    ioScope = ioScope,
                    execute = {
                        started.countDown()
                        assertTrue(allowFinish.await(5, TimeUnit.SECONDS))
                        BydBridge.MusicRoleResult(
                            confirmed = true,
                            isSelf = false,
                            currentPkg = mediaCenterPkg,
                            currentLabel = "媒体中心",
                            message = "已恢复为 媒体中心",
                            logReason = "ok",
                        )
                    },
                    persistRole = { persisted.complete(it) },
                )
            }

            assertTrue(started.await(5, TimeUnit.SECONDS))
            // Simulate user collapsing CarLabSection / leaving the screen mid-flight
            uiScope.cancel()
            job.join()
            allowFinish.countDown()

            assertEquals(false, persisted.await())
        } finally {
            uiScope.cancel()
            ioScope.cancel()
        }
    }

    @Test fun executeMusicRoleChangeDoesNotPersistOnException() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            var persisted: Boolean? = null
            val initial = CarLabMusicRoleState(
                loading = false,
                busy = true,
                currentPkg = selfPkg,
                currentLabel = "小宇宙车机版",
                isSelf = true,
            )
            val res = executeMusicRoleChange(
                prevState = initial,
                ioScope = ioScope,
                execute = { throw SecurityException("provider denied") },
                persistRole = { persisted = it },
            )
            assertNull(persisted)
            assertFalse(res.confirmed)
            assertTrue(res.isSelf)
            assertEquals("exception:SecurityException", res.logReason)
        } finally {
            ioScope.cancel()
        }
    }

    @Test fun fallbackAppLabelNeverExposesRawPackageNames() {
        assertEquals("媒体中心", BydBridge.fallbackAppLabel("com.byd.mediacenter"))
        assertEquals("本地音乐", BydBridge.fallbackAppLabel("com.byd.localmusic"))
        assertEquals("本应用", BydBridge.fallbackAppLabel(selfPkg, selfPkg))
        assertEquals("未设置", BydBridge.fallbackAppLabel(""))
        val unknown = BydBridge.fallbackAppLabel("com.unknown.music.app")
        assertFalse(unknown.contains("com."))
    }
}
