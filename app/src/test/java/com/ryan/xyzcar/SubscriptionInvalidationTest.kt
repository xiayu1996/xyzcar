package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.screens.podcastHeaderPhase
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SubscriptionInvalidationTest {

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

    private fun subscriptionServer(
        subsCalls: AtomicInteger,
        inboxCalls: AtomicInteger,
    ): MockWebServer = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("subscription/list") -> {
                        val n = subsCalls.incrementAndGet()
                        MockResponse().setBody(
                            """{"data":[{"pid":"p$n","title":"节目$n","subscriptionStatus":"ON"}]}""",
                        )
                    }
                    path.contains("inbox/list") -> {
                        val n = inboxCalls.incrementAndGet()
                        MockResponse().setBody(
                            """{"data":[{"eid":"e$n","pid":"p$n","title":"单集$n","duration":600}]}""",
                        )
                    }
                    path.contains("progress/list") -> MockResponse().setBody("""{"data":[]}""")
                    path.contains("subscription/update") -> MockResponse().setBody(
                        """{"data":{"pid":"p1","title":"节目1","subscriptionStatus":"OFF"}}""",
                    )
                    path.contains("subscription-star/update") -> MockResponse().setBody(
                        """{"data":{"pid":"p1","title":"节目1","subscriptionStatus":"ON","subscriptionStar":true}}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
    }

    @Test
    fun setSubscribedInvalidatesBothSubsAndInboxCaches() = runBlocking {
        val subsCalls = AtomicInteger()
        val inboxCalls = AtomicInteger()
        val server = subscriptionServer(subsCalls, inboxCalls)
        server.start()
        try {
            val repo = newRepo(server)

            // Warm both caches
            assertEquals("p1", repo.subscriptionsFirstPage(force = false).items.first().pid)
            assertEquals("e1", repo.inbox(null, force = false).items.first().eid)
            assertEquals(1, subsCalls.get())
            assertEquals(1, inboxCalls.get())

            // Cached reads do not hit the server
            assertEquals("p1", repo.subscriptionsFirstPage(force = false).items.first().pid)
            assertEquals("e1", repo.inbox(null, force = false).items.first().eid)
            assertEquals(1, subsCalls.get())
            assertEquals(1, inboxCalls.get())

            // Mutating subscription invalidates both "subs" and "inbox"
            repo.setSubscribed("p1", false)

            assertEquals("p2", repo.subscriptionsFirstPage(force = false).items.first().pid)
            assertEquals("e2", repo.inbox(null, force = false).items.first().eid)
            assertEquals(2, subsCalls.get())
            assertEquals(2, inboxCalls.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun setStarredInvalidatesSubsCacheOnly() = runBlocking {
        val subsCalls = AtomicInteger()
        val inboxCalls = AtomicInteger()
        val server = subscriptionServer(subsCalls, inboxCalls)
        server.start()
        try {
            val repo = newRepo(server)

            assertEquals("p1", repo.subscriptionsFirstPage(force = false).items.first().pid)
            assertEquals("e1", repo.inbox(null, force = false).items.first().eid)
            assertEquals(1, subsCalls.get())
            assertEquals(1, inboxCalls.get())

            repo.setStarred("p1", true)

            assertEquals("p2", repo.subscriptionsFirstPage(force = false).items.first().pid)
            assertEquals("e1", repo.inbox(null, force = false).items.first().eid)
            assertEquals(2, subsCalls.get())
            assertEquals(1, inboxCalls.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun invalidateSubscriptionHoldersDropsShowsAndInboxKeysOnly() {
        assertEquals("tab:Subscriptions:shows", AppViewModel.SUBS_SHOWS_HOLDER_KEY)
        assertEquals("tab:Subscriptions:inbox", AppViewModel.SUBS_INBOX_HOLDER_KEY)

        val holders = linkedMapOf(
            AppViewModel.SUBS_SHOWS_HOLDER_KEY to "shows",
            AppViewModel.SUBS_INBOX_HOLDER_KEY to "inbox",
            "tab:Subscriptions:state" to "state",
            "pod:p1:info" to "podInfo",
        )
        AppViewModel.invalidateSubscriptionHolders { holders.remove(it) }

        assertFalse(holders.containsKey(AppViewModel.SUBS_SHOWS_HOLDER_KEY))
        assertFalse(holders.containsKey(AppViewModel.SUBS_INBOX_HOLDER_KEY))
        assertTrue(holders.containsKey("tab:Subscriptions:state"))
        assertTrue(holders.containsKey("pod:p1:info"))
    }

    @Test
    fun podcastHeaderPhaseShowsSkeletonWhileLoadingWithoutData() {
        assertEquals(0, podcastHeaderPhase(hasData = true, loading = false, hasError = false))
        assertEquals(0, podcastHeaderPhase(hasData = true, loading = true, hasError = false))
        assertEquals(1, podcastHeaderPhase(hasData = false, loading = true, hasError = false))
        assertEquals(1, podcastHeaderPhase(hasData = false, loading = true, hasError = true))
        assertEquals(2, podcastHeaderPhase(hasData = false, loading = false, hasError = true))
        assertEquals(3, podcastHeaderPhase(hasData = false, loading = false, hasError = false))
    }
}
