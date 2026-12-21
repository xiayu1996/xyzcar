package com.ryan.xyzcar

import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.ui.AuthSessionController
import com.ryan.xyzcar.ui.NetworkMonitor
import com.ryan.xyzcar.ui.NotificationPermissionGate
import com.ryan.xyzcar.ui.QrLifecycleState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class AuthSessionControllerTest {

    private class FakeNetworkMonitor(var online: Boolean = true) : NetworkMonitor {
        var registerCount = 0
        var unregisterCount = 0
        private var listener: (() -> Unit)? = null

        override fun isOnline(): Boolean = online

        override fun register(onAvailable: () -> Unit): AutoCloseable {
            registerCount++
            listener = onAvailable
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
                pollQr = {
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
                pollQr = { XyzApi.QrState.WAITING },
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
                pollQr = { id ->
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
                pollQr = { pollStates.removeFirstOrNull() ?: XyzApi.QrState.CONFIRMED },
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
}
