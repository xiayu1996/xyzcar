package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.ui.LoadHolder
import com.ryan.xyzcar.ui.PagedHolder
import com.ryan.xyzcar.ui.screens.CategoryDetailState
import com.ryan.xyzcar.ui.screens.DiscoverState
import com.ryan.xyzcar.ui.screens.RecommendState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class DiscoverRefreshAndStateTest {

    private fun newRepo(server: MockWebServer): Repository {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = synchronized(map) { map[key] }
            override fun put(vararg pairs: Pair<String, String?>) = synchronized(map) {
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

    @Test
    fun categoriesUsesCacheByDefaultAndBypassesCacheWhenForced() = runBlocking {
        val hits = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/v1/category/list-all") {
                    val n = hits.incrementAndGet()
                    return MockResponse().setBody(
                        """{"data":[{"id":"c$n","name":"分类$n","icon":{"url":""}}]}""",
                    )
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val repo = newRepo(server)

            // Initial non-forced load fetches from network
            val first = repo.categories()
            assertEquals(1, hits.get())
            assertEquals(listOf("c1"), first.map { it.id })

            // Second non-forced load returns 5-minute cached data
            val cached = repo.categories(force = false)
            assertEquals(1, hits.get())
            assertEquals(listOf("c1"), cached.map { it.id })

            // Forced refresh bypasses cache and fetches fresh categories
            val forced = repo.categories(force = true)
            assertEquals(2, hits.get())
            assertEquals(listOf("c2"), forced.map { it.id })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun categoryDetailStatePassesLiveForceFlagIntoCachedPagedHolder() {
        val st = CategoryDetailState()
        val recordedForces = mutableListOf<Pair<String?, Boolean>>()
        val sub = st.subTab

        // Simulate vm.pagedHolder retaining the initial lambda across navigation returns
        val h = PagedHolder<String>(CoroutineScope(Dispatchers.Unconfined), {}, { it }) { key ->
            val force = if (key == null) st.consumeForceRefresh(sub) else false
            recordedForces += (key?.toString() to force)
            Page(listOf("ep-${recordedForces.size}"), JsonPrimitive("next-${recordedForces.size}"))
        }

        // Initial load: force = false
        h.ensureLoaded()
        assertEquals(listOf(null to false), recordedForces)

        // Load more pagination: force = false even if another tab has a pending force
        st.requestForceRefresh("HOT")
        h.loadMore()
        assertEquals(listOf(null to false, "\"next-1\"" to false), recordedForces)

        // Returning from EpisodeDetail and tapping Refresh sets force on ViewModel-retained state
        st.requestForceRefresh(sub)
        h.refresh()
        assertEquals(
            listOf(null to false, "\"next-1\"" to false, null to true),
            recordedForces,
        )

        // Subsequent non-forced refresh consumes no leftover flag
        h.refresh()
        assertEquals(
            listOf(null to false, "\"next-1\"" to false, null to true, null to false),
            recordedForces,
        )

        // Unrelated sub-tab flag was not disturbed
        assertTrue(st.consumeForceRefresh("HOT"))
        assertFalse(st.consumeForceRefresh("HOT"))
    }

    @Test
    fun loadHolderPreservesCachedDataOnRefreshFailureAndClearsBannerErrorOnRetry() {
        var failNext = false
        var calls = 0
        val h = LoadHolder<List<String>>(CoroutineScope(Dispatchers.Unconfined), {}) { force ->
            calls++
            if (failNext) throw IOException("signal lost")
            listOf("batch-$calls-force-$force")
        }

        // Initial load succeeds
        h.ensureLoaded()
        assertEquals(listOf("batch-1-force-false"), h.data)
        assertNull(h.error)

        // Manual refresh fails: cached data stays intact and error is exposed for RefreshErrorBanner
        failNext = true
        h.load(true)
        assertEquals(listOf("batch-1-force-false"), h.data)
        assertNotNull(h.error)
        assertTrue(h.data != null && h.error != null)

        // Retry succeeds: error clears automatically and data updates
        failNext = false
        h.load(true)
        assertNull(h.error)
        assertEquals(listOf("batch-3-force-true"), h.data)
    }

    @Test
    fun hoistedForYouLoadHolderRecoversFromInitialFailureOnManualRefresh() {
        var failNext = true
        val h = LoadHolder<List<String>>(CoroutineScope(Dispatchers.Unconfined), {}) { force ->
            if (failNext) throw IOException("offline")
            listOf("rec-force-$force")
        }

        // Initial load fails -> data is null, error is set (ErrorBox visible)
        h.ensureLoaded()
        assertNull(h.data)
        assertNotNull(h.error)

        // Manual refresh when data == null calls load(true) and recovers
        failNext = false
        if (h.data == null) h.load(true)
        assertNull(h.error)
        assertEquals(listOf("rec-force-true"), h.data)
    }

    @Test
    fun screenStateHoldersRetainGridStateInstances() {
        val discover = DiscoverState()
        val recommend = RecommendState()
        assertSame(discover.categoryGridState, discover.categoryGridState)
        assertSame(recommend.gridState, recommend.gridState)
        assertEquals(0, discover.categoryGridState.firstVisibleItemIndex)
        assertEquals(0, recommend.gridState.firstVisibleItemIndex)
    }
}
