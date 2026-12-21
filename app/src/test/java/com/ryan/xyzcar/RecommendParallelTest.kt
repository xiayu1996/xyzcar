package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.XyzApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RecommendParallelTest {

    private fun newRepo(server: MockWebServer): Repository {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = map[key]
            override fun put(vararg pairs: Pair<String, String?>) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        val accounts = AccountStore(memKv).apply { save("tok", "ref") }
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
        return Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
    }

    private fun epJson(eid: String, pid: String = "p1"): String =
        """{"type":"EPISODE","eid":"$eid","pid":"$pid","title":"单集$eid","duration":600,""" +
            """"enclosure":{"url":"https://a.example/$eid.m4a"},"podcast":{"pid":"$pid","title":"节目$pid"}}"""

    private fun refreshJson(vararg eids: String): String {
        val targets = eids.joinToString(",") { """{"episode":${epJson(it)}}""" }
        return """{"data":{"title":"为你推荐","target":[$targets]}}"""
    }

    private fun discoveryPageJson(
        forYouEids: List<String> = emptyList(),
        includeEditorPick: Boolean = false,
        topListCategory: String? = null,
        topListTitle: String = "最热榜",
        loadMoreKey: String? = null,
    ): String {
        val items = mutableListOf<String>()
        if (forYouEids.isNotEmpty()) {
            val targets = forYouEids.joinToString(",") { """{"episode":${epJson(it)}}""" }
            items += """{"type":"DISCOVERY_EPISODE_RECOMMEND","data":{"title":"为你推荐","target":[$targets]}}"""
        }
        if (includeEditorPick) {
            items += """{"type":"EDITOR_PICK","data":{"picks":[{"episode":${epJson("pick-preview-1")}}]}}"""
        }
        if (topListCategory != null) {
            items += """{"type":"TOP_LIST","data":[{"title":"$topListTitle","category":"$topListCategory","items":[{"item":${epJson("top-preview-$topListCategory")}}]}]}"""
        }
        val keyField = if (loadMoreKey != null) ""","loadMoreKey":"$loadMoreKey"""" else ""
        return """{"data":[${items.joinToString(",")}] $keyField}"""
    }

    private fun topListFullJson(category: String, count: Int = 5): String {
        val items = (1..count).joinToString(",") { """{"item":${epJson("top-$category-$it")}}""" }
        return """{"data":{"title":"榜单$category","items":[$items]}}"""
    }

    private fun editorPicksFullJson(count: Int = 5): String {
        val picks = (1..count).joinToString(",") { """{"episode":${epJson("pick-full-$it")}}""" }
        return """{"data":[{"picks":[$picks]}]}"""
    }

    @Test
    fun benchmarkColdRecommendAndRefreshBatchAt100msRtt() = runBlocking {
        val recorded = Collections.synchronizedList(mutableListOf<String>())
        val refreshCount = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val method = request.method.orEmpty()
                recorded += "$method $path"
                val body = request.body.readUtf8()
                val resp = when {
                    path == "/v1/discovery-feed/list" -> when {
                        body.contains("page2") -> MockResponse().setBody(
                            discoveryPageJson(topListCategory = "HOT_EPISODES_IN_24_HOURS", topListTitle = "最热榜", loadMoreKey = "page3"),
                        )
                        body.contains("page3") -> MockResponse().setBody(
                            discoveryPageJson(topListCategory = "SKYROCKET_EPISODES", topListTitle = "锋芒榜", loadMoreKey = "page4"),
                        )
                        body.contains("page4") -> MockResponse().setBody(
                            discoveryPageJson(topListCategory = "NEW_STAR_EPISODES", topListTitle = "新星榜", loadMoreKey = null),
                        )
                        else -> MockResponse().setBody(
                            discoveryPageJson(
                                forYouEids = listOf("d1", "d2", "d3"),
                                includeEditorPick = true,
                                loadMoreKey = "page2",
                            ),
                        )
                    }
                    path == "/v1/discovery-collection/refresh-episode-recommend" -> {
                        val n = refreshCount.incrementAndGet()
                        MockResponse().setBody(refreshJson("r${n}-1", "r${n}-2", "r${n}-3"))
                    }
                    path.startsWith("/v1/top-list/get") -> {
                        val cat = path.substringAfter("category=")
                        MockResponse().setBody(topListFullJson(cat))
                    }
                    path == "/v1/editor-pick/list-history" -> MockResponse().setBody(editorPicksFullJson())
                    else -> MockResponse().setResponseCode(404)
                }
                return resp.setHeadersDelay(100, TimeUnit.MILLISECONDS)
            }
        }
        server.start()
        try {
            val repo = newRepo(server)
            // Warm up OkHttp / kotlinx.serialization classloading before measuring RTT stages
            repo.refreshRecommendBatch()
            recorded.clear()
            refreshCount.set(0)

            // 1. Cold recommend(force = true)
            val t0 = System.nanoTime()
            val episodes = repo.recommend(force = true)
            val recommendMs = (System.nanoTime() - t0) / 1_000_000L
            val recommendReqs = recorded.toList()
            val recommendBreakdown = recommendReqs.groupingBy { it }.eachCount()
            println("BENCH recommend(force=true): requests=${recommendReqs.size} latency=${recommendMs}ms breakdown=$recommendBreakdown")

            assertEquals(9, episodes.size)
            assertEquals(9, episodes.map { it.eid }.toSet().size)
            // Page-1 "为你推荐" episodes must appear first in original order
            assertEquals(listOf("d1", "d2", "d3"), episodes.take(3).map { it.eid })
            // Exactly 3 requests: 1 discovery page + 2 refreshRecommend, 0 top-list / editor-pick calls
            assertEquals(3, recommendReqs.size)
            assertEquals(1, recommendBreakdown["POST /v1/discovery-feed/list"])
            assertEquals(2, recommendBreakdown["POST /v1/discovery-collection/refresh-episode-recommend"])
            assertTrue(recommendReqs.none { it.contains("/v1/top-list/get") })
            assertTrue(recommendReqs.none { it.contains("/v1/editor-pick/list-history") })
            // 1 concurrent RTT stage at 100ms delay (well below 300ms sequential / 700ms baseline)
            assertTrue("expected 1-stage concurrent latency < 250ms, got ${recommendMs}ms", recommendMs < 250L)

            // 2. refreshRecommendBatch()
            recorded.clear()
            val t1 = System.nanoTime()
            val batch = repo.refreshRecommendBatch()
            val batchMs = (System.nanoTime() - t1) / 1_000_000L
            val batchReqs = recorded.toList()
            val batchBreakdown = batchReqs.groupingBy { it }.eachCount()
            println("BENCH refreshRecommendBatch(): requests=${batchReqs.size} latency=${batchMs}ms breakdown=$batchBreakdown")

            assertEquals(6, batch.size)
            assertEquals(6, batch.map { it.eid }.toSet().size)
            assertEquals(2, batchReqs.size)
            assertEquals(2, batchBreakdown["POST /v1/discovery-collection/refresh-episode-recommend"])
            assertTrue("expected 1-stage concurrent latency < 190ms, got ${batchMs}ms", batchMs < 190L)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deduplicatesOverlapAndCapsFallbackToSingleCall() = runBlocking {
        val refreshHits = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/discovery-feed/list" -> MockResponse().setBody(
                    discoveryPageJson(forYouEids = listOf("e1", "e2", "e3"), loadMoreKey = "page2"),
                )
                "/v1/discovery-collection/refresh-episode-recommend" -> {
                    when (refreshHits.incrementAndGet()) {
                        1 -> MockResponse().setBody(refreshJson("e2", "e4", "e5")) // overlaps e2
                        2 -> MockResponse().setBody(refreshJson("e3", "e5", "e6")) // overlaps e3, e5
                        3 -> MockResponse().setBody(refreshJson("e6", "e7", "e1")) // bounded fallback still leaves 7 < 9
                        else -> MockResponse().setBody(refreshJson("should-not-be-called"))
                    }
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val repo = newRepo(server)
            val eps = repo.recommend(force = true)
            // Initial 3 calls yield 6 unique (e1..e6) < 9 -> exactly 1 bounded fallback adds e7 -> stops at 7
            assertEquals(3, refreshHits.get())
            assertEquals(listOf("e1", "e2", "e3"), eps.take(3).map { it.eid })
            assertEquals(setOf("e1", "e2", "e3", "e4", "e5", "e6", "e7"), eps.map { it.eid }.toSet())
            assertEquals(7, eps.size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun missingPageOneForYouSectionTriggersSingleFallbackToReachNine() = runBlocking {
        val refreshHits = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/discovery-feed/list" -> MockResponse().setBody(
                    discoveryPageJson(forYouEids = emptyList(), includeEditorPick = true, loadMoreKey = "page2"),
                )
                "/v1/discovery-collection/refresh-episode-recommend" -> {
                    val n = refreshHits.incrementAndGet()
                    MockResponse().setBody(refreshJson("f${n}-1", "f${n}-2", "f${n}-3"))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val repo = newRepo(server)
            val eps = repo.recommend(force = true)
            assertEquals(3, refreshHits.get())
            assertEquals(9, eps.size)
            assertEquals(9, eps.map { it.eid }.toSet().size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun partialFailureReturnsSuccessfulEpisodesAndTotalFailureThrows() = runBlocking {
        // Case 1: 1 of 3 requests returns HTTP 500 in recommend -> still returns episodes (and tops up via fallback)
        val refreshHits = AtomicInteger()
        val partialServer = MockWebServer()
        partialServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/discovery-feed/list" -> MockResponse().setResponseCode(500).setBody("{}")
                "/v1/discovery-collection/refresh-episode-recommend" -> {
                    val n = refreshHits.incrementAndGet()
                    MockResponse().setBody(refreshJson("p${n}-1", "p${n}-2", "p${n}-3"))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        partialServer.start()
        try {
            val repo = newRepo(partialServer)
            val eps = repo.recommend(force = true)
            assertEquals(9, eps.size)
            assertEquals(3, refreshHits.get())
        } finally {
            partialServer.shutdown()
        }

        // Case 2: All 3 requests return HTTP 500 in recommend -> throws without running fallback
        val totalHits = AtomicInteger()
        val failServer = MockWebServer()
        failServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                totalHits.incrementAndGet()
                return MockResponse().setResponseCode(500).setBody("{}")
            }
        }
        failServer.start()
        try {
            val repo = newRepo(failServer)
            val recErr = runCatching { repo.recommend(force = true) }.exceptionOrNull()
            assertTrue("expected ApiException on total recommend failure, got $recErr", recErr is ApiException)
            assertEquals("should not issue fallback when all 3 initial calls fail", 3, totalHits.get())

            totalHits.set(0)
            val batchErr = runCatching { repo.refreshRecommendBatch() }.exceptionOrNull()
            assertTrue("expected ApiException on total refreshRecommendBatch failure, got $batchErr", batchErr is ApiException)
            assertEquals(2, totalHits.get())
        } finally {
            failServer.shutdown()
        }

        // Case 3: 1 of 2 requests returns HTTP 500 in refreshRecommendBatch -> returns episodes from successful call
        val batchPartialHits = AtomicInteger()
        val batchPartialServer = MockWebServer()
        batchPartialServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (batchPartialHits.incrementAndGet() == 1) {
                    MockResponse().setResponseCode(500).setBody("{}")
                } else {
                    MockResponse().setBody(refreshJson("ok1", "ok2", "ok3"))
                }
            }
        }
        batchPartialServer.start()
        try {
            val repo = newRepo(batchPartialServer)
            val eps = repo.refreshRecommendBatch()
            assertEquals(listOf("ok1", "ok2", "ok3"), eps.map { it.eid })
        } finally {
            batchPartialServer.shutdown()
        }
    }

    @Test
    fun cancellationPropagatesWithoutBeingSwallowed() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setHeadersDelay(3, TimeUnit.SECONDS)
                    .setBody(refreshJson("late1", "late2", "late3"))
        }
        server.start()
        try {
            val repo = newRepo(server)

            val t0 = System.nanoTime()
            val recTimedOut = withTimeoutOrNull(150L) {
                repo.recommend(force = true)
            }
            val recElapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertNull(recTimedOut)
            assertTrue("recommend cancellation should abort promptly, got ${recElapsedMs}ms", recElapsedMs < 1500L)

            val t1 = System.nanoTime()
            val batchTimedOut = withTimeoutOrNull(150L) {
                repo.refreshRecommendBatch()
            }
            val batchElapsedMs = (System.nanoTime() - t1) / 1_000_000L
            assertNull(batchTimedOut)
            assertTrue("refreshRecommendBatch cancellation should abort promptly, got ${batchElapsedMs}ms", batchElapsedMs < 1500L)

            // Explicit job cancellation must propagate CancellationException
            val job = async(Dispatchers.IO) { repo.recommend(force = true) }
            delay(50)
            job.cancel()
            val err = runCatching { job.await() }.exceptionOrNull()
            assertTrue("expected CancellationException, got $err", err is CancellationException)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun discoverSquareStillPaginatesAndEnrichesTopListsAndEditorPicks() = runBlocking {
        val recorded = Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                recorded += path
                val body = request.body.readUtf8()
                return when {
                    path == "/v1/discovery-feed/list" -> when {
                        body.contains("page2") -> MockResponse().setBody(
                            discoveryPageJson(topListCategory = "HOT_EPISODES_IN_24_HOURS", topListTitle = "最热榜", loadMoreKey = "page3"),
                        )
                        body.contains("page3") -> MockResponse().setBody(
                            discoveryPageJson(topListCategory = "SKYROCKET_EPISODES", topListTitle = "锋芒榜", loadMoreKey = null),
                        )
                        else -> MockResponse().setBody(
                            discoveryPageJson(
                                forYouEids = listOf("d1", "d2", "d3"),
                                includeEditorPick = true,
                                loadMoreKey = "page2",
                            ),
                        )
                    }
                    path.startsWith("/v1/top-list/get") -> {
                        val cat = path.substringAfter("category=")
                        MockResponse().setBody(topListFullJson(cat, count = 5))
                    }
                    path == "/v1/editor-pick/list-history" -> MockResponse().setBody(editorPicksFullJson(count = 5))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = newRepo(server)
            val sections = repo.discoverSquare(force = true)
            // "为你推荐" filtered out; ordered Top Lists -> Editor Picks
            assertEquals(listOf("最热榜", "锋芒榜", "编辑精选"), sections.map { it.title })
            assertEquals(5, sections[0].episodes.size)
            assertEquals(5, sections[1].episodes.size)
            assertEquals(5, sections[2].episodes.size)
            assertEquals(3, recorded.count { it == "/v1/discovery-feed/list" })
            assertEquals(1, recorded.count { it == "/v1/top-list/get?category=HOT_EPISODES_IN_24_HOURS" })
            assertEquals(1, recorded.count { it == "/v1/top-list/get?category=SKYROCKET_EPISODES" })
            assertEquals(1, recorded.count { it == "/v1/editor-pick/list-history" })
        } finally {
            server.shutdown()
        }
    }
}
