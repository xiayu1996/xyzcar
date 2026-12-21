package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.NextPicker
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.XyzApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PickNextShortCircuitTest {
    private class InMemoryKv : KeyValue {
        private val map = HashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(vararg pairs: Pair<String, String?>) {
            pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
        }
    }

    private class FakeLocalStore(override var autoFresh: Boolean = true) : RepoLocalStore {
        override val pendingProgress: List<PendingProgress> = emptyList()
        override var recentSearches: List<String> = emptyList()
        override var autoRejected: List<String> = emptyList()
        override var queue: List<Episode> = emptyList()
        override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) = Unit
        override fun dropAccount(id: String) = Unit
        override fun putCache(key: String, value: String) = Unit
        override fun getCache(key: String): Pair<String, Long>? = null
    }

    private fun episodeJson(eid: String, pid: String, pubDate: String, durationSec: Int = 3600): String =
        """{"eid":"$eid","pid":"$pid","title":"Title $eid","duration":$durationSec,"pubDate":"$pubDate"}"""

    private fun newRepo(server: MockWebServer, autoFresh: Boolean): Repository {
        val accounts = AccountStore(InMemoryKv()).apply { save("tok", "ref") }
        val local = FakeLocalStore(autoFresh = autoFresh)
        val base = server.url("").toString().trimEnd('/')
        return Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
    }

    private fun recentIso(hoursAgo: Long = 2): String =
        Instant.now().minusSeconds(hoursAgo * 3600).toString()

    @Test
    fun sameShowPage1MatchWithAutoFreshEnabledMakesOnlyTwoRequests() = runBlocking {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val recent = recentIso()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                paths += path
                return when (path) {
                    "/v1/episode/list" -> MockResponse().setBody(
                        """{"data":[${episodeJson("eNewer", "p1", recent)},${episodeJson("eCur", "p1", recent)}]}""",
                    )
                    "/v1/playback-progress/list" -> {
                        val body = request.body.readUtf8()
                        val data = if (body.contains("eHist")) {
                            """[{"eid":"eHist","pid":"p2","progress":600,"playedAt":"$recent"}]"""
                        } else {
                            """[{"eid":"eNewer","pid":"p1","progress":0,"playedAt":"$recent"},{"eid":"eCur","pid":"p1","progress":3600,"playedAt":"$recent"}]"""
                        }
                        MockResponse().setBody("""{"data":$data}""")
                    }
                    "/v1/episode-played/list-history" -> MockResponse().setBody(
                        """{"data":[{"episode":${episodeJson("eHist", "p2", recent)}}]}""",
                    )
                    "/v1/inbox/list" -> MockResponse().setBody(
                        """{"data":[${episodeJson("eFresh", "p3", recent)}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = newRepo(server, autoFresh = true)
            val finished = Episode("eCur", "p1", "Cur", durationSec = 3600, progressSec = 3600)
            val pick = repo.pickNext(finished, emptySet())
            assertEquals("eNewer", pick?.episode?.eid)
            assertEquals(NextPicker.Reason.Continue, pick?.reason)
            assertEquals(
                "Expected 2 requests on same-show match with autoFresh=true, got ${paths.size}: $paths",
                listOf("/v1/episode/list", "/v1/playback-progress/list"),
                paths,
            )
            assertFalse(paths.contains("/v1/episode-played/list-history"))
            assertFalse(paths.contains("/v1/inbox/list"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sameShowPage1MatchWithAutoFreshDisabledMakesOnlyTwoRequests() = runBlocking {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val recent = recentIso()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                paths += path
                return when (path) {
                    "/v1/episode/list" -> MockResponse().setBody(
                        """{"data":[${episodeJson("eNewer", "p1", recent)},${episodeJson("eCur", "p1", recent)}]}""",
                    )
                    "/v1/playback-progress/list" -> {
                        val body = request.body.readUtf8()
                        val data = if (body.contains("eHist")) {
                            """[{"eid":"eHist","pid":"p2","progress":600,"playedAt":"$recent"}]"""
                        } else {
                            """[{"eid":"eNewer","pid":"p1","progress":0,"playedAt":"$recent"},{"eid":"eCur","pid":"p1","progress":3600,"playedAt":"$recent"}]"""
                        }
                        MockResponse().setBody("""{"data":$data}""")
                    }
                    "/v1/episode-played/list-history" -> MockResponse().setBody(
                        """{"data":[{"episode":${episodeJson("eHist", "p2", recent)}}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = newRepo(server, autoFresh = false)
            val finished = Episode("eCur", "p1", "Cur", durationSec = 3600, progressSec = 3600)
            val pick = repo.pickNext(finished, emptySet())
            assertEquals("eNewer", pick?.episode?.eid)
            assertEquals(NextPicker.Reason.Continue, pick?.reason)
            assertEquals(
                "Expected 2 requests on same-show match with autoFresh=false, got ${paths.size}: $paths",
                listOf("/v1/episode/list", "/v1/playback-progress/list"),
                paths,
            )
            assertFalse(paths.contains("/v1/episode-played/list-history"))
            assertFalse(paths.contains("/v1/inbox/list"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun historyFallbackMatchWithAutoFreshEnabledSkipsInbox() = runBlocking {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val recent = recentIso()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                paths += path
                return when (path) {
                    // Newer episode is already almost finished (3550/3600s), so tier 1 fetches progress (2 reqs) and misses
                    "/v1/episode/list" -> MockResponse().setBody(
                        """{"data":[${episodeJson("eNewerDone", "p1", recent)},${episodeJson("eCur", "p1", recent)}]}""",
                    )
                    "/v1/playback-progress/list" -> {
                        val body = request.body.readUtf8()
                        val data = if (body.contains("eHist")) {
                            """[{"eid":"eHist","pid":"p2","progress":600,"playedAt":"$recent"}]"""
                        } else {
                            """[{"eid":"eNewerDone","pid":"p1","progress":3550,"playedAt":"$recent"},{"eid":"eCur","pid":"p1","progress":3600,"playedAt":"$recent"}]"""
                        }
                        MockResponse().setBody("""{"data":$data}""")
                    }
                    "/v1/episode-played/list-history" -> MockResponse().setBody(
                        """{"data":[{"episode":${episodeJson("eHist", "p2", recent)}}]}""",
                    )
                    "/v1/inbox/list" -> MockResponse().setBody(
                        """{"data":[${episodeJson("eFresh", "p3", recent)}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = newRepo(server, autoFresh = true)
            val finished = Episode("eCur", "p1", "Cur", durationSec = 3600, progressSec = 3600)
            val pick = repo.pickNext(finished, emptySet())
            assertEquals("eHist", pick?.episode?.eid)
            assertEquals(NextPicker.Reason.InProgress, pick?.reason)
            assertEquals(
                "Expected 4 requests on history fallback match, got ${paths.size}: $paths",
                listOf(
                    "/v1/episode/list",
                    "/v1/playback-progress/list",
                    "/v1/episode-played/list-history",
                    "/v1/playback-progress/list",
                ),
                paths,
            )
            assertFalse(paths.contains("/v1/inbox/list"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fallsThroughToFreshWhenEnabledAndReturnsNullWhenDisabled() = runBlocking {
        val recent = recentIso()
        fun createServer(paths: MutableList<String>): MockWebServer = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    paths += path
                    return when (path) {
                        "/v1/episode/list" -> MockResponse().setBody(
                            """{"data":[${episodeJson("eCur", "p1", recent)}]}""",
                        )
                        "/v1/episode-played/list-history" -> MockResponse().setBody("""{"data":[]}""")
                        "/v1/inbox/list" -> MockResponse().setBody(
                            """{"data":[${episodeJson("eFresh", "p3", recent)}]}""",
                        )
                        "/v1/playback-progress/list" -> MockResponse().setBody(
                            """{"data":[{"eid":"eFresh","pid":"p3","progress":0,"playedAt":"$recent"}]}""",
                        )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }

        val pathsEnabled = Collections.synchronizedList(mutableListOf<String>())
        val serverEnabled = createServer(pathsEnabled)
        try {
            val repo = newRepo(serverEnabled, autoFresh = true)
            val finished = Episode("eCur", "p1", "Cur", durationSec = 3600, progressSec = 3600)
            val pick = repo.pickNext(finished, emptySet())
            assertEquals("eFresh", pick?.episode?.eid)
            assertEquals(NextPicker.Reason.Fresh, pick?.reason)
            assertTrue(pathsEnabled.contains("/v1/inbox/list"))
        } finally {
            serverEnabled.shutdown()
        }

        val pathsDisabled = Collections.synchronizedList(mutableListOf<String>())
        val serverDisabled = createServer(pathsDisabled)
        try {
            val repo = newRepo(serverDisabled, autoFresh = false)
            val finished = Episode("eCur", "p1", "Cur", durationSec = 3600, progressSec = 3600)
            val pick = repo.pickNext(finished, emptySet())
            assertNull(pick)
            assertFalse(pathsDisabled.contains("/v1/inbox/list"))
        } finally {
            serverDisabled.shutdown()
        }
    }

    @Test
    fun tier1NetworkErrorFallsBackToTier2History() = runBlocking {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val recent = recentIso()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                paths += path
                return when (path) {
                    "/v1/episode/list" -> MockResponse().setResponseCode(500).setBody("{}")
                    "/v1/episode-played/list-history" -> MockResponse().setBody(
                        """{"data":[{"episode":${episodeJson("eHist", "p2", recent)}}]}""",
                    )
                    "/v1/playback-progress/list" -> MockResponse().setBody(
                        """{"data":[{"eid":"eHist","pid":"p2","progress":600,"playedAt":"$recent"}]}""",
                    )
                    "/v1/inbox/list" -> MockResponse().setBody(
                        """{"data":[${episodeJson("eFresh", "p3", recent)}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = newRepo(server, autoFresh = true)
            val finished = Episode("eCur", "p1", "Cur", durationSec = 3600, progressSec = 3600)
            val pick = repo.pickNext(finished, emptySet())
            assertEquals("eHist", pick?.episode?.eid)
            assertEquals(NextPicker.Reason.InProgress, pick?.reason)
            assertEquals(
                listOf(
                    "/v1/episode/list",
                    "/v1/episode-played/list-history",
                    "/v1/playback-progress/list",
                ),
                paths,
            )
            assertFalse(paths.contains("/v1/inbox/list"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun coroutineCancellationPropagatesWithoutProceedingToLowerTiers() = runBlocking {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val episodeListEntered = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                paths += path
                return when (path) {
                    "/v1/episode/list" -> {
                        episodeListEntered.countDown()
                        MockResponse().setHeadersDelay(5, TimeUnit.SECONDS).setBody("""{"data":[]}""")
                    }
                    else -> MockResponse().setBody("""{"data":[]}""")
                }
            }
        }
        server.start()
        try {
            val repo = newRepo(server, autoFresh = true)
            val finished = Episode("eCur", "p1", "Cur", durationSec = 3600, progressSec = 3600)
            val caughtCancellation = AtomicBoolean(false)
            val job = async(Dispatchers.IO) {
                try {
                    repo.pickNext(finished, emptySet())
                } catch (e: CancellationException) {
                    caughtCancellation.set(true)
                    throw e
                }
            }
            assertTrue("Tier 1 request should reach MockWebServer", episodeListEntered.await(3, TimeUnit.SECONDS))
            delay(50)
            job.cancelAndJoin()
            assertTrue("Expected CancellationException to propagate out of pickNext", caughtCancellation.get())
            assertEquals(listOf("/v1/episode/list"), paths)
        } finally {
            server.shutdown()
        }
    }
}
