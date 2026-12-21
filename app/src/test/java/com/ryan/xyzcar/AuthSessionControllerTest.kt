package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.ui.AuthSessionController
import com.ryan.xyzcar.ui.LoadHolder
import com.ryan.xyzcar.ui.LoginCompletionResult
import com.ryan.xyzcar.ui.NetworkMonitor
import com.ryan.xyzcar.ui.NotificationPermissionGate
import com.ryan.xyzcar.ui.PagedHolder
import com.ryan.xyzcar.ui.QrLifecycleState
import com.ryan.xyzcar.ui.evaluateLoginCompletion
import com.ryan.xyzcar.ui.qrErrorText
import com.ryan.xyzcar.ui.runLoginCompletion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AuthSessionControllerTest {

    private class FakeNetworkMonitor(
        var online: Boolean = true,
        private val emitOnRegister: Boolean = true,
    ) : NetworkMonitor {
        var registerCount = 0
        var unregisterCount = 0
        private var listener: (() -> Unit)? = null

        override fun isOnline(): Boolean = online

        override fun register(onAvailable: () -> Unit): AutoCloseable {
            registerCount++
            listener = onAvailable
            if (emitOnRegister && online) {
                onAvailable()
            }
            return AutoCloseable {
                unregisterCount++
                listener = null
            }
        }

        fun emitAvailable() {
            online = true
            listener?.invoke()
        }
    }

    private fun awaitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun offlineFailureStopsSpinnerAndAutoRecoversOnConnectivityReturn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = false)
            val createCalls = AtomicInteger()
            val expectedQr = XyzApi.LoginQr("qr-1", "https://h5.example/oauth?qrcode_id=qr-1")
            val pollGate = CompletableDeferred<Unit>()

            val controller = AuthSessionController(
                scope = scope,
                createQr = {
                    val call = createCalls.incrementAndGet()
                    if (call == 1) throw IOException("offline")
                    expectedQr
                },
                pollQr = { _, _ ->
                    pollGate.await()
                    XyzApi.QrState.WAITING
                },
                onConfirmed = {},
                networkMonitor = network,
                delayFn = { /* fast test */ },
                backoffScheduleMs = listOf(0L, 10L, 20L),
            )

            controller.start()
            awaitUntil { controller.state.value is QrLifecycleState.Failed }

            val failed = controller.state.value as QrLifecycleState.Failed
            assertTrue("Offline failure should indicate waitingForNetwork", failed.waitingForNetwork)
            assertEquals(1, createCalls.get())
            assertEquals(1, network.registerCount)
            assertEquals(0, network.unregisterCount)

            // Connectivity returns -> automatically fetches QR without manual tap
            network.emitAvailable()
            awaitUntil { controller.state.value is QrLifecycleState.Ready }

            val ready = controller.state.value as QrLifecycleState.Ready
            assertEquals(expectedQr, ready.qr)
            assertEquals(XyzApi.QrState.WAITING, ready.state)
            assertEquals(2, createCalls.get())

            controller.stop()
            assertEquals(1, network.unregisterCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun connectivityReturnAutoRetryIsBoundedToThreeAttempts() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = false)
            val createCalls = AtomicInteger()
            val seenRetryingAttempts = mutableListOf<Int>()

            lateinit var controller: AuthSessionController
            controller = AuthSessionController(
                scope = scope,
                createQr = {
                    createCalls.incrementAndGet()
                    throw IOException("still flaky")
                },
                pollQr = { _, _ -> XyzApi.QrState.WAITING },
                onConfirmed = {},
                networkMonitor = network,
                delayFn = {
                    (controller.state.value as? QrLifecycleState.Retrying)?.let {
                        seenRetryingAttempts += it.attempt
                    }
                },
                backoffScheduleMs = listOf(10L, 20L, 40L),
            )

            controller.start()
            awaitUntil { controller.state.value is QrLifecycleState.Failed }
            assertEquals(1, createCalls.get())

            // Connectivity event triggers at most 3 attempts (total 1 + 3 = 4)
            network.emitAvailable()
            awaitUntil { createCalls.get() == 4 && controller.state.value is QrLifecycleState.Failed }

            assertEquals(listOf(1, 2, 3), seenRetryingAttempts)
            assertEquals(4, createCalls.get())
            assertTrue(controller.state.value is QrLifecycleState.Failed)

            controller.stop()
            assertEquals(1, network.unregisterCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun manualRefreshRecoversImmediatelyFromFailedAndExpiredStates() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true)
            val createCalls = AtomicInteger()
            val pollCalls = AtomicInteger()
            val qr1 = XyzApi.LoginQr("qr-1", "https://h5.example/1")
            val qr2 = XyzApi.LoginQr("qr-2", "https://h5.example/2")
            val holdSecondPoll = CompletableDeferred<Unit>()

            val controller = AuthSessionController(
                scope = scope,
                createQr = {
                    when (createCalls.incrementAndGet()) {
                        1 -> throw IOException("initial fail")
                        2 -> qr1
                        else -> qr2
                    }
                },
                pollQr = { id, _ ->
                    pollCalls.incrementAndGet()
                    if (id == "qr-1") XyzApi.QrState.EXPIRED
                    else {
                        holdSecondPoll.await()
                        XyzApi.QrState.WAITING
                    }
                },
                onConfirmed = {},
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            awaitUntil { controller.state.value is QrLifecycleState.Failed }

            // Manual refresh from Failed -> gets qr1 -> expires
            controller.refresh()
            awaitUntil {
                val s = controller.state.value
                s is QrLifecycleState.Ready && s.qr == qr1 && s.state == XyzApi.QrState.EXPIRED
            }

            // Manual refresh from EXPIRED -> gets qr2
            controller.refresh()
            awaitUntil {
                val s = controller.state.value
                s is QrLifecycleState.Ready && s.qr == qr2 && s.state == XyzApi.QrState.WAITING
            }

            controller.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun confirmedLoginStopsPollingAndUnregistersNetworkCallback() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true)
            val confirmedCount = AtomicInteger()
            val pollStates = ArrayDeque(listOf(XyzApi.QrState.WAITING, XyzApi.QrState.SCANNED, XyzApi.QrState.CONFIRMED))
            val qr = XyzApi.LoginQr("qr-ok", "https://h5.example/ok")

            val controller = AuthSessionController(
                scope = scope,
                createQr = { qr },
                pollQr = { _, commit ->
                    val next = pollStates.removeFirstOrNull() ?: XyzApi.QrState.CONFIRMED
                    if (next == XyzApi.QrState.CONFIRMED) {
                        if (commit { true }) XyzApi.QrState.CONFIRMED else XyzApi.QrState.EXPIRED
                    } else {
                        next
                    }
                },
                onConfirmed = { confirmedCount.incrementAndGet() },
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            awaitUntil { confirmedCount.get() == 1 }

            assertEquals(1, network.registerCount)
            assertEquals(1, network.unregisterCount)
            assertTrue(pollStates.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun notificationPermissionGatePromptsAtMostOnceOnApi33Plus() {
        // Below API 33: never prompt
        assertFalse(NotificationPermissionGate.shouldRequest(sdkInt = 32, alreadyRequested = false, alreadyGranted = false))
        // API 33+ first playback, not granted: prompt once
        assertTrue(NotificationPermissionGate.shouldRequest(sdkInt = 33, alreadyRequested = false, alreadyGranted = false))
        assertTrue(NotificationPermissionGate.shouldRequest(sdkInt = 34, alreadyRequested = false, alreadyGranted = false))
        // Already requested (even if user declined): never prompt again
        assertFalse(NotificationPermissionGate.shouldRequest(sdkInt = 34, alreadyRequested = true, alreadyGranted = false))
        // Already granted: no need to prompt
        assertFalse(NotificationPermissionGate.shouldRequest(sdkInt = 34, alreadyRequested = false, alreadyGranted = true))
    }

    @Test
    fun stalePollConfirmationAfterRefreshOrStopCannotCommitTokens() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true)
            val qr1 = XyzApi.LoginQr("qr-1", "https://h5.example/1")
            val qr2 = XyzApi.LoginQr("qr-2", "https://h5.example/2")
            val createCount = AtomicInteger()
            val savedTokens = AtomicInteger()
            val confirmedCount = AtomicInteger()
            var capturedStaleCommit: (((() -> Boolean) -> Boolean))? = null
            val stalePollStarted = CompletableDeferred<Unit>()
            val holdQr2Poll = CompletableDeferred<Unit>()

            val controller = AuthSessionController(
                scope = scope,
                createQr = { if (createCount.incrementAndGet() == 1) qr1 else qr2 },
                pollQr = { id, commit ->
                    if (id == "qr-1") {
                        capturedStaleCommit = commit
                        stalePollStarted.complete(Unit)
                        CompletableDeferred<Unit>().await()
                        XyzApi.QrState.WAITING
                    } else {
                        holdQr2Poll.await()
                        XyzApi.QrState.WAITING
                    }
                },
                onConfirmed = { confirmedCount.incrementAndGet() },
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            stalePollStarted.await()

            // Refresh advances generation; stale QR #1's commit callback must be rejected atomically
            controller.refresh()
            awaitUntil {
                val s = controller.state.value
                s is QrLifecycleState.Ready && s.qr == qr2
            }

            val committedAfterRefresh = capturedStaleCommit!!.invoke {
                savedTokens.incrementAndGet()
                true
            }
            assertFalse("Stale QR poll must not commit after refresh()", committedAfterRefresh)
            assertEquals(0, savedTokens.get())
            assertEquals(0, confirmedCount.get())

            // Stop also invalidates generation
            controller.stop()
            val committedAfterStop = capturedStaleCommit!!.invoke {
                savedTokens.incrementAndGet()
                true
            }
            assertFalse("Stale QR poll must not commit after stop()", committedAfterStop)
            assertEquals(0, savedTokens.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun failAndRecoverRestoresRetryableStateAndRespectsBackgroundStop() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true)
            val createCount = AtomicInteger()
            val qr1 = XyzApi.LoginQr("qr-1", "https://h5.example/1")
            val qr2 = XyzApi.LoginQr("qr-2", "https://h5.example/2")
            val holdQr2 = CompletableDeferred<Unit>()
            lateinit var controller: AuthSessionController

            controller = AuthSessionController(
                scope = scope,
                createQr = { if (createCount.incrementAndGet() == 1) qr1 else qr2 },
                pollQr = { id, commit ->
                    if (id == "qr-1") {
                        if (commit { true }) XyzApi.QrState.CONFIRMED else XyzApi.QrState.EXPIRED
                    } else {
                        holdQr2.await()
                        XyzApi.QrState.WAITING
                    }
                },
                onConfirmed = {
                    // Simulate finishLogin() failing (e.g. 401/network) while LoginScreen is still started
                    controller.failAndRecover("登录校验失败，请重新扫码登录")
                },
                networkMonitor = network,
                delayFn = {},
                backoffScheduleMs = listOf(0L, 10L),
            )

            controller.start()
            awaitUntil { controller.state.value is QrLifecycleState.Failed }

            val failed = controller.state.value as QrLifecycleState.Failed
            assertEquals("登录校验失败，请重新扫码登录", failed.message)
            // Network callback was re-registered because UI is still started
            assertEquals(2, network.registerCount)
            assertEquals(1, network.unregisterCount)

            // Connectivity event recovers to Ready(qr2)
            network.emitAvailable()
            awaitUntil {
                val s = controller.state.value
                s is QrLifecycleState.Ready && s.qr == qr2
            }

            // If UI stops (backgrounded) before failAndRecover, it must NOT re-register network callback
            controller.stop()
            assertEquals(2, network.unregisterCount)
            controller.failAndRecover("后台失败")
            assertEquals(2, network.registerCount)
            assertTrue(controller.state.value is QrLifecycleState.Failed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun loadHolderAndPagedHolderRefreshSilentRouteAuthExpired() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            // LoadHolder
            val loadExpiredCount = AtomicInteger()
            var loadMode = "ok"
            val loadHolder = LoadHolder(
                scope = scope,
                onAuthExpired = { loadExpiredCount.incrementAndGet() },
                loader = {
                    when (loadMode) {
                        "ok" -> "cached-value"
                        "io" -> throw IOException("offline")
                        else -> throw AuthExpiredException()
                    }
                },
            )
            loadHolder.load()
            awaitUntil { loadHolder.data == "cached-value" && !loadHolder.loading }

            loadMode = "io"
            loadHolder.refreshSilent()
            assertEquals(0, loadExpiredCount.get())
            assertEquals("cached-value", loadHolder.data)

            loadMode = "expired"
            loadHolder.refreshSilent()
            awaitUntil { loadExpiredCount.get() == 1 }
            assertEquals("cached-value", loadHolder.data)

            // PagedHolder
            val pagedExpiredCount = AtomicInteger()
            var pagedMode = "ok"
            val pagedHolder = PagedHolder(
                scope = scope,
                onAuthExpired = { pagedExpiredCount.incrementAndGet() },
                dedupeKey = { it },
                loader = {
                    when (pagedMode) {
                        "ok" -> Page(listOf("item-1"), null)
                        "io" -> throw IOException("offline")
                        else -> throw AuthExpiredException()
                    }
                },
            )
            pagedHolder.refresh()
            awaitUntil { pagedHolder.loadedOnce && !pagedHolder.loading }

            pagedMode = "io"
            pagedHolder.refreshSilent()
            assertEquals(0, pagedExpiredCount.get())
            assertEquals(listOf("item-1"), pagedHolder.items.toList())

            pagedMode = "expired"
            pagedHolder.refreshSilent()
            awaitUntil { pagedExpiredCount.get() == 1 }
            assertEquals(listOf("item-1"), pagedHolder.items.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationBetweenSaveLoginAndPollReturnStillDeliversOnConfirmed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true)
            val qr = XyzApi.LoginQr("qr-race", "https://h5.example/race")
            val createCount = AtomicInteger()
            val savedTokens = AtomicInteger()
            val confirmedCount = AtomicInteger()
            val committedOnIo = CompletableDeferred<Unit>()
            val pollCancelled = CompletableDeferred<Unit>()

            val controller = AuthSessionController(
                scope = scope,
                createQr = {
                    createCount.incrementAndGet()
                    qr
                },
                pollQr = { _, commit ->
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        val ok = commit {
                            savedTokens.incrementAndGet()
                            true
                        }
                        assertTrue("Expected commit to succeed", ok)
                        committedOnIo.complete(Unit)
                        // Simulate suspension window between saveLogin() on IO and returning CONFIRMED to Main
                        try {
                            CompletableDeferred<Unit>().await()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            pollCancelled.complete(Unit)
                            throw e
                        }
                        XyzApi.QrState.CONFIRMED
                    }
                },
                onConfirmed = { confirmedCount.incrementAndGet() },
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            committedOnIo.await()

            // Concurrent ON_STOP (stop()) and refresh() arrive before pollQr() returns
            controller.stop()
            pollCancelled.await()
            controller.refresh()

            awaitUntil { confirmedCount.get() == 1 }
            assertEquals(1, savedTokens.get())
            assertEquals(1, confirmedCount.get())
            assertEquals("refresh() during confirming must not fetch a new QR", 1, createCount.get())
            assertEquals(1, network.unregisterCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finishLoginNetworkFailureRetriesCompletionWithoutRescanning() = runBlocking {
        // Pure decision checks
        assertEquals(LoginCompletionResult.Success, evaluateLoginCompletion(null, isLoggedIn = true))
        val networkRetry = evaluateLoginCompletion(IOException("offline"), isLoggedIn = true)
        assertTrue(networkRetry is LoginCompletionResult.RetryCompletion)
        assertEquals("网络不可用，请检查车机网络", (networkRetry as LoginCompletionResult.RetryCompletion).message)
        val expiredRestart = evaluateLoginCompletion(AuthExpiredException(), isLoggedIn = false)
        assertTrue(expiredRestart is LoginCompletionResult.RestartQr)
        val missingTokensRestart = evaluateLoginCompletion(null, isLoggedIn = false)
        assertTrue(missingTokensRestart is LoginCompletionResult.RestartQr)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true)
            val createCount = AtomicInteger()
            val confirmAttempts = AtomicInteger()
            val qr = XyzApi.LoginQr("qr-1", "https://h5.example/1")
            lateinit var controller: AuthSessionController

            controller = AuthSessionController(
                scope = scope,
                createQr = {
                    createCount.incrementAndGet()
                    qr
                },
                pollQr = { _, commit ->
                    if (commit { true }) XyzApi.QrState.CONFIRMED else XyzApi.QrState.EXPIRED
                },
                onConfirmed = {
                    when (confirmAttempts.incrementAndGet()) {
                        1 -> controller.failAndRecover("网络不可用，请检查车机网络", retryCompletion = true)
                        2 -> controller.failAndRecover("网络不可用，请检查车机网络", retryCompletion = true)
                        else -> controller.reset()
                    }
                },
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            awaitUntil { controller.state.value is QrLifecycleState.Failed && confirmAttempts.get() == 1 }
            assertEquals(1, createCount.get())

            // Manual refresh retries finishLogin() directly instead of creating a new QR
            controller.refresh()
            awaitUntil { controller.state.value is QrLifecycleState.Failed && confirmAttempts.get() == 2 }
            assertEquals("Retry completion must not create a new QR", 1, createCount.get())

            // Connectivity return also retries finishLogin() directly and succeeds on attempt 3
            network.emitAvailable()
            awaitUntil { confirmAttempts.get() == 3 }
            assertEquals("Network recovery retry must not create a new QR", 1, createCount.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun qrErrorTextNeverForwardsRawExceptionMessage() {
        val raw = IllegalStateException("Unexpected JSON token at offset 0: <html>SECRET_SNIPPET</html>")
        val text = qrErrorText(raw)
        assertEquals("获取登录二维码失败，请稍后重试", text)
        assertFalse(text.contains("SECRET_SNIPPET"))
        assertFalse(text.contains("JSON"))
    }

    @Test
    fun persistentHttp500WhileOnlineDoesNotLoopAndAutoCompletionRetriesAreCappedWithBackoff() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true, emitOnRegister = true)
            val createCount = AtomicInteger()
            val confirmAttempts = AtomicInteger()
            val recordedDelays = mutableListOf<Long>()
            val qr = XyzApi.LoginQr("qr-500", "https://h5.example/500")
            lateinit var controller: AuthSessionController

            controller = AuthSessionController(
                scope = scope,
                createQr = {
                    createCount.incrementAndGet()
                    qr
                },
                pollQr = { _, commit ->
                    if (commit { true }) XyzApi.QrState.CONFIRMED else XyzApi.QrState.EXPIRED
                },
                onConfirmed = {
                    confirmAttempts.incrementAndGet()
                    controller.failAndRecover("服务器异常，请稍后重试", retryCompletion = true)
                },
                networkMonitor = network,
                delayFn = { ms -> recordedDelays += ms },
                backoffScheduleMs = listOf(10L, 20L, 40L),
            )

            controller.start()
            awaitUntil { controller.state.value is QrLifecycleState.Failed && confirmAttempts.get() == 1 }
            recordedDelays.clear()

            // Immediate onAvailable() callback fired on register() while online must NOT trigger a retry loop
            Thread.sleep(50)
            assertEquals("Immediate onAvailable() while online must be ignored", 1, confirmAttempts.get())
            assertTrue("No backoff delay should be scheduled on immediate online register", recordedDelays.isEmpty())
            assertTrue(controller.state.value is QrLifecycleState.Failed)
            assertEquals(1, createCount.get())

            // Subsequent connectivity transitions auto-retry with backoff and stop after the 3-attempt cap
            repeat(5) {
                network.emitAvailable()
                awaitUntil { controller.state.value is QrLifecycleState.Failed }
            }
            assertEquals("Auto completion retries must be capped at 3 (1 initial + 3 auto)", 4, confirmAttempts.get())
            assertEquals(listOf(10L, 20L, 40L), recordedDelays)
            assertEquals(1, createCount.get())

            // Manual refresh resets the auto-retry cap and retries immediately
            controller.refresh()
            awaitUntil { controller.state.value is QrLifecycleState.Failed && confirmAttempts.get() == 5 }
            assertEquals(1, createCount.get())

            controller.reset()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resetInvalidatesAlreadyQueuedOnConfirmedCoroutine() = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        try {
            val network = FakeNetworkMonitor(online = true, emitOnRegister = true)
            val qr = XyzApi.LoginQr("qr-cancel-add", "https://h5.example/cancel")
            val confirmedCount = AtomicInteger()
            val pollEnteredIo = CountDownLatch(1)
            val allowCommit = CountDownLatch(1)
            val commitDone = CountDownLatch(1)

            val controller = AuthSessionController(
                scope = scope,
                createQr = { qr },
                pollQr = { _, commit ->
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        pollEnteredIo.countDown()
                        assertTrue(allowCommit.await(2, TimeUnit.SECONDS))
                        val committed = commit { true }
                        assertTrue("Expected commit to succeed before reset()", committed)
                        commitDone.countDown()
                        XyzApi.QrState.CONFIRMED
                    }
                },
                onConfirmed = { confirmedCount.incrementAndGet() },
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            assertTrue(pollEnteredIo.await(2, TimeUnit.SECONDS))

            // Block the single-threaded main dispatcher so scope.launch { onConfirmed() } stays queued
            val mainBlocked = CountDownLatch(1)
            val releaseMain = CountDownLatch(1)
            mainExecutor.execute {
                mainBlocked.countDown()
                releaseMain.await(2, TimeUnit.SECONDS)
            }
            assertTrue(mainBlocked.await(2, TimeUnit.SECONDS))

            // Let IO thread commit tokens and queue onConfirmed() on the blocked main dispatcher
            allowCommit.countDown()
            assertTrue(commitDone.await(2, TimeUnit.SECONDS))

            // User cancels "add account" -> reset() increments resetEpoch before queued callback executes
            controller.reset()

            // Unblock main dispatcher and drain all queued tasks
            releaseMain.countDown()
            val drained = CountDownLatch(1)
            mainExecutor.execute { drained.countDown() }
            assertTrue(drained.await(2, TimeUnit.SECONDS))

            assertEquals("reset() must invalidate already-queued onConfirmed() coroutine", 0, confirmedCount.get())
        } finally {
            scope.cancel()
            mainDispatcher.close()
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun cancelAddAccountDuringInFlightProfileDoesNotPollutePendingCompletionOrNextLogin() = runBlocking {
        val profileStarted = CountDownLatch(1)
        val releaseProfile = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/profile/get" -> {
                    profileStarted.countDown()
                    releaseProfile.await(5, TimeUnit.SECONDS)
                    MockResponse().setBody("""{"data":{"uid":"u2","nickname":"新账号"}}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val memKv = object : KeyValue {
                private val map = HashMap<String, String>()
                override fun get(key: String): String? = synchronized(map) { map[key] }
                override fun put(vararg pairs: Pair<String, String?>) = synchronized(map) {
                    pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                }
            }
            val accounts = AccountStore(memKv).apply { save("acc1-tok", "acc1-ref") }
            val local = object : RepoLocalStore {
                override val pendingProgress: List<PendingProgress> = emptyList()
                override var recentSearches: List<String> = emptyList()
                override var autoRejected: List<String> = emptyList()
                override var autoFresh: Boolean = false
                override var queue: List<Episode> = emptyList()
                override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) = Unit
                override fun dropAccount(id: String) = Unit
                override fun putCache(key: String, value: String) = Unit
                override fun getCache(key: String): Pair<String, Long>? = null
            }
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            // Simulate entering "add account" flow (active account switched to null)
            repo.switchAccount(null)

            val network = FakeNetworkMonitor(online = true, emitOnRegister = true)
            val createCount = AtomicInteger()
            val errorCount = AtomicInteger()
            val successCount = AtomicInteger()
            val qr1 = XyzApi.LoginQr("qr-add-1", "https://h5.example/add-1")
            val qr2 = XyzApi.LoginQr("qr-add-2", "https://h5.example/add-2")
            val holdQr2 = CompletableDeferred<Unit>()
            val completionJob = AtomicReference<Job?>(null)
            lateinit var controller: AuthSessionController

            controller = AuthSessionController(
                scope = scope,
                createQr = {
                    if (createCount.incrementAndGet() == 1) qr1 else qr2
                },
                pollQr = { id, commit ->
                    if (id == qr1.id) {
                        val committed = commit { accounts.saveLogin("acc2-tok", "acc2-ref") }
                        if (committed) XyzApi.QrState.CONFIRMED else XyzApi.QrState.EXPIRED
                    } else {
                        holdQr2.await()
                        XyzApi.QrState.WAITING
                    }
                },
                onConfirmed = {
                    val epoch = controller.currentResetEpoch()
                    val nextJob = scope.launch {
                        runLoginCompletion(
                            authController = controller,
                            expectedResetEpoch = epoch,
                            finishLogin = { repo.finishLogin() },
                            isLoggedIn = { repo.isLoggedIn },
                            onError = { errorCount.incrementAndGet() },
                            onSuccess = { successCount.incrementAndGet() },
                        )
                    }
                    completionJob.getAndSet(nextJob)?.cancel()
                },
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            assertTrue("Expected /v1/profile/get to start", profileStarted.await(2, TimeUnit.SECONDS))

            // User cancels "add account" while /v1/profile/get is in flight
            val job = completionJob.get()!!
            job.cancel()
            controller.reset()
            job.join()

            assertTrue("finishLogin() must propagate CancellationException", job.isCancelled)
            assertEquals("Cancelled finishLogin() must not report error", 0, errorCount.get())
            assertEquals("Cancelled finishLogin() must not complete login", 0, successCount.get())

            // Re-entering LoginScreen must create a fresh QR (pendingCompletion must NOT be set)
            controller.start()
            awaitUntil {
                val s = controller.state.value
                s is QrLifecycleState.Ready && s.qr == qr2 && s.state == XyzApi.QrState.WAITING
            }
            assertEquals("Next LoginScreen entry must create a fresh QR", 2, createCount.get())
            controller.reset()
        } finally {
            releaseProfile.countDown()
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun staleCompletionFailureAfterResetDoesNotSetPendingCompletion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val network = FakeNetworkMonitor(online = true, emitOnRegister = true)
            val createCount = AtomicInteger()
            val qr1 = XyzApi.LoginQr("qr-stale-1", "https://h5.example/stale-1")
            val qr2 = XyzApi.LoginQr("qr-stale-2", "https://h5.example/stale-2")
            val holdQr2 = CompletableDeferred<Unit>()
            val finishStarted = CompletableDeferred<Unit>()
            val releaseFinish = CompletableDeferred<Unit>()
            lateinit var controller: AuthSessionController

            controller = AuthSessionController(
                scope = scope,
                createQr = { if (createCount.incrementAndGet() == 1) qr1 else qr2 },
                pollQr = { id, commit ->
                    if (id == qr1.id) {
                        if (commit { true }) XyzApi.QrState.CONFIRMED else XyzApi.QrState.EXPIRED
                    } else {
                        holdQr2.await()
                        XyzApi.QrState.WAITING
                    }
                },
                onConfirmed = {},
                networkMonitor = network,
                delayFn = {},
            )

            controller.start()
            awaitUntil { createCount.get() == 1 }
            val staleEpoch = controller.currentResetEpoch()

            // Simulate a completion coroutine that returns an IOException after reset() already incremented resetEpoch
            val completionJob = scope.launch {
                runLoginCompletion(
                    authController = controller,
                    expectedResetEpoch = staleEpoch,
                    finishLogin = {
                        finishStarted.complete(Unit)
                        releaseFinish.await()
                        IOException("late network error")
                    },
                    isLoggedIn = { true },
                    onSuccess = {},
                )
            }
            finishStarted.await()
            controller.reset()
            releaseFinish.complete(Unit)
            completionJob.join()

            // Direct failAndRecover with stale epoch must also be rejected
            assertFalse(controller.failAndRecover("stale", retryCompletion = true, expectedResetEpoch = staleEpoch))

            // Next LoginScreen entry must create qr2 instead of skipping QR creation
            controller.start()
            awaitUntil {
                val s = controller.state.value
                s is QrLifecycleState.Ready && s.qr == qr2 && s.state == XyzApi.QrState.WAITING
            }
            assertEquals(2, createCount.get())
            controller.reset()
        } finally {
            scope.cancel()
        }
    }
}
