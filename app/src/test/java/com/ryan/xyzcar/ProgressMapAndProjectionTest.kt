package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.ui.SubsFeedFilter
import com.ryan.xyzcar.ui.screens.RetainedEpisodeProgress
import com.ryan.xyzcar.ui.screens.RetainedProgress
import com.ryan.xyzcar.ui.screens.episodeProgressFlow
import com.ryan.xyzcar.ui.screens.mergeEpisodeProgress
import com.ryan.xyzcar.ui.screens.mergeRelevantProgress
import com.ryan.xyzcar.ui.screens.projectHistoryItems
import com.ryan.xyzcar.ui.screens.projectPodcastEpisodes
import com.ryan.xyzcar.ui.screens.projectRelevantProgress
import com.ryan.xyzcar.ui.screens.projectSubscriptionsInbox
import com.ryan.xyzcar.ui.screens.relevantProgressFlow
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressMapAndProjectionTest {

    private class MemLocalStore(private val accounts: AccountStore) : RepoLocalStore {
        private val queues = HashMap<String, List<PendingProgress>>()
        override val pendingProgress: List<PendingProgress>
            get() = synchronized(queues) { queues[accounts.activeId].orEmpty() }
        override var recentSearches: List<String> = emptyList()
        override var autoRejected: List<String> = emptyList()
        override var autoFresh: Boolean = false
        override var queue: List<Episode> = emptyList()
        override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) {
            synchronized(queues) { queues[id] = change(queues[id].orEmpty()) }
        }
        override fun dropAccount(id: String) {
            synchronized(queues) { queues.remove(id) }
        }
        override fun putCache(key: String, value: String) = Unit
        override fun getCache(key: String): Pair<String, Long>? = null
    }

    private fun newRepo(baseUrl: String = "http://127.0.0.1:1"): Triple<Repository, AccountStore, MemLocalStore> {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = synchronized(map) { map[key] }
            override fun put(vararg pairs: Pair<String, String?>) = synchronized(map) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        val accounts = AccountStore(memKv).apply { save("tokA", "refA") }
        val local = MemLocalStore(accounts)
        val repo = Repository(XyzApi(accounts, base = baseUrl, webBase = baseUrl), local, accounts)
        return Triple(repo, accounts, local)
    }

    private fun ep(
        eid: String,
        durationSec: Int = 1800,
        progressSec: Int = 0,
        finished: Boolean = false,
        podcastTitle: String = "Podcast",
    ) = Episode(
        eid = eid,
        pid = "p1",
        title = "Episode $eid",
        podcastTitle = podcastTitle,
        durationSec = durationSec,
        progressSec = progressSec,
        finished = finished,
    )

    @Test
    fun progressFlowCapsAt500EntriesWithLruEviction() {
        val (repo, _, _) = newRepo()
        val cap = Repository.MAX_PROGRESS_ENTRIES
        assertEquals(500, cap)

        // Populate 500 entries via publishProgress: e0 .. e499
        val initialBatch = LinkedHashMap<String, Int>(cap)
        for (i in 0 until cap) {
            initialBatch["e$i"] = i + 10
        }
        repo.publishProgress(initialBatch)
        assertEquals(cap, repo.progressFlow.value.size)

        // Access e0 via recordLocalProgress (sub-threshold still touches LRU access order)
        repo.recordLocalProgress("e0", 12, durationSec = 1800)
        // Also touch e1 via publishProgress no-op
        repo.publishProgress(mapOf("e1" to 11))

        // Insert 20 new entries via recordLocalProgress and publishProgress
        for (i in cap until cap + 10) {
            repo.recordLocalProgress("e$i", 100, durationSec = 1800)
            assertTrue("Size must never exceed $cap", repo.progressFlow.value.size <= cap)
        }
        val extraBatch = (cap + 10 until cap + 20).associate { "e$it" to 200 }
        repo.publishProgress(extraBatch)

        val snap = repo.progressFlow.value
        assertEquals(cap, snap.size)
        // e0 and e1 were recently accessed so they must survive LRU eviction
        assertTrue("Recently accessed e0 should remain", "e0" in snap)
        assertTrue("Recently accessed e1 should remain", "e1" in snap)
        // e2..e21 were the eldest untouched entries and must be evicted
        for (i in 2 until 22) {
            assertFalse("Eldest entry e$i should be evicted", "e$i" in snap)
        }
        // Newest entries must be present
        for (i in cap until cap + 20) {
            assertTrue("New entry e$i should be present", "e$i" in snap)
        }
    }

    @Test
    fun recordLocalProgressGatesSubThresholdUpdatesAndEmitsImmediatelyOnFinish() {
        val (repo, _, _) = newRepo()
        assertEquals(15, Repository.PROGRESS_EMIT_DELTA_SEC)

        // First write always emits
        repo.recordLocalProgress("e1", 100, durationSec = 1800)
        val snap1 = repo.progressFlow.value
        assertEquals(Repository.EpisodeProgress(100, false), snap1["e1"])

        // Sub-threshold ticks (+5s, +10s, +14s) must NOT allocate a new map or emit
        repo.recordLocalProgress("e1", 105, durationSec = 1800)
        assertSame(snap1, repo.progressFlow.value)
        repo.recordLocalProgress("e1", 110, durationSec = 1800)
        assertSame(snap1, repo.progressFlow.value)
        repo.recordLocalProgress("e1", 114, durationSec = 1800)
        assertSame(snap1, repo.progressFlow.value)

        // Reaching delta >= 15s emits a new map
        repo.recordLocalProgress("e1", 115, durationSec = 1800)
        val snap2 = repo.progressFlow.value
        assertNotSame(snap1, snap2)
        assertEquals(Repository.EpisodeProgress(115, false), snap2["e1"])

        // Flipping done to true via explicit finished=true emits immediately even with 0s delta
        repo.recordLocalProgress("e1", 115, durationSec = 1800, finished = true)
        val snap3 = repo.progressFlow.value
        assertNotSame(snap2, snap3)
        assertEquals(Repository.EpisodeProgress(115, true), snap3["e1"])

        // Flipping done to true via duration cutoff emits immediately even with 5s delta
        repo.recordLocalProgress("e2", 1765, durationSec = 1800)
        val snap4 = repo.progressFlow.value
        assertEquals(Repository.EpisodeProgress(1765, false), snap4["e2"])
        repo.recordLocalProgress("e2", 1770, durationSec = 1800)
        val snap5 = repo.progressFlow.value
        assertNotSame(snap4, snap5)
        assertEquals(Repository.EpisodeProgress(1770, true), snap5["e2"])

        // Subsequent sub-threshold tick when already finished does not re-emit
        repo.recordLocalProgress("e2", 1775, durationSec = 1800)
        assertSame(snap5, repo.progressFlow.value)

        // Restarting a finished episode (done flips true -> false) emits immediately
        repo.recordLocalProgress("e2", 0, durationSec = 1800, finished = false)
        val snap6 = repo.progressFlow.value
        assertNotSame(snap5, snap6)
        assertEquals(Repository.EpisodeProgress(0, false), snap6["e2"])
    }

    @Test
    fun recordLocalProgressEmitsAcrossZeroBoundaryAndOnForcePublish() {
        val (repo, _, _) = newRepo()
        val rawEp = ep("e1", durationSec = 1800, progressSec = 0)

        // Seed at 0s (unplayed)
        repo.recordLocalProgress("e1", 0, durationSec = 1800)
        val snap0 = repo.progressFlow.value
        assertEquals(Repository.EpisodeProgress(0, false), snap0["e1"])

        // 0s -> 10s (< 15s) crosses 0 <-> positive boundary and must emit immediately
        repo.recordLocalProgress("e1", 10, durationSec = 1800)
        val snap1 = repo.progressFlow.value
        assertNotSame(snap0, snap1)
        assertEquals(Repository.EpisodeProgress(10, false), snap1["e1"])
        assertEquals(listOf("e1"), projectHistoryItems(listOf(rawEp), listeningOnly = true, snap1).map { it.eid })
        assertTrue(rawEp.withLiveProgress(snap1).progressSec > 0)

        // Playing 4s more without force stays throttled, but pause (force = true) publishes immediately
        repo.recordLocalProgress("e1", 14, durationSec = 1800)
        assertSame(snap1, repo.progressFlow.value)
        repo.recordLocalProgress("e1", 14, durationSec = 1800, force = true)
        val snap2 = repo.progressFlow.value
        assertNotSame(snap1, snap2)
        assertEquals(Repository.EpisodeProgress(14, false), snap2["e1"])

        // Identical force update does not allocate a new map
        repo.recordLocalProgress("e1", 14, durationSec = 1800, force = true)
        assertSame(snap2, repo.progressFlow.value)

        // Dragging 14s -> 0s (< 15s) crosses positive -> 0 boundary and must emit immediately even without force
        repo.recordLocalProgress("e1", 0, durationSec = 1800)
        val snap3 = repo.progressFlow.value
        assertNotSame(snap2, snap3)
        assertEquals(Repository.EpisodeProgress(0, false), snap3["e1"])
        assertTrue(projectHistoryItems(listOf(rawEp), listeningOnly = true, snap3).isEmpty())
        assertEquals(0, rawEp.withLiveProgress(snap3).progressSec)
    }

    @Test
    fun evictionProtectsActivePlayingAndFinishedEpisodesPast500Writes() = runBlocking {
        val (repo, _, _) = newRepo()
        val cap = Repository.MAX_PROGRESS_ENTRIES

        val staleLocalDone = ep("eFinishedLocal", durationSec = 1800, progressSec = 0, finished = false)
        val staleRemoteDone = ep("eFinishedRemote", durationSec = 1800, progressSec = 0, finished = false)
        val stalePlaying = ep("ePlaying", durationSec = 1800, progressSec = 0, finished = false)
        val inboxItems = listOf(staleLocalDone, staleRemoteDone, stalePlaying)
        val inboxEids = inboxItems.map { it.eid }.toSet()

        var latestRelevant: Map<String, Repository.EpisodeProgress> = emptyMap()
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            relevantProgressFlow(repo.progressFlow, inboxEids).collect { latestRelevant = it }
        }

        // 1. Mark eFinishedLocal finished locally, hydrate eFinishedRemote as finished, and start playing ePlaying
        repo.recordLocalProgress("eFinishedLocal", 1800, durationSec = 1800, finished = true)
        repo.publishProgress(mapOf("eFinishedRemote" to 1790), listOf(staleRemoteDone))
        repo.recordLocalProgress("ePlaying", 120, durationSec = 1800)
        yield()

        // 2. Write 600 unrelated unfinished episodes across simulated pages (> 500 cap)
        for (page in 0 until 12) {
            val batch = (page * 50 until (page + 1) * 50).associate { "page-$it" to 30 }
            repo.publishProgress(batch)
        }
        yield()

        val snapAfterUnfinished = repo.progressFlow.value
        assertEquals(cap, snapAfterUnfinished.size)
        assertEquals(Repository.EpisodeProgress(120, false), snapAfterUnfinished["ePlaying"])
        assertEquals(Repository.EpisodeProgress(1800, true), snapAfterUnfinished["eFinishedLocal"])
        assertEquals(Repository.EpisodeProgress(1790, true), latestRelevant["eFinishedRemote"])

        // Stale inbox items must NOT revert to Todo or lose playing progress
        val todoAfter = projectSubscriptionsInbox(inboxItems, SubsFeedFilter.Todo, latestRelevant)
        assertEquals(listOf("ePlaying"), todoAfter.map { it.eid })
        assertEquals(120, todoAfter.single().progressSec)

        // 3. Even if 600 unrelated *finished* remote episodes are hydrated, active playing & locally finished
        // survive in the global map, and page-retained projection keeps eFinishedRemote finished (not Todo)
        val remoteFinishedEps = (0 until 600).map { ep("remote-done-$it", durationSec = 1800) }
        repo.publishProgress(remoteFinishedEps.associate { it.eid to 1790 }, remoteFinishedEps)
        yield()

        val snapAfterFinished = repo.progressFlow.value
        assertEquals(cap, snapAfterFinished.size)
        assertEquals(Repository.EpisodeProgress(120, false), snapAfterFinished["ePlaying"])
        assertEquals(Repository.EpisodeProgress(1800, true), snapAfterFinished["eFinishedLocal"])
        assertFalse(staleLocalDone.withLiveProgress(snapAfterFinished).isTodo())
        assertEquals(120, stalePlaying.withLiveProgress(snapAfterFinished).progressSec)

        // Page projection must retain eFinishedRemote as finished even after global LRU eviction
        assertEquals(Repository.EpisodeProgress(1790, true), latestRelevant["eFinishedRemote"])
        assertFalse(staleRemoteDone.withLiveProgress(latestRelevant).isTodo())
        val todoAfterFinished = projectSubscriptionsInbox(inboxItems, SubsFeedFilter.Todo, latestRelevant)
        assertEquals(listOf("ePlaying"), todoAfterFinished.map { it.eid })
        assertEquals(120, todoAfterFinished.single().progressSec)

        // Pagination / returning to screen with retained snapshot also preserves eFinishedRemote
        val mergedAfterReturn = mergeRelevantProgress(
            previous = latestRelevant,
            allProgress = snapAfterFinished,
            eids = inboxEids + "remote-done-599",
        )
        assertEquals(Repository.EpisodeProgress(1790, true), mergedAfterReturn["eFinishedRemote"])
        assertEquals(Repository.EpisodeProgress(1790, true), mergedAfterReturn["remote-done-599"])
        assertFalse(staleRemoteDone.withLiveProgress(mergedAfterReturn).isTodo())

        collectorJob.cancel()
    }

    @Test
    fun retainedProgressHonorsExplicitResetPruningAndAccountClear() = runBlocking {
        val progressFlow = MutableStateFlow<Map<String, Repository.EpisodeProgress>>(
            mapOf(
                "e1" to Repository.EpisodeProgress(1790, true),
                "e2" to Repository.EpisodeProgress(300, false),
            ),
        )
        val listEmissions = mutableListOf<Map<String, Repository.EpisodeProgress>>()
        val epEmissions = mutableListOf<Repository.EpisodeProgress?>()

        val job1 = launch(start = CoroutineStart.UNDISPATCHED) {
            relevantProgressFlow(progressFlow, setOf("e1", "e2")).collect { listEmissions += it }
        }
        val job2 = launch(start = CoroutineStart.UNDISPATCHED) {
            episodeProgressFlow(progressFlow, "e1").collect { epEmissions += it }
        }

        assertEquals(1, listEmissions.size)
        assertEquals(Repository.EpisodeProgress(1790, true), listEmissions.last()["e1"])
        assertEquals(1, epEmissions.size)
        assertEquals(Repository.EpisodeProgress(1790, true), epEmissions.last())

        // Global LRU eviction removes e1 while other entries remain -> retained with ZERO new emissions
        progressFlow.value = mapOf(
            "e2" to Repository.EpisodeProgress(300, false),
            "other" to Repository.EpisodeProgress(500, true),
        )
        yield()
        assertEquals(1, listEmissions.size)
        assertEquals(1, epEmissions.size)

        // Explicit restart / seek back to 0 overrides retained finished state immediately
        progressFlow.value = progressFlow.value + ("e1" to Repository.EpisodeProgress(0, false))
        yield()
        assertEquals(2, listEmissions.size)
        assertEquals(Repository.EpisodeProgress(0, false), listEmissions.last()["e1"])
        assertEquals(2, epEmissions.size)
        assertEquals(Repository.EpisodeProgress(0, false), epEmissions.last())

        // Pruning drops eids no longer on screen
        val pruned = mergeRelevantProgress(listEmissions.last(), progressFlow.value, setOf("e2"))
        assertEquals(setOf("e2"), pruned.keys)

        // Account switch / logout emits emptyMap() -> clears retained snapshots
        progressFlow.value = emptyMap()
        yield()
        assertEquals(3, listEmissions.size)
        assertTrue(listEmissions.last().isEmpty())
        assertEquals(3, epEmissions.size)
        assertNull(epEmissions.last())
        assertNull(mergeEpisodeProgress(Repository.EpisodeProgress(100, false), emptyMap(), "e1"))

        job1.cancel()
        job2.cancel()
    }

    @Test
    fun remoteReplayAfterFullFinishedCacheEvictionUpdatesRetainedProjection() = runBlocking {
        val (repo, _, _) = newRepo()
        val cap = Repository.MAX_PROGRESS_ENTRIES
        val targetEid = "eTarget"
        val initialEp = ep(targetEid, durationSec = 1800, progressSec = 0, finished = false)

        var latestRelevant: Map<String, Repository.EpisodeProgress> = emptyMap()
        var latestEpisode: Repository.EpisodeProgress? = null
        val listJob = launch(start = CoroutineStart.UNDISPATCHED) {
            relevantProgressFlow(repo.progressFlow, setOf(targetEid)).collect { latestRelevant = it }
        }
        val epJob = launch(start = CoroutineStart.UNDISPATCHED) {
            episodeProgressFlow(repo.progressFlow, targetEid).collect { latestEpisode = it }
        }

        // 1. Target episode (1800s) is heard remotely to 1790s (finished)
        repo.publishProgress(mapOf(targetEid to 1790), listOf(initialEp))
        yield()
        assertEquals(Repository.EpisodeProgress(1790, true), repo.progressFlow.value[targetEid])
        assertEquals(Repository.EpisodeProgress(1790, true), latestRelevant[targetEid])
        assertEquals(Repository.EpisodeProgress(1790, true), latestEpisode)
        assertTrue(projectSubscriptionsInbox(listOf(initialEp), SubsFeedFilter.Todo, latestRelevant).isEmpty())

        // 2. Write 600 unrelated remote finished records -> fills global cache with 500 finished entries
        //    and evicts eTarget from global cache while page projection retains 1790s finished
        val remoteFinished = (0 until 600).map { ep("remote-done-$it", durationSec = 1800) }
        repo.publishProgress(remoteFinished.associate { it.eid to 1790 }, remoteFinished)
        yield()
        assertEquals(cap, repo.progressFlow.value.size)
        assertFalse("eTarget should be evicted from global cache", targetEid in repo.progressFlow.value)
        assertTrue("Global cache should be full of finished entries", repo.progressFlow.value.values.all { it.finished })
        assertEquals(Repository.EpisodeProgress(1790, true), latestRelevant[targetEid])
        assertEquals(Repository.EpisodeProgress(1790, true), latestEpisode)

        // 3. Phone replays eTarget from 300s (unfinished); car refreshes and publishes 300s
        val refreshedEp = ep(targetEid, durationSec = 1800, progressSec = 300, finished = false)
        repo.publishProgress(mapOf(targetEid to 300), listOf(refreshedEp))
        yield()

        // Newly written 300s entry must NOT be immediately evicted before emitting _progressFlow
        assertEquals(cap, repo.progressFlow.value.size)
        assertEquals(Repository.EpisodeProgress(300, false), repo.progressFlow.value[targetEid])
        assertEquals(Repository.EpisodeProgress(300, false), latestRelevant[targetEid])
        assertEquals(Repository.EpisodeProgress(300, false), latestEpisode)

        // Page projections must reflect 300s unfinished (Todo), NOT be overwritten by stale 1790s snapshot
        val projectedTodo = projectSubscriptionsInbox(listOf(refreshedEp), SubsFeedFilter.Todo, latestRelevant)
        assertEquals(1, projectedTodo.size)
        assertEquals(300, projectedTodo.single().progressSec)
        assertFalse(projectedTodo.single().finished)
        assertTrue(projectedTodo.single().isTodo())

        val projectedDetail = refreshedEp.withLiveProgress(latestRelevant)
        assertEquals(300, projectedDetail.progressSec)
        assertFalse(projectedDetail.finished)
        assertTrue(projectedDetail.isTodo())

        listJob.cancel()
        epJob.cancel()
    }

    @Test
    fun consecutiveRemotePublishesWithoutYieldKeepUnfinishedReplayInCache() = runBlocking {
        val (repo, _, _) = newRepo()
        val cap = Repository.MAX_PROGRESS_ENTRIES
        val eidA = "eTargetA"
        val eidB = "eOtherB"
        val initialEpA = ep(eidA, durationSec = 1800, progressSec = 0, finished = false)

        var latestRelevant: Map<String, Repository.EpisodeProgress> = emptyMap()
        var latestEpisode: Repository.EpisodeProgress? = null
        val listJob = launch(start = CoroutineStart.UNDISPATCHED) {
            relevantProgressFlow(repo.progressFlow, setOf(eidA)).collect { latestRelevant = it }
        }
        val epJob = launch(start = CoroutineStart.UNDISPATCHED) {
            episodeProgressFlow(repo.progressFlow, eidA).collect { latestEpisode = it }
        }

        // 1. Seed eTargetA as finished (1790s), then fill global cache with 500 unrelated finished entries
        repo.publishProgress(mapOf(eidA to 1790), listOf(initialEpA))
        yield()
        val remoteFinished = (0 until cap).map { ep("remote-done-$it", durationSec = 1800) }
        repo.publishProgress(remoteFinished.associate { it.eid to 1790 }, remoteFinished)
        yield()
        assertEquals(cap, repo.progressFlow.value.size)
        assertFalse(eidA in repo.progressFlow.value)
        assertEquals(Repository.EpisodeProgress(1790, true), latestRelevant[eidA])
        assertEquals(Repository.EpisodeProgress(1790, true), latestEpisode)

        // 2. Publish A (300s unfinished), then WITHOUT yielding immediately publish B (finished)
        val refreshedEpA = ep(eidA, durationSec = 1800, progressSec = 300, finished = false)
        val epB = ep(eidB, durationSec = 1800, progressSec = 1790, finished = true)
        repo.publishProgress(mapOf(eidA to 300), listOf(refreshedEpA))
        repo.publishProgress(mapOf(eidB to 1790), listOf(epB))
        yield()

        // Pure LRU must evict oldest finished entries, NOT newly written unfinished A
        assertEquals(cap, repo.progressFlow.value.size)
        assertEquals(Repository.EpisodeProgress(300, false), repo.progressFlow.value[eidA])
        assertEquals(Repository.EpisodeProgress(1790, true), repo.progressFlow.value[eidB])
        assertEquals(Repository.EpisodeProgress(300, false), latestRelevant[eidA])
        assertEquals(Repository.EpisodeProgress(300, false), latestEpisode)

        val projectedTodo = projectSubscriptionsInbox(listOf(refreshedEpA), SubsFeedFilter.Todo, latestRelevant)
        assertEquals(1, projectedTodo.size)
        assertEquals(300, projectedTodo.single().progressSec)
        assertFalse(projectedTodo.single().finished)

        listJob.cancel()
        epJob.cancel()
    }

    @Test
    fun pausedCollectionReceivesUnfinishedReplayAfterConsecutivePublishes() = runBlocking {
        val (repo, _, _) = newRepo()
        val cap = Repository.MAX_PROGRESS_ENTRIES
        val eidA = "eTargetA"
        val eidB = "eOtherB"
        val initialEpA = ep(eidA, durationSec = 1800, progressSec = 0, finished = false)
        val retainedList = RetainedProgress()
        val retainedEp = RetainedEpisodeProgress()

        // 1. Collect while active: eTargetA reaches 1790s finished, then evicted by 500 finished entries
        val listJob1 = launch(start = CoroutineStart.UNDISPATCHED) {
            relevantProgressFlow(repo.progressFlow, setOf(eidA), initial = retainedList.map).collect {
                retainedList.map = it
            }
        }
        val epJob1 = launch(start = CoroutineStart.UNDISPATCHED) {
            episodeProgressFlow(repo.progressFlow, eidA, initial = retainedEp.value).collect {
                retainedEp.value = it
            }
        }
        repo.publishProgress(mapOf(eidA to 1790), listOf(initialEpA))
        yield()
        val remoteFinished = (0 until cap).map { ep("remote-done-$it", durationSec = 1800) }
        repo.publishProgress(remoteFinished.associate { it.eid to 1790 }, remoteFinished)
        yield()
        assertFalse(eidA in repo.progressFlow.value)
        assertEquals(Repository.EpisodeProgress(1790, true), retainedList.map[eidA])
        assertEquals(Repository.EpisodeProgress(1790, true), retainedEp.value)

        // 2. Pause collection (e.g. switched to Subscriptions Shows wall)
        listJob1.cancel()
        epJob1.cancel()

        // 3. While paused, publish A (300s unfinished) and then publish B (finished)
        val refreshedEpA = ep(eidA, durationSec = 1800, progressSec = 300, finished = false)
        val epB = ep(eidB, durationSec = 1800, progressSec = 1790, finished = true)
        repo.publishProgress(mapOf(eidA to 300), listOf(refreshedEpA))
        repo.publishProgress(mapOf(eidB to 1790), listOf(epB))

        // 4. Resume collection with retained snapshots -> must receive A's 300s, NOT stale 1790s
        val resumedListInitial = mergeRelevantProgress(retainedList.map, repo.progressFlow.value, setOf(eidA))
        val resumedEpInitial = mergeEpisodeProgress(retainedEp.value, repo.progressFlow.value, eidA)
        retainedList.map = resumedListInitial
        retainedEp.value = resumedEpInitial

        var latestRelevant = resumedListInitial
        var latestEpisode = resumedEpInitial
        val listJob2 = launch(start = CoroutineStart.UNDISPATCHED) {
            relevantProgressFlow(repo.progressFlow, setOf(eidA), initial = resumedListInitial).collect {
                retainedList.map = it
                latestRelevant = it
            }
        }
        val epJob2 = launch(start = CoroutineStart.UNDISPATCHED) {
            episodeProgressFlow(repo.progressFlow, eidA, initial = resumedEpInitial).collect {
                retainedEp.value = it
                latestEpisode = it
            }
        }
        yield()

        assertEquals(Repository.EpisodeProgress(300, false), latestRelevant[eidA])
        assertEquals(Repository.EpisodeProgress(300, false), latestEpisode)
        val projectedTodo = projectSubscriptionsInbox(listOf(refreshedEpA), SubsFeedFilter.Todo, latestRelevant)
        assertEquals(1, projectedTodo.size)
        assertEquals(300, projectedTodo.single().progressSec)
        assertFalse(projectedTodo.single().finished)
        assertTrue(projectedTodo.single().isTodo())

        listJob2.cancel()
        epJob2.cancel()
    }

    @Test
    fun retainedProgressDoesNotOverrideRefreshedEpisodesAfterEviction() {
        val retained = RetainedProgress()
        val initialItems = listOf(
            ep("e1", durationSec = 1800, progressSec = 0, finished = false),
            ep("e1Reset", durationSec = 1800, progressSec = 0, finished = false),
            ep("e2Tail", durationSec = 1800, progressSec = 0, finished = false),
        )
        retained.syncWithItems(initialItems, refreshVersion = 1L) { 1L }
        retained.map = mapOf(
            "e1" to Repository.EpisodeProgress(1790, true),
            "e1Reset" to Repository.EpisodeProgress(1790, true),
            "e2Tail" to Repository.EpisodeProgress(1790, true),
        )

        // Simulate silent refresh updating page 1 (e1 -> 300s, e1Reset -> 0s) while e2Tail stays from page 2,
        // and global progressFlow no longer contains e1 / e1Reset / e2Tail (evicted by >500 other entries).
        val refreshedItems = listOf(
            ep("e1", durationSec = 1800, progressSec = 300, finished = false),
            ep("e1Reset", durationSec = 1800, progressSec = 0, finished = false),
            ep("e2Tail", durationSec = 1800, progressSec = 0, finished = false),
        )
        retained.syncWithItems(refreshedItems, refreshVersion = 2L) { id ->
            if (id == "e1" || id == "e1Reset") 2L else 1L
        }
        val merged = mergeRelevantProgress(
            previous = retained.map,
            allProgress = mapOf("other" to Repository.EpisodeProgress(100, false)),
            eids = refreshedItems.map { it.eid }.toSet(),
        )

        // Refreshed page-1 items must NOT be overridden by stale 1790s retained snapshots
        assertNull(merged["e1"])
        assertNull(merged["e1Reset"])
        // Un-refreshed page-2 tail item still retains its finished snapshot
        assertEquals(Repository.EpisodeProgress(1790, true), merged["e2Tail"])

        val todo = projectSubscriptionsInbox(refreshedItems, SubsFeedFilter.Todo, merged)
        assertEquals(listOf("e1", "e1Reset"), todo.map { it.eid })
        assertEquals(300, todo.first().progressSec)
        assertEquals(0, todo.last().progressSec)

        // RetainedEpisodeProgress also drops stale retained snapshot when episode base progress changes
        val retainedEp = RetainedEpisodeProgress()
        retainedEp.syncWithEpisode(ep("e1", durationSec = 1800, progressSec = 0, finished = false))
        retainedEp.value = Repository.EpisodeProgress(1790, true)
        retainedEp.syncWithEpisode(ep("e1", durationSec = 1800, progressSec = 300, finished = false))
        assertNull(retainedEp.value)
    }

    @Test
    fun publishProgressSuppressesIdenticalUpdates() {
        val (repo, _, _) = newRepo()
        val eps = listOf(ep("e1", durationSec = 1000), ep("e2", durationSec = 1000))

        repo.publishProgress(mapOf("e1" to 200, "e2" to 980), eps)
        val snap1 = repo.progressFlow.value
        assertEquals(Repository.EpisodeProgress(200, false), snap1["e1"])
        assertEquals(Repository.EpisodeProgress(980, true), snap1["e2"])

        // Identical values must not allocate or emit a new map
        repo.publishProgress(mapOf("e1" to 200, "e2" to 980), eps)
        assertSame(snap1, repo.progressFlow.value)

        // Subset with identical values must also be a no-op
        repo.publishProgress(mapOf("e1" to 200), eps)
        assertSame(snap1, repo.progressFlow.value)

        // Changing one entry emits a new map
        repo.publishProgress(mapOf("e1" to 250, "e2" to 980), eps)
        val snap2 = repo.progressFlow.value
        assertNotSame(snap1, snap2)
        assertEquals(Repository.EpisodeProgress(250, false), snap2["e1"])
    }

    @Test
    fun accountLifecycleResetsClearBoundedProgressMap() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":{"uid":"u1","nickname":"User 1"}}"""),
            )
            server.start()
            val base = server.url("").toString().trimEnd('/')
            val (repo, accounts, _) = newRepo(base)

            // 1. switchAccount clears both _progressFlow and underlying progressCache
            repo.recordLocalProgress("eA", 300, durationSec = 1800)
            assertEquals(1, repo.progressFlow.value.size)
            repo.switchAccount(null)
            assertTrue(repo.progressFlow.value.isEmpty())
            repo.recordLocalProgress("eNew", 50, durationSec = 1800)
            assertEquals(setOf("eNew"), repo.progressFlow.value.keys)

            // 2. removeAccount clears map
            val accId = accounts.accounts().first().id
            repo.removeAccount(accId)
            assertTrue(repo.progressFlow.value.isEmpty())

            // 3. finishLogin clears map
            accounts.save("tokB", "refB")
            repo.recordLocalProgress("eBeforeLogin", 120, durationSec = 1800)
            assertEquals(1, repo.progressFlow.value.size)
            val err = repo.finishLogin()
            assertNull(err)
            assertTrue(repo.progressFlow.value.isEmpty())
            repo.recordLocalProgress("eAfterLogin", 60, durationSec = 1800)
            assertEquals(setOf("eAfterLogin"), repo.progressFlow.value.keys)

            // 4. logout clears map
            repo.logout()
            assertTrue(repo.progressFlow.value.isEmpty())
            repo.recordLocalProgress("ePostLogout", 30, durationSec = 1800)
            assertEquals(setOf("ePostLogout"), repo.progressFlow.value.keys)
        }
    }

    @Test
    fun scopedProgressFlowSkipsEmissionsForUnrelatedEpisodes() = runBlocking {
        val progressFlow = MutableStateFlow<Map<String, Repository.EpisodeProgress>>(emptyMap())
        val items = (1..20).map { ep("e$it", durationSec = 1800) }
        val eids = items.map { it.eid }.toSet()

        val listEmissions = mutableListOf<Map<String, Repository.EpisodeProgress>>()
        val epEmissions = mutableListOf<Repository.EpisodeProgress?>()

        val job1 = launch(start = CoroutineStart.UNDISPATCHED) {
            relevantProgressFlow(progressFlow, eids).collect { listEmissions += it }
        }
        val job2 = launch(start = CoroutineStart.UNDISPATCHED) {
            episodeProgressFlow(progressFlow, "e5").collect { epEmissions += it }
        }

        // Initial emissions
        assertEquals(1, listEmissions.size)
        assertEquals(emptyMap<String, Repository.EpisodeProgress>(), listEmissions.last())
        assertEquals(1, epEmissions.size)
        assertNull(epEmissions.last())

        // Update unrelated episodes repeatedly -> zero new emissions
        for (tick in 1..20) {
            progressFlow.value = progressFlow.value + ("unrelated" to Repository.EpisodeProgress(tick * 15, false))
            yield()
        }
        assertEquals("Unrelated updates must not emit to list projection", 1, listEmissions.size)
        assertEquals("Unrelated updates must not emit to episode screen", 1, epEmissions.size)

        // Update e3 (in list, not e5) -> list emits once, e5 does not
        progressFlow.value = progressFlow.value + ("e3" to Repository.EpisodeProgress(120, false))
        yield()
        assertEquals(2, listEmissions.size)
        assertEquals(mapOf("e3" to Repository.EpisodeProgress(120, false)), listEmissions.last())
        assertEquals(1, epEmissions.size)

        // Update e5 -> both emit
        progressFlow.value = progressFlow.value + ("e5" to Repository.EpisodeProgress(600, false))
        yield()
        assertEquals(3, listEmissions.size)
        assertEquals(2, epEmissions.size)
        assertEquals(Repository.EpisodeProgress(600, false), epEmissions.last())

        job1.cancel()
        job2.cancel()
    }

    @Test
    fun projectionHelpersPreserveSemanticsAndSkipUnrelatedRebuilds() {
        val items = listOf(
            ep("e1", durationSec = 1000, progressSec = 0),
            ep("e2", durationSec = 1000, progressSec = 100),
            ep("e3", durationSec = 1000, progressSec = 990, finished = true),
        )
        val eids = items.map { it.eid }.toSet()

        // No matching progress returns emptyMap singleton
        val relEmpty = projectRelevantProgress(
            mapOf("other" to Repository.EpisodeProgress(500, false)),
            eids,
        )
        assertSame(emptyMap<String, Repository.EpisodeProgress>(), relEmpty)

        // Subscriptions Todo filter hides finished episodes once progress crosses completion
        val subsBefore = projectSubscriptionsInbox(items, SubsFeedFilter.Todo, relEmpty)
        assertEquals(listOf("e1", "e2"), subsBefore.map { it.eid })

        val relFinishE2 = projectRelevantProgress(
            mapOf(
                "other" to Repository.EpisodeProgress(500, false),
                "e2" to Repository.EpisodeProgress(975, true),
            ),
            eids,
        )
        val subsAfter = projectSubscriptionsInbox(items, SubsFeedFilter.Todo, relFinishE2)
        assertEquals(listOf("e1"), subsAfter.map { it.eid })

        // History listeningOnly keeps only progressSec > 0 && isTodo()
        val relStartE1 = projectRelevantProgress(
            mapOf("e1" to Repository.EpisodeProgress(60, false)),
            eids,
        )
        val histListening = projectHistoryItems(items, listeningOnly = true, relStartE1)
        assertEquals(listOf("e1", "e2"), histListening.map { it.eid })
        assertEquals(60, histListening.first().progressSec)

        // Podcast projection fills missing podcast metadata and overlays live progress
        val rawPodcastEps = listOf(ep("e1", durationSec = 1000, podcastTitle = ""))
        val pod = Podcast("p1", "My Show", coverUrl = "https://img/cover.png", color = ThemeColor("#112233"))
        val podProjected = projectPodcastEpisodes(rawPodcastEps, relStartE1, pod)
        assertEquals("My Show", podProjected.single().podcastTitle)
        assertEquals("https://img/cover.png", podProjected.single().coverUrl)
        assertEquals(60, podProjected.single().progressSec)
    }

    @Test
    fun benchmarkRecordLocalProgressAndListProjectionOver200Ticks() {
        val listSize = 100
        val ticks = 200
        val items = (0 until listSize).map { ep("list-$it", durationSec = 3600, progressSec = if (it % 2 == 0) 100 else 0) }
        val eids = items.map { it.eid }.toSet()

        // --- Baseline (before): unbounded map copy every 5s tick + unmemoized list projection every tick ---
        var baselineMap = (0 until 600).associate { "hist-$it" to Repository.EpisodeProgress(it * 5, false) }
        var baselineMapCopies = 0
        var baselineListProjections = 0
        val baselineStart = System.nanoTime()
        for (tick in 1..ticks) {
            val sec = tick * 5
            val prev = baselineMap["playing-unrelated"]
            if (prev == null || kotlin.math.abs(prev.progressSec - sec) >= 5) {
                baselineMap = baselineMap + ("playing-unrelated" to Repository.EpisodeProgress(sec, false))
                baselineMapCopies++
            }
            val projected = items.map { it.withLiveProgress(baselineMap) }.filter { it.isTodo() }
            if (projected.isNotEmpty()) baselineListProjections++
        }
        val baselineNs = System.nanoTime() - baselineStart

        // --- Optimized (after): bounded LRU + 15s threshold + scoped relevantProgress memoization ---
        val (repo, _, _) = newRepo()
        repo.publishProgress((0 until 600).associate { "hist-$it" to it * 5 })
        var afterMapCopies = 0
        var afterListProjections = 0
        var lastFlowRef = repo.progressFlow.value
        var lastRelevant = projectRelevantProgress(lastFlowRef, eids)
        var memoizedList = projectSubscriptionsInbox(items, SubsFeedFilter.Todo, lastRelevant)
        val afterStart = System.nanoTime()
        for (tick in 1..ticks) {
            val sec = tick * 5
            repo.recordLocalProgress("playing-unrelated", sec, durationSec = 3600)
            val curRef = repo.progressFlow.value
            if (curRef !== lastFlowRef) {
                lastFlowRef = curRef
                afterMapCopies++
                val nextRelevant = projectRelevantProgress(curRef, eids)
                if (nextRelevant != lastRelevant) {
                    lastRelevant = nextRelevant
                    memoizedList = projectSubscriptionsInbox(items, SubsFeedFilter.Todo, nextRelevant)
                    afterListProjections++
                }
            }
        }
        val afterNs = System.nanoTime() - afterStart

        println(
            "BENCHMARK (100 items x 200 ticks, unrelated playing): " +
                "baseline[mapCopies=$baselineMapCopies, listProjections=$baselineListProjections, mapSize=${baselineMap.size}, timeUs=${baselineNs / 1000}] vs " +
                "after[mapCopies=$afterMapCopies, listProjections=$afterListProjections, mapSize=${repo.progressFlow.value.size}, timeUs=${afterNs / 1000}]"
        )

        assertEquals(200, baselineMapCopies)
        assertEquals(200, baselineListProjections)
        assertEquals(601, baselineMap.size)
        // 15s threshold cuts 5s-tick emissions by ~3x (1 initial + 66 subsequent = 67)
        assertEquals(67, afterMapCopies)
        // Unrelated playing episode triggers ZERO list projections
        assertEquals(0, afterListProjections)
        assertEquals(Repository.MAX_PROGRESS_ENTRIES, repo.progressFlow.value.size)
        assertEquals(listSize, memoizedList.size)
    }

    @Test
    fun remoteWriteSurvivesAfter500LocalEntriesSaturateCache() {
        val (repo, _, _) = newRepo()
        val cap = Repository.MAX_PROGRESS_ENTRIES
        val protectedCap = Repository.MAX_PROTECTED_LOCAL_ENTRIES

        // 1. Saturate global progressCache with 500 distinct local playback records
        for (i in 0 until cap) {
            repo.recordLocalProgress("local-$i", 100 + (i % 60), durationSec = 1800)
        }
        assertEquals(cap, repo.progressFlow.value.size)

        // 2. Write a new remote progress record -> must NOT be immediately evicted by 500 historical local entries
        val remoteEp = ep("remote-new", durationSec = 1800, progressSec = 300, finished = false)
        repo.publishProgress(mapOf("remote-new" to 300), listOf(remoteEp))

        val snap1 = repo.progressFlow.value
        assertEquals(cap, snap1.size)
        assertEquals(Repository.EpisodeProgress(300, false), snap1["remote-new"])
        assertFalse("Oldest unprotected local-0 should be evicted", "local-0" in snap1)
        assertTrue("Active local-499 must survive", "local-${cap - 1}" in snap1)

        // 3. Write a batch of 50 more remote records -> all new remote records + protected recent local entries survive
        val remoteBatchEps = (0 until 50).map { ep("remote-batch-$it", durationSec = 1800) }
        repo.publishProgress(remoteBatchEps.associate { it.eid to 450 }, remoteBatchEps)

        val snap2 = repo.progressFlow.value
        assertEquals(cap, snap2.size)
        assertEquals(Repository.EpisodeProgress(300, false), snap2["remote-new"])
        for (i in 0 until 50) {
            assertEquals(Repository.EpisodeProgress(450, false), snap2["remote-batch-$i"])
        }
        // Oldest 51 unprotected local entries were evicted in LRU order
        for (i in 0 until 51) {
            assertFalse("Unprotected local-$i should be evicted", "local-$i" in snap2)
        }
        // Most recent protectedCap local entries (including activeLocalEid) remain protected
        for (i in cap - protectedCap until cap) {
            assertTrue("Recent local-$i should remain protected", "local-$i" in snap2)
        }
    }
}
