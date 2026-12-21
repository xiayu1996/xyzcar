package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.player.PlaybackCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SyncCacheAndCoalesceTest {

    private fun newAccountStore(): AccountStore {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = synchronized(map) { map[key] }
            override fun put(vararg pairs: Pair<String, String?>) = synchronized(map) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        return AccountStore(memKv).apply { save("tok1", "ref1") }
    }

    private fun addSecondAccount(accounts: AccountStore): String {
        val firstId = accounts.activeId
        accounts.activate(null)
        accounts.save("tok2", "ref2")
        val secondId = accounts.activeId!!
        accounts.activate(firstId)
        return secondId
    }

    private class MemoryLocalStore : RepoLocalStore {
        private val cache = HashMap<String, Pair<String, Long>>()
        override var recentSearches: List<String> = emptyList()
        override var autoRejected: List<String> = emptyList()
        override var autoFresh: Boolean = false
        override var queue: List<Episode> = emptyList()
        override val pendingProgress: List<PendingProgress> = emptyList()
        override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) = Unit
        override fun getCache(key: String): Pair<String, Long>? = cache[key]
        override fun putCache(key: String, value: String) { cache[key] = value to System.currentTimeMillis() }
        override fun dropAccount(id: String) { cache.clear() }
    }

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
        override fun loadSilent(ep: Episode, positionMs: Long) {
            currentEid = ep.eid
            currentPositionMs = positionMs
            mediaItemCount = 1
            isIdle = false
        }
        override fun seekSilent(positionMs: Long) { currentPositionMs = positionMs }
        override fun playEpisode(ep: Episode, positionMs: Long) {
            currentEid = ep.eid
            currentPositionMs = positionMs
            mediaItemCount = 1
            isPlaying = true
            playWhenReady = true
            isIdle = false
        }
        override fun playCurrent(resetToZero: Boolean) {
            if (resetToZero) currentPositionMs = 0L
            isPlaying = true
            playWhenReady = true
            isIdle = false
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
        }
    }

    private class CountingRepoStore(
        private val repo: Repository,
        private val accounts: AccountStore,
    ) : PlaybackCoordinator.Store {
        val invalidateCount = AtomicInteger(0)
        override val isLoggedIn: Boolean get() = repo.isLoggedIn
        override val isDemo: Boolean get() = repo.demo
        override val activeAccountId: String? get() = accounts.activeId
        override var lastPlayed: LastPlayed? = null
        override val pendingProgress: List<PendingProgress> get() = emptyList()
        override val speed: Float = 1f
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
        override fun recordLocalProgress(eid: String, progressSec: Int, durationSec: Int, finished: Boolean) =
            repo.recordLocalProgress(eid, progressSec, durationSec, finished)
        override fun resetHistoryMark(account: String?) = repo.resetHistoryMark(account)
        override fun invalidateProgressCaches() {
            invalidateCount.incrementAndGet()
            repo.invalidateProgressCaches()
        }
    }

    private fun historyJson(vararg eids: String): String {
        val items = eids.joinToString(",") { eid ->
            """{"episode":{"eid":"$eid","pid":"p1","title":"Title $eid","duration":1800,"enclosure":{"url":"https://audio.example/$eid.m4a"}}}"""
        }
        return """{"data":[$items]}"""
    }

    private fun inboxJson(vararg eids: String): String {
        val items = eids.joinToString(",") { eid ->
            """{"eid":"$eid","pid":"p1","title":"Title $eid","duration":1800,"enclosure":{"url":"https://audio.example/$eid.m4a"}}"""
        }
        return """{"data":[$items]}"""
    }

    private fun progressJson(entries: List<Triple<String, Int, String>>, requestBody: String? = null): String {
        val filtered = if (requestBody.isNullOrEmpty()) entries else entries.filter { (eid, _, _) -> "\"$eid\"" in requestBody }
        val items = filtered.joinToString(",") { (eid, sec, at) ->
            """{"eid":"$eid","pid":"p1","progress":$sec,"playedAt":"$at"}"""
        }
        return """{"data":[$items]}"""
    }

    private fun episodeGetJson(eid: String, mediaId: String = "media-$eid"): String =
        """{"data":{"eid":"$eid","pid":"p1","title":"Episode $eid","shownotes":"<p>Notes</p>","duration":1200,"enclosure":{"url":"https://audio.example/$eid.m4a"},"transcript":{"mediaId":"$mediaId"}}}"""

    private fun transcriptJson(): String =
        """[{"startMs":0,"text":"Hello world"}]"""

    @Test
    fun unchangedFullSyncSkipsCacheInvalidationAndHistoryReload() = runBlocking {
        val historyHits = AtomicInteger()
        val inboxHits = AtomicInteger()
        val subsHits = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> {
                    historyHits.incrementAndGet()
                    MockResponse().setBody(historyJson("e1", "e2"))
                }
                "/v1/playback-progress/list" -> MockResponse().setBody(
                    progressJson(
                        listOf(
                            Triple("e1", 120, "2026-12-20T08:00:00.000Z"),
                            Triple("e2", 300, "2026-12-19T08:00:00.000Z"),
                        ),
                        request.body.readUtf8(),
                    ),
                )
                "/v1/inbox/list" -> {
                    inboxHits.incrementAndGet()
                    MockResponse().setBody(inboxJson("e1", "e2"))
                }
                "/v1/subscription/list" -> {
                    subsHits.incrementAndGet()
                    MockResponse().setBody("""{"data":[{"pid":"p1","title":"Pod 1"}]}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val mainExecutor = Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val base = server.url("").toString().trimEnd('/')
            val accounts = newAccountStore()
            val api = XyzApi(accounts, base = base, webBase = base)
            val repo = Repository(api, MemoryLocalStore(), accounts)
            val store = CountingRepoStore(repo, accounts)
            val engine = FakeEngine()
            var nowMs = 1_000L
            val coord = PlaybackCoordinator(
                store = store,
                ioScope = ioScope,
                mainScope = mainScope,
                clockElapsedMs = { nowMs },
            )

            // Sync 1: establishes remote history fingerprint
            withContext(mainDispatcher) { coord.attachEngine(engine) }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 1) delay(10)
            }
            assertEquals(1, store.invalidateCount.get())
            assertEquals(1, coord.historyRevision.value)

            // Populate list caches (simulating open History & Subscriptions screens)
            repo.history(null, force = false)
            repo.inbox(null, force = false)
            repo.subscriptionsFirstPage(force = false)
            val historyHitsBefore = historyHits.get()
            val inboxHitsBefore = inboxHits.get()
            val subsHitsBefore = subsHits.get()

            // Sync 2: identical remote history & progress after foreground resume
            nowMs += PlaybackCoordinator.SYNC_FRESH_MS + 1_000L
            withContext(mainDispatcher) { coord.onForeground() }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 2) delay(10)
            }

            // Invalidation and historyRevision must NOT fire on unchanged sync
            assertEquals("invalidateProgressCaches should not run on unchanged sync", 1, store.invalidateCount.get())
            assertEquals("historyRevision should not increment on unchanged sync", 1, coord.historyRevision.value)
            assertEquals("syncVersion should still increment for PlayerConnection", 2, coord.syncVersion.value)

            // Cached list pages remain intact -> 0 follow-up list refetches
            val historyAfterSync = historyHits.get()
            assertEquals("sync 2 should only fetch history once inside remoteSyncSnapshot", historyHitsBefore + 1, historyAfterSync)
            repo.history(null, force = false)
            repo.inbox(null, force = false)
            repo.subscriptionsFirstPage(force = false)
            assertEquals("cached history page should not be invalidated", historyAfterSync, historyHits.get())
            assertEquals("cached inbox page should not be invalidated", inboxHitsBefore, inboxHits.get())
            assertEquals("cached subscriptions page should not be invalidated", subsHitsBefore, subsHits.get())
        } finally {
            ioScope.cancel()
            mainScope.cancel()
            mainExecutor.shutdownNow()
            server.shutdown()
        }
    }

    @Test
    fun progressOnlyRemoteUpdateEmitsProgressFlowWithoutInvalidatingCaches() = runBlocking {
        val currentProgress = AtomicReference(
            listOf(
                Triple("e1", 120, "2026-12-20T08:00:00.000Z"),
                Triple("e2", 300, "2026-12-19T08:00:00.000Z"),
            ),
        )
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> MockResponse().setBody(historyJson("e1", "e2"))
                "/v1/playback-progress/list" -> MockResponse().setBody(progressJson(currentProgress.get(), request.body.readUtf8()))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val mainExecutor = Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val base = server.url("").toString().trimEnd('/')
            val accounts = newAccountStore()
            val api = XyzApi(accounts, base = base, webBase = base)
            val repo = Repository(api, MemoryLocalStore(), accounts)
            val store = CountingRepoStore(repo, accounts)
            val engine = FakeEngine()
            var nowMs = 1_000L
            val coord = PlaybackCoordinator(
                store = store,
                ioScope = ioScope,
                mainScope = mainScope,
                clockElapsedMs = { nowMs },
            )

            // Sync 1
            withContext(mainDispatcher) { coord.attachEngine(engine) }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 1) delay(10)
            }
            assertEquals(120, repo.progressFlow.value["e1"]?.progressSec)
            assertEquals(1, store.invalidateCount.get())
            assertEquals(1, coord.historyRevision.value)

            // Sync 2: another device updates progress on e1 (same history order)
            currentProgress.set(
                listOf(
                    Triple("e1", 540, "2026-12-20T09:00:00.000Z"),
                    Triple("e2", 300, "2026-12-19T08:00:00.000Z"),
                ),
            )
            nowMs += PlaybackCoordinator.SYNC_FRESH_MS + 1_000L
            withContext(mainDispatcher) { coord.onForeground() }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 2) delay(10)
            }

            assertEquals("progressFlow should emit updated seconds", 540, repo.progressFlow.value["e1"]?.progressSec)
            assertEquals("progress-only update must skip invalidateProgressCaches", 1, store.invalidateCount.get())
            assertEquals("progress-only update must not bump historyRevision", 1, coord.historyRevision.value)
        } finally {
            ioScope.cancel()
            mainScope.cancel()
            mainExecutor.shutdownNow()
            server.shutdown()
        }
    }

    @Test
    fun newRemoteEpisodeOrOrderChangeInvalidatesCachesAndIncrementsHistoryRevision() = runBlocking {
        val currentHistory = AtomicReference(listOf("e1", "e2"))
        val currentProgress = AtomicReference(
            listOf(
                Triple("e1", 120, "2026-12-20T08:00:00.000Z"),
                Triple("e2", 300, "2026-12-19T08:00:00.000Z"),
            ),
        )
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> MockResponse().setBody(historyJson(*currentHistory.get().toTypedArray()))
                "/v1/playback-progress/list" -> MockResponse().setBody(progressJson(currentProgress.get(), request.body.readUtf8()))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val mainExecutor = Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val base = server.url("").toString().trimEnd('/')
            val accounts = newAccountStore()
            val api = XyzApi(accounts, base = base, webBase = base)
            val repo = Repository(api, MemoryLocalStore(), accounts)
            val store = CountingRepoStore(repo, accounts)
            val engine = FakeEngine()
            var nowMs = 1_000L
            val coord = PlaybackCoordinator(
                store = store,
                ioScope = ioScope,
                mainScope = mainScope,
                clockElapsedMs = { nowMs },
            )

            // Sync 1
            withContext(mainDispatcher) { coord.attachEngine(engine) }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 1) delay(10)
            }
            assertEquals(1, store.invalidateCount.get())
            assertEquals(1, coord.historyRevision.value)

            // Sync 2: new episode e3 appears at the top of remote history
            currentHistory.set(listOf("e3", "e1", "e2"))
            currentProgress.set(
                listOf(
                    Triple("e3", 60, "2026-12-20T10:00:00.000Z"),
                    Triple("e1", 120, "2026-12-20T08:00:00.000Z"),
                    Triple("e2", 300, "2026-12-19T08:00:00.000Z"),
                ),
            )
            nowMs += PlaybackCoordinator.SYNC_FRESH_MS + 1_000L
            withContext(mainDispatcher) { coord.onForeground() }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 2) delay(10)
            }
            assertEquals("new top episode must invalidate caches", 2, store.invalidateCount.get())
            assertEquals("new top episode must increment historyRevision", 2, coord.historyRevision.value)

            // Sync 3: existing episode e2 moves to the top (ordering change)
            currentHistory.set(listOf("e2", "e3", "e1"))
            currentProgress.set(
                listOf(
                    Triple("e2", 400, "2026-12-20T11:00:00.000Z"),
                    Triple("e3", 60, "2026-12-20T10:00:00.000Z"),
                    Triple("e1", 120, "2026-12-20T08:00:00.000Z"),
                ),
            )
            nowMs += PlaybackCoordinator.SYNC_FRESH_MS + 1_000L
            withContext(mainDispatcher) { coord.onForeground() }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 3) delay(10)
            }
            assertEquals("ordering change must invalidate caches", 3, store.invalidateCount.get())
            assertEquals("ordering change must increment historyRevision", 3, coord.historyRevision.value)

            // Account switch resets remote history fingerprint even if next account has identical eids
            val acct2 = addSecondAccount(accounts)
            withContext(mainDispatcher) { coord.onAccountChanging() }
            repo.switchAccount(acct2)
            withContext(mainDispatcher) { coord.onAccountAttached() }
            withTimeout(5_000L) {
                while (coord.syncVersion.value < 4) delay(10)
            }
            assertEquals("account switch must reset fingerprint and invalidate on first sync", 4, store.invalidateCount.get())
            assertEquals("account switch must increment historyRevision on first sync", 4, coord.historyRevision.value)
        } finally {
            ioScope.cancel()
            mainScope.cancel()
            mainExecutor.shutdownNow()
            server.shutdown()
        }
    }

    @Test
    fun concurrentEpisodeAndTranscriptCoalesceIntoSingleEpisodeGetRequest() = runBlocking {
        val episodeGetHits = AtomicInteger()
        val transcriptHits = AtomicInteger()
        val episodeRequestArrived = CountDownLatch(1)
        val releaseEpisodeResponse = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/episode/get") -> {
                        episodeGetHits.incrementAndGet()
                        episodeRequestArrived.countDown()
                        releaseEpisodeResponse.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody(episodeGetJson("eCoal", mediaId = "mCoal"))
                    }
                    path.startsWith("/v1/episode-transcript/get") -> {
                        transcriptHits.incrementAndGet()
                        val cdnUrl = server.url("/cdn/transcript.json").toString()
                        MockResponse().setBody("""{"data":{"transcriptUrl":"$cdnUrl"}}""")
                    }
                    path == "/cdn/transcript.json" -> {
                        MockResponse().setBody(transcriptJson())
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val accounts = newAccountStore()
            val api = XyzApi(accounts, base = base, webBase = base)
            val repo = Repository(api, MemoryLocalStore(), accounts)

            val (ep, lines) = supervisorScope {
                val epJob = async(Dispatchers.IO) { repo.episode("eCoal") }
                assertTrue("first episode/get request should reach server", episodeRequestArrived.await(5, TimeUnit.SECONDS))
                val trJob = async(Dispatchers.IO) { repo.transcript("eCoal") }
                // Give transcript() coroutine a moment to join inFlight["ep:eCoal"] before releasing
                delay(50)
                releaseEpisodeResponse.countDown()
                epJob.await() to trJob.await()
            }

            assertEquals("eCoal", ep.eid)
            assertEquals(1, lines.size)
            assertEquals("Hello world", lines.first().text)
            assertEquals("concurrent episode() and transcript() must share 1 GET /v1/episode/get", 1, episodeGetHits.get())
            assertEquals(1, transcriptHits.get())
        } finally {
            releaseEpisodeResponse.countDown()
            server.shutdown()
        }
    }

    @Test
    fun coalescedCallerCancellationPreservesSharedFetchAndErrorClearsInFlight() = runBlocking {
        val cancelEpHits = AtomicInteger()
        val cancelArrived = CountDownLatch(1)
        val cancelRelease = CountDownLatch(1)
        val errEpHits = AtomicInteger()
        val switchEpHits = AtomicInteger()
        val switchArrived = CountDownLatch(1)
        val switchRelease = CountDownLatch(1)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("eid=eCancel") -> {
                        cancelEpHits.incrementAndGet()
                        cancelArrived.countDown()
                        cancelRelease.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody(episodeGetJson("eCancel"))
                    }
                    path.contains("eid=eErr") -> {
                        val n = errEpHits.incrementAndGet()
                        if (n == 1) MockResponse().setResponseCode(500).setBody("{}")
                        else MockResponse().setBody(episodeGetJson("eErr"))
                    }
                    path.contains("eid=eSwitch") -> {
                        val n = switchEpHits.incrementAndGet()
                        if (n == 1) {
                            switchArrived.countDown()
                            switchRelease.await(5, TimeUnit.SECONDS)
                        }
                        MockResponse().setBody(episodeGetJson("eSwitch"))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val accounts = newAccountStore()
            val acct2 = addSecondAccount(accounts)
            val api = XyzApi(accounts, base = base, webBase = base)
            val repo = Repository(api, MemoryLocalStore(), accounts)

            // 1. Cancelling caller 1 must not cancel the shared fetch for caller 2
            val ep2 = supervisorScope {
                val caller1 = async(Dispatchers.IO) { repo.episode("eCancel") }
                assertTrue("first request should arrive", cancelArrived.await(5, TimeUnit.SECONDS))
                val caller2 = async(Dispatchers.IO) { repo.episode("eCancel") }
                delay(50)
                caller1.cancelAndJoin()
                cancelRelease.countDown()
                caller2.await()
            }
            assertEquals("eCancel", ep2.eid)
            assertEquals("shared fetch should still execute only once", 1, cancelEpHits.get())

            // 2. Error clears inFlight immediately so immediate retry succeeds
            val err = runCatching { repo.episode("eErr") }.exceptionOrNull()
            assertNotNull("first call should fail on HTTP 500", err)
            val recovered = repo.episode("eErr")
            assertEquals("eErr", recovered.eid)
            assertEquals("retry after error should issue a fresh request", 2, errEpHits.get())

            // 3. switchAccount clears inFlight so new account does not join old account's fetch
            val (oldErr, newEp) = supervisorScope {
                val oldCall = async(Dispatchers.IO) { repo.episode("eSwitch") }
                assertTrue("old account request should arrive", switchArrived.await(5, TimeUnit.SECONDS))
                repo.switchAccount(acct2)
                val newCall = async(Dispatchers.IO) { repo.episode("eSwitch") }
                val epNew = newCall.await()
                switchRelease.countDown()
                val errOld = runCatching { oldCall.await() }.exceptionOrNull()
                errOld to epNew
            }
            assertTrue("old account call should fail with AccountSwitchedException, got $oldErr", oldErr is AccountSwitchedException)
            assertEquals("eSwitch", newEp.eid)
            assertEquals("new account must issue its own fetch after inFlight clear", 2, switchEpHits.get())
        } finally {
            cancelRelease.countDown()
            switchRelease.countDown()
            server.shutdown()
        }
    }
}
