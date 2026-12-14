package com.ryan.xyzcar

import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.withLiveProgress
import org.junit.Assert.assertEquals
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
        assertEquals(PlaybackSync.Decision.SeekCurrent(900_000L, newerTs), seek)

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
}
