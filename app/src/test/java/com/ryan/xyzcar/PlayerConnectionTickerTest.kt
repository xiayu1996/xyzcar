package com.ryan.xyzcar

import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.player.ProgressTicker
import com.ryan.xyzcar.player.resolvePlaybackSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PlayerConnectionTickerTest {

    private fun ep(id: String, durationSec: Int = 1800) = Episode(
        eid = id,
        pid = "p-$id",
        title = "Episode $id",
        podcastTitle = "Podcast $id",
        durationSec = durationSec,
    )

    @Test
    fun foregroundPlayTicksAndPauseStopsWithZeroIdleTicks() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            var playing = false
            val ticks = AtomicInteger(0)
            val gate = Channel<Unit>(Channel.RENDEZVOUS)
            val ticker = ProgressTicker(
                scope = scope,
                intervalMs = 500L,
                isPlaying = { playing },
                onTick = { ticks.incrementAndGet() },
                waitNextTick = { gate.receive() },
            )

            // Starts in foreground (default true), but not playing -> does not run
            ticker.sync()
            assertFalse(ticker.isRunning)
            assertEquals(0, ticks.get())

            // Start playing in foreground -> starts ticking
            playing = true
            ticker.sync()
            assertTrue(ticker.isRunning)

            gate.send(Unit)
            gate.send(Unit)
            // Yield so the second tick executes before pausing
            delay(10)
            assertEquals(2, ticks.get())

            // Pause -> cancels ticker immediately
            playing = false
            ticker.sync()
            assertFalse(ticker.isRunning)
            assertEquals(2, ticks.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backgroundCancelsTickerAndForegroundRefreshesAndResumes() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            var playing = true
            val ticks = AtomicInteger(0)
            val gate = Channel<Unit>(Channel.RENDEZVOUS)
            val ticker = ProgressTicker(
                scope = scope,
                intervalMs = 500L,
                isPlaying = { playing },
                onTick = { ticks.incrementAndGet() },
                waitNextTick = { gate.receive() },
            )

            ticker.sync()
            assertTrue(ticker.isRunning)
            gate.send(Unit)
            delay(10)
            assertEquals(1, ticks.get())

            // Moving to background cancels the ticker even while playing
            ticker.onBackground()
            assertFalse(ticker.isRunning)
            assertEquals(1, ticks.get())

            // Syncing while in background does not restart ticker
            ticker.sync()
            assertFalse(ticker.isRunning)
            assertEquals(1, ticks.get())

            // Returning to foreground refreshes immediately and restarts ticker
            ticker.onForeground()
            assertEquals(2, ticks.get())
            assertTrue(ticker.isRunning)

            gate.send(Unit)
            delay(10)
            assertEquals(3, ticks.get())

            // Returning to foreground while paused refreshes immediately without starting ticker
            playing = false
            ticker.onBackground()
            assertFalse(ticker.isRunning)
            ticker.onForeground()
            assertEquals(4, ticks.get())
            assertFalse(ticker.isRunning)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun duplicateSyncCallsDoNotStartSecondLoop() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val ticks = AtomicInteger(0)
            val waitsStarted = AtomicInteger(0)
            val gate = Channel<Unit>(Channel.RENDEZVOUS)
            val ticker = ProgressTicker(
                scope = scope,
                intervalMs = 500L,
                isPlaying = { true },
                onTick = { ticks.incrementAndGet() },
                waitNextTick = {
                    waitsStarted.incrementAndGet()
                    gate.receive()
                },
            )

            ticker.sync()
            ticker.sync()
            ticker.sync()
            delay(10)
            assertTrue(ticker.isRunning)
            assertEquals(1, waitsStarted.get())

            // One gate release produces exactly one tick (only one active loop)
            gate.send(Unit)
            delay(10)
            assertEquals(1, ticks.get())
            assertEquals(2, waitsStarted.get())

            // Calling onForeground while already active refreshes once and keeps single loop
            ticker.onForeground()
            delay(10)
            assertEquals(2, ticks.get())
            assertEquals(2, waitsStarted.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun controllerConnectingAfterBackgroundDoesNotStartTicker() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            var connected = false
            var controllerPlaying = true
            val ticks = AtomicInteger(0)
            val ticker = ProgressTicker(
                scope = scope,
                intervalMs = 500L,
                isPlaying = { connected && controllerPlaying },
                onTick = { ticks.incrementAndGet() },
            )

            // User backgrounds app before MediaController finishes connecting
            ticker.onBackground()

            // MediaController connects while playing
            connected = true
            ticker.sync()
            assertFalse(ticker.isRunning)
            assertEquals(0, ticks.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun realDelayProducesZeroTicksWhenIdleOrBackgrounded() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var playing = false
            val ticks = AtomicInteger(0)
            val ticker = ProgressTicker(
                scope = scope,
                intervalMs = 20L,
                isPlaying = { playing },
                onTick = { ticks.incrementAndGet() },
            )

            // Idle in foreground: zero ticks over multiple intervals
            ticker.sync()
            delay(100)
            assertFalse(ticker.isRunning)
            assertEquals(0, ticks.get())

            // Playing in foreground: ticks occur
            playing = true
            ticker.sync()
            delay(90)
            val afterForegroundPlay = ticks.get()
            assertTrue("Expected foreground playback ticks, got $afterForegroundPlay", afterForegroundPlay >= 2)

            // Backgrounded while still playing: zero additional ticks
            ticker.onBackground()
            val snapshotAfterBg = ticks.get()
            delay(100)
            assertFalse(ticker.isRunning)
            assertEquals(snapshotAfterBg, ticks.get())

            // Resume in foreground, then pause: zero additional ticks after pause
            ticker.onForeground()
            delay(50)
            playing = false
            ticker.sync()
            val snapshotAfterPause = ticks.get()
            delay(100)
            assertFalse(ticker.isRunning)
            assertEquals(snapshotAfterPause, ticks.get())

            // Stop (release) cancels active ticker
            playing = true
            ticker.sync()
            assertTrue(ticker.isRunning)
            ticker.stop()
            val snapshotAfterStop = ticks.get()
            delay(80)
            assertFalse(ticker.isRunning)
            assertEquals(snapshotAfterStop, ticks.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resolvePlaybackSnapshotReadsLastPlayedAtMostOnce() {
        val savedEp = ep("e1")
        val saved = LastPlayed(episode = savedEp, positionMs = 45_000L)

        // Case 1: mediaItemCount == 0 and no mediaEpisode / activeSession -> reads lastPlayed once for both episode and position
        var reads = 0
        val fallback = resolvePlaybackSnapshot(
            mediaEpisode = null,
            activeSessionEpisode = null,
            mediaItemCount = 0,
            currentPositionMs = 0L,
            readLastPlayed = { reads++; saved },
        )
        assertEquals(savedEp, fallback.episode)
        assertEquals(45_000L, fallback.positionMs)
        assertEquals(1, reads)

        // Case 2: activeSession matches lastPlayed when mediaItemCount == 0 -> reads lastPlayed once for position
        reads = 0
        val sessionMatched = resolvePlaybackSnapshot(
            mediaEpisode = null,
            activeSessionEpisode = savedEp,
            mediaItemCount = 0,
            currentPositionMs = 0L,
            readLastPlayed = { reads++; saved },
        )
        assertEquals(savedEp, sessionMatched.episode)
        assertEquals(45_000L, sessionMatched.positionMs)
        assertEquals(1, reads)

        // Case 3: activeSession does not match lastPlayed when mediaItemCount == 0 -> reads lastPlayed once, position 0
        val otherEp = ep("e2")
        reads = 0
        val sessionMismatched = resolvePlaybackSnapshot(
            mediaEpisode = null,
            activeSessionEpisode = otherEp,
            mediaItemCount = 0,
            currentPositionMs = 0L,
            readLastPlayed = { reads++; saved },
        )
        assertEquals(otherEp, sessionMismatched.episode)
        assertEquals(0L, sessionMismatched.positionMs)
        assertEquals(1, reads)

        // Case 4: lastPlayed is null when mediaItemCount == 0 -> reads lastPlayed once, returns null / 0
        reads = 0
        val empty = resolvePlaybackSnapshot(
            mediaEpisode = null,
            activeSessionEpisode = null,
            mediaItemCount = 0,
            currentPositionMs = 0L,
            readLastPlayed = { reads++; null },
        )
        assertNull(empty.episode)
        assertEquals(0L, empty.positionMs)
        assertEquals(1, reads)

        // Case 5: normal playback with mediaItemCount > 0 and mediaEpisode -> zero lastPlayed reads
        reads = 0
        val playing = resolvePlaybackSnapshot(
            mediaEpisode = otherEp,
            activeSessionEpisode = null,
            mediaItemCount = 1,
            currentPositionMs = 12_345L,
            readLastPlayed = { reads++; saved },
        )
        assertEquals(otherEp, playing.episode)
        assertEquals(12_345L, playing.positionMs)
        assertEquals(0, reads)
    }
}
