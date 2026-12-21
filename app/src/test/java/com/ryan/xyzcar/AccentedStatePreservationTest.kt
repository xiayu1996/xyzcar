package com.ryan.xyzcar

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot as PaparazziSnapshot
import app.cash.paparazzi.SnapshotHandler
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.ui.theme.Accented
import com.ryan.xyzcar.ui.theme.ThemeMode
import com.ryan.xyzcar.ui.theme.XyzCarTheme
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

/**
 * Verifies that Accented keeps a stable composition tree across light/dark theme switches
 * (including intermediate 450ms animation frames) and ThemeColor changes so remembered
 * state and LazyListState instances are never destroyed.
 */
class AccentedStatePreservationTest {
    private val noopHandler = object : SnapshotHandler {
        override fun close() = Unit
        override fun newFrameHandler(snapshot: PaparazziSnapshot, frameCount: Int, fps: Int): SnapshotHandler.FrameHandler {
            val type = SnapshotHandler.FrameHandler::class.java
            return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, _ -> null } as SnapshotHandler.FrameHandler
        }
    }

    // Initializes LayoutLib native bridges (e.g. android.os.Trace) without touching AndroidUiDispatcher/Choreographer.
    @get:Rule val paparazzi = Paparazzi(snapshotHandler = noopHandler)

    @Test
    fun accentedPreservesCompositionStateAcrossThemeAndColorSwitches() = runBlocking {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + clock)
        val recomposerJob = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }
        val applier = object : AbstractApplier<Unit>(Unit) {
            override fun insertTopDown(index: Int, instance: Unit) = Unit
            override fun insertBottomUp(index: Int, instance: Unit) = Unit
            override fun remove(index: Int, count: Int) = Unit
            override fun move(from: Int, to: Int, count: Int) = Unit
            override fun onClear() = Unit
        }
        val composition = Composition(applier, recomposer)

        var mode by mutableStateOf(ThemeMode.Light)
        var accentColor by mutableStateOf<ThemeColor?>(null)
        var disposedCount = 0
        var latestToken: Any? = null
        var latestListState: LazyListState? = null
        var latestPrimary: Color = Color.Unspecified
        var frameNanos = 0L

        suspend fun pumpFrames(count: Int, stepMs: Long = 50L) {
            repeat(count) {
                Snapshot.sendApplyNotifications()
                yield()
                frameNanos += stepMs * 1_000_000L
                clock.sendFrame(frameNanos)
                yield()
            }
        }

        try {
            composition.setContent {
                XyzCarTheme(mode = mode) {
                    Accented(color = accentColor) {
                        val token = remember { Any() }
                        val listState = rememberLazyListState()
                        latestToken = token
                        latestListState = listState
                        latestPrimary = MaterialTheme.colorScheme.primary
                        DisposableEffect(Unit) {
                            onDispose { disposedCount++ }
                        }
                    }
                }
            }
            pumpFrames(2)

            val initialToken = latestToken!!
            val initialListState = latestListState!!
            val lightPrimary = latestPrimary

            // Light -> Dark with null ThemeColor, stepping across the 450ms animation
            mode = ThemeMode.Dark
            pumpFrames(12)
            assertSame("Token must survive Light -> Dark transition", initialToken, latestToken)
            assertSame("LazyListState must survive Light -> Dark transition", initialListState, latestListState)
            assertEquals("Subtree must not be disposed during Light -> Dark transition", 0, disposedCount)
            val darkPrimary = latestPrimary
            assertNotEquals("Primary color must update from Light to Dark", lightPrimary, darkPrimary)

            // Dark -> Light with null ThemeColor
            mode = ThemeMode.Light
            pumpFrames(12)
            assertSame("Token must survive Dark -> Light transition", initialToken, latestToken)
            assertSame("LazyListState must survive Dark -> Light transition", initialListState, latestListState)
            assertEquals("Subtree must not be disposed during Dark -> Light transition", 0, disposedCount)
            assertEquals("Primary color must return to Light accent", lightPrimary, latestPrimary)

            // Switch from null to custom ThemeColor and back to null
            accentColor = ThemeColor(original = "#1A1A1A", light = "#ACACAC", dark = "#1A1A1A")
            pumpFrames(2)
            assertSame("Token must survive null -> custom ThemeColor", initialToken, latestToken)
            assertSame("LazyListState must survive null -> custom ThemeColor", initialListState, latestListState)
            assertEquals(Color(0xFF1A1A1A), latestPrimary)

            accentColor = null
            pumpFrames(2)
            assertSame("Token must survive custom -> null ThemeColor", initialToken, latestToken)
            assertSame("LazyListState must survive custom -> null ThemeColor", initialListState, latestListState)
            assertEquals("Subtree must never be disposed across any Accented switch", 0, disposedCount)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.join()
        }
    }
}
