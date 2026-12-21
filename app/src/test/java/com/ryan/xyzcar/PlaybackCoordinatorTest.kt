package com.ryan.xyzcar

import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.player.PlaybackCoordinator
import com.ryan.xyzcar.player.WriteAuthority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlaybackCoordinatorTest {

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

        val playedLog = mutableListOf<Pair<String, Long>>()
        val seekLog = mutableListOf<Long>()
        val flushedBeforeSwitch = mutableListOf<Pair<String?, String>>()
        var playCurrentCalls = 0
        var pauseCalls = 0
        var pauseSilentCalls = 0
        var autoStartAudio = true
        var onNonSilentPause: (() -> Unit)? = null

        override fun flushBeforeSwitch(nextEid: String) {
            flushedBeforeSwitch += currentEid to nextEid
        }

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
            seekLog += positionMs
        }

        override fun playEpisode(ep: Episode, positionMs: Long) {
            currentEid = ep.eid
            currentPositionMs = positionMs
            mediaItemCount = 1
            isIdle = false
            isEnded = false
            hasError = false
            playWhenReady = true
            isPlaying = autoStartAudio
            playedLog += ep.eid to positionMs
        }

        override fun playCurrent(resetToZero: Boolean) {
            playCurrentCalls++
            if (resetToZero) currentPositionMs = 0L
            isIdle = false
            isEnded = false
            playWhenReady = true
            isPlaying = autoStartAudio
        }

        override fun pauseInternal() {
            pauseCalls++
            val wasPlaying = isPlaying
            isPlaying = false
            playWhenReady = false
            if (wasPlaying) onNonSilentPause?.invoke()
        }

        override fun pauseSilent(positionMs: Long?) {
            pauseSilentCalls++
            isPlaying = false
            playWhenReady = false
            if (positionMs != null) {
                currentPositionMs = positionMs
                seekLog += positionMs
            }
        }

        override fun clearInternal() {
            currentEid = null
            currentPositionMs = 0L
            mediaItemCount = 0
            isPlaying = false
            playWhenReady = false
            isIdle = true
        }
    }

    private class FakeStore : PlaybackCoordinator.Store {
        override var isLoggedIn: Boolean = true
        override var isDemo: Boolean = false
        override var activeAccountId: String? = "accA"
        override var lastPlayed: LastPlayed? = null
        val pending = mutableListOf<PendingProgress>()
        override val pendingProgress: List<PendingProgress> get() = pending.toList()
        override var speed: Float = 1f

        var ensurePlayableImpl: suspend (Episode) -> Episode = { it }
        var ensurePlayableWithFastImpl: (suspend (Episode, Boolean) -> Episode)? = null
        var episodeProgImpl: suspend (Episode, String?) -> Pair<Int, Long>? = { _, _ -> null }
        var snapshotImpl: suspend (String?, String?) -> Repository.RemoteSyncSnapshot = { eid, _ ->
            Repository.RemoteSyncSnapshot(null, setOfNotNull(eid), emptyMap())
        }
        var flushImpl: suspend (String?, Map<String, Pair<Int, String>>?, Set<String>?, (Set<String>) -> Unit) -> Repository.FlushOutcome = { _, _, _, _ ->
            Repository.FlushOutcome()
        }
        var beforeUploadGuard: (suspend (PendingProgress) -> Unit)? = null

        val uploadedItems = mutableListOf<PendingProgress>()
        val markedPlayedEids = mutableListOf<Pair<String, String?>>()
        var snapshotCalls = 0

        override suspend fun ensurePlayable(ep: Episode, fast: Boolean): Episode =
            ensurePlayableWithFastImpl?.invoke(ep, fast) ?: ensurePlayableImpl(ep)
        override suspend fun episodeRemoteProgressFast(ep: Episode, account: String?): Pair<Int, Long>? = episodeProgImpl(ep, account)
        override suspend fun remoteSyncSnapshot(currentEid: String?, account: String?): Repository.RemoteSyncSnapshot {
            snapshotCalls++
            return snapshotImpl(currentEid, account)
        }
        override suspend fun reconcileAndFlushPending(
            account: String?,
            knownRemoteMap: Map<String, Pair<Int, String>>?,
            knownQueriedEids: Set<String>?,
            onConflicts: (Set<String>) -> Unit,
        ): Repository.FlushOutcome = flushImpl(account, knownRemoteMap, knownQueriedEids, onConflicts)

        var stagedPlayedAtIso: String = "2026-12-17T08:00:00.000Z"
        var stageShouldFail: Boolean = false
        val knownBaselines = mutableMapOf<String, Repository.RemoteBaseline>()

        override fun knownRemoteBaseline(eid: String): Repository.RemoteBaseline? = knownBaselines[eid]

        override fun stagePendingProgress(
            ep: Episode,
            progressSec: Int,
            account: String?,
            baseRemotePlayedAtMs: Long,
            baseRemoteProgressSec: Int,
            baseConfirmedEmpty: Boolean,
        ): PendingProgress? {
            if (stageShouldFail) return null
            val item = PendingProgress(
                eid = ep.eid,
                pid = ep.pid,
                progressSec = progressSec,
                playedAt = stagedPlayedAtIso,
                baseRemotePlayedAtMs = baseRemotePlayedAtMs,
                baseRemoteProgressSec = baseRemoteProgressSec,
                baseConfirmedEmpty = baseConfirmedEmpty && baseRemotePlayedAtMs == 0L,
                id = "id-${pending.size}-${progressSec}",
            )
            pending.removeAll { it.eid == ep.eid }
            pending.add(item)
            return item
        }

        data class LocalProgressCall(
            val eid: String,
            val progressSec: Int,
            val durationSec: Int,
            val finished: Boolean,
            val manualOverride: Boolean,
        )
        val localProgressLog = mutableListOf<LocalProgressCall>()
        var uploadShouldSucceed: Boolean = true
        var invalidateCachesCalls: Int = 0

        override suspend fun uploadVerifiedProgress(item: PendingProgress, account: String?, guard: () -> Boolean): Boolean {
            beforeUploadGuard?.invoke(item)
            if (!uploadShouldSucceed) return false
            if (!guard() || account != activeAccountId) return false
            val cur = pending.lastOrNull { it.eid == item.eid } ?: return false
            if (!PlaybackSync.sameRecord(cur, item)) return false
            uploadedItems += cur
            pending.remove(cur)
            return true
        }

        override suspend fun markPlayed(ep: Episode, account: String?, guard: () -> Boolean) {
            if (!guard() || account != activeAccountId) return
            markedPlayedEids += ep.eid to account
        }

        override fun recordLocalProgress(
            eid: String,
            progressSec: Int,
            durationSec: Int,
            finished: Boolean,
            manualOverride: Boolean,
        ) {
            localProgressLog += LocalProgressCall(eid, progressSec, durationSec, finished, manualOverride)
        }
        override fun resetHistoryMark(account: String?) = Unit
        override fun invalidateProgressCaches() { invalidateCachesCalls++ }
    }

    private fun newCoord(
        store: FakeStore,
        scope: CoroutineScope,
        clock: () -> Long = { 1_000L },
    ) = PlaybackCoordinator(
        store = store,
        ioScope = scope,
        mainScope = scope,
        clockElapsedMs = clock,
        retryDelaysMs = longArrayOf(5_000L),
    )

    @Test
    fun fullSyncForEpisodeANeverAuthorizesOrSeeksEpisodeB() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T08:30:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 10_000L, savedAt = 1000L, remotePlayedAtMs = 1000L, remoteProgressSec = 10)

            val snapA = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> snapA.await() }
            // B 单集查进度失败，以 Unverified 从 0s 起播
            store.episodeProgImpl = { _, _ -> throw IOException("weak") }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            coord.requestPlayEpisode(epB)
            assertEquals("eB", engine.currentEid)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            // A 的全量同步返回（仅覆盖 eA，不含 eB），且 A 有 2400s 进度
            snapA.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 2400, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (2400 to "2026-12-17T08:30:00.000Z")),
                ),
            )

            // B 绝不能被 A 的 2400s 定位，也不能被 A 的结果解锁或上报！
            assertEquals("eB", engine.currentEid)
            assertEquals(0L, engine.currentPositionMs)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertTrue(store.uploadedItems.isEmpty())
            assertTrue(store.markedPlayedEids.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun accountSwitchWindowBlocksPlayAndPreventsABAWrite() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            store.lastPlayed = LastPlayed(epA, 60_000L)

            val slowEnsure = CompletableDeferred<Episode>()
            store.ensurePlayableImpl = { if (it.eid == "eA") slowEnsure.await() else it }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            // 账号 A 发起点播 eA（挂起中）
            coord.requestPlayEpisode(epA)
            val oldSession = coord.activeSession

            // 开始切账号 A -> B：切换窗口内拒绝一切点播
            coord.onAccountChanging()
            coord.requestPlayEpisode(epB)
            assertNull(engine.currentEid.takeIf { it == "eB" })

            // 切到 B 再切回 A（ABA 场景）
            store.activeAccountId = "accB"
            store.lastPlayed = null
            coord.onAccountAttached()

            coord.onAccountChanging()
            store.activeAccountId = "accA"
            store.lastPlayed = LastPlayed(epA, 60_000L)
            coord.onAccountAttached()

            // 旧代次的 slowEnsure 终于返回：不得抢播，旧 session 不得写入
            slowEnsure.complete(epA)
            assertTrue(engine.playedLog.isEmpty())
            assertFalse(coord.canWrite(oldSession, "accA"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun heldPendingOrUnplayableRemoteSwitchNeverUpgradesToVerified() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epPaidB = ep("eB", audio = "") // 远端新集拿不到音频地址
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 30_000L, savedAt = 1000L, remotePlayedAtMs = 1000L, remoteProgressSec = 30)

            // 情况 1：远端最新是付费/无音频的 B，SwitchEpisode 无法播放 B -> 绝不能反向授权旧集 A
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epPaidB, 1200, t2),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf("eB" to (1200 to "2026-12-17T09:00:00.000Z")),
                )
            }
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestResume()
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            // 情况 2：同集存在被 hold 的冲突 pending -> KeepLocal 绝不能授予 Verified
            val heldItem = PendingProgress("eA", "p-eA", 30, "2026-12-17T08:00:00.000Z")
            store.pending.add(heldItem)
            store.flushImpl = { _, _, _, onConflicts ->
                onConflicts(setOf("eA"))
                Repository.FlushOutcome(held = listOf(heldItem))
            }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 2000, 0L),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (2000 to "")),
                )
            }
            engine.pauseInternal()
            coord.onForeground()
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun slowPlayADoesNotOverrideFastPlayBAndResolvingClearsOnSeek() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val gateA = CompletableDeferred<Episode>()
            store.ensurePlayableImpl = { if (it.eid == "eA") gateA.await() else it }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            coord.requestPlayEpisode(epA)
            assertTrue(coord.resolving.value)

            // 在 A 挂起时用户快速点 B
            coord.requestPlayEpisode(epB)
            assertEquals("eB", engine.currentEid)
            assertFalse(coord.resolving.value)

            // A 姗姗来迟：绝不能覆盖正在播的 B
            gateA.complete(epA)
            assertEquals("eB", engine.currentEid)
            assertEquals(listOf("eB"), engine.playedLog.map { it.first })

            // 再测试等待同步期间用户拖动当前集：resolving 必须归 false
            val gateResume = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> gateResume.await() }
            engine.pauseInternal()
            coord.onBackground()
            coord.requestResume()
            assertTrue(coord.resolving.value)
            coord.onUserSeek("eB", 500_000L)
            assertFalse(coord.resolving.value)
            assertEquals(WriteAuthority.UserOverride, coord.activeSession?.authority)
            gateResume.complete(Repository.RemoteSyncSnapshot(null, setOf("eB"), emptyMap()))
            assertFalse(coord.resolving.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backgroundPauseInvalidatesVerifiedAndInFlightSyncDoesNotOverrideUserSeek() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 100)
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 100, t1),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (100 to "2026-12-17T08:00:00.000Z")),
                )
            }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.onForeground()
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)

            // 退后台暂停：立刻失效 Verified，之后收到方向盘 PLAY 必须重新查云端
            val callsBeforeBg = store.snapshotCalls
            coord.onBackground()
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            val bgSnap = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> bgSnap.await() }
            coord.requestResume()
            assertTrue(store.snapshotCalls > callsBeforeBg)

            // 暂停态用户在途拖动：旧同步回来不得覆盖用户拖动位置
            coord.requestPause()
            coord.onUserSeek("eA", 900_000L)
            engine.currentPositionMs = 900_000L
            bgSnap.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 2400, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (2400 to "2026-12-17T09:00:00.000Z")),
                ),
            )
            assertEquals(900_000L, engine.currentPositionMs)
            assertTrue(engine.seekLog.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bufferingBeforeAudioStartedNeverMarksPlayedOrUploadsOnUnlock() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine().apply { autoStartAudio = false } // playWhenReady=true 但 isPlaying=false（缓冲中）
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 300_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 300)

            val snapGate = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> snapGate.await() }
            store.episodeProgImpl = { _, _ -> throw IOException("timeout") }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            assertTrue(engine.playWhenReady)
            assertFalse(engine.isPlaying)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            // 缓冲期间同步返回无冲突：解锁权限，但因为尚未真正出声，绝不顶置历史也不提前上传
            snapGate.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 300, t1),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (300 to "2026-12-17T08:00:00.000Z")),
                ),
            )
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)
            assertTrue(store.markedPlayedEids.isEmpty())
            assertTrue(store.uploadedItems.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resolveResumptionCancelsOnPauseAndAvoidsDoubleGate() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 500_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 500)

            val gate = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> gate.await() }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            // 1. 等待期间暂停 -> resolveResumption 必须返回 null，不得重新出声
            var pausedResult: Pair<Episode, Long>? = epA to 0L
            val job = scope.launch { pausedResult = coord.resolveResumption() }
            coord.requestPause()
            gate.complete(Repository.RemoteSyncSnapshot(PlaybackSync.RemotePlayed(epA, 500, t1), setOf("eA"), mapOf("eA" to (500 to "2026-12-17T08:00:00.000Z"))))
            job.join()
            assertNull(pausedResult)

            // 2. 正常解析后发放一次性放行令牌 -> 紧接着 Media3 下发 requestResume() 0ms 直通不再发新同步
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(PlaybackSync.RemotePlayed(epA, 500, t1), setOf("eA"), mapOf("eA" to (500 to "2026-12-17T08:00:00.000Z")))
            }
            val ok = coord.resolveResumption()
            assertNotNull(ok)
            val callsAfterResolve = store.snapshotCalls
            coord.requestResume()
            assertEquals(callsAfterResolve, store.snapshotCalls)
            assertEquals(1, engine.playCurrentCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun skeletonDelays180msAndClearsOnSyncComplete() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            store.lastPlayed = LastPlayed(epA, 100_000L)
            val gate = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> gate.await() }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            // 刚启动 < 180ms 不闪骨架屏
            assertFalse(coord.syncingBar.value)
            delay(260)
            // 超过 180ms 仍未返回 -> 显示骨架屏
            assertTrue(coord.syncingBar.value)

            // 同步返回 -> 立刻关闭骨架屏
            gate.complete(Repository.RemoteSyncSnapshot(null, setOf("eA"), emptyMap()))
            delay(80)
            assertFalse(coord.syncingBar.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleOrSupersededPendingNeverUploadsOutOfOrder() = runBlocking {
        val store = FakeStore()
        val epA = ep("eA")
        // 1. P1 暂存后被仲裁淘汰，随后旧上传任务拿锁 -> 0 上传
        val p1 = store.stagePendingProgress(epA, 30, "accA", 0L, -1)!!
        store.pending.remove(p1) // 模拟 reconcileAndFlushPending 淘汰了旧 pending
        assertFalse(store.uploadVerifiedProgress(p1, "accA") { true })
        assertTrue(store.uploadedItems.isEmpty())

        // 2. 同集连续产生 P2(100s) -> P3(200s)，队列仅保留 P3；乱序先推 P3 再推 P2 -> P2 不得覆盖 P3
        val p2 = store.stagePendingProgress(epA, 100, "accA", 0L, -1)!!
        val p3 = store.stagePendingProgress(epA, 200, "accA", 0L, -1)!!
        assertTrue(store.uploadVerifiedProgress(p3, "accA") { true })
        assertFalse(store.uploadVerifiedProgress(p2, "accA") { true })
        assertEquals(listOf(p3), store.uploadedItems)
    }

    @Test
    fun pausedUnverifiedEpisodeBNeverReceivesEpisodeAProgress() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 100, verified = true)

            // 1. 明确点播 B，查进度失败 -> B 以 Unverified 起播后用户暂停 B（可信 lastPlayed 仍是 A）
            store.episodeProgImpl = { _, _ -> throw IOException("offline") }
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epB)
            assertEquals("eB", engine.currentEid)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            coord.requestPause()

            // 2. 联网触发新同步：服务端 A 在 2400s，B 尚无服务端进度（0s）
            store.episodeProgImpl = { _, _ -> null }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 2400, t2),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf("eA" to (2400 to "2026-12-17T09:00:00.000Z")),
                )
            }
            coord.onNetworkAvailable()

            // B 绝不能被套上 A 的 2400s 进度！
            assertEquals("eB", engine.currentEid)
            assertEquals(0L, engine.currentPositionMs)
            assertEquals("eB", coord.activeSession?.eid)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun activeVerifiedSessionDemotesAndReconcilesWhenPendingDroppedByPhone() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val t3 = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 100, verified = true)
            store.episodeProgImpl = { _, _ -> 100 to t1 }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)

            // 1. B2 真实生产路径并发回归：P2 经 coord.submitVerifiedProgress() 入队并阻塞等锁 ->
            //    冲突撤权 -> AutoSeek 以相同 sessionId 重新授权（新 writeEpoch） -> 旧 P2 拿到锁仍必须被生产 guard 拦截！
            engine.currentPositionMs = 300_000L
            val sessionA1 = coord.activeSession!!
            val staleP1 = store.stagePendingProgress(epA, 300, "accA", t1, 100)!!
            val p2Entered = CompletableDeferred<Unit>()
            val releaseP2 = CompletableDeferred<Unit>()
            store.beforeUploadGuard = { item ->
                if (item.progressSec == 330) {
                    p2Entered.complete(Unit)
                    releaseP2.await()
                }
            }
            // 真正调用生产 submitVerifiedProgress（内部把生产 guard 传给 uploadVerifiedProgress）
            coord.submitVerifiedProgress(sessionA1, 330, "accA")
            p2Entered.await()

            store.flushImpl = { _, _, _, onConflicts ->
                onConflicts(setOf("eA"))
                store.pending.remove(staleP1)
                Repository.FlushOutcome(dropped = listOf(staleP1))
            }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 2400, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (2400 to "2026-12-17T09:00:00.000Z")),
                )
            }

            coord.onNetworkAvailable()
            // AutoSeek 已以相同 sessionId 重新授权为 Verified，且分配了新 writeEpoch
            val reauthorized = coord.activeSession!!
            assertEquals(sessionA1.sessionId, reauthorized.sessionId)
            assertEquals(WriteAuthority.Verified, reauthorized.authority)
            assertTrue(reauthorized.writeEpoch != sessionA1.writeEpoch)
            assertEquals(2400_000L, engine.currentPositionMs)
            assertEquals(t2, reauthorized.remotePlayedAtMs)
            assertEquals(2400, reauthorized.remoteProgressSec)

            // 放行迟到拿锁的旧 P2：即使同 sessionId 已被 AutoSeek 重新授权，旧 writeEpoch 永久作废，零上传！
            releaseP2.complete(Unit)
            assertTrue(store.uploadedItems.isEmpty())

            // 2. B2 切集回归：撤权后切到新集 eB，迟到拿锁的旧 P2 也绝不能绕过生产 guard 上传！
            val p2SwitchEntered = CompletableDeferred<Unit>()
            val releaseP2Switch = CompletableDeferred<Unit>()
            store.beforeUploadGuard = { item ->
                if (item.progressSec == 2500) {
                    p2SwitchEntered.complete(Unit)
                    releaseP2Switch.await()
                }
            }
            coord.submitVerifiedProgress(reauthorized, 2500, "accA")
            p2SwitchEntered.await()

            // 手机回拖到 1200s 触发冲突撤权（SuggestSeekEarlier 保持 Unverified），随后用户点播新集 eB
            store.flushImpl = { _, _, _, onConflicts ->
                onConflicts(setOf("eA"))
                Repository.FlushOutcome()
            }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 1200, t3),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (1200 to "2026-12-17T10:00:00.000Z")),
                )
            }
            coord.onNetworkAvailable()
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            store.episodeProgImpl = { _, _ -> 0 to t3 }
            coord.requestPlayEpisode(ep("eB"))
            assertEquals("eB", coord.activeSession?.eid)

            releaseP2Switch.complete(Unit)
            assertTrue(store.uploadedItems.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleForegroundAuthRevokesBeforeSyncAndMedia3FailureCallbackDoesNotRestartAfterPause() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var nowMs = 1_000L
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epPaidB = ep("eB", audio = "")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 100, verified = true)
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(PlaybackSync.RemotePlayed(epA, 100, t1), setOf("eA"), mapOf("eA" to (100 to "2026-12-17T08:00:00.000Z")))
            }

            val coord = newCoord(store, scope, clock = { nowMs })
            coord.attachEngine(engine)
            coord.onForeground()
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)

            // 1. 超过 5 分钟新鲜期后，远端新集 B 拿不到音频 -> 旧集 A 的 Verified 必须先被撤销，绝不沿用
            nowMs += PlaybackCoordinator.SYNC_FRESH_MS + 10_000L
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(PlaybackSync.RemotePlayed(epPaidB, 1200, t2), setOf("eA", "eB"), mapOf("eB" to (1200 to "2026-12-17T09:00:00.000Z")))
            }
            coord.requestResume()
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            // 2. B5: 模拟 onPlaybackResumption 暂停中止后 Media3 onFailure() 紧接着调 CarPlayer.play()
            engine.pauseInternal()
            val playCallsBefore = engine.playCurrentCalls
            coord.armSuppressResumptionFallbackPlay()
            coord.onExternalPlayCommand() // 框架 onFailure() 回调 -> 被一次性精准拦截
            assertEquals(playCallsBefore, engine.playCurrentCalls)
            assertFalse(engine.isPlaying)

            // 3. 随后用户下一次真正点击播放不受误伤
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(PlaybackSync.RemotePlayed(epA, 100, t1), setOf("eA"), mapOf("eA" to (100 to "2026-12-17T08:00:00.000Z")))
            }
            coord.onExternalPlayCommand()
            assertTrue(engine.isPlaying)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun flushUploadedBaselineNotOverwrittenByStaleSnapshotAndNonRetryableStopsRetryLoop() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t0 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t1Iso = "2026-12-17T08:10:00.000Z"
            val t1 = PlaybackSync.parseIsoMs(t1Iso)!!
            store.lastPlayed = LastPlayed(epA, 200_000L, savedAt = t1, remotePlayedAtMs = t0, remoteProgressSec = 100, verified = true)
            val p1 = PendingProgress("eA", "p-eA", 200, t1Iso, baseRemotePlayedAtMs = t0, baseRemoteProgressSec = 100, id = "p1")
            store.pending.add(p1)

            // 1. 快照返回 T0，但仲裁把 P1(T1) 成功补发 -> 最终会话与本地基线必须保留 T1，不被 T0 覆盖！
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 100, t0),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (100 to "2026-12-17T08:00:00.000Z")),
                )
            }
            store.flushImpl = { _, _, _, _ ->
                store.pending.clear()
                Repository.FlushOutcome(uploaded = listOf(p1))
            }
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            assertEquals(t1, coord.activeSession?.remotePlayedAtMs)
            assertEquals(200, coord.activeSession?.remoteProgressSec)
            assertEquals(t1, store.lastPlayed?.remotePlayedAtMs)

            // 2. M6 + M3: 前台环境下首次同步遇不可重试 403 -> 外层重试循环与出声回调均不得再发请求（总计严格 +1 次）
            val callsBefore = store.snapshotCalls
            store.snapshotImpl = { _, _ -> throw com.ryan.xyzcar.data.api.ApiException(403, "forbidden") }
            val fastRetryCoord = PlaybackCoordinator(
                store = store,
                ioScope = scope,
                mainScope = scope,
                retryDelaysMs = longArrayOf(10L, 10L),
            )
            fastRetryCoord.onForeground() // 明确处于前台，排除后台空闲早退干扰（触发第 1 次 403）
            fastRetryCoord.attachEngine(engine) // 同代次已遇不可重试错误，不得重复发请求
            fastRetryCoord.onAudioStartedPlaying() // 出声回调亦不得再发请求
            delay(60)
            assertEquals(callsBefore + 1, store.snapshotCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun crossEpisodeFlushRecomputesLatestAndSwitchUsesUploadedProgress() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t0 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t1Iso = "2026-12-17T08:10:00.000Z"
            val t1 = PlaybackSync.parseIsoMs(t1Iso)!!
            val t2Iso = "2026-12-17T08:20:00.000Z"
            val t2 = PlaybackSync.parseIsoMs(t2Iso)!!

            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t0, remotePlayedAtMs = t0, remoteProgressSec = 100, verified = true)
            val pendingB = PendingProgress("eB", "p-eB", 1200, t2Iso, baseRemotePlayedAtMs = t1, baseRemoteProgressSec = 200, id = "pb")
            store.pending.add(pendingB)

            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epB, 200, t1),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf(
                        "eA" to (100 to "2026-12-17T08:00:00.000Z"),
                        "eB" to (200 to t1Iso),
                    ),
                    historyEpisodes = listOf(epB, epA),
                )
            }
            store.flushImpl = { _, _, _, _ ->
                store.pending.clear()
                Repository.FlushOutcome(uploaded = listOf(pendingB))
            }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            // B3: 跨集补发 B 成功后，effectiveSnap.latest 必须更新为 1200s @ T2，绝不回退 200s @ T1！
            assertEquals("eB", engine.currentEid)
            assertEquals(1200_000L, engine.currentPositionMs)
            assertEquals(t2, coord.activeSession?.remotePlayedAtMs)
            assertEquals(1200, coord.activeSession?.remoteProgressSec)
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun fullSyncSwitchSuspendedEnsurePlayableDoesNotTouchDetachedEngineAndSwitchFlushesOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val oldEngine = FakeEngine()
            val newEngine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB", audio = "") // 需挂起 ensurePlayable 补齐音频
            val t0 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t0, remotePlayedAtMs = t0, remoteProgressSec = 100, verified = true)

            val ensureB = CompletableDeferred<Episode>()
            store.ensurePlayableImpl = { if (it.eid == "eB") ensureB.await() else it }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epB, 1800, t1),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf("eB" to (1800 to "2026-12-17T09:00:00.000Z")),
                    historyEpisodes = listOf(epB, epA),
                )
            }

            val coord = newCoord(store, scope)
            coord.attachEngine(oldEngine)
            // M1: 全量同步 SwitchEpisode 挂起在 ensurePlayable 时销毁旧引擎并挂载新引擎
            coord.detachEngine(oldEngine)
            store.snapshotImpl = { _, _ -> Repository.RemoteSyncSnapshot(null, setOf("eA"), emptyMap()) }
            coord.attachEngine(newEngine)
            ensureB.complete(epB.copy(audioUrl = "https://cdn.example/eB.m4a"))

            // 旧同步恢复后绝不能操作旧引擎或把新引擎切去 eB！
            assertEquals("eA", oldEngine.currentEid)
            assertEquals("eA", newEngine.currentEid)

            // B1: 处于 Unverified 态的 A 切集到 C 时，flushBeforeSwitch 只被调用 1 次，且调用瞬间 activeSession 仍是 Unverified(A)
            var authorityAtFlush: WriteAuthority? = null
            val spyEngine = object : PlaybackCoordinator.Engine by newEngine {
                var flushCount = 0
                override fun flushBeforeSwitch(nextEid: String) {
                    flushCount++
                    authorityAtFlush = coord.activeSession?.authority
                }
            }
            coord.detachEngine(newEngine)
            store.snapshotImpl = { _, _ -> throw IOException("offline") }
            coord.attachEngine(spyEngine)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            store.ensurePlayableImpl = { it }
            store.episodeProgImpl = { _, _ -> 100 to t0 }
            coord.requestPlayEpisode(ep("eC"))
            assertEquals(1, spyEngine.flushCount)
            assertEquals(WriteAuthority.Unverified, authorityAtFlush)
            assertEquals("eC", coord.activeSession?.eid)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun detachEngineInvalidatesInFlightPlayAndSeekProtectGuardsDebounceWindow() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var nowMs = 10_000L
            val store = FakeStore()
            val oldEngine = FakeEngine()
            val newEngine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 100, verified = true)

            // 1. M8: 引擎销毁后旧挂起请求返回绝不操作旧引擎
            val ensureGate = CompletableDeferred<Episode>()
            store.ensurePlayableImpl = { ensureGate.await() }
            val coord = newCoord(store, scope, clock = { nowMs })
            coord.attachEngine(oldEngine)
            coord.requestPlayEpisode(epA)
            coord.detachEngine(oldEngine)
            coord.attachEngine(newEngine)
            ensureGate.complete(epA)
            assertTrue(oldEngine.playedLog.isEmpty())

            // 2. M5: 暂停拖动后 1.5s 防抖保护期内联网触发新同步 -> 绝不覆盖用户刚拖动的位置
            store.ensurePlayableImpl = { it }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 2400, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (2400 to "2026-12-17T09:00:00.000Z")),
                )
            }
            newEngine.currentPositionMs = 600_000L
            coord.onUserSeek("eA", 600_000L)
            nowMs += 500L // 仍在 2.5s 防抖保护期内
            coord.onNetworkAvailable()
            assertEquals(600_000L, newEngine.currentPositionMs)
            assertTrue(newEngine.seekLog.isEmpty())
            assertEquals(600_000L, store.lastPlayed?.positionMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nonRetryableAfterResumptionTimeoutAndSingleQueryStopsRetryLoop() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            store.lastPlayed = LastPlayed(epA, 120_000L, verified = true)

            // 1. M3: resolveResumption 先 900ms 超时并启动重试循环，随后原后台请求才返回 403 -> 重试循环必须检查 nonRetryableErrorEpoch 立即停止
            val slow403Gate = CompletableDeferred<Unit>()
            store.snapshotImpl = { _, _ ->
                slow403Gate.await()
                throw com.ryan.xyzcar.data.api.ApiException(403, "forbidden")
            }
            val coord = PlaybackCoordinator(
                store = store,
                ioScope = scope,
                mainScope = scope,
                retryDelaysMs = longArrayOf(60L, 60L),
            )
            coord.onForeground()
            coord.attachEngine(engine)
            val resumed = coord.resolveResumption()
            assertNotNull(resumed)
            assertEquals(1, store.snapshotCalls)
            // 后台原请求现在返回 403，此时重试循环已在 60ms 退避等待中
            slow403Gate.complete(Unit)
            delay(180)
            // 绝不能再发第 2 次请求
            assertEquals(1, store.snapshotCalls)

            // 2. M3: 单集快查遇 403 也必须标记 nonRetryableErrorEpoch，阻止出声回调与重试循环重复请求
            val store2 = FakeStore()
            val engine2 = FakeEngine()
            store2.episodeProgImpl = { _, _ -> throw com.ryan.xyzcar.data.api.ApiException(403, "forbidden") }
            store2.snapshotImpl = { _, _ -> Repository.RemoteSyncSnapshot(null, emptySet(), emptyMap()) }
            val coord2 = PlaybackCoordinator(
                store = store2,
                ioScope = scope,
                mainScope = scope,
                retryDelaysMs = longArrayOf(30L, 30L),
            )
            coord2.attachEngine(engine2)
            val callsAfterAttach = store2.snapshotCalls
            coord2.requestPlayEpisode(ep("eB"))
            coord2.onAudioStartedPlaying()
            delay(100)
            assertEquals(callsAfterAttach, store2.snapshotCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun missingPidWithinPlayGateBudgetStartsAudioAndBackfillsPidInBackground() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epNoPid = Episode(
                eid = "eNoPid",
                pid = "",
                title = "缺pid单集",
                durationSec = 1800,
                audioUrl = "https://cdn.example/nopid.m4a",
            )
            val fastGate = CompletableDeferred<Episode>()
            store.episodeProgImpl = { _, _ -> 120 to PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!! }
            store.ensurePlayableWithFastImpl = { ep, fast ->
                if (fast) {
                    fastGate.await() // 模拟 1.5s 起播预算超时
                } else {
                    ep.copy(pid = "p-backfilled", podcastTitle = "后台补齐节目")
                }
            }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epNoPid)

            // 1.5s 预算到期后立即出声，随后后台静默补齐 pid 到 activeSession
            kotlinx.coroutines.withTimeout(3_000L) {
                while (coord.activeSession?.episode?.pid != "p-backfilled") delay(20)
            }
            assertEquals("eNoPid", engine.currentEid)
            assertEquals(120_000L, engine.currentPositionMs)
            assertEquals("p-backfilled", coord.activeSession?.episode?.pid)
            assertEquals("后台补齐节目", coord.activeSession?.episode?.podcastTitle)
            fastGate.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun switchBeforeFlushAndInFlightUploadRevokedWhenRemoteAhead() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val t3 = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 100_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 100, verified = true)
            store.episodeProgImpl = { _, _ -> 100 to t1 }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)

            // 1. B2 场景一：全量同步拿到 A 远端更新后挂起补发其他集 C，期间用户切去 B -> A 在进入补发前已被提前撤权，切集不得上传旧 P2
            store.stagePendingProgress(ep("eC"), 30, "accA", 0L, -1)
            val flushEntered = CompletableDeferred<Unit>()
            val releaseFlush = CompletableDeferred<Unit>()
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 2400, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (2400 to "2026-12-17T09:00:00.000Z")),
                )
            }
            store.flushImpl = { _, _, _, _ ->
                flushEntered.complete(Unit)
                releaseFlush.await()
                Repository.FlushOutcome()
            }
            coord.onNetworkAvailable()
            kotlinx.coroutines.withTimeout(5_000L) { flushEntered.await() }
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            coord.submitVerifiedProgress(coord.activeSession, 300, "accA")
            store.episodeProgImpl = { _, _ -> 0 to t2 }
            coord.requestPlayEpisode(epB)
            releaseFlush.complete(Unit)
            assertTrue(store.uploadedItems.isEmpty())

            // 2. B2 场景二：remoteSyncSnapshot 尚未返回时就已切去 B，且 A 的旧 P2 已入队挂起等锁 -> 快照返回发现 A 远端更新，必须撤销已离开 activeSession 的旧 writeEpoch
            store.episodeProgImpl = { _, _ -> 2400 to t2 }
            coord.requestPlayEpisode(epA)
            val sessionA = coord.activeSession!!
            assertEquals(WriteAuthority.Verified, sessionA.authority)
            // 放一条其他集 C 的待补发记录，使联网必然触发全量同步（即使当前 A 在播且此前同步过）
            store.stagePendingProgress(ep("eC"), 60, "accA", 0L, -1)
            val snapEntered = CompletableDeferred<Unit>()
            val releaseSnap = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ ->
                snapEntered.complete(Unit)
                releaseSnap.await()
            }
            store.flushImpl = { _, _, _, _ -> Repository.FlushOutcome() }
            coord.onNetworkAvailable()
            kotlinx.coroutines.withTimeout(5_000L) { snapEntered.await() }

            val p2Entered = CompletableDeferred<Unit>()
            val releaseP2 = CompletableDeferred<Unit>()
            store.beforeUploadGuard = { item ->
                if (item.eid == "eA" && item.progressSec == 2450) {
                    p2Entered.complete(Unit)
                    releaseP2.await()
                }
            }
            coord.submitVerifiedProgress(sessionA, 2450, "accA")
            kotlinx.coroutines.withTimeout(5_000L) { p2Entered.await() }
            // 用户在快照返回前切去 B，activeSession 变为 B
            store.episodeProgImpl = { _, _ -> 0 to t2 }
            coord.requestPlayEpisode(epB)
            assertEquals("eB", coord.activeSession?.eid)

            // 快照返回：手机端已把 A 听到 3000s @ T3 > T2
            releaseSnap.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 3000, t3),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf("eA" to (3000 to "2026-12-17T10:00:00.000Z")),
                ),
            )
            // 放行迟到拿锁的旧 A/P2：必须被撤销的 writeEpoch 拦截，零上传！
            releaseP2.complete(Unit)
            assertTrue(store.uploadedItems.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun lateCrossAccountErrorDoesNotOverwriteNewAccountNonRetryableEpoch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val oldProgGate = CompletableDeferred<Pair<Int, Long>?>()
            store.episodeProgImpl = { _, account ->
                if (account == "accA") oldProgGate.await() else null
            }
            val coord = PlaybackCoordinator(
                store = store,
                ioScope = scope,
                mainScope = scope,
                retryDelaysMs = longArrayOf(30L, 30L),
            )
            coord.onForeground()
            coord.attachEngine(engine)

            // 账号 A 发起单集快查并挂起
            coord.requestPlayEpisode(ep("eA"))

            // 切换到账号 B，预先为 B 构造本地续播点使其挂载后进入真实 Unverified 会话，排除 activeSession == null 假通过盲区
            coord.onAccountChanging()
            store.activeAccountId = "accB"
            store.lastPlayed = LastPlayed(ep("eB"), 60_000L, verified = false)
            store.snapshotImpl = { _, _ -> throw com.ryan.xyzcar.data.api.ApiException(403, "forbidden-B") }
            val callsBeforeB = store.snapshotCalls
            coord.onAccountAttached()
            assertEquals("eB", coord.activeSession?.eid)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertEquals(callsBeforeB + 1, store.snapshotCalls)

            // 模拟 B 已在播放中且处于 Unverified：若 nonRetryableErrorEpoch 被旧账号 A 覆盖，onAudioStartedPlaying() 必然再次发起同步！
            engine.isPlaying = true
            engine.playWhenReady = true
            oldProgGate.completeExceptionally(com.ryan.xyzcar.data.api.ApiException(403, "late-A"))
            coord.onAudioStartedPlaying()
            delay(100)
            assertEquals(callsBeforeB + 1, store.snapshotCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sameEpisodeChapterSeekPreservesBackgroundPidBackfill() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epNoPid = Episode(
                eid = "eNoPid2",
                pid = "",
                title = "缺pid章节单集",
                durationSec = 1800,
                audioUrl = "https://cdn.example/nopid2.m4a",
            )
            val fastGate = CompletableDeferred<Episode>()
            val backfillStarted = CompletableDeferred<Unit>()
            val backfillGate = CompletableDeferred<Episode>()
            store.episodeProgImpl = { _, _ -> 120 to PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!! }
            store.ensurePlayableWithFastImpl = { _, fast ->
                if (fast) {
                    fastGate.await()
                } else {
                    backfillStarted.complete(Unit)
                    backfillGate.await()
                }
            }

            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epNoPid)
            backfillStarted.await()
            val originalSessionId = coord.activeSession!!.sessionId

            // 后台 pid 补齐完成前点击同集章节，重建了新 sessionId 且继承空 pid
            coord.requestPlayAt(epNoPid, 600_000L)
            val chapterSession = coord.activeSession!!
            assertTrue(chapterSession.sessionId != originalSessionId)
            assertEquals("", chapterSession.episode.pid)

            // 后台补齐完成后按 (accountEpoch, eid) 合并，绝不因 sessionId 变化丢失 pid！
            backfillGate.complete(epNoPid.copy(pid = "p-chapter-filled", podcastTitle = "章节补齐节目"))
            kotlinx.coroutines.withTimeout(3_000L) {
                while (
                    coord.activeSession?.episode?.pid != "p-chapter-filled" ||
                    store.lastPlayed?.episode?.pid != "p-chapter-filled"
                ) {
                    delay(10)
                }
            }
            assertEquals("p-chapter-filled", coord.activeSession?.episode?.pid)
            assertEquals("章节补齐节目", coord.activeSession?.episode?.podcastTitle)
            assertEquals("p-chapter-filled", store.lastPlayed?.episode?.pid)
            fastGate.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun zeroBaselineSwitchRevokesOldWriteAndSelfFlushDoesNotRevokeSharedWriteEpoch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t0Iso = "2026-12-17T08:00:00.000Z"
            val t1Iso = "2026-12-17T08:10:00.000Z"
            val t2Iso = "2026-12-17T09:00:00.000Z"
            val t0 = PlaybackSync.parseIsoMs(t0Iso)!!
            val t1 = PlaybackSync.parseIsoMs(t1Iso)!!
            val t2 = PlaybackSync.parseIsoMs(t2Iso)!!

            // 1. B2 零基线回归：首次播放 A 时服务端无记录 -> 建立 remotePlayedAtMs == 0L 的 Verified 会话
            store.episodeProgImpl = { _, _ -> null }
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            val zeroSession = coord.activeSession!!
            assertEquals(WriteAuthority.Verified, zeroSession.authority)
            assertEquals(0L, zeroSession.remotePlayedAtMs)

            // 1a. 手机新产生 A 进度 T2；全量快照返回并挂起补发 C 期间切去 B -> 零基线活跃会话在进入补发前即被撤权
            store.stagePendingProgress(ep("eC"), 20, "accA", 0L, -1)
            val flushEntered = CompletableDeferred<Unit>()
            val releaseFlush = CompletableDeferred<Unit>()
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 1800, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (1800 to t2Iso)),
                )
            }
            store.flushImpl = { _, _, _, _ ->
                flushEntered.complete(Unit)
                releaseFlush.await()
                Repository.FlushOutcome()
            }
            coord.onNetworkAvailable()
            kotlinx.coroutines.withTimeout(5_000L) { flushEntered.await() }
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            coord.submitVerifiedProgress(coord.activeSession, 40, "accA")
            store.episodeProgImpl = { _, _ -> 0 to t2 }
            coord.requestPlayEpisode(epB)
            releaseFlush.complete(Unit)
            assertTrue(store.uploadedItems.isEmpty())

            // 1b. 零基线会话（确认空基线）在车机时钟偏快 3 小时下产生在途 P2 并切去 B，随后快照返回手机新进度 T2 ->
            //     无论是在途上传 guard 还是真实 PlaybackSync.resolvePending 补发路径，均严格拦截丢弃，零上传！
            store.episodeProgImpl = { _, _ -> null }
            coord.requestPlayEpisode(epA)
            val zeroSession2 = coord.activeSession!!
            assertEquals(0L, zeroSession2.remotePlayedAtMs)
            assertTrue(zeroSession2.remoteConfirmedEmpty)
            store.stagedPlayedAtIso = "2026-12-17T12:00:00.000Z" // 模拟车机时钟比手机 09:00 快 3 小时
            store.stagePendingProgress(ep("eC"), 25, "accA", 0L, -1)
            val snapEntered = CompletableDeferred<Unit>()
            val releaseSnap = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ ->
                snapEntered.complete(Unit)
                releaseSnap.await()
            }
            // 使用真实 PlaybackSync.resolvePending 仲裁（不绕过补发逻辑），仅把 A 纳入检查
            store.flushImpl = { _, remoteMap, _, onConflicts ->
                val aPending = store.pending.filter { it.eid == "eA" }
                val res = PlaybackSync.resolvePending(aPending, remoteMap.orEmpty())
                val conflicts = (res.dropAsStale + res.hold).mapTo(HashSet()) { it.eid }
                if (conflicts.isNotEmpty()) onConflicts(conflicts)
                store.pending.removeAll(res.dropAsStale.toSet())
                store.uploadedItems.addAll(res.safeToUpload)
                store.pending.removeAll(res.safeToUpload.toSet())
                Repository.FlushOutcome(uploaded = res.safeToUpload, dropped = res.dropAsStale, held = res.hold)
            }
            coord.onNetworkAvailable()
            kotlinx.coroutines.withTimeout(5_000L) { snapEntered.await() }

            val zeroP2Entered = CompletableDeferred<Unit>()
            val releaseZeroP2 = CompletableDeferred<Unit>()
            store.beforeUploadGuard = { item ->
                if (item.eid == "eA" && item.progressSec == 55) {
                    zeroP2Entered.complete(Unit)
                    releaseZeroP2.await()
                }
            }
            coord.submitVerifiedProgress(zeroSession2, 55, "accA")
            kotlinx.coroutines.withTimeout(5_000L) { zeroP2Entered.await() }
            store.episodeProgImpl = { _, _ -> 0 to t2 }
            coord.requestPlayEpisode(epB)
            releaseSnap.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 1800, t2),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf("eA" to (1800 to t2Iso)),
                ),
            )
            releaseZeroP2.complete(Unit)
            assertTrue(store.uploadedItems.isEmpty())
            assertTrue(store.pending.none { it.eid == "eA" })
            store.stagedPlayedAtIso = "2026-12-17T08:00:00.000Z"

            // 2. 自身补发安全回归：P1(T0->T1) 补发期间同一 writeEpoch 产生 P2(260s) 等锁 ->
            //    P1 补发成功后绝不误撤自身共享 writeEpoch，canWrite 持续为 true，P2 与后续进度均正常上传！
            store.beforeUploadGuard = null
            store.pending.clear()
            store.episodeProgImpl = { _, _ -> 100 to t0 }
            coord.requestPlayEpisode(epA)
            val selfSession = coord.activeSession!!
            assertEquals(WriteAuthority.Verified, selfSession.authority)
            assertEquals(t0, selfSession.remotePlayedAtMs)

            val p1 = PendingProgress("eA", "p-eA", 200, t1Iso, baseRemotePlayedAtMs = t0, baseRemoteProgressSec = 100, id = "p1-self")
            store.pending.add(p1)
            val selfFlushEntered = CompletableDeferred<Unit>()
            val releaseSelfFlush = CompletableDeferred<Unit>()
            val selfP2Entered = CompletableDeferred<Unit>()
            val releaseSelfP2 = CompletableDeferred<Unit>()
            store.beforeUploadGuard = { item ->
                if (item.eid == "eA" && item.progressSec == 260) {
                    selfP2Entered.complete(Unit)
                    releaseSelfP2.await()
                }
            }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 100, t0),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (100 to t0Iso)),
                )
            }
            store.flushImpl = { _, _, _, _ ->
                selfFlushEntered.complete(Unit)
                releaseSelfFlush.await()
                store.pending.remove(p1)
                Repository.FlushOutcome(uploaded = listOf(p1))
            }

            coord.onNetworkAvailable()
            kotlinx.coroutines.withTimeout(5_000L) { selfFlushEntered.await() }
            // 补发 P1 期间同一 writeEpoch 产生 P2 等锁
            coord.submitVerifiedProgress(selfSession, 260, "accA")
            kotlinx.coroutines.withTimeout(5_000L) { selfP2Entered.await() }

            // P1 补发完成：共享 writeEpoch 绝不能被自身补发误撤销！
            releaseSelfFlush.complete(Unit)
            assertTrue(coord.canWrite(coord.activeSession, "accA"))
            assertEquals(t1, coord.activeSession?.remotePlayedAtMs)

            // 放行 P2 并继续提交后续进度 300s，均应畅通上传
            releaseSelfP2.complete(Unit)
            store.beforeUploadGuard = null
            coord.submitVerifiedProgress(coord.activeSession, 300, "accA")
            assertEquals(listOf(260, 300), store.uploadedItems.map { it.progressSec })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pausedFastClockConfirmedEmptyDropsPendingAlignsToPhoneAndResumesAtPhoneProgress() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val phoneIso = "2026-12-17T09:00:00.000Z"
            val fastCarIso = "2026-12-17T12:00:00.000Z"
            val phoneTs = PlaybackSync.parseIsoMs(phoneIso)!!
            val fastCarTs = PlaybackSync.parseIsoMs(fastCarIso)!!

            // 1. 首次播放 A（云端无记录），在车机快钟 3 小时下播到 55s、落盘并产生待补发 pending，随后暂停
            store.episodeProgImpl = { _, _ -> null }
            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            val s = coord.activeSession!!
            assertTrue(s.remoteConfirmedEmpty)
            engine.currentPositionMs = 55_000L
            coord.saveVerifiedLocal(s, 55_000L, 1f)
            assertTrue(store.lastPlayed!!.remoteConfirmedEmpty)
            // 模拟车机时钟偏快 3 小时
            store.lastPlayed = store.lastPlayed!!.copy(savedAt = fastCarTs)
            store.stagedPlayedAtIso = fastCarIso
            store.stagePendingProgress(epA, 55, "accA", 0L, -1, baseConfirmedEmpty = true)
            coord.requestPause()
            assertFalse(engine.isPlaying)

            // 2. 联网同步：手机已在 09:00 把 A 听到 1800s；使用真实 PlaybackSync.resolvePending 仲裁
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 1800, phoneTs),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (1800 to phoneIso)),
                    historyEpisodes = listOf(epA),
                )
            }
            store.flushImpl = { _, remoteMap, _, onConflicts ->
                val res = PlaybackSync.resolvePending(store.pendingProgress, remoteMap.orEmpty())
                val conflicts = (res.dropAsStale + res.hold).mapTo(HashSet()) { it.eid }
                if (conflicts.isNotEmpty()) onConflicts(conflicts)
                store.pending.removeAll(res.dropAsStale.toSet())
                store.uploadedItems.addAll(res.safeToUpload)
                store.pending.removeAll(res.safeToUpload.toSet())
                Repository.FlushOutcome(uploaded = res.safeToUpload, dropped = res.dropAsStale, held = res.hold)
            }
            coord.onNetworkAvailable()

            // 旧 55s pending 被丢弃且 0 上传；暂停态对账必须把播放器对齐到手机的 1800s，绝不保留 55s！
            assertTrue(store.uploadedItems.isEmpty())
            assertTrue(store.pending.isEmpty())
            assertEquals(1800_000L, engine.currentPositionMs)
            assertEquals(1800_000L, store.lastPlayed?.positionMs)
            assertEquals(phoneTs, store.lastPlayed?.remotePlayedAtMs)
            assertFalse(store.lastPlayed!!.remoteConfirmedEmpty)
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)

            // 3. 用户点击恢复播放：从手机的 1800s 续播，继续听到 1830s 上报 1830s，绝不会把 55s 覆盖到手机！
            coord.requestResume()
            assertTrue(engine.isPlaying)
            assertEquals(1800_000L, engine.currentPositionMs)
            coord.submitVerifiedProgress(coord.activeSession, 1830, "accA")
            assertEquals(listOf(1830), store.uploadedItems.map { it.progressSec })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dismissingConflictNoticesPromotesToUserOverrideSavesLocalAndAllowsWrites() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val t3 = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 1800_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1800, verified = true)

            // 1. SuggestSeekEarlier：车机在 1800s 未验证起播，手机回拖到 600s -> 弹出冲突提示（8~10s）
            val snapGate = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> snapGate.await() }
            store.episodeProgImpl = { _, _ -> throw IOException("offline") }

            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            engine.currentPositionMs = 1800_000L
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertFalse(coord.canWrite(coord.activeSession, "accA"))

            snapGate.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (600 to "2026-12-17T09:00:00.000Z")),
                ),
            )
            val seekNotice = coord.notice.value
            assertNotNull(seekNotice)
            assertTrue(seekNotice!!.action is com.ryan.xyzcar.player.SyncNotice.Action.SeekEarlier)
            assertTrue(seekNotice.durationMs in 8_000L..10_000L)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            val prevEpoch = coord.activeSession!!.writeEpoch

            // 关闭提示（等同点击提示条或 MainLayout 计时器到期调 dismissNotice(cur.id)）-> 升级 UserOverride + 新 writeEpoch + 立即落盘
            coord.dismissNotice(seekNotice.id)
            assertNull(coord.notice.value)
            val upgraded = coord.activeSession!!
            assertEquals(WriteAuthority.UserOverride, upgraded.authority)
            assertTrue(upgraded.writeEpoch > prevEpoch)
            assertTrue(coord.canWrite(upgraded, "accA"))
            assertEquals(1800_000L, store.lastPlayed?.positionMs)
            assertTrue(store.lastPlayed!!.verified)
            coord.submitVerifiedProgress(upgraded, 1820, "accA")
            assertEquals(listOf(1820), store.uploadedItems.map { it.progressSec })

            // 2. SuggestSwitchEpisode：续播 A 时手机切去听 B -> 弹出跨集提示（8~10s），关闭/超时后同样解锁 A 写入
            store.uploadedItems.clear()
            engine.pauseInternal()
            coord.onBackground()
            val switchGate = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> switchGate.await() }
            // 直接触发降级续播 A（Unverified）
            val resumeSession = coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t2, 1800)
            engine.playEpisode(epA, 1900_000L)
            coord.onForeground()
            switchGate.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epB, 1200, t3),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf(
                        "eA" to (1800 to "2026-12-17T09:00:00.000Z"),
                        "eB" to (1200 to "2026-12-17T10:00:00.000Z"),
                    ),
                ),
            )
            val switchNotice = coord.notice.value
            assertNotNull(switchNotice)
            assertTrue(switchNotice!!.action is com.ryan.xyzcar.player.SyncNotice.Action.SwitchEpisode)
            assertTrue(switchNotice.durationMs in 8_000L..10_000L)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertEquals(resumeSession.sessionId, coord.activeSession?.sessionId)
            val switchPrevEpoch = coord.activeSession!!.writeEpoch

            coord.dismissNotice(switchNotice.id)
            assertNull(coord.notice.value)
            val switchUpgraded = coord.activeSession!!
            assertEquals(WriteAuthority.UserOverride, switchUpgraded.authority)
            assertTrue(switchUpgraded.writeEpoch > switchPrevEpoch)
            assertTrue(coord.canWrite(switchUpgraded, "accA"))
            assertEquals(1900_000L, store.lastPlayed?.positionMs)
            coord.submitVerifiedProgress(switchUpgraded, 1915, "accA")
            assertEquals(listOf(1915), store.uploadedItems.map { it.progressSec })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nonConflictAndStaleNoticesNeverUpgradeAuthority() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 1800_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1800, verified = true)

            // 1. 普通信息提示（action == null）关闭时不得解锁 StayUnverified 会话
            store.episodeProgImpl = { _, _ -> throw IOException("offline") }
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, 0L),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (600 to "")), // 缺时间戳 -> StayUnverified
                )
            }
            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            coord.postMessage("同步暂不可用")
            val infoNotice = coord.notice.value
            assertNotNull(infoNotice)
            assertNull(infoNotice!!.action)
            coord.dismissNotice(infoNotice.id)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertFalse(coord.canWrite(coord.activeSession, "accA"))

            // 2. 冲突提示被传入错误 noticeId 时不清除也不升级
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (600 to "2026-12-17T09:00:00.000Z")),
                )
            }
            engine.currentPositionMs = 1800_000L
            coord.onNetworkAvailable()
            val conflict = coord.notice.value!!
            assertNotNull(conflict.action)
            coord.dismissNotice(conflict.id + 999L)
            assertNotNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            // 3. 切到新单集 B（Unverified）后，旧会话 A 的残留提示绝不能升级 B 的写权限
            val snapBGate = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> snapBGate.await() }
            coord.requestPlayEpisode(epB)
            assertEquals("eB", coord.activeSession?.eid)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            // 残留提示仍属于旧 sessionId，关闭后仅清理提示，绝不升级 B
            coord.dismissNotice(conflict.id)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            // 4. 切账号窗口内不会误升级新账号会话
            coord.onAccountChanging()
            store.activeAccountId = "accB"
            store.lastPlayed = LastPlayed(epB, 100_000L)
            coord.onAccountAttached()
            coord.dismissNotice()
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            snapBGate.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dismissedConflictCarriesObservedRemoteBaselineForOfflineRetryFlush() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val t3 = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 1800_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1800, verified = true)

            // 1. SuggestSeekEarlier：车机旧基线 T1/1800s，手机回拖到 T2/600s -> 关闭提示后携带 T2/600s
            val snapGate = CompletableDeferred<Repository.RemoteSyncSnapshot>()
            store.snapshotImpl = { _, _ -> snapGate.await() }
            store.episodeProgImpl = { _, _ -> throw IOException("offline") }

            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)
            coord.requestPlayEpisode(epA)
            engine.currentPositionMs = 1800_000L

            val remoteMapSeek = mapOf("eA" to (600 to "2026-12-17T09:00:00.000Z"))
            snapGate.complete(
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = remoteMapSeek,
                ),
            )
            val seekNotice = coord.notice.value!!
            assertTrue(seekNotice.action is com.ryan.xyzcar.player.SyncNotice.Action.SeekEarlier)

            coord.dismissNotice(seekNotice.id)
            val upgraded = coord.activeSession!!
            assertEquals(WriteAuthority.UserOverride, upgraded.authority)
            assertEquals(t2, upgraded.remotePlayedAtMs)
            assertEquals(600, upgraded.remoteProgressSec)
            assertEquals(t2, store.lastPlayed?.remotePlayedAtMs)
            assertEquals(600, store.lastPlayed?.remoteProgressSec)

            // 离线上传失败进入 pendingProgress，记录的基线应为 T2 / 600s
            store.beforeUploadGuard = { throw IOException("offline") }
            store.stagedPlayedAtIso = "2026-12-17T09:05:00.000Z"
            coord.submitVerifiedProgress(upgraded, 1820, "accA")
            assertEquals(1, store.pending.size)
            assertEquals(t2, store.pending.single().baseRemotePlayedAtMs)
            assertEquals(600, store.pending.single().baseRemoteProgressSec)

            // 恢复联网后经 PlaybackSync.resolvePending 仲裁：不得因 remoteTs(T2) > T1 被误丢弃，应安全补发
            store.beforeUploadGuard = null
            var lastResolution: PlaybackSync.PendingResolution? = null
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = remoteMapSeek,
                )
            }
            store.flushImpl = { _, knownRemoteMap, _, _ ->
                val resolved = PlaybackSync.resolvePending(store.pending.toList(), knownRemoteMap ?: emptyMap())
                lastResolution = resolved
                store.uploadedItems.addAll(resolved.safeToUpload)
                store.pending.removeAll(resolved.safeToUpload)
                store.pending.removeAll(resolved.dropAsStale)
                Repository.FlushOutcome(uploaded = resolved.safeToUpload, dropped = resolved.dropAsStale, held = resolved.hold)
            }
            coord.onNetworkAvailable()
            assertNotNull(lastResolution)
            assertTrue("expected offline progress not to be dropped", lastResolution!!.dropAsStale.isEmpty())
            assertEquals(listOf(1820), lastResolution!!.safeToUpload.map { it.progressSec })
            assertTrue(store.pending.isEmpty())
            assertEquals(listOf(1820), store.uploadedItems.map { it.progressSec })

            // 2. SuggestSwitchEpisode：当前集 eA 在远端推进到 T2/1900s，手机随后切去听 eB（T3/1200s）
            store.uploadedItems.clear()
            engine.pauseInternal()
            coord.onBackground()
            store.lastPlayed = LastPlayed(epA, 1950_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1800, verified = true)
            coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t1, 1800)
            engine.playEpisode(epA, 1950_000L)
            val remoteMapSwitch = mapOf(
                "eA" to (1900 to "2026-12-17T09:00:00.000Z"),
                "eB" to (1200 to "2026-12-17T10:00:00.000Z"),
            )
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epB, 1200, t3),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = remoteMapSwitch,
                )
            }
            coord.onForeground()
            val switchNotice = coord.notice.value!!
            assertTrue(switchNotice.action is com.ryan.xyzcar.player.SyncNotice.Action.SwitchEpisode)

            coord.dismissNotice(switchNotice.id)
            val switchUpgraded = coord.activeSession!!
            assertEquals(WriteAuthority.UserOverride, switchUpgraded.authority)
            assertEquals(t2, switchUpgraded.remotePlayedAtMs)
            assertEquals(1900, switchUpgraded.remoteProgressSec)

            // 离线暂存 eA 进度后复网补发，同样基于 eA 自身观察到的 T2/1900s 安全补发
            store.beforeUploadGuard = { throw IOException("offline") }
            store.stagedPlayedAtIso = "2026-12-17T10:05:00.000Z"
            coord.submitVerifiedProgress(switchUpgraded, 1960, "accA")
            assertEquals(1, store.pending.size)
            assertEquals(t2, store.pending.single().baseRemotePlayedAtMs)
            assertEquals(1900, store.pending.single().baseRemoteProgressSec)

            store.beforeUploadGuard = null
            lastResolution = null
            coord.onNetworkAvailable()
            assertNotNull(lastResolution)
            assertTrue(lastResolution!!.dropAsStale.isEmpty())
            assertEquals(listOf(1960), lastResolution!!.safeToUpload.map { it.progressSec })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun autoTimeoutDismissalGuardsPausedBufferingAndBackgroundedSessions() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val t3 = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!
            val t4 = PlaybackSync.parseIsoMs("2026-12-17T11:00:00.000Z")!!
            val t5 = PlaybackSync.parseIsoMs("2026-12-17T12:00:00.000Z")!!
            val initialLast = LastPlayed(epA, 1500_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1500, verified = true)
            store.lastPlayed = initialLast

            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)

            suspend fun triggerSeekConflict(remoteTs: Long, iso: String): com.ryan.xyzcar.player.SyncNotice {
                coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t1, 1500)
                engine.playEpisode(epA, 1800_000L)
                store.snapshotImpl = { _, _ ->
                    Repository.RemoteSyncSnapshot(
                        latest = PlaybackSync.RemotePlayed(epA, 600, remoteTs),
                        queriedEids = setOf("eA"),
                        rawProgressMap = mapOf("eA" to (600 to iso)),
                    )
                }
                coord.onNetworkAvailable()
                return coord.notice.value!!
            }

            // 1. 暂停态超时：仅清除提示，不升级 UserOverride，不覆写可信 LastPlayed
            val pausedNotice = triggerSeekConflict(t2, "2026-12-17T09:00:00.000Z")
            engine.pauseInternal()
            coord.dismissNotice(pausedNotice.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertEquals(initialLast, store.lastPlayed)

            // 2. 缓冲未出声态（playWhenReady=true, isPlaying=false）超时：不升级、不覆写 LastPlayed
            val bufferingNotice = triggerSeekConflict(t3, "2026-12-17T10:00:00.000Z")
            engine.playWhenReady = true
            engine.isPlaying = false
            coord.dismissNotice(bufferingNotice.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertEquals(initialLast, store.lastPlayed)

            // 3. 后台态超时：不升级、不覆写 LastPlayed
            val bgNotice = triggerSeekConflict(t4, "2026-12-17T11:00:00.000Z")
            coord.onBackground()
            coord.dismissNotice(bgNotice.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertEquals(initialLast, store.lastPlayed)

            // 4. 前台且真正出声播放中超时：自动升级 UserOverride 并持久化当前位置
            coord.onForeground()
            val fgPlayingNotice = triggerSeekConflict(t5, "2026-12-17T12:00:00.000Z")
            coord.dismissNotice(fgPlayingNotice.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.UserOverride, coord.activeSession?.authority)
            assertEquals(1800_000L, store.lastPlayed?.positionMs)
            assertEquals(t5, store.lastPlayed?.remotePlayedAtMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun syncNoticeBoundToWriteEpochAndClearedOnAuthorityChange() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val t3 = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!
            val t4 = PlaybackSync.parseIsoMs("2026-12-17T11:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 1800_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1800, verified = true)

            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)

            // 会话 S1 在 writeEpoch E1 收到冲突提示
            val s1 = coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t1, 1800)
            engine.playEpisode(epA, 1800_000L)
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (600 to "2026-12-17T09:00:00.000Z")),
                )
            }
            coord.onNetworkAvailable()
            val noticeE1 = coord.notice.value
            assertNotNull(noticeE1)
            assertEquals(s1.sessionId, noticeE1!!.sessionId)
            assertEquals(s1.writeEpoch, noticeE1.writeEpoch)

            // 同一 sessionId 经 UnlockVerified 重新变为 Verified（writeEpoch 升级为 E2）时，E1 的旧冲突提示必须被自动清理
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 1805, t3),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (1805 to "2026-12-17T10:00:00.000Z")),
                )
            }
            coord.onNetworkAvailable()
            val verifiedS1 = coord.activeSession!!
            assertEquals(s1.sessionId, verifiedS1.sessionId)
            assertEquals(WriteAuthority.Verified, verifiedS1.authority)
            assertTrue(verifiedS1.writeEpoch > s1.writeEpoch)
            assertNull(coord.notice.value)

            // 随后同一 sessionId 暂停退后台被撤销回新的 Unverified 代次 E3，恢复前台播放后再次收到冲突提示
            engine.pauseInternal()
            coord.onBackground()
            val revokedS1 = coord.activeSession!!
            assertEquals(s1.sessionId, revokedS1.sessionId)
            assertEquals(WriteAuthority.Unverified, revokedS1.authority)
            assertTrue(revokedS1.writeEpoch > verifiedS1.writeEpoch)

            engine.playEpisode(epA, 1805_000L)
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 500, t4),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (500 to "2026-12-17T11:00:00.000Z")),
                )
            }
            coord.onForeground()

            // 旧代次 E1 的 noticeId 无法关闭或解锁新代次 E3
            val noticeE3 = coord.notice.value!!
            assertEquals(revokedS1.writeEpoch, noticeE3.writeEpoch)
            assertTrue(noticeE3.writeEpoch > noticeE1.writeEpoch)
            coord.dismissNotice(noticeE1.id)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)
            assertEquals(noticeE3.id, coord.notice.value?.id)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun skippedAutoTimeoutResetsNotifiedConflictKeyAndRepromptsOnForegroundAndResume() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            store.lastPlayed = LastPlayed(epA, 1500_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1500, verified = true)

            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)

            // 1. 后台态超时跳过 UserOverride：必须重置 notifiedConflictKey，回前台对同一远端时间戳重新弹出提示
            coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t1, 1500)
            engine.playEpisode(epA, 1800_000L)
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (600 to "2026-12-17T09:00:00.000Z")),
                )
            }
            coord.onNetworkAvailable()
            val bgNotice = coord.notice.value
            assertNotNull(bgNotice)
            coord.onBackground()
            coord.dismissNotice(bgNotice!!.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            // 回到前台且保持同一远端时间戳 t2：应重新弹出冲突提示，随后前台播放超时可正常升级 UserOverride
            coord.onForeground()
            val repromptedFg = coord.notice.value
            assertNotNull("returning to foreground should re-prompt same conflict after skipped timeout", repromptedFg)
            assertTrue(repromptedFg!!.id > bgNotice.id)
            assertTrue(repromptedFg.action is com.ryan.xyzcar.player.SyncNotice.Action.SeekEarlier)

            // 2. 暂停态超时跳过 UserOverride：同样重置 notifiedConflictKey，恢复播放后对同一远端时间戳重新弹出并解锁
            engine.pauseInternal()
            coord.dismissNotice(repromptedFg.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.Unverified, coord.activeSession?.authority)

            engine.playCurrent(resetToZero = false)
            coord.onNetworkAvailable()
            val repromptedResume = coord.notice.value
            assertNotNull("resuming playback should re-prompt same conflict after skipped timeout", repromptedResume)
            assertTrue(repromptedResume!!.id > repromptedFg.id)

            coord.dismissNotice(repromptedResume.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.UserOverride, coord.activeSession?.authority)
            assertTrue(coord.canWrite(coord.activeSession, "accA"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dismissedSwitchConflictPreservesConfirmedEmptyBaselineAgainstFastCarClock() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val epB = ep("eB")
            val tPhoneB = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val tPhoneAIso = "2026-12-17T09:30:00.000Z"
            val tPhoneA = PlaybackSync.parseIsoMs(tPhoneAIso)!!
            val fastCarIso = "2026-12-17T12:30:00.000Z"

            // 车机本地续播 A（从未查到云端记录），全量对账查证 A 在服务端确实无记录，同时手机播了 B -> SuggestSwitchEpisode
            store.lastPlayed = LastPlayed(epA, 120_000L, savedAt = 0L, remotePlayedAtMs = 0L, remoteProgressSec = -1, verified = false)

            val coord = newCoord(store, scope)
            coord.onForeground()
            coord.attachEngine(engine)
            coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, 0L, -1)
            engine.playEpisode(epA, 120_000L)
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epB, 900, tPhoneB),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf("eB" to (900 to "2026-12-17T09:00:00.000Z")),
                )
            }
            coord.onNetworkAvailable()

            val switchNotice = coord.notice.value
            assertNotNull(switchNotice)
            assertTrue(switchNotice!!.action is com.ryan.xyzcar.player.SyncNotice.Action.SwitchEpisode)
            assertTrue(switchNotice.currentRemoteConfirmedEmpty)

            // 关闭跨集切换提示 -> UserOverride 必须保留 remoteConfirmedEmpty = true（remotePlayedAtMs == 0L）
            coord.dismissNotice(switchNotice.id)
            val upgraded = coord.activeSession!!
            assertEquals(WriteAuthority.UserOverride, upgraded.authority)
            assertEquals(0L, upgraded.remotePlayedAtMs)
            assertTrue(upgraded.remoteConfirmedEmpty)
            assertTrue(store.lastPlayed!!.remoteConfirmedEmpty)

            // 车机时钟比手机快 3 小时，离线暂存 A 进度 -> pendingProgress 携带 baseConfirmedEmpty = true
            store.beforeUploadGuard = { throw IOException("offline") }
            store.stagedPlayedAtIso = fastCarIso
            coord.submitVerifiedProgress(upgraded, 180, "accA")
            assertEquals(1, store.pending.size)
            assertTrue(store.pending.single().baseConfirmedEmpty)

            // 复网时手机已在 09:30（墙钟早于车机快钟 12:30）播放了 A 到 1500s -> resolvePending 必须丢弃车机离线进度，不得覆盖手机
            store.beforeUploadGuard = null
            var lastResolution: PlaybackSync.PendingResolution? = null
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 1500, tPhoneA),
                    queriedEids = setOf("eA", "eB"),
                    rawProgressMap = mapOf(
                        "eA" to (1500 to tPhoneAIso),
                        "eB" to (900 to "2026-12-17T09:00:00.000Z"),
                    ),
                )
            }
            store.flushImpl = { _, knownRemoteMap, _, _ ->
                val resolved = PlaybackSync.resolvePending(store.pending.toList(), knownRemoteMap ?: emptyMap())
                lastResolution = resolved
                store.uploadedItems.addAll(resolved.safeToUpload)
                store.pending.removeAll(resolved.safeToUpload)
                store.pending.removeAll(resolved.dropAsStale)
                Repository.FlushOutcome(uploaded = resolved.safeToUpload, dropped = resolved.dropAsStale, held = resolved.hold)
            }
            coord.onNetworkAvailable()
            assertNotNull(lastResolution)
            assertTrue(lastResolution!!.safeToUpload.isEmpty())
            assertEquals(listOf(180), lastResolution!!.dropAsStale.map { it.progressSec })
            assertTrue(store.uploadedItems.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun foregroundTrackedBeforeFirstLoginEnablesAutoTimeoutAfterLogin() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val epA = ep("eA")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!

            // 首次冷启动未登录时 MainActivity.onStart() 调用 onForeground()：不发同步请求，但记录前台状态
            store.isLoggedIn = false
            store.activeAccountId = null
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)
            coord.onForeground()
            assertEquals(0, store.snapshotCalls)

            // 登录完成后（无 Activity 重启）直接进入账号并播放遇到冲突，自动超时应正常升级 UserOverride
            store.isLoggedIn = true
            store.activeAccountId = "accA"
            coord.onAccountAttached()
            store.lastPlayed = LastPlayed(epA, 1500_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1500, verified = true)
            coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t1, 1500)
            engine.playEpisode(epA, 1800_000L)
            store.snapshotImpl = { _, _ ->
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (600 to "2026-12-17T09:00:00.000Z")),
                )
            }
            coord.onNetworkAvailable()

            val notice = coord.notice.value
            assertNotNull(notice)
            coord.dismissNotice(notice!!.id, userInitiated = false)
            assertNull(coord.notice.value)
            assertEquals(WriteAuthority.UserOverride, coord.activeSession?.authority)
            assertTrue(coord.canWrite(coord.activeSession, "accA"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun requestResumeMeetsPlayGateBudgetWhileMarkPlayedIsStalled() = runBlocking {
        val markInFlight = java.util.concurrent.CountDownLatch(1)
        val releaseMark = java.util.concurrent.CountDownLatch(1)
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse = when (request.path) {
                "/v1/episode-played/create" -> {
                    markInFlight.countDown()
                    releaseMark.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    okhttp3.mockwebserver.MockResponse().setBody("{}")
                }
                "/v1/episode-played/list-history" -> okhttp3.mockwebserver.MockResponse().setBody(
                    """{"data":[{"episode":{"eid":"eA","pid":"p-eA","title":"单集-eA","duration":3600,"enclosure":{"url":"https://cdn.example/eA.m4a"}}}]}""",
                )
                "/v1/playback-progress/list" -> {
                    val body = request.body.readUtf8()
                    if (body.contains("\"eA\"")) {
                        okhttp3.mockwebserver.MockResponse().setBody(
                            """{"data":[{"eid":"eA","pid":"p-eA","progress":600,"playedAt":"2026-12-17T08:00:00.000Z"}]}""",
                        )
                    } else {
                        okhttp3.mockwebserver.MockResponse().setBody("""{"data":[]}""")
                    }
                }
                "/v1/playback-progress/update" -> okhttp3.mockwebserver.MockResponse().setBody("{}")
                else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
            }
        }
        server.start()

        val mainExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val memKv = object : com.ryan.xyzcar.data.KeyValue {
                private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
                override fun get(key: String): String? = map[key]
                override fun put(vararg pairs: Pair<String, String?>) {
                    pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                }
            }
            val accounts = com.ryan.xyzcar.data.AccountStore(memKv).apply { save("tok", "ref") }
            val local = object : com.ryan.xyzcar.data.RepoLocalStore {
                private val queues = HashMap<String, List<PendingProgress>>()
                override val pendingProgress: List<PendingProgress>
                    @Synchronized get() = queues[accounts.activeId].orEmpty()
                override var recentSearches: List<String> = emptyList()
                override var autoRejected: List<String> = emptyList()
                override var autoFresh: Boolean = false
                override var queue: List<Episode> = emptyList()
                @Synchronized
                override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) {
                    queues[id] = change(queues[id].orEmpty())
                }
                @Synchronized
                override fun dropAccount(id: String) { queues.remove(id) }
                override fun putCache(key: String, value: String) = Unit
                override fun getCache(key: String): Pair<String, Long>? = null
            }
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(com.ryan.xyzcar.data.api.XyzApi(accounts, base = base, webBase = base), local, accounts)
            val acc = accounts.activeId!!
            val epA = ep("eA")
            val epHist = ep("eHist")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            repo.stagePendingProgress(ep("ePend"), 120, acc, 0L, -1)

            var lastPlayedHolder: LastPlayed? = LastPlayed(epA, 600_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 600, verified = true)
            val store = object : PlaybackCoordinator.Store {
                override val isLoggedIn get() = repo.isLoggedIn
                override val isDemo get() = repo.demo
                override val activeAccountId get() = repo.accountId
                override var lastPlayed: LastPlayed?
                    get() = lastPlayedHolder
                    set(v) { lastPlayedHolder = v }
                override val pendingProgress get() = local.pendingProgress
                override val speed = 1f
                override suspend fun ensurePlayable(ep: Episode, fast: Boolean) = ep
                override suspend fun episodeRemoteProgressFast(ep: Episode, account: String?) = repo.episodeRemoteProgressFast(ep, account)
                override suspend fun remoteSyncSnapshot(currentEid: String?, account: String?) = repo.remoteSyncSnapshot(currentEid, account)
                override suspend fun reconcileAndFlushPending(
                    account: String?,
                    knownRemoteMap: Map<String, Pair<Int, String>>?,
                    knownQueriedEids: Set<String>?,
                    onConflicts: (Set<String>) -> Unit,
                ) = repo.reconcileAndFlushPending(account, knownRemoteMap, knownQueriedEids, onConflicts)
                override fun stagePendingProgress(
                    ep: Episode,
                    progressSec: Int,
                    account: String?,
                    baseRemotePlayedAtMs: Long,
                    baseRemoteProgressSec: Int,
                    baseConfirmedEmpty: Boolean,
                ) = repo.stagePendingProgress(ep, progressSec, account, baseRemotePlayedAtMs, baseRemoteProgressSec, baseConfirmedEmpty)
                override suspend fun uploadVerifiedProgress(item: PendingProgress, account: String?, guard: () -> Boolean) =
                    repo.uploadVerifiedProgress(item, account, guard)
                override suspend fun markPlayed(ep: Episode, account: String?, guard: () -> Boolean) =
                    repo.markPlayed(ep, account, guard)
                override fun recordLocalProgress(eid: String, progressSec: Int, durationSec: Int, finished: Boolean, manualOverride: Boolean) =
                    repo.recordLocalProgress(eid, progressSec, durationSec, finished, manualOverride)
                override fun resetHistoryMark(account: String?) = repo.resetHistoryMark(account)
                override fun invalidateProgressCaches() { repo.invalidateProgressCaches() }
            }

            val engine = FakeEngine()
            val coord = PlaybackCoordinator(
                store = store,
                ioScope = ioScope,
                mainScope = mainScope,
                retryDelaysMs = longArrayOf(5_000L),
            )
            coord.attachEngine(engine)

            // Start a stalled markPlayed call (5s delay) before requesting resume
            val markJob = ioScope.launch { repo.markPlayed(epHist, acc) }
            assertTrue("markPlayed should reach MockWebServer", markInFlight.await(3, java.util.concurrent.TimeUnit.SECONDS))

            val t0 = System.nanoTime()
            coord.requestResume()
            kotlinx.coroutines.withTimeout(PlaybackCoordinator.PLAY_GATE_TIMEOUT_MS) {
                while (!engine.isPlaying) delay(10)
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("requestResume took ${elapsedMs}ms, expected < ${PlaybackCoordinator.PLAY_GATE_TIMEOUT_MS}ms", elapsedMs < PlaybackCoordinator.PLAY_GATE_TIMEOUT_MS)
            assertEquals("eA", engine.currentEid)
            assertEquals(WriteAuthority.Verified, coord.activeSession?.authority)
            assertTrue(local.pendingProgress.isEmpty())
            assertEquals("markPlayed should still be stalled on server", 1L, releaseMark.count)
            markJob.cancel()
        } finally {
            releaseMark.countDown()
            ioScope.cancel()
            mainScope.cancel()
            mainExecutor.shutdownNow()
            server.shutdown()
        }
    }

    @Test
    fun switchingToNewlyVerifiedEpisodeDuringPendingBackfillDoesNotRevokeWriteAuthority() = runBlocking {
        val mainExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val oldBackfillInFlight = java.util.concurrent.CountDownLatch(1)
        val releaseOldBackfill = java.util.concurrent.CountDownLatch(1)
        val uploadedEids = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val body = request.body.readUtf8()
                return when (request.path) {
                    "/v1/episode-played/list-history" -> okhttp3.mockwebserver.MockResponse().setBody(
                        """{"data":[{"episode":{"eid":"eA","pid":"p-eA","title":"单集-eA","duration":3600,"enclosure":{"url":"https://cdn.example/eA.m4a"}}}]}""",
                    )
                    "/v1/playback-progress/list" -> when {
                        body.contains("\"eOld\"") -> {
                            oldBackfillInFlight.countDown()
                            releaseOldBackfill.await(10, java.util.concurrent.TimeUnit.SECONDS)
                            okhttp3.mockwebserver.MockResponse().setBody(
                                """{"data":[{"eid":"eOld","pid":"p-eOld","progress":80,"playedAt":"2026-12-17T08:00:00.000Z"}]}""",
                            )
                        }
                        body.contains("\"eB\"") -> okhttp3.mockwebserver.MockResponse().setBody(
                            """{"data":[{"eid":"eB","pid":"p-eB","progress":300,"playedAt":"2026-12-17T08:00:00.000Z"}]}""",
                        )
                        else -> okhttp3.mockwebserver.MockResponse().setBody(
                            """{"data":[{"eid":"eA","pid":"p-eA","progress":600,"playedAt":"2026-12-17T08:00:00.000Z"}]}""",
                        )
                    }
                    "/v1/playback-progress/update" -> {
                        if (body.contains("\"eOld\"")) uploadedEids += "eOld"
                        if (body.contains("\"eB\"")) uploadedEids += "eB"
                        okhttp3.mockwebserver.MockResponse().setBody("{}")
                    }
                    "/v1/episode-played/create" -> okhttp3.mockwebserver.MockResponse().setBody("{}")
                    else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val memKv = object : com.ryan.xyzcar.data.KeyValue {
                private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
                override fun get(key: String): String? = map[key]
                override fun put(vararg pairs: Pair<String, String?>) {
                    pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                }
            }
            val accounts = com.ryan.xyzcar.data.AccountStore(memKv).apply { save("tok", "ref") }
            val local = object : com.ryan.xyzcar.data.RepoLocalStore {
                private val queues = HashMap<String, List<PendingProgress>>()
                override val pendingProgress: List<PendingProgress>
                    @Synchronized get() = queues[accounts.activeId].orEmpty()
                override var recentSearches: List<String> = emptyList()
                override var autoRejected: List<String> = emptyList()
                override var autoFresh: Boolean = false
                override var queue: List<Episode> = emptyList()
                @Synchronized
                override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) {
                    queues[id] = change(queues[id].orEmpty())
                }
                @Synchronized
                override fun dropAccount(id: String) { queues.remove(id) }
                override fun putCache(key: String, value: String) = Unit
                override fun getCache(key: String): Pair<String, Long>? = null
            }
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(com.ryan.xyzcar.data.api.XyzApi(accounts, base = base, webBase = base), local, accounts)
            val acc = accounts.activeId!!
            val epA = ep("eA")
            val epB = ep("eB")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            // Existing offline pending for eOld (not in history snapshot -> triggers backfill query under uploadLock)
            repo.stagePendingProgress(ep("eOld"), 100, acc, t1, 80)

            var lastPlayedHolder: LastPlayed? = LastPlayed(epA, 600_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 600, verified = true)
            val store = object : PlaybackCoordinator.Store {
                override val isLoggedIn get() = repo.isLoggedIn
                override val isDemo get() = repo.demo
                override val activeAccountId get() = repo.accountId
                override var lastPlayed: LastPlayed?
                    get() = lastPlayedHolder
                    set(v) { lastPlayedHolder = v }
                override val pendingProgress get() = local.pendingProgress
                override val speed = 1f
                override suspend fun ensurePlayable(ep: Episode, fast: Boolean) = ep
                override suspend fun episodeRemoteProgressFast(ep: Episode, account: String?) = repo.episodeRemoteProgressFast(ep, account)
                override suspend fun remoteSyncSnapshot(currentEid: String?, account: String?) = repo.remoteSyncSnapshot(currentEid, account)
                override suspend fun reconcileAndFlushPending(
                    account: String?,
                    knownRemoteMap: Map<String, Pair<Int, String>>?,
                    knownQueriedEids: Set<String>?,
                    onConflicts: (Set<String>) -> Unit,
                ) = repo.reconcileAndFlushPending(account, knownRemoteMap, knownQueriedEids, onConflicts)
                override fun stagePendingProgress(
                    ep: Episode,
                    progressSec: Int,
                    account: String?,
                    baseRemotePlayedAtMs: Long,
                    baseRemoteProgressSec: Int,
                    baseConfirmedEmpty: Boolean,
                ) = repo.stagePendingProgress(ep, progressSec, account, baseRemotePlayedAtMs, baseRemoteProgressSec, baseConfirmedEmpty)
                override suspend fun uploadVerifiedProgress(item: PendingProgress, account: String?, guard: () -> Boolean) =
                    repo.uploadVerifiedProgress(item, account, guard)
                override suspend fun markPlayed(ep: Episode, account: String?, guard: () -> Boolean) =
                    repo.markPlayed(ep, account, guard)
                override fun recordLocalProgress(eid: String, progressSec: Int, durationSec: Int, finished: Boolean, manualOverride: Boolean) =
                    repo.recordLocalProgress(eid, progressSec, durationSec, finished, manualOverride)
                override fun resetHistoryMark(account: String?) = repo.resetHistoryMark(account)
                override fun invalidateProgressCaches() { repo.invalidateProgressCaches() }
            }

            val engine = FakeEngine()
            val coord = PlaybackCoordinator(
                store = store,
                ioScope = ioScope,
                mainScope = mainScope,
                retryDelaysMs = longArrayOf(5_000L),
            )
            kotlinx.coroutines.withContext(mainDispatcher) {
                coord.attachEngine(engine)
                coord.onForeground()
            }

            // 1. Full sync is now holding per-account uploadLock while backfilling eOld
            assertTrue("eOld backfill query should be in flight", oldBackfillInFlight.await(3, java.util.concurrent.TimeUnit.SECONDS))

            // 2. While eOld backfill is in flight, user switches to unqueried eB and passes single-episode fast verification
            kotlinx.coroutines.withContext(mainDispatcher) { coord.requestPlayEpisode(epB) }
            kotlinx.coroutines.withTimeout(3_000L) {
                while (coord.activeSession?.eid != "eB" || coord.activeSession?.authority != WriteAuthority.Verified) {
                    delay(10)
                }
            }

            // 3. Verified eB produces new progress into pending and queues uploadVerifiedProgress behind uploadLock
            kotlinx.coroutines.withContext(mainDispatcher) {
                coord.submitVerifiedProgress(coord.activeSession, 360, acc)
            }
            assertTrue("eB pending progress should be staged while eOld backfill is in flight", local.pendingProgress.any { it.eid == "eB" })

            val syncVersionBefore = coord.syncVersion.value
            // 4. Release eOld backfill -> full sync completes; eB must NOT be put into held or revoked, and must upload cleanly
            releaseOldBackfill.countDown()
            kotlinx.coroutines.withTimeout(5_000L) {
                while (coord.syncVersion.value <= syncVersionBefore || local.pendingProgress.isNotEmpty() || "eOld" !in uploadedEids || "eB" !in uploadedEids) {
                    delay(10)
                }
            }
            // Wait for mainScope post-flush callbacks to settle
            kotlinx.coroutines.withContext(mainDispatcher) {
                assertEquals("eB", coord.activeSession?.eid)
                assertEquals("eB must keep Verified authority after eOld backfill finishes", WriteAuthority.Verified, coord.activeSession?.authority)
            }
            assertTrue("eOld should be uploaded", "eOld" in uploadedEids)
            assertTrue("eB should be uploaded after uploadLock releases", "eB" in uploadedEids)
            assertTrue("pending queue should drain completely", local.pendingProgress.isEmpty())
        } finally {
            releaseOldBackfill.countDown()
            ioScope.cancel()
            mainScope.cancel()
            mainExecutor.shutdownNow()
            server.shutdown()
        }
    }

    @Test
    fun setEpisodePlayedMarkPlayedUploadsAndMarksPlayed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            val target = ep("e1", durationSec = 2400)
            coord.setEpisodePlayed(target, played = true)

            assertEquals(1, store.localProgressLog.size)
            assertEquals(FakeStore.LocalProgressCall("e1", 2400, 2400, finished = true, manualOverride = true), store.localProgressLog.last())
            assertTrue(store.invalidateCachesCalls > 0)
            assertEquals(1, store.uploadedItems.size)
            assertEquals("e1", store.uploadedItems.single().eid)
            assertEquals(2400, store.uploadedItems.single().progressSec)
            assertEquals(listOf("e1" to "accA"), store.markedPlayedEids)
            assertTrue(store.pending.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedMarkUnplayedClearsWithoutMarkPlayed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            val target = ep("e1", durationSec = 2400).copy(progressSec = 2400, finished = true)
            coord.setEpisodePlayed(target, played = false)

            assertEquals(FakeStore.LocalProgressCall("e1", 0, 2400, finished = false, manualOverride = true), store.localProgressLog.last())
            assertEquals(1, store.uploadedItems.size)
            assertEquals(0, store.uploadedItems.single().progressSec)
            assertTrue("marking unplayed must not call markPlayed", store.markedPlayedEids.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedPausesAndResetsCurrentlyPlayingEpisode() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            val epA = ep("eA", durationSec = 1800)
            coord.requestPlayEpisode(epA)
            assertTrue(engine.isPlaying)
            assertEquals("eA", engine.currentEid)

            coord.setEpisodePlayed(epA, played = true)

            assertFalse("currently playing episode must be paused", engine.isPlaying)
            assertTrue(engine.pauseSilentCalls > 0)
            assertEquals(1800_000L, engine.currentPositionMs)
            assertEquals(1800_000L, store.lastPlayed?.positionMs)
            assertTrue(store.lastPlayed?.episode?.finished == true)
            assertEquals(WriteAuthority.UserOverride, coord.activeSession?.authority)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedFetchesDurationViaEnsurePlayableWhenZero() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            var ensureCalls = 0
            store.ensurePlayableImpl = { e ->
                ensureCalls++
                e.copy(durationSec = 1500)
            }
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            val zeroDur = ep("eZero", durationSec = 0)
            coord.setEpisodePlayed(zeroDur, played = true)

            assertEquals(1, ensureCalls)
            assertEquals(FakeStore.LocalProgressCall("eZero", 1500, 1500, finished = true, manualOverride = true), store.localProgressLog.last())
            assertEquals(1500, store.uploadedItems.single().progressSec)
            assertEquals(listOf("eZero" to "accA"), store.markedPlayedEids)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedOfflineRetainsStagedPendingProgress() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            store.uploadShouldSucceed = false
            val engine = FakeEngine()
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            val target = ep("eOff", durationSec = 2000)
            var result: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(target, played = true) { result = it }

            assertEquals(PlaybackCoordinator.ManualPlayedResult.QueuedOffline, result)
            assertEquals(FakeStore.LocalProgressCall("eOff", 2000, 2000, finished = true, manualOverride = true), store.localProgressLog.last())
            assertTrue(store.uploadedItems.isEmpty())
            assertTrue(store.markedPlayedEids.isEmpty())
            assertEquals(1, store.pending.size)
            assertEquals("eOff", store.pending.single().eid)
            assertEquals(2000, store.pending.single().progressSec)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedPreservesKnownBaselineUnderFastCarClockSkew() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            store.uploadShouldSucceed = false
            val engine = FakeEngine()
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            val t1Iso = "2026-12-17T08:00:00.000Z"
            val phoneIso = "2026-12-17T09:00:00.000Z"
            val fastCarIso = "2026-12-17T12:00:00.000Z" // 车机时钟比手机快 3 小时
            val t1 = PlaybackSync.parseIsoMs(t1Iso)!!
            store.stagedPlayedAtIso = fastCarIso

            // 1. 活跃会话带已知远端基线 (t1, 1800s) -> 离线标记未听 -> 手机听到 600s -> 联网仲裁丢弃旧 pending，绝不覆写手机
            val epA = ep("eA", durationSec = 1800).copy(progressSec = 1800, finished = true)
            coord.bindVerifiedSession(epA, PlaybackSync.PlayOrigin.ExplicitEpisode, t1, 1800)
            coord.setEpisodePlayed(epA, played = false)
            val stagedA = store.pending.single { it.eid == "eA" }
            assertEquals(t1, stagedA.baseRemotePlayedAtMs)
            assertEquals(1800, stagedA.baseRemoteProgressSec)
            val resolvedA = PlaybackSync.resolvePending(listOf(stagedA), mapOf("eA" to (600 to phoneIso)))
            assertTrue("stale offline unplayed must not overwrite phone progress", resolvedA.safeToUpload.isEmpty())
            assertEquals(listOf(stagedA), resolvedA.dropAsStale)

            // 2. 非活跃单集但 Repository 已知远端基线 (t1, 1800s) -> 同样复用远端基线
            store.pending.clear()
            val epB = ep("eB", durationSec = 1800).copy(progressSec = 1800, finished = true)
            store.knownBaselines["eB"] = Repository.RemoteBaseline(playedAtMs = t1, progressSec = 1800, confirmedEmpty = false)
            coord.setEpisodePlayed(epB, played = false)
            val stagedB = store.pending.single { it.eid == "eB" }
            assertEquals(t1, stagedB.baseRemotePlayedAtMs)
            assertEquals(1800, stagedB.baseRemoteProgressSec)
            val resolvedB = PlaybackSync.resolvePending(listOf(stagedB), mapOf("eB" to (600 to phoneIso)))
            assertTrue(resolvedB.safeToUpload.isEmpty())
            assertEquals(listOf(stagedB), resolvedB.dropAsStale)

            // 3. 无时间戳基线但有已知原进度 1800s -> 兜底携带 baseRemoteProgressSec=1800，手机播到 600s 时触发 baseConflict 保护
            store.pending.clear()
            val epC = ep("eC", durationSec = 1800).copy(progressSec = 1800, finished = true)
            coord.setEpisodePlayed(epC, played = false)
            val stagedC = store.pending.single { it.eid == "eC" }
            assertEquals(0L, stagedC.baseRemotePlayedAtMs)
            assertEquals(1800, stagedC.baseRemoteProgressSec)
            val resolvedC = PlaybackSync.resolvePending(listOf(stagedC), mapOf("eC" to (600 to phoneIso)))
            assertTrue(resolvedC.safeToUpload.isEmpty())
            assertEquals(listOf(stagedC), resolvedC.dropAsStale)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedMetadataAndStageFailuresAbortWithoutMutatingOrMarkingPlayed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            // 1. 缺时长且补全失败 -> 返回 Failed，绝不写出 progressSec=0 & finished=true，也不调 markPlayed
            val zeroDur = ep("eNoDur", durationSec = 0)
            var res1: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(zeroDur, played = true) { res1 = it }
            assertEquals(PlaybackCoordinator.ManualPlayedResult.Failed, res1)
            assertTrue(store.localProgressLog.isEmpty())
            assertTrue(store.uploadedItems.isEmpty())
            assertTrue(store.markedPlayedEids.isEmpty())

            // 2. 缺 pid 且补全失败 -> 登录态返回 Failed，绝不提交本地状态也不调 markPlayed
            val noPid = ep("eNoPid", durationSec = 1800).copy(pid = "")
            var res2: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(noPid, played = true) { res2 = it }
            assertEquals(PlaybackCoordinator.ManualPlayedResult.Failed, res2)
            assertTrue(store.localProgressLog.isEmpty())
            assertTrue(store.markedPlayedEids.isEmpty())

            // 3. stagePendingProgress 返回 null -> 返回 Failed，绝不误报成功也不调 markPlayed
            store.stageShouldFail = true
            val validEp = ep("eStageFail", durationSec = 1800)
            var res3: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(validEp, played = true) { res3 = it }
            assertEquals(PlaybackCoordinator.ManualPlayedResult.Failed, res3)
            assertTrue(store.localProgressLog.isEmpty())
            assertTrue(store.markedPlayedEids.isEmpty())

            // 4. 正常成功时返回 Synced
            store.stageShouldFail = false
            var res4: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(validEp, played = true) { res4 = it }
            assertEquals(PlaybackCoordinator.ManualPlayedResult.Synced, res4)
            assertEquals(listOf("eStageFail" to "accA"), store.markedPlayedEids)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedStaleMetadataFetchCancelledByConcurrentPlayOrSeek() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val metaGate = CompletableDeferred<Episode>()
            store.ensurePlayableImpl = { e ->
                if (e.durationSec <= 0) metaGate.await() else e
            }
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            // 1. 发起需要补全元数据的标记请求
            val incomplete = ep("eRace", durationSec = 0)
            var result: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(incomplete, played = true) { result = it }

            // 2. 补全在途期间用户主动点播并拖动同一集
            val playable = ep("eRace", durationSec = 1800)
            coord.requestPlayEpisode(playable)
            assertTrue(engine.isPlaying)
            engine.currentPositionMs = 420_000L
            coord.onUserSeek("eRace", 420_000L)
            val pausesBefore = engine.pauseCalls

            // 3. 迟到的旧元数据补全返回 -> 必须被单集操作代次拦截，绝不暂停、绝不重置位置、绝不写入标记
            metaGate.complete(playable)
            assertNull(result)
            assertTrue("stale toggle callback must not pause active playback", engine.isPlaying)
            assertEquals(pausesBefore, engine.pauseCalls)
            assertEquals(0, engine.pauseSilentCalls)
            assertEquals(420_000L, engine.currentPositionMs)
            assertTrue(store.localProgressLog.isEmpty())
            assertTrue(store.uploadedItems.isEmpty())
            assertTrue(store.markedPlayedEids.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedPausesSilentlyWithoutPauseCallbackOverwritingStagedProgress() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            val epA = ep("ePlaying", durationSec = 1800)
            coord.requestPlayEpisode(epA)
            engine.currentPositionMs = 300_000L
            assertTrue(engine.isPlaying)

            // 模拟真实 ExoPlayer.pause() 触发 onIsPlayingChanged(false) -> saveAndReport(force = true) 用旧位置 300s 覆写 pending
            engine.onNonSilentPause = {
                val oldSec = (engine.currentPositionMs / 1000L).toInt()
                coord.submitVerifiedProgress(coord.activeSession, oldSec, "accA")
            }

            var result: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(epA, played = false) { result = it }

            assertEquals(PlaybackCoordinator.ManualPlayedResult.Synced, result)
            assertFalse("episode must be paused", engine.isPlaying)
            assertEquals("must not trigger non-silent pauseInternal", 0, engine.pauseCalls)
            assertTrue("must use silent pause", engine.pauseSilentCalls > 0)
            assertEquals(0L, engine.currentPositionMs)
            assertEquals(listOf(0), store.uploadedItems.map { it.progressSec })
            assertEquals(FakeStore.LocalProgressCall("ePlaying", 0, 1800, finished = false, manualOverride = true), store.localProgressLog.last())
            assertTrue(store.pending.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setEpisodePlayedLateMetadataForEpisodeADoesNotCancelPlayEpisodeB() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = FakeStore()
            val engine = FakeEngine()
            val metaGateA = CompletableDeferred<Episode>()
            val progGateB = CompletableDeferred<Pair<Int, Long>?>()
            val epA = ep("eA", durationSec = 1800)
            val epB = ep("eB", durationSec = 2400)
            store.ensurePlayableImpl = { e ->
                if (e.eid == "eA" && e.durationSec <= 0) metaGateA.await() else e
            }
            store.episodeProgImpl = { e, _ ->
                if (e.eid == "eB") progGateB.await() else null
            }
            val coord = newCoord(store, scope)
            coord.attachEngine(engine)

            // 1. 当前正在播放 A
            coord.requestPlayEpisode(epA)
            assertEquals("eA", engine.currentEid)
            assertTrue(engine.isPlaying)

            // 2. 发起需要异步补全元数据的 A 集标记已听
            var resultA: PlaybackCoordinator.ManualPlayedResult? = null
            coord.setEpisodePlayed(epA.copy(durationSec = 0), played = true) { resultA = it }

            // 3. A 补全在途期间，用户点播 B（B 正在解析进度，此时引擎上仍停留在 A）
            coord.requestPlayEpisode(epB)
            assertEquals("eA", engine.currentEid)

            // 4. A 的元数据补全返回 -> 必须正常完成 A 的标记，且绝不递增全局 intentId 取消正在解析的 B
            metaGateA.complete(epA)
            assertEquals(PlaybackCoordinator.ManualPlayedResult.Synced, resultA)
            assertEquals(listOf(1800), store.uploadedItems.map { it.progressSec })

            // 5. B 解析返回 -> B 正常起播，未被 A 的迟到回调取消
            progGateB.complete(null)
            assertEquals("eB", engine.currentEid)
            assertTrue("episode B must start playing", engine.isPlaying)
            assertEquals("eB", coord.activeSession?.eid)
        } finally {
            scope.cancel()
        }
    }
}
