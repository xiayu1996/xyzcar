package com.ryan.xyzcar

import androidx.media3.common.PlaybackException
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.player.PlaybackCoordinator
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.player.SyncNotice
import com.ryan.xyzcar.player.WriteAuthority
import com.ryan.xyzcar.player.formatPlaybackError
import com.ryan.xyzcar.player.formatPlaybackErrorCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlaybackErrorAndSwapTest {

    private fun ep(id: String, audio: String = "https://cdn.example/$id.m4a", durationSec: Int = 3600) =
        Episode(eid = id, pid = "p-$id", title = "单集-$id", podcastTitle = "节目-$id", durationSec = durationSec, audioUrl = audio)

    private class FakeEngine : PlaybackCoordinator.Engine {
        override var isPlaying: Boolean = false
        override var playWhenReady: Boolean = false
        override var isIdle: Boolean = true
        override var isEnded: Boolean = false
        override var hasError: Boolean = false
        override var mediaItemCount: Int = 0
        override var currentEid: String? = null
        override var currentPositionMs: Long = 0L
        override var currentSpeed: Float = 1f

        var playCurrentCalls = 0
        val playedLog = mutableListOf<Pair<String, Long>>()

        override fun loadSilent(ep: Episode, positionMs: Long) {
            currentEid = ep.eid
            currentPositionMs = positionMs
            mediaItemCount = 1
            isIdle = true
            isPlaying = false
            playWhenReady = false
            hasError = false
        }

        override fun seekSilent(positionMs: Long) {
            currentPositionMs = positionMs
        }

        override fun playEpisode(ep: Episode, positionMs: Long) {
            currentEid = ep.eid
            currentPositionMs = positionMs
            mediaItemCount = 1
            isIdle = false
            isEnded = false
            hasError = false
            playWhenReady = true
            isPlaying = true
            playedLog += ep.eid to positionMs
        }

        override fun playCurrent(resetToZero: Boolean) {
            playCurrentCalls++
            if (resetToZero) currentPositionMs = 0L
            hasError = false
            isIdle = false
            isEnded = false
            playWhenReady = true
            isPlaying = true
        }

        override fun pauseInternal() {
            isPlaying = false
            playWhenReady = false
        }

        override fun clearInternal() {
            currentEid = null
            currentPositionMs = 0L
            mediaItemCount = 0
            isPlaying = false
            playWhenReady = false
            isIdle = true
            hasError = false
        }
    }

    private class FakeStore : PlaybackCoordinator.Store {
        override var isLoggedIn: Boolean = true
        override var isDemo: Boolean = false
        override var activeAccountId: String? = "accA"
        override var lastPlayed: LastPlayed? = null
        override val pendingProgress: List<PendingProgress> = emptyList()
        override var speed: Float = 1f

        var snapshotImpl: suspend (String?, String?) -> Repository.RemoteSyncSnapshot = { eid, _ ->
            Repository.RemoteSyncSnapshot(null, setOfNotNull(eid), emptyMap())
        }

        override suspend fun ensurePlayable(ep: Episode, fast: Boolean): Episode = ep
        override suspend fun episodeRemoteProgressFast(ep: Episode, account: String?): Pair<Int, Long>? = null
        override suspend fun remoteSyncSnapshot(currentEid: String?, account: String?): Repository.RemoteSyncSnapshot =
            snapshotImpl(currentEid, account)
        override suspend fun reconcileAndFlushPending(
            account: String?,
            knownRemoteMap: Map<String, Pair<Int, String>>?,
            knownQueriedEids: Set<String>?,
            onConflicts: (Set<String>) -> Unit,
        ): Repository.FlushOutcome = Repository.FlushOutcome()
        override fun stagePendingProgress(
            ep: Episode,
            progressSec: Int,
            account: String?,
            baseRemotePlayedAtMs: Long,
            baseRemoteProgressSec: Int,
            baseConfirmedEmpty: Boolean,
        ): PendingProgress? = null
        override suspend fun uploadVerifiedProgress(item: PendingProgress, account: String?, guard: () -> Boolean): Boolean = true
        override suspend fun markPlayed(ep: Episode, account: String?, guard: () -> Boolean) = Unit
        override fun recordLocalProgress(eid: String, progressSec: Int, durationSec: Int, finished: Boolean) = Unit
        override fun resetHistoryMark(account: String?) = Unit
        override fun invalidateProgressCaches() = Unit
    }

    private fun newCoordinator(
        store: FakeStore,
        nowMs: () -> Long = { 10_000L },
    ): Pair<PlaybackCoordinator, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val coord = PlaybackCoordinator(
            store = store,
            ioScope = scope,
            mainScope = scope,
            clockElapsedMs = nowMs,
            retryDelaysMs = longArrayOf(60_000L),
        )
        return coord to scope
    }

    @Test
    fun formatPlaybackError_mapsCodesToConciseSingleLineMessages() {
        assertNull(formatPlaybackError(null))
        assertEquals("网络异常，播放已中断", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals("网络异常，播放已中断", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals("网络异常，播放已中断", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_TIMEOUT))
        assertEquals("音频加载失败，请重试", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertEquals("音频加载失败，请重试", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertEquals("音频解码失败", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertEquals("音频输出异常", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED))
        assertEquals("播放出错，请重试", formatPlaybackErrorCode(PlaybackException.ERROR_CODE_UNSPECIFIED))

        val samples = listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        ).map { formatPlaybackErrorCode(it) }
        samples.forEach { msg ->
            assertFalse("Message should be single-line: $msg", msg.contains("\n"))
            assertFalse("Message should not expose URL: $msg", msg.contains("http"))
            assertTrue("Message should be concise: $msg", msg.length <= 16)
        }
    }

    @Test
    fun playerUi_defaultsToNullErrorMessage() {
        val ui = PlayerUi(episode = ep("e1"))
        assertNull(ui.errorMessage)
        val withErr = ui.copy(errorMessage = "网络异常，播放已中断")
        assertEquals("网络异常，播放已中断", withErr.errorMessage)
    }

    @Test
    fun retryPlaybackNotice_fastPath_recoversViaPlayCurrent() = runBlocking {
        val store = FakeStore()
        val engine = FakeEngine()
        val episode = ep("e1")
        store.lastPlayed = LastPlayed(episode, 120_000L, 1f)
        val (coord, scope) = newCoordinator(store)
        try {
            coord.onForeground()
            coord.attachEngine(engine)
            delay(50)
            // Simulate ExoPlayer hitting a network PlaybackException mid-playback
            engine.isPlaying = false
            engine.playWhenReady = true
            engine.isIdle = true
            engine.hasError = true

            coord.postPlaybackError("网络异常，播放已中断")
            val notice = coord.notice.value
            assertNotNull(notice)
            assertEquals("网络异常，播放已中断", notice!!.message)
            assertEquals("重试", notice.actionLabel)
            assertEquals(SyncNotice.Action.RetryPlayback, notice.action)

            coord.applyNoticeAction(notice.id)
            assertNull(coord.notice.value)
            assertEquals(1, engine.playCurrentCalls)
            assertFalse(engine.hasError)
            assertTrue(engine.isPlaying)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryPlaybackNotice_weakNetworkTimeout_recoversViaPlayCurrent() = runBlocking {
        val store = FakeStore()
        val engine = FakeEngine()
        val episode = ep("e1")
        store.lastPlayed = LastPlayed(episode, 60_000L, 1f)
        store.snapshotImpl = { _, _ -> throw IOException("tunnel offline") }
        val (coord, scope) = newCoordinator(store)
        try {
            coord.attachEngine(engine)
            delay(50)
            engine.isPlaying = false
            engine.playWhenReady = true
            engine.isIdle = true
            engine.hasError = true

            coord.postPlaybackError("网络异常，播放已中断")
            val notice = coord.notice.value!!
            coord.applyNoticeAction(notice.id)
            delay(50)

            assertEquals(1, engine.playCurrentCalls)
            assertFalse(engine.hasError)
            assertTrue(engine.isPlaying)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryPlaybackNotice_rejectsStaleAccountEpochAndSessionId() = runBlocking {
        val store = FakeStore()
        val engine = FakeEngine()
        val e1 = ep("e1")
        val e2 = ep("e2")
        store.lastPlayed = LastPlayed(e1, 30_000L, 1f)
        val (coord, scope) = newCoordinator(store)
        try {
            coord.onForeground()
            coord.attachEngine(engine)
            delay(50)
            engine.hasError = true
            coord.postPlaybackError("网络异常，播放已中断")
            val staleNoticeId = coord.notice.value!!.id

            // Account switch clears notice and increments accountEpoch
            coord.onAccountChanging()
            assertNull(coord.notice.value)
            store.activeAccountId = "accB"
            store.lastPlayed = LastPlayed(e2, 0L, 1f)
            coord.onAccountAttached()
            delay(50)

            // Applying old notice id must not resume playback
            coord.applyNoticeAction(staleNoticeId)
            assertEquals(0, engine.playCurrentCalls)

            // Switching episodes also clears active playback error notice
            engine.hasError = true
            coord.postPlaybackError("音频加载失败，请重试")
            assertNotNull(coord.notice.value)
            coord.requestPlayEpisode(e1, PlaybackSync.PlayOrigin.ExplicitEpisode)
            assertNull(coord.notice.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearPlaybackErrorNotice_onlyClearsRetryNotices() = runBlocking {
        val store = FakeStore()
        val engine = FakeEngine()
        store.lastPlayed = LastPlayed(ep("e1"), 30_000L, 1f)
        val (coord, scope) = newCoordinator(store)
        try {
            coord.attachEngine(engine)
            delay(50)

            coord.postPlaybackError("网络异常，播放已中断")
            assertNotNull(coord.notice.value)
            coord.clearPlaybackErrorNotice()
            assertNull(coord.notice.value)

            coord.postMessage("暂无可换的下一集")
            assertNotNull(coord.notice.value)
            coord.clearPlaybackErrorNotice()
            assertNotNull("Non-retry notices should not be cleared", coord.notice.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun swapResolvingState_activatesAndStopsCleanlyWithoutRaces(): Unit = runBlocking {
        val store = FakeStore()
        val engine = FakeEngine()
        val gate = CompletableDeferred<Unit>()
        store.snapshotImpl = { eid, _ ->
            gate.await()
            Repository.RemoteSyncSnapshot(null, setOfNotNull(eid), emptyMap())
        }
        val (coord, scope) = newCoordinator(store)
        try {
            coord.attachEngine(engine)
            val intent1 = coord.nextIntent()
            coord.beginResolving(intent1)
            assertTrue(coord.resolving.value)

            // Completing swap with no pick stops resolving and posts notice
            coord.postMessage("暂无可换的下一集")
            coord.endResolving(intent1)
            assertFalse(coord.resolving.value)
            assertEquals("暂无可换的下一集", coord.notice.value?.message)

            // Handoff from swap intent to newer intent must not prematurely clear resolving
            val swapIntent = coord.nextIntent()
            coord.beginResolving(swapIntent)
            assertTrue(coord.resolving.value)
            val newerIntent = coord.nextIntent()
            coord.beginResolving(newerIntent)
            coord.endResolving(swapIntent)
            assertTrue("Stale endResolving must not clear newer resolving intent", coord.resolving.value)

            // Pause cancels resolving
            coord.requestPause()
            assertFalse(coord.resolving.value)
            gate.complete(Unit)
            Unit
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dismissRetryPlaybackNotice_doesNotPromoteUnverifiedSessionToUserOverride() = runBlocking {
        val store = FakeStore()
        val engine = FakeEngine()
        val ep1 = ep("e1")
        val (coord, scope) = newCoordinator(store)
        try {
            coord.attachEngine(engine)
            coord.bindUnverifiedSession(ep1, PlaybackSync.PlayOrigin.Resume)
            engine.loadSilent(ep1, 45_000L)
            engine.hasError = true

            coord.postPlaybackError("网络异常，播放已中断")
            val notice = coord.notice.value
            assertNotNull(notice)
            assertEquals(coord.activeSession?.writeEpoch, notice!!.writeEpoch)

            // User-initiated dismissal of a playback error notice must NOT grant UserOverride
            coord.dismissNotice(notice.id, userInitiated = true)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
        } finally {
            scope.cancel()
        }
    }
}
