package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.DemoData
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.ui.screens.shouldShowPodcastUnplayedEmpty
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSyncTest {
    private fun ep(id: String, durationSec: Int = 3600, finished: Boolean = false) =
        Episode(eid = id, pid = "p-$id", title = "单集-$id", podcastTitle = "节目-$id", durationSec = durationSec, audioUrl = "https://a.example/$id.m4a", finished = finished)

    @Test
    fun pickLatestChoosesMostRecentPlayedAtAcrossHistory() {
        val e1 = ep("e1")
        val e2 = ep("e2")
        val e3 = ep("e3")
        val latest = PlaybackSync.pickLatest(
            history = listOf(e1, e2, e3),
            progressMap = mapOf(
                "e1" to (500 to "2026-12-13T10:00:00.000Z"),
                "e2" to (1080 to "2026-12-14T01:23:11.371Z"),
                "e3" to (300 to "2026-12-12T08:00:00.000Z"),
            ),
        )!!
        assertEquals("e2", latest.episode.eid)
        assertEquals(1080, latest.progressSec)
        assertEquals(PlaybackSync.parseIsoMs("2026-12-14T01:23:11.371Z"), latest.playedAtMs)
    }

    @Test
    fun pickLatestFallsBackToFirstHistoryWhenProgressMissing() {
        val e1 = ep("e1")
        val latest = PlaybackSync.pickLatest(listOf(e1), emptyMap())!!
        assertEquals("e1", latest.episode.eid)
        assertEquals(0, latest.progressSec)
    }

    @Test
    fun filterListeningReturnsAllInProgressSortedByPlayedAtDesc() {
        val e1 = ep("e1", durationSec = 3600) // 在听 30%，最新
        val e2 = ep("e2", durationSec = 3600) // 在听 50%，次新
        val e3 = ep("e3", durationSec = 3600) // 已听完（剩 10 秒）
        val e4 = ep("e4", durationSec = 3600, finished = true) // 标记已听完
        val e5 = ep("e5", durationSec = 3600) // 进度为 0（未开始）
        val list = PlaybackSync.filterListening(
            history = listOf(e3, e2, e1, e4, e5, e1),
            progressMap = mapOf(
                "e1" to (1080 to "2026-12-14T02:00:00.000Z"),
                "e2" to (1800 to "2026-12-14T01:00:00.000Z"),
                "e3" to (3590 to "2026-12-14T03:00:00.000Z"),
                "e4" to (1200 to "2026-12-14T02:30:00.000Z"),
                "e5" to (0 to "2026-12-14T02:40:00.000Z"),
            ),
        )
        assertEquals(listOf("e1", "e2"), list.map { it.eid })
        assertEquals(listOf(1080, 1800), list.map { it.progressSec })
    }

    @Test
    fun freshLoginLoadsRemoteEpisodeAtExactProgress() {
        val eA = ep("eA", durationSec = 3000)
        val ts = PlaybackSync.parseIsoMs("2026-12-14T01:20:00.000Z")!!
        val decision = PlaybackSync.decide(
            local = null,
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eA, 900, ts),
            currentEpisodeRemote = null,
        )
        assertTrue(decision is PlaybackSync.Decision.SwitchEpisode)
        decision as PlaybackSync.Decision.SwitchEpisode
        assertEquals("eA", decision.episode.eid)
        assertEquals(900_000L, decision.positionMs)
        assertEquals(ts, decision.playedAtMs)
    }

    @Test
    fun switchesToNewerRemoteEpisodeWhenAnotherDevicePlayedDifferentShow() {
        val eOld = ep("eOld", durationSec = 3000)
        val ePhone = ep("ePhone", durationSec = 3000)
        val oldTs = PlaybackSync.parseIsoMs("2026-12-13T10:00:00.000Z")!!
        val phoneTs = PlaybackSync.parseIsoMs("2026-12-14T01:23:00.000Z")!!
        val decision = PlaybackSync.decide(
            local = LastPlayed(eOld, 600_000L, savedAt = oldTs),
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(ePhone, 900, phoneTs),
            currentEpisodeRemote = null,
        )
        assertTrue(decision is PlaybackSync.Decision.SwitchEpisode)
        decision as PlaybackSync.Decision.SwitchEpisode
        assertEquals("ePhone", decision.episode.eid)
        assertEquals(900_000L, decision.positionMs)
        assertEquals(phoneTs, decision.playedAtMs)
    }

    @Test
    fun protectsUnsentLocalPendingProgressFromStaleRemote() {
        val eLocal = ep("eLocal", durationSec = 3000)
        val eOldRemote = ep("eOldRemote", durationSec = 3000)
        val remoteTs = PlaybackSync.parseIsoMs("2026-12-14T01:00:00.000Z")!!
        val localTs = PlaybackSync.parseIsoMs("2026-12-14T01:30:00.000Z")!!
        val decision = PlaybackSync.decide(
            local = LastPlayed(eLocal, 1200_000L, savedAt = localTs),
            localPending = listOf(PendingProgress("eLocal", "p-eLocal", 1200, "2026-12-14T01:30:00.000Z")),
            latestRemote = PlaybackSync.RemotePlayed(eOldRemote, 500, remoteTs),
            currentEpisodeRemote = 400 to remoteTs,
        )
        assertEquals(PlaybackSync.Decision.KeepLocal, decision)
    }

    @Test
    fun seeksSameEpisodeOnlyWhenRemoteIsNewerAndDiffExceedsTolerance() {
        val eA = ep("eA", durationSec = 3000)
        val localTs = PlaybackSync.parseIsoMs("2026-12-14T01:00:00.000Z")!!
        val newerTs = PlaybackSync.parseIsoMs("2026-12-14T01:20:00.000Z")!!
        val olderTs = PlaybackSync.parseIsoMs("2026-12-14T00:50:00.000Z")!!

        // 远端更新且相差 > 5 秒：对齐
        val seek = PlaybackSync.decide(
            local = LastPlayed(eA, 300_000L, savedAt = localTs),
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eA, 900, newerTs),
            currentEpisodeRemote = 900 to newerTs,
        )
        assertEquals(PlaybackSync.Decision.SeekCurrent("eA", 900_000L, newerTs), seek)

        // 远端更旧（如主从延迟）：不倒退本地进度
        val stale = PlaybackSync.decide(
            local = LastPlayed(eA, 900_000L, savedAt = localTs),
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eA, 300, olderTs),
            currentEpisodeRemote = 300 to olderTs,
        )
        assertEquals(PlaybackSync.Decision.KeepLocal, stale)

        // 差距在 5 秒内：不抖动
        val tiny = PlaybackSync.decide(
            local = LastPlayed(eA, 900_000L, savedAt = localTs),
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eA, 903, newerTs),
            currentEpisodeRemote = 903 to newerTs,
        )
        assertEquals(PlaybackSync.Decision.KeepLocal, tiny)
    }

    @Test
    fun nearEndRemoteEpisodeResetsToZeroForReplay() {
        val eDone = ep("eDone", durationSec = 1000)
        val ts = PlaybackSync.parseIsoMs("2026-12-14T01:20:00.000Z")!!
        val decision = PlaybackSync.decide(
            local = null,
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eDone, 995, ts),
            currentEpisodeRemote = null,
        ) as PlaybackSync.Decision.SwitchEpisode
        assertEquals(0L, decision.positionMs)
    }

    @Test
    fun liveProgressOverlayAppliesOnlyToMatchingEpisode() {
        val e1 = ep("e1", durationSec = 1000)
        val e2 = ep("e2", durationSec = 1000)
        val live = mapOf("e1" to Repository.EpisodeProgress(450, finished = false))
        assertEquals(450, e1.withLiveProgress(live).progressSec)
        assertEquals(0, e2.withLiveProgress(live).progressSec)
    }

    @Test
    fun relisteningFinishedEpisodeDoesNotResetToZero() {
        val finishedEp = ep("eFin", durationSec = 3600, finished = true)
        assertEquals(2400_000L, PlaybackSync.resumeMs(finishedEp, 2400))
        assertEquals(0L, PlaybackSync.resumeMs(finishedEp, 3595))
        // 极短单集（≤ 10s）只有在真正播完时才归零
        val tiny = ep("eTiny", durationSec = 8, finished = false)
        assertEquals(5_000L, PlaybackSync.resumeMs(tiny, 5))
        assertEquals(0L, PlaybackSync.resumeMs(tiny, 8))
    }

    @Test
    fun resolvePendingDropsStaleAndProtectsPhoneWhenRemoteUpdated() {
        val staleCar = PendingProgress("eA", "p-eA", 30, "2026-12-16T10:00:00.000Z")
        val res = PlaybackSync.resolvePending(
            pending = listOf(staleCar),
            remoteMap = mapOf("eA" to (2400 to "2026-12-17T08:00:00.000Z")),
        )
        assertTrue(res.safeToUpload.isEmpty())
        assertEquals(listOf(staleCar), res.dropAsStale)
    }

    @Test
    fun resolvePendingUploadsWhenRemoteMatchesBaselineAndDropsOnConflictDespiteFastClock() {
        val baseTs = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
        val tunnelItem = PendingProgress(
            eid = "eA", pid = "p-eA", progressSec = 1500,
            playedAt = "2026-12-17T10:00:00.000Z", // 假设车机时钟偏快 2 小时
            baseRemotePlayedAtMs = baseTs, baseRemoteProgressSec = 1200,
        )
        // 云端仍在基线 → 安全补发
        val ok = PlaybackSync.resolvePending(
            pending = listOf(tunnelItem),
            remoteMap = mapOf("eA" to (1200 to "2026-12-17T08:00:00.000Z")),
        )
        assertEquals(listOf(tunnelItem), ok.safeToUpload)
        assertTrue(ok.dropAsStale.isEmpty())

        // 手机在 T1+5min 更新了云端（即使车机本地时间快了 2 小时）→ 严格丢弃旧 pending
        val conflict = PlaybackSync.resolvePending(
            pending = listOf(tunnelItem),
            remoteMap = mapOf("eA" to (2400 to "2026-12-17T08:05:00.000Z")),
        )
        assertTrue(conflict.safeToUpload.isEmpty())
        assertEquals(listOf(tunnelItem), conflict.dropAsStale)

        // 远端时间不可解析且进度不同 → hold 隔离，不盲写
        val unknown = PlaybackSync.resolvePending(
            pending = listOf(tunnelItem),
            remoteMap = mapOf("eA" to (2000 to "")),
        )
        assertTrue(unknown.safeToUpload.isEmpty())
        assertEquals(listOf(tunnelItem), unknown.hold)
    }

    @Test
    fun resolvePendingDropsZeroBaselineConfirmedEmptyDespiteFastCarClock() {
        // 首次播放确认云端无记录，车机时钟偏快 3 小时（12:00 vs 手机 09:00）
        val confirmedEmpty = PendingProgress(
            eid = "eA",
            pid = "p-eA",
            progressSec = 55,
            playedAt = "2026-12-17T12:00:00.000Z",
            baseRemotePlayedAtMs = 0L,
            baseRemoteProgressSec = -1,
            baseConfirmedEmpty = true,
        )
        // 云端仍无记录 → 安全补发
        val stillEmpty = PlaybackSync.resolvePending(listOf(confirmedEmpty), emptyMap())
        assertEquals(listOf(confirmedEmpty), stillEmpty.safeToUpload)
        assertTrue(stillEmpty.dropAsStale.isEmpty())

        // 手机新产生了有效进度（即使车机本地时间比手机晚 3 小时）→ 严格丢弃，绝不覆写手机
        val phoneCreated = PlaybackSync.resolvePending(
            pending = listOf(confirmedEmpty),
            remoteMap = mapOf("eA" to (1800 to "2026-12-17T09:00:00.000Z")),
        )
        assertTrue(phoneCreated.safeToUpload.isEmpty())
        assertEquals(listOf(confirmedEmpty), phoneCreated.dropAsStale)
    }

    @Test
    fun decideSeeksAndSwitchesFromConfirmedEmptyDespiteFastCarClock() {
        val eA = ep("eA", durationSec = 3600)
        val eB = ep("eB", durationSec = 3600)
        val phoneTs = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
        val fastCarClock = PlaybackSync.parseIsoMs("2026-12-17T12:00:00.000Z")!!
        val localConfirmedEmpty = LastPlayed(
            episode = eA,
            positionMs = 55_000L,
            savedAt = fastCarClock,
            remotePlayedAtMs = 0L,
            remoteProgressSec = -1,
            verified = true,
            remoteConfirmedEmpty = true,
        )

        // 同集：手机新产生了 1800s，无视车机快钟 3 小时的 savedAt，必须对齐到 1800s
        val seek = PlaybackSync.decide(
            local = localConfirmedEmpty,
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eA, 1800, phoneTs),
            currentEpisodeRemote = 1800 to phoneTs,
        )
        assertEquals(PlaybackSync.Decision.SeekCurrent("eA", 1800_000L, phoneTs), seek)

        // 跨集：手机播了另一集 B，无视车机快钟 savedAt，必须切到 B
        val sw = PlaybackSync.decide(
            local = localConfirmedEmpty,
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eB, 1200, phoneTs),
            currentEpisodeRemote = null,
        )
        assertTrue(sw is PlaybackSync.Decision.SwitchEpisode)
        assertEquals("eB", (sw as PlaybackSync.Decision.SwitchEpisode).episode.eid)
        assertEquals(1200_000L, sw.positionMs)
    }

    @Test
    fun decideUsesRemoteAnchorToBeatFastCarClockAndIgnoresUnverifiedLocal() {
        val eA = ep("eA", durationSec = 3600)
        val anchorTs = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
        val fastLocalClock = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!
        val phoneTs = PlaybackSync.parseIsoMs("2026-12-17T08:15:00.000Z")!!

        val seek = PlaybackSync.decide(
            local = LastPlayed(eA, 600_000L, savedAt = fastLocalClock, remotePlayedAtMs = anchorTs, remoteProgressSec = 600, verified = true),
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eA, 2400, phoneTs),
            currentEpisodeRemote = 2400 to phoneTs,
        )
        assertEquals(PlaybackSync.Decision.SeekCurrent("eA", 2400_000L, phoneTs), seek)

        // 未验证本地记录绝不阻挡云端对齐
        val unverified = PlaybackSync.decide(
            local = LastPlayed(eA, 30_000L, savedAt = fastLocalClock, verified = false),
            localPending = emptyList(),
            latestRemote = PlaybackSync.RemotePlayed(eA, 2400, phoneTs),
            currentEpisodeRemote = 2400 to phoneTs,
        )
        assertEquals(PlaybackSync.Decision.SeekCurrent("eA", 2400_000L, phoneTs), unverified)
    }

    @Test
    fun reconcilePlayingCoversAutoSeekEarlierSuggestAndOriginBoundary() {
        val eA = ep("eA", durationSec = 3600)
        val eB = ep("eB", durationSec = 3600)
        val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
        val t2 = PlaybackSync.parseIsoMs("2026-12-17T08:30:00.000Z")!!
        val baseA = LastPlayed(eA, 30_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 30)

        // 1. 同集云端远超当前（2400s vs 15s）→ AutoSeek
        val auto = PlaybackSync.reconcilePlaying(
            currentEpisode = eA, currentPositionMs = 15_000L,
            origin = PlaybackSync.PlayOrigin.Resume, localBaseline = baseA,
            latestRemote = PlaybackSync.RemotePlayed(eA, 2400, t2),
            currentEpisodeRemote = 2400 to t2, remoteQueried = true,
        )
        assertEquals(PlaybackSync.ReconcileAction.AutoSeek(2400_000L, t2, 2400), auto)

        // 2. 同集手机主动回拖（600s vs 车机 2400s）→ SuggestSeekEarlier，不覆写手机
        val baseHigh = LastPlayed(eA, 2400_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 2400)
        val earlier = PlaybackSync.reconcilePlaying(
            currentEpisode = eA, currentPositionMs = 2400_000L,
            origin = PlaybackSync.PlayOrigin.Resume, localBaseline = baseHigh,
            latestRemote = PlaybackSync.RemotePlayed(eA, 600, t2),
            currentEpisodeRemote = 600 to t2, remoteQueried = true,
        )
        assertEquals(PlaybackSync.ReconcileAction.SuggestSeekEarlier(600_000L, t2, 600), earlier)

        // 3. 手机听另一集 B：Resume 建议切换；ExplicitEpisode 绝不强切
        val suggestSwitch = PlaybackSync.reconcilePlaying(
            currentEpisode = eA, currentPositionMs = 15_000L,
            origin = PlaybackSync.PlayOrigin.Resume, localBaseline = baseA,
            latestRemote = PlaybackSync.RemotePlayed(eB, 1800, t2),
            currentEpisodeRemote = 30 to t1, remoteQueried = true,
        )
        assertTrue(suggestSwitch is PlaybackSync.ReconcileAction.SuggestSwitchEpisode)
        assertEquals("eB", (suggestSwitch as PlaybackSync.ReconcileAction.SuggestSwitchEpisode).episode.eid)

        val explicitStay = PlaybackSync.reconcilePlaying(
            currentEpisode = eA, currentPositionMs = 15_000L,
            origin = PlaybackSync.PlayOrigin.ExplicitEpisode, localBaseline = baseA,
            latestRemote = PlaybackSync.RemotePlayed(eB, 1800, t2),
            currentEpisodeRemote = 30 to t1, remoteQueried = true,
        )
        assertEquals(PlaybackSync.ReconcileAction.UnlockVerified(t1, 30), explicitStay)

        // 4. ExplicitPosition 直接解锁；未查询到保持 StayUnverified
        val explicitPos = PlaybackSync.reconcilePlaying(
            currentEpisode = eA, currentPositionMs = 900_000L,
            origin = PlaybackSync.PlayOrigin.ExplicitPosition, localBaseline = baseA,
            latestRemote = null, currentEpisodeRemote = null, remoteQueried = false,
        )
        assertTrue(explicitPos is PlaybackSync.ReconcileAction.UnlockVerified)

        val unqueried = PlaybackSync.reconcilePlaying(
            currentEpisode = eA, currentPositionMs = 15_000L,
            origin = PlaybackSync.PlayOrigin.Resume, localBaseline = baseA,
            latestRemote = null, currentEpisodeRemote = null, remoteQueried = false,
        )
        assertEquals(PlaybackSync.ReconcileAction.StayUnverified, unqueried)
    }

    @Test
    fun manualOverrideClearsFinishedStateWhileAutomaticPreservesIt() {
        val finishedEp = ep("e1", durationSec = 1800, finished = true).copy(progressSec = 1800)

        // 自动进度上报（manualOverride = false）保留原有 finished = true
        val autoLive = mapOf("e1" to Repository.EpisodeProgress(progressSec = 0, finished = false, manualOverride = false))
        val afterAuto = finishedEp.withLiveProgress(autoLive)
        assertEquals(0, afterAuto.progressSec)
        assertTrue(afterAuto.finished)
        assertFalse(afterAuto.isTodo())

        // 手动标记未听（manualOverride = true）直接覆写 finished = false
        val manualUnplayed = mapOf("e1" to Repository.EpisodeProgress(progressSec = 0, finished = false, manualOverride = true))
        val afterManualUnplayed = finishedEp.withLiveProgress(manualUnplayed)
        assertEquals(0, afterManualUnplayed.progressSec)
        assertFalse(afterManualUnplayed.finished)
        assertTrue(afterManualUnplayed.isTodo())

        // 手动标记已听完（manualOverride = true）直接置 finished = true
        val unplayedEp = ep("e2", durationSec = 1800, finished = false)
        val manualPlayed = mapOf("e2" to Repository.EpisodeProgress(progressSec = 1800, finished = true, manualOverride = true))
        val afterManualPlayed = unplayedEp.withLiveProgress(manualPlayed)
        assertEquals(1800, afterManualPlayed.progressSec)
        assertTrue(afterManualPlayed.finished)
        assertFalse(afterManualPlayed.isTodo())
    }

    @Test
    fun repositoryEpisodesCachesByOrderInvalidatesBothAndReversesInDemo() = runBlocking {
        val requestedOrders = mutableListOf<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode/list" -> {
                    val obj = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val order = obj["order"]?.jsonPrimitive?.content.orEmpty()
                    requestedOrders += order
                    val eids = if (order == "asc") listOf("e1", "e2") else listOf("e2", "e1")
                    val items = eids.joinToString(",") { eid ->
                        """{"eid":"$eid","pid":"p1","title":"单集$eid","duration":1800,"enclosure":{"url":"https://a.example/$eid.m4a"},"podcast":{"pid":"p1","title":"节目1"}}"""
                    }
                    MockResponse().setBody("""{"data":[$items]}""")
                }
                "/v1/playback-progress/list" -> MockResponse().setBody("""{"data":[]}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val memKv = object : KeyValue {
                private val map = HashMap<String, String>()
                override fun get(key: String): String? = map[key]
                override fun put(vararg pairs: Pair<String, String?>) {
                    pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                }
            }
            val accounts = AccountStore(memKv).apply { save("tokA", "refA") }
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

            // desc 与 asc 分别缓存，互不串味
            assertEquals(listOf("e2", "e1"), repo.episodes("p1", null, "desc").items.map { it.eid })
            assertEquals(listOf("e1", "e2"), repo.episodes("p1", null, "asc").items.map { it.eid })
            assertEquals(listOf("desc", "asc"), requestedOrders)

            // 再次读取命中各自缓存
            assertEquals(listOf("e2", "e1"), repo.episodes("p1", null, "desc").items.map { it.eid })
            assertEquals(listOf("e1", "e2"), repo.episodes("p1", null, "asc").items.map { it.eid })
            assertEquals(listOf("desc", "asc"), requestedOrders)

            // invalidateProgressCaches() 清空两种排序缓存
            repo.invalidateProgressCaches()
            repo.episodes("p1", null, "desc")
            repo.episodes("p1", null, "asc")
            assertEquals(listOf("desc", "asc", "desc", "asc"), requestedOrders)

            // manualOverride = true 不受 5 秒去抖阻挡
            repo.recordLocalProgress("e1", progressSec = 3, durationSec = 1800, finished = false, manualOverride = false)
            repo.recordLocalProgress("e1", progressSec = 0, durationSec = 1800, finished = false, manualOverride = true)
            assertEquals(Repository.EpisodeProgress(0, finished = false, manualOverride = true), repo.progressFlow.value["e1"])

            // demo 模式 asc 倒序排列
            repo.demo = true
            val demoDesc = repo.episodes("demo-p1", null, "desc").items.map { it.eid }
            val demoAsc = repo.episodes("demo-p1", null, "asc").items.map { it.eid }
            assertEquals(demoDesc.reversed(), demoAsc)
            assertTrue(demoDesc.isNotEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun podcastUnplayedEmptyRespectsAutoFillCap() {
        assertFalse(shouldShowPodcastUnplayedEmpty(unplayedOnly = true, loadedOnce = true, totalItems = 20, shownCount = 0, loading = false, end = false, hasError = false))
        assertTrue(shouldShowPodcastUnplayedEmpty(unplayedOnly = true, loadedOnce = true, totalItems = 20, shownCount = 0, loading = false, end = true, hasError = false))
        assertTrue(shouldShowPodcastUnplayedEmpty(unplayedOnly = true, loadedOnce = true, totalItems = Repository.PODCAST_AUTO_FILL_CAP, shownCount = 0, loading = false, end = false, hasError = false))
        assertFalse(shouldShowPodcastUnplayedEmpty(unplayedOnly = false, loadedOnce = true, totalItems = 20, shownCount = 0, loading = false, end = true, hasError = false))

        // 达到 100 集自动补页上限后无论当前未听有 0 条还是 1-2 条，均停用外层 AutoLoadList 自动加载，保留手动加载更多按钮
        assertTrue(com.ryan.xyzcar.ui.screens.shouldBlockPodcastAutoLoad(unplayedOnly = true, totalItems = Repository.PODCAST_AUTO_FILL_CAP, hasError = false))
        assertFalse(com.ryan.xyzcar.ui.screens.shouldBlockPodcastAutoLoad(unplayedOnly = true, totalItems = 40, hasError = false))
        assertFalse(com.ryan.xyzcar.ui.screens.shouldBlockPodcastAutoLoad(unplayedOnly = false, totalItems = Repository.PODCAST_AUTO_FILL_CAP, hasError = false))
        assertTrue(com.ryan.xyzcar.ui.screens.shouldBlockPodcastAutoLoad(unplayedOnly = false, totalItems = 20, hasError = true))

        // 达到 100 集上限且存在 1-2 条未听时展示底部手动加载更多按钮；空态时由空态卡片负责不重复展示
        assertTrue(com.ryan.xyzcar.ui.screens.shouldShowPodcastManualLoadMore(unplayedOnly = true, totalItems = Repository.PODCAST_AUTO_FILL_CAP, shownCount = 2, loading = false, end = false, hasError = false))
        assertFalse(com.ryan.xyzcar.ui.screens.shouldShowPodcastManualLoadMore(unplayedOnly = true, totalItems = Repository.PODCAST_AUTO_FILL_CAP, shownCount = 0, loading = false, end = false, hasError = false))
        assertFalse(com.ryan.xyzcar.ui.screens.shouldShowPodcastManualLoadMore(unplayedOnly = true, totalItems = 40, shownCount = 2, loading = false, end = false, hasError = false))
        assertFalse(com.ryan.xyzcar.ui.screens.shouldShowPodcastManualLoadMore(unplayedOnly = true, totalItems = Repository.PODCAST_AUTO_FILL_CAP, shownCount = 2, loading = true, end = false, hasError = false))
        assertFalse(com.ryan.xyzcar.ui.screens.shouldShowPodcastManualLoadMore(unplayedOnly = true, totalItems = Repository.PODCAST_AUTO_FILL_CAP, shownCount = 2, loading = false, end = true, hasError = false))
        assertFalse(com.ryan.xyzcar.ui.screens.shouldShowPodcastManualLoadMore(unplayedOnly = false, totalItems = Repository.PODCAST_AUTO_FILL_CAP, shownCount = 20, loading = false, end = false, hasError = false))
    }

    @Test
    fun manualUnplayedOverrideSurvivesRemoteZeroAndLocalTicksUntilCompleted() = runBlocking {
        var remoteSec = 0
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/list" -> MockResponse().setBody(
                    """{"data":[{"eid":"e1","progress":$remoteSec,"playedAt":"2026-12-17T09:00:00.000Z"}]}""",
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val memKv = object : KeyValue {
                private val map = HashMap<String, String>()
                override fun get(key: String): String? = map[key]
                override fun put(vararg pairs: Pair<String, String?>) {
                    pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                }
            }
            val accounts = AccountStore(memKv).apply { save("tokA", "refA") }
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

            // 列表中的原条目仍带 finished = true
            val staleListItem = ep("e1", durationSec = 1800, finished = true).copy(progressSec = 1800)

            // 1. 手动标记未听
            repo.recordLocalProgress("e1", progressSec = 0, durationSec = 1800, finished = false, manualOverride = true)
            assertTrue(staleListItem.withLiveProgress(repo.progressFlow.value).isTodo())

            // 2. 远端确认返回 0s（即便传入的 Episode 仍带 finished=true），publishProgress 不得清掉 manualOverride 或盖回已听
            remoteSec = 0
            repo.withProgress(listOf(staleListItem))
            val afterRemoteZero = staleListItem.withLiveProgress(repo.progressFlow.value)
            assertEquals(0, afterRemoteZero.progressSec)
            assertFalse("remote 0s must not revert manually unplayed item back to finished", afterRemoteZero.finished)
            assertTrue(afterRemoteZero.isTodo())

            // 3. 本端继续播放到 120s（普通进度上报）仍保留未听覆盖，不被旧列表 finished=true 盖回
            repo.recordLocalProgress("e1", progressSec = 120, durationSec = 1800, finished = false, manualOverride = false)
            val afterLocalTick = staleListItem.withLiveProgress(repo.progressFlow.value)
            assertEquals(120, afterLocalTick.progressSec)
            assertFalse(afterLocalTick.finished)
            assertTrue(afterLocalTick.isTodo())

            // 4. 远端按位置重新播满（1790s >= 1800 - 30）时自然结束覆盖，恢复已听完
            remoteSec = 1790
            repo.withProgress(listOf(staleListItem))
            val afterRemoteDone = staleListItem.withLiveProgress(repo.progressFlow.value)
            assertEquals(1790, afterRemoteDone.progressSec)
            assertTrue(afterRemoteDone.finished)
            assertFalse(afterRemoteDone.isTodo())
            assertFalse(repo.progressFlow.value["e1"]!!.manualOverride)
        } finally {
            server.shutdown()
        }
    }
}
