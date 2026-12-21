package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.ui.PagedHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ProgressBatchHydrationTest {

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

    private fun newRepo(server: MockWebServer): Triple<Repository, AccountStore, MemLocalStore> {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = synchronized(map) { map[key] }
            override fun put(vararg pairs: Pair<String, String?>) = synchronized(map) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        val accounts = AccountStore(memKv).apply { save("tokA", "refA") }
        val local = MemLocalStore(accounts)
        val base = server.url("").toString().trimEnd('/')
        val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
        return Triple(repo, accounts, local)
    }

    private fun parseRequestedEids(body: String): List<String> {
        val obj = Json.parseToJsonElement(body).jsonObject
        val arr = obj["eids"]?.jsonArray ?: JsonArray(emptyList())
        return arr.map { it.jsonPrimitive.content }
    }

    private fun progressListJson(
        eids: List<String>,
        progressOf: (String) -> Int,
        playedAt: String = "2026-12-17T08:00:00.000Z",
    ): String {
        val entries = eids.joinToString(",") { eid ->
            """{"eid":"$eid","pid":"p1","progress":${progressOf(eid)},"playedAt":"$playedAt"}"""
        }
        return """{"data":[$entries]}"""
    }

    private fun epJson(eid: String, duration: Int = 1800): String =
        """{"eid":"$eid","pid":"p1","title":"单集$eid","duration":$duration,""" +
            """"enclosure":{"url":"https://a.example/$eid.m4a"},"podcast":{"pid":"p1","title":"节目1"}}"""

    private fun inboxPageJson(eids: List<String>, loadMoreKey: String?): String {
        val data = eids.joinToString(",") { epJson(it) }
        val keyField = if (loadMoreKey != null) ""","loadMoreKey":"$loadMoreKey"""" else ""
        return """{"data":[$data]$keyField}"""
    }

    private fun historyPageJson(eids: List<String>, loadMoreKey: String?): String {
        val data = eids.joinToString(",") { """{"episode":${epJson(it)}}""" }
        val keyField = if (loadMoreKey != null) ""","loadMoreKey":"$loadMoreKey"""" else ""
        return """{"data":[$data]$keyField}"""
    }

    @Test
    fun withProgressRunsThreeChunksConcurrentlyInAboutOneRttAndBoundsParallelism() = runBlocking {
        val delayMs = 200L
        val chunkBarrier = CountDownLatch(3)
        val allThreeConcurrent = AtomicBoolean(true)
        val chunkSizes = Collections.synchronizedList(mutableListOf<Int>())

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/playback-progress/list") return MockResponse().setResponseCode(404)
                val eids = parseRequestedEids(request.body.readUtf8())
                chunkSizes += eids.size
                chunkBarrier.countDown()
                if (!chunkBarrier.await(5, TimeUnit.SECONDS)) {
                    allThreeConcurrent.set(false)
                }
                val body = progressListJson(eids, { eid -> eid.removePrefix("e").toInt() * 10 })
                return MockResponse()
                    .setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
                    .setBody(body)
            }
        }
        server.start()
        try {
            val (repo) = newRepo(server)
            val eps = (1..150).map { i -> Episode("e$i", "p1", "Ep $i", durationSec = 3600) }
            val t0 = System.nanoTime()
            val hydrated = repo.withProgress(eps)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("all 3 chunks must arrive concurrently", allThreeConcurrent.get())
            assertEquals(0L, chunkBarrier.count)
            assertEquals(listOf(50, 50, 50), chunkSizes.sorted())
            // 3 serial chunks would take >= 600ms; parallel should finish near 1 RTT (~200ms)
            assertTrue("expected ~1 RTT (< 550ms) instead of 3 RTTs (>= 600ms), got ${elapsedMs}ms", elapsedMs < 550L)
            assertEquals(150, hydrated.size)
            for (i in 1..150) {
                assertEquals(i * 10, hydrated[i - 1].progressSec)
                assertEquals(i * 10, repo.progressFlow.value["e$i"]?.progressSec)
            }
        } finally {
            server.shutdown()
        }

        // Verify semaphore bounds concurrency to <= PROGRESS_MAX_CONCURRENCY across 6 chunks (300 IDs)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val boundedServer = MockWebServer()
        boundedServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/playback-progress/list") return MockResponse().setResponseCode(404)
                val cur = inFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(cur, ::maxOf)
                val eids = parseRequestedEids(request.body.readUtf8())
                Thread.sleep(60)
                inFlight.decrementAndGet()
                return MockResponse().setBody(progressListJson(eids, { eid -> eid.removePrefix("e").toInt() }))
            }
        }
        boundedServer.start()
        try {
            val (repo) = newRepo(boundedServer)
            val eps = (1..300).map { i -> Episode("e$i", "p1", "Ep $i", durationSec = 3600) }
            val hydrated = repo.withProgress(eps)
            assertEquals(300, hydrated.size)
            assertEquals(300, hydrated.last().progressSec)
            assertTrue("expected parallel execution (>= 2 in flight), got ${maxInFlight.get()}", maxInFlight.get() >= 2)
            assertTrue(
                "expected bounded concurrency (<= ${Repository.PROGRESS_MAX_CONCURRENCY}), got ${maxInFlight.get()}",
                maxInFlight.get() <= Repository.PROGRESS_MAX_CONCURRENCY,
            )
        } finally {
            boundedServer.shutdown()
        }
    }

    @Test
    fun remoteSyncSnapshotAndReconcileRunThreeProgressChunksConcurrentlyInAboutOneRtt() = runBlocking {
        val delayMs = 200L
        val activeBarrier = AtomicReference(CountDownLatch(3))
        val allConcurrent = AtomicBoolean(true)
        val progressChunkCounts = Collections.synchronizedList(mutableListOf<Int>())

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> MockResponse().setBody(historyPageJson(emptyList(), null))
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    progressChunkCounts += eids.size
                    val barrier = activeBarrier.get()
                    barrier.countDown()
                    if (!barrier.await(5, TimeUnit.SECONDS)) {
                        allConcurrent.set(false)
                    }
                    val body = progressListJson(
                        eids = eids,
                        progressOf = { eid -> eid.removePrefix("p").toInt() * 5 },
                        playedAt = "2099-01-01T00:00:00.000Z",
                    )
                    MockResponse()
                        .setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setBody(body)
                }
                "/v1/playback-progress/update" -> MockResponse().setBody("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val (repo, accounts, local) = newRepo(server)
            val acc = accounts.activeId!!
            local.updatePending(acc) {
                (1..150).map { i ->
                    PendingProgress(
                        eid = "p$i",
                        pid = "pod1",
                        progressSec = 10,
                        playedAt = "2026-12-17T07:00:00.000Z",
                        id = "id-$i",
                    )
                }
            }

            // 1. remoteSyncSnapshot() runs 3 chunks of 50 in ~1 RTT
            val t0 = System.nanoTime()
            val snap = repo.remoteSyncSnapshot(currentEid = null, account = acc)
            val snapMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("remoteSyncSnapshot chunks must run concurrently", allConcurrent.get())
            assertEquals(listOf(50, 50, 50), progressChunkCounts.sorted())
            assertTrue("remoteSyncSnapshot expected ~1 RTT (< 550ms), got ${snapMs}ms", snapMs < 550L)
            assertEquals(150, snap.queriedEids.size)
            assertEquals(150, snap.rawProgressMap.size)
            for (i in 1..150) {
                assertEquals(i * 5, snap.rawProgressMap["p$i"]?.first)
            }

            // 2. reconcileAndFlushPending() runs 3 chunks of 50 in ~1 RTT
            progressChunkCounts.clear()
            allConcurrent.set(true)
            activeBarrier.set(CountDownLatch(3))

            val t1 = System.nanoTime()
            val outcome = repo.reconcileAndFlushPending(
                account = acc,
                knownRemoteMap = null,
                knownQueriedEids = null,
            )
            val reconcileMs = (System.nanoTime() - t1) / 1_000_000L

            assertTrue("reconcileAndFlushPending chunks must run concurrently", allConcurrent.get())
            assertEquals(listOf(50, 50, 50), progressChunkCounts.sorted())
            assertTrue("reconcileAndFlushPending expected ~1 RTT (< 550ms), got ${reconcileMs}ms", reconcileMs < 550L)
            assertEquals(150, outcome.dropped.size)
            assertTrue(outcome.uploaded.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deferredInboxBatchFor100ItemsUsesTwoParallelProgressRequestsAndCutsRtts() = runBlocking {
        val delayMs = 150L
        val inboxHits = AtomicInteger()
        val progressChunkSizes = Collections.synchronizedList(mutableListOf<Int>())
        val progressBarrier = CountDownLatch(2)
        val progressParallel = AtomicBoolean(true)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/inbox/list" -> {
                    val pageNum = inboxHits.incrementAndGet()
                    val start = (pageNum - 1) * 20 + 1
                    val eids = (start until start + 20).map { "i$it" }
                    val nextKey = if (pageNum < 6) "k${pageNum + 1}" else null
                    MockResponse()
                        .setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setBody(inboxPageJson(eids, nextKey))
                }
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    progressChunkSizes += eids.size
                    progressBarrier.countDown()
                    if (!progressBarrier.await(5, TimeUnit.SECONDS)) {
                        progressParallel.set(false)
                    }
                    MockResponse()
                        .setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setBody(progressListJson(eids, { eid -> eid.removePrefix("i").toInt() * 12 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val (repo) = newRepo(server)
            val t0 = System.nanoTime()
            val page = repo.inboxBatch(key = null, maxPages = 5, maxItems = 100, force = true)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertEquals(5, inboxHits.get())
            assertEquals(listOf(50, 50), progressChunkSizes.sorted())
            assertTrue("both 50-item progress requests must run in parallel", progressParallel.get())
            // 5 list RTTs + 1 parallel progress RTT = 6 RTTs (~900ms) vs 10-RTT baseline (>= 1500ms)
            assertTrue("expected < 1400ms (6 RTTs vs 10-RTT baseline 1500ms), got ${elapsedMs}ms", elapsedMs < 1400L)
            assertEquals(100, page.items.size)
            assertEquals("i1", page.items.first().eid)
            assertEquals("i100", page.items.last().eid)
            assertEquals(JsonPrimitive("k6"), page.loadMoreKey)
            for (i in 1..100) {
                assertEquals(i * 12, page.items[i - 1].progressSec)
                assertEquals(i * 12, repo.progressFlow.value["i$i"]?.progressSec)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deferredHistoryBatchFor80ItemsUsesTwoParallelProgressRequestsAndCutsRtts() = runBlocking {
        val delayMs = 150L
        val historyHits = AtomicInteger()
        val progressChunkSizes = Collections.synchronizedList(mutableListOf<Int>())
        val progressBarrier = CountDownLatch(2)
        val progressParallel = AtomicBoolean(true)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> {
                    val pageNum = historyHits.incrementAndGet()
                    val start = (pageNum - 1) * 20 + 1
                    val eids = (start until start + 20).map { "h$it" }
                    val nextKey = if (pageNum < 5) "hk${pageNum + 1}" else null
                    MockResponse()
                        .setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setBody(historyPageJson(eids, nextKey))
                }
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    progressChunkSizes += eids.size
                    progressBarrier.countDown()
                    if (!progressBarrier.await(5, TimeUnit.SECONDS)) {
                        progressParallel.set(false)
                    }
                    MockResponse()
                        .setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setBody(progressListJson(eids, { eid -> eid.removePrefix("h").toInt() * 7 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val (repo) = newRepo(server)
            val t0 = System.nanoTime()
            val page = repo.historyBatch(key = null, maxPages = 4, maxItems = 80, force = true)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertEquals(4, historyHits.get())
            assertEquals(listOf(30, 50), progressChunkSizes.sorted())
            assertTrue("both progress requests must run in parallel", progressParallel.get())
            // 4 list RTTs + 1 parallel progress RTT = 5 RTTs (~750ms) vs 8-RTT baseline (>= 1200ms)
            assertTrue("expected < 1100ms (5 RTTs vs 8-RTT baseline 1200ms), got ${elapsedMs}ms", elapsedMs < 1100L)
            assertEquals(80, page.items.size)
            assertEquals("h1", page.items.first().eid)
            assertEquals("h80", page.items.last().eid)
            assertEquals(JsonPrimitive("hk5"), page.loadMoreKey)
            for (i in 1..80) {
                assertEquals(i * 7, page.items[i - 1].progressSec)
                assertEquals(i * 7, repo.progressFlow.value["h$i"]?.progressSec)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deferredBatchStopsEarlyOnNullKeyEmptyPageAndCapAndDeduplicates() = runBlocking {
        // Case 1: loadMoreKey becomes null on page 2 with overlapping eids
        val hits1 = AtomicInteger()
        val server1 = MockWebServer()
        server1.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/inbox/list" -> when (hits1.incrementAndGet()) {
                    1 -> MockResponse().setBody(inboxPageJson(listOf("a1", "a2", "a3"), "k2"))
                    2 -> MockResponse().setBody(inboxPageJson(listOf("a2", "a4"), null))
                    else -> MockResponse().setResponseCode(500)
                }
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    MockResponse().setBody(progressListJson(eids, { 120 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server1.start()
        try {
            val (repo) = newRepo(server1)
            val page = repo.inboxBatch(key = null, maxPages = 5, maxItems = 100, force = true)
            assertEquals(2, hits1.get())
            assertEquals(listOf("a1", "a2", "a3", "a4"), page.items.map { it.eid })
            assertNull(page.loadMoreKey)
        } finally {
            server1.shutdown()
        }

        // Case 2: empty page stops early and clears loadMoreKey so PagedHolder marks end = true
        val hits2 = AtomicInteger()
        val server2 = MockWebServer()
        server2.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> when (hits2.incrementAndGet()) {
                    1 -> MockResponse().setBody(historyPageJson(listOf("h1", "h2"), "k2"))
                    2 -> MockResponse().setBody(historyPageJson(emptyList(), "k3"))
                    else -> MockResponse().setResponseCode(500)
                }
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    MockResponse().setBody(progressListJson(eids, { 300 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server2.start()
        try {
            val (repo) = newRepo(server2)
            val page = repo.historyBatch(key = null, maxPages = 5, maxItems = 80, force = true)
            assertEquals(2, hits2.get())
            assertEquals(listOf("h1", "h2"), page.items.map { it.eid })
            assertNull(page.loadMoreKey)
        } finally {
            server2.shutdown()
        }

        // Case 3: maxItems cap stops collecting before maxPages
        val hits3 = AtomicInteger()
        val server3 = MockWebServer()
        server3.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/inbox/list" -> {
                    val n = hits3.incrementAndGet()
                    val eids = ((n - 1) * 20 + 1..n * 20).map { "c$it" }
                    MockResponse().setBody(inboxPageJson(eids, "k${n + 1}"))
                }
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    MockResponse().setBody(progressListJson(eids, { 60 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server3.start()
        try {
            val (repo) = newRepo(server3)
            val page = repo.inboxBatch(key = null, maxPages = 5, maxItems = 40, force = true)
            assertEquals(2, hits3.get())
            assertEquals(40, page.items.size)
            assertEquals(JsonPrimitive("k3"), page.loadMoreKey)
        } finally {
            server3.shutdown()
        }
    }

    @Test
    fun networkErrorMidRawWaveSurfacesInPagedHolderAndHaltsAutoRetryUntilManualRetry() = runBlocking {
        val inboxHits = AtomicInteger()
        val progressHits = AtomicInteger()
        val failPage3 = AtomicBoolean(true)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/inbox/list" -> {
                    inboxHits.incrementAndGet()
                    val body = request.body.readUtf8()
                    val key = (Json.parseToJsonElement(body) as? JsonObject)?.get("loadMoreKey")?.jsonPrimitive?.content
                    when (key) {
                        null -> MockResponse().setBody(inboxPageJson((1..20).map { "e$it" }, "k2"))
                        "k2" -> MockResponse().setBody(inboxPageJson((21..40).map { "e$it" }, "k3"))
                        "k3" -> if (failPage3.get()) {
                            MockResponse().setResponseCode(500).setBody("{}")
                        } else {
                            MockResponse().setBody(inboxPageJson((41..60).map { "e$it" }, "k4"))
                        }
                        else -> MockResponse().setBody(inboxPageJson(emptyList(), null))
                    }
                }
                "/v1/playback-progress/list" -> {
                    progressHits.incrementAndGet()
                    val eids = parseRequestedEids(request.body.readUtf8())
                    MockResponse().setBody(progressListJson(eids, { 1800 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val (repo) = newRepo(server)
            val holder = PagedHolder<Episode>(
                scope = CoroutineScope(Dispatchers.Unconfined),
                onAuthExpired = {},
                dedupeKey = { it.eid },
            ) { key -> repo.inbox(key) }

            holder.refresh()
            withTimeout(5_000L) { while (holder.loading || !holder.loadedOnce) delay(5) }
            assertEquals(20, holder.items.size)
            assertEquals(1, inboxHits.get())
            assertEquals(1, progressHits.get())
            assertNull(holder.error)

            // Wave fails mid-batch on page 3: error surfaces, no partial items appended, no progress call for failed wave
            holder.loadMoreBatch { key -> repo.inboxBatch(key, maxPages = 3, maxItems = 80) }
            withTimeout(5_000L) { while (holder.loading || holder.error == null) delay(5) }
            assertNotNull(holder.error)
            assertFalse(holder.end)
            assertEquals(20, holder.items.size)
            assertEquals(3, inboxHits.get())
            assertEquals(1, progressHits.get())

            // Automatic triggers (loadMoreBatch / loadMore) must stay halted while error != null
            repeat(5) {
                holder.loadMoreBatch { key -> repo.inboxBatch(key, maxPages = 3, maxItems = 80) }
                holder.loadMore()
            }
            assertEquals(3, inboxHits.get())
            assertEquals(1, progressHits.get())

            // Manual retry clears error and resumes from k2 cleanly
            failPage3.set(false)
            holder.retry()
            withTimeout(5_000L) { while (holder.loading || holder.items.size < 40) delay(5) }
            assertNull(holder.error)
            assertEquals(40, holder.items.size)
            assertEquals("e21", holder.items[20].eid)
            assertEquals("e40", holder.items[39].eid)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parallelRemoteProgressPropagatesCancellationAndAccountSwitch() = runBlocking {
        // 1. Cancellation propagates without hanging
        val slowServer = MockWebServer()
        slowServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> MockResponse().setBody(historyPageJson(emptyList(), null))
                "/v1/playback-progress/list" -> MockResponse()
                    .setHeadersDelay(3, TimeUnit.SECONDS)
                    .setBody("""{"data":[]}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        slowServer.start()
        try {
            val (repo, accounts, local) = newRepo(slowServer)
            val acc = accounts.activeId!!
            local.updatePending(acc) {
                (1..120).map { i ->
                    PendingProgress(
                        eid = "c$i",
                        pid = "p1",
                        progressSec = 10,
                        playedAt = "2026-12-17T07:00:00.000Z",
                        id = "cid-$i",
                    )
                }
            }
            val t0 = System.nanoTime()
            val timedOut = withTimeoutOrNull(150L) { repo.remoteSyncSnapshot(null, acc) }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertNull(timedOut)
            assertTrue("expected prompt cancellation, got ${elapsedMs}ms", elapsedMs < 1500L)

            val job = async(Dispatchers.IO) { repo.remoteSyncSnapshot(null, acc) }
            delay(50)
            job.cancel()
            val err = runCatching { job.await() }.exceptionOrNull()
            assertTrue("expected CancellationException, got $err", err is CancellationException)
        } finally {
            slowServer.shutdown()
        }

        // 2. Account switch mid-chunked progress fetch throws AccountSwitchedException
        val arrived = CountDownLatch(2)
        val release = CountDownLatch(1)
        val switchServer = MockWebServer()
        switchServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> MockResponse().setBody(historyPageJson(emptyList(), null))
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    arrived.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    MockResponse().setBody(progressListJson(eids, { 100 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        switchServer.start()
        try {
            val (repo, accounts, local) = newRepo(switchServer)
            val accA = accounts.activeId!!
            accounts.activate(null)
            accounts.save("tokB", "refB")
            val accB = accounts.activeId!!
            accounts.activate(accA)

            local.updatePending(accA) {
                (1..100).map { i ->
                    PendingProgress(
                        eid = "s$i",
                        pid = "p1",
                        progressSec = 10,
                        playedAt = "2026-12-17T07:00:00.000Z",
                        id = "sid-$i",
                    )
                }
            }

            val err = supervisorScope {
                val job = async(Dispatchers.IO) { repo.remoteSyncSnapshot(null, accA) }
                assertTrue("both progress chunks should reach server", arrived.await(5, TimeUnit.SECONDS))
                repo.switchAccount(accB)
                release.countDown()
                runCatching { job.await() }.exceptionOrNull()
            }
            assertTrue("expected AccountSwitchedException, got $err", err is AccountSwitchedException)
        } finally {
            switchServer.shutdown()
        }
    }

    @Test
    fun midBatchAccountSwitchThrowsAccountSwitchedAndStopsSubsequentPages() = runBlocking {
        val page1Arrived = CountDownLatch(1)
        val releasePage1 = CountDownLatch(1)
        val inboxHits = AtomicInteger()
        val progressHits = AtomicInteger()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/inbox/list" -> {
                    val n = inboxHits.incrementAndGet()
                    if (n == 1) {
                        page1Arrived.countDown()
                        releasePage1.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody(inboxPageJson(listOf("a1", "a2"), "k2"))
                    } else {
                        MockResponse().setBody(inboxPageJson(listOf("b1", "b2"), null))
                    }
                }
                "/v1/playback-progress/list" -> {
                    progressHits.incrementAndGet()
                    val eids = parseRequestedEids(request.body.readUtf8())
                    MockResponse().setBody(progressListJson(eids, { 120 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val (repo, accounts) = newRepo(server)
            val accA = accounts.activeId!!
            accounts.activate(null)
            accounts.save("tokB", "refB")
            val accB = accounts.activeId!!
            accounts.activate(accA)

            val err = supervisorScope {
                val job = async(Dispatchers.IO) {
                    repo.inboxBatch(key = JsonPrimitive("k1"), maxPages = 3, maxItems = 60, force = true)
                }
                assertTrue("page 1 should reach server", page1Arrived.await(5, TimeUnit.SECONDS))
                repo.switchAccount(accB)
                releasePage1.countDown()
                runCatching { job.await() }.exceptionOrNull()
            }
            assertTrue("expected AccountSwitchedException, got $err", err is AccountSwitchedException)
            assertEquals("must not fetch page 2 after account switch", 1, inboxHits.get())
            assertEquals("must not hydrate progress after account switch", 0, progressHits.get())
            assertTrue("Account B progressFlow must remain untouched", repo.progressFlow.value.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun withProgressPreservesSuccessfulChunksOnPartialFailureWhileSyncFailsFast() = runBlocking {
        // 1. List hydration (withProgress) preserves chunks 1 & 3 when chunk 2 fails with HTTP 500
        val listServer = MockWebServer()
        listServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/playback-progress/list") return MockResponse().setResponseCode(404)
                val eids = parseRequestedEids(request.body.readUtf8())
                if ("e51" in eids) return MockResponse().setResponseCode(500).setBody("{}")
                return MockResponse().setBody(progressListJson(eids, { eid -> eid.removePrefix("e").toInt() * 10 }))
            }
        }
        listServer.start()
        try {
            val (repo) = newRepo(listServer)
            val eps = (1..150).map { i -> Episode("e$i", "p1", "Ep $i", durationSec = 3600) }
            val hydrated = repo.withProgress(eps)

            assertEquals(150, hydrated.size)
            for (i in 1..50) {
                assertEquals(i * 10, hydrated[i - 1].progressSec)
                assertEquals(i * 10, repo.progressFlow.value["e$i"]?.progressSec)
            }
            for (i in 51..100) {
                assertEquals(0, hydrated[i - 1].progressSec)
                assertNull(repo.progressFlow.value["e$i"])
            }
            for (i in 101..150) {
                assertEquals(i * 10, hydrated[i - 1].progressSec)
                assertEquals(i * 10, repo.progressFlow.value["e$i"]?.progressSec)
            }
        } finally {
            listServer.shutdown()
        }

        // 2. Sync path (remoteSyncSnapshot) keeps strict fail-fast behavior on any chunk error
        val syncServer = MockWebServer()
        syncServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/list-history" -> MockResponse().setBody(historyPageJson(emptyList(), null))
                "/v1/playback-progress/list" -> {
                    val eids = parseRequestedEids(request.body.readUtf8())
                    if ("p51" in eids) MockResponse().setResponseCode(400).setBody("""{"toast":"bad request"}""")
                    else MockResponse().setBody(progressListJson(eids, { 100 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        syncServer.start()
        try {
            val (repo, accounts, local) = newRepo(syncServer)
            val acc = accounts.activeId!!
            local.updatePending(acc) {
                (1..150).map { i ->
                    PendingProgress("p$i", "pod1", 10, "2026-12-17T07:00:00.000Z", id = "id-$i")
                }
            }
            val err = runCatching { repo.remoteSyncSnapshot(currentEid = null, account = acc) }.exceptionOrNull()
            assertTrue("expected ApiException on sync chunk failure, got $err", err is ApiException)
        } finally {
            syncServer.shutdown()
        }
    }

    @Test
    fun withProgressRethrowsAuthExpiredAndAccountSwitched() = runBlocking {
        // 1. AuthExpiredException is rethrown instead of degraded to emptyMap()
        val authServer = MockWebServer()
        authServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/list" -> MockResponse().setResponseCode(401).setBody("{}")
                "/app_auth_tokens.refresh" -> MockResponse().setResponseCode(401).setBody("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }
        authServer.start()
        try {
            val (repo) = newRepo(authServer)
            val eps = (1..100).map { i -> Episode("e$i", "p1", "Ep $i", durationSec = 3600) }
            val err = runCatching { repo.withProgress(eps) }.exceptionOrNull()
            assertTrue("expected AuthExpiredException, got $err", err is AuthExpiredException)
        } finally {
            authServer.shutdown()
        }

        // 2. AccountSwitchedException is rethrown instead of degraded to emptyMap()
        val arrived = CountDownLatch(2)
        val release = CountDownLatch(1)
        val switchServer = MockWebServer()
        switchServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/playback-progress/list") return MockResponse().setResponseCode(404)
                val eids = parseRequestedEids(request.body.readUtf8())
                arrived.countDown()
                release.await(5, TimeUnit.SECONDS)
                return MockResponse().setBody(progressListJson(eids, { 240 }))
            }
        }
        switchServer.start()
        try {
            val (repo, accounts) = newRepo(switchServer)
            val accA = accounts.activeId!!
            accounts.activate(null)
            accounts.save("tokB", "refB")
            val accB = accounts.activeId!!
            accounts.activate(accA)

            val eps = (1..100).map { i -> Episode("e$i", "p1", "Ep $i", durationSec = 3600) }
            val err = supervisorScope {
                val job = async(Dispatchers.IO) { repo.withProgress(eps) }
                assertTrue("both chunks should reach server", arrived.await(5, TimeUnit.SECONDS))
                repo.switchAccount(accB)
                release.countDown()
                runCatching { job.await() }.exceptionOrNull()
            }
            assertTrue("expected AccountSwitchedException, got $err", err is AccountSwitchedException)
            assertTrue("Account B progressFlow must remain empty", repo.progressFlow.value.isEmpty())
        } finally {
            switchServer.shutdown()
        }
    }
}
