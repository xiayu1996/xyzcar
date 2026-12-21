package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.PagedHolder
import com.ryan.xyzcar.ui.screens.podcastHeaderPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SubscriptionInvalidationTest {

    private class FakeLocalStore : RepoLocalStore {
        val caches = ConcurrentHashMap<String, String>()
        override val pendingProgress: List<PendingProgress> = emptyList()
        override var recentSearches: List<String> = emptyList()
        override var autoRejected: List<String> = emptyList()
        override var autoFresh: Boolean = false
        override var queue: List<Episode> = emptyList()
        override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) = Unit
        override fun dropAccount(id: String) = Unit
        override fun putCache(key: String, value: String) { caches[key] = value }
        override fun getCache(key: String): Pair<String, Long>? = caches[key]?.let { it to 0L }
    }

    private fun newRepo(server: MockWebServer, local: RepoLocalStore = FakeLocalStore()): Repository {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = synchronized(map) { map[key] }
            override fun put(vararg pairs: Pair<String, String?>) = synchronized(map) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        val accounts = AccountStore(memKv).apply { save("tok", "ref") }
        val base = server.url("").toString().trimEnd('/')
        return Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
    }

    private fun subscriptionServer(
        subsCalls: AtomicInteger,
        inboxCalls: AtomicInteger,
        onFirstSubsRequest: (() -> Unit)? = null,
        onFirstInboxRequest: (() -> Unit)? = null,
    ): MockWebServer = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("subscription/list") -> {
                        val n = subsCalls.incrementAndGet()
                        if (n == 1) onFirstSubsRequest?.invoke()
                        MockResponse().setBody(
                            """{"data":[{"pid":"p$n","title":"节目$n","subscriptionStatus":"ON"}]}""",
                        )
                    }
                    path.contains("inbox/list") -> {
                        val n = inboxCalls.incrementAndGet()
                        if (n == 1) onFirstInboxRequest?.invoke()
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
    fun inFlightSubscriptionsFetchDoesNotRepolluteMemOrDiskCacheAfterSetSubscribed() = runBlocking {
        val subsCalls = AtomicInteger()
        val inboxCalls = AtomicInteger()
        val firstSubsEntered = CountDownLatch(1)
        val releaseFirstSubs = CountDownLatch(1)
        val local = FakeLocalStore()
        val server = subscriptionServer(
            subsCalls = subsCalls,
            inboxCalls = inboxCalls,
            onFirstSubsRequest = {
                firstSubsEntered.countDown()
                assertTrue(releaseFirstSubs.await(5, TimeUnit.SECONDS))
            },
        )
        server.start()
        try {
            val repo = newRepo(server, local)

            val staleFetch = async(Dispatchers.IO) { repo.subscriptionsFirstPage(force = false) }
            assertTrue(firstSubsEntered.await(5, TimeUnit.SECONDS))

            // Subscription mutation completes while page-1 fetch is still in flight
            repo.setSubscribed("p1", false)

            // Late pre-mutation response finishes; must NOT repollute memCache or disk cache
            releaseFirstSubs.countDown()
            assertEquals("p1", staleFetch.await().items.first().pid)
            assertNull(local.caches["subs"])

            // Subsequent non-forced read must bypass memCache and fetch fresh p2
            assertEquals("p2", repo.subscriptionsFirstPage(force = false).items.first().pid)
            assertEquals(2, subsCalls.get())
            assertTrue(local.caches["subs"].orEmpty().contains("\"p2\""))
        } finally {
            releaseFirstSubs.countDown()
            server.shutdown()
        }
    }

    @Test
    fun inFlightInboxFetchDoesNotRepolluteMemCacheAfterSetSubscribed() = runBlocking {
        val subsCalls = AtomicInteger()
        val inboxCalls = AtomicInteger()
        val firstInboxEntered = CountDownLatch(1)
        val releaseFirstInbox = CountDownLatch(1)
        val server = subscriptionServer(
            subsCalls = subsCalls,
            inboxCalls = inboxCalls,
            onFirstInboxRequest = {
                firstInboxEntered.countDown()
                assertTrue(releaseFirstInbox.await(5, TimeUnit.SECONDS))
            },
        )
        server.start()
        try {
            val repo = newRepo(server)

            val staleFetch = async(Dispatchers.IO) { repo.inbox(null, force = false) }
            assertTrue(firstInboxEntered.await(5, TimeUnit.SECONDS))

            repo.setSubscribed("p1", false)

            releaseFirstInbox.countDown()
            assertEquals("e1", staleFetch.await().items.first().eid)

            // Subsequent non-forced read must hit the server again instead of reading stale e1
            assertEquals("e2", repo.inbox(null, force = false).items.first().eid)
            assertEquals(2, inboxCalls.get())
        } finally {
            releaseFirstInbox.countDown()
            server.shutdown()
        }
    }

    @Test
    fun invalidateSubscriptionHoldersDropsAndCancelsInFlightLoads() = runBlocking {
        assertEquals("tab:Subscriptions:shows", AppViewModel.SUBS_SHOWS_HOLDER_KEY)
        assertEquals("tab:Subscriptions:inbox", AppViewModel.SUBS_INBOX_HOLDER_KEY)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val showsEntered = CompletableDeferred<Unit>()
            val showsCancelled = CompletableDeferred<Unit>()
            val shows = PagedHolder<Podcast>(scope, {}, { it.pid }) {
                showsEntered.complete(Unit)
                try {
                    CompletableDeferred<Page<Podcast>>().await()
                } catch (e: CancellationException) {
                    showsCancelled.complete(Unit)
                    throw e
                }
            }
            val inboxEntered = CompletableDeferred<Unit>()
            val inboxCancelled = CompletableDeferred<Unit>()
            val inbox = PagedHolder<Episode>(scope, {}, { it.eid }) {
                inboxEntered.complete(Unit)
                try {
                    CompletableDeferred<Page<Episode>>().await()
                } catch (e: CancellationException) {
                    inboxCancelled.complete(Unit)
                    throw e
                }
            }
            val holders = linkedMapOf<String, Any>(
                AppViewModel.SUBS_SHOWS_HOLDER_KEY to shows,
                AppViewModel.SUBS_INBOX_HOLDER_KEY to inbox,
                "tab:Subscriptions:state" to "state",
                "pod:p1:info" to "podInfo",
            )

            shows.refresh()
            inbox.refresh()
            withTimeout(5_000) {
                showsEntered.await()
                inboxEntered.await()
            }

            AppViewModel.invalidateSubscriptionHolders(holders)

            withTimeout(5_000) {
                showsCancelled.await()
                inboxCancelled.await()
            }
            assertFalse(holders.containsKey(AppViewModel.SUBS_SHOWS_HOLDER_KEY))
            assertFalse(holders.containsKey(AppViewModel.SUBS_INBOX_HOLDER_KEY))
            assertFalse(shows.loading)
            assertFalse(inbox.loading)
            assertTrue(holders.containsKey("tab:Subscriptions:state"))
            assertTrue(holders.containsKey("pod:p1:info"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun refreshStarredShowPreservesInboxHolderAndShowsGridStateAndPagination() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val inboxCalls = AtomicInteger()
            val inbox = PagedHolder<Episode>(scope, {}, { it.eid }) {
                inboxCalls.incrementAndGet()
                Page(listOf(Episode("e1", "p1", "单集1", "节目1", "", "", 600, "")), null)
            }
            inbox.refresh()
            val inboxGridState = inbox.gridState

            var page1Fetches = 0
            val shows = PagedHolder<Podcast>(scope, {}, { it.pid }) { key ->
                if (key == null) {
                    page1Fetches++
                    if (page1Fetches == 1) {
                        Page(
                            listOf(
                                Podcast("p1", "节目1", "作者", "", "", subscribed = true, starred = false),
                                Podcast("p2", "节目2", "作者", "", "", subscribed = true, starred = false),
                            ),
                            JsonPrimitive("page2"),
                        )
                    } else {
                        // Server reorders starred p3 to page 1
                        Page(
                            listOf(
                                Podcast("p3", "节目3", "作者", "", "", subscribed = true, starred = true),
                                Podcast("p1", "节目1", "作者", "", "", subscribed = true, starred = false),
                            ),
                            JsonPrimitive("page2"),
                        )
                    }
                } else {
                    Page(
                        listOf(
                            Podcast("p3", "节目3", "作者", "", "", subscribed = true, starred = false),
                            Podcast("p4", "节目4", "作者", "", "", subscribed = true, starred = false),
                        ),
                        null,
                    )
                }
            }
            shows.refresh()
            shows.loadMore()
            assertEquals(listOf("p1", "p2", "p3", "p4"), shows.items.map { it.pid })
            val showsGridState = shows.gridState

            val holders = linkedMapOf<String, Any>(
                AppViewModel.SUBS_INBOX_HOLDER_KEY to inbox,
                AppViewModel.SUBS_SHOWS_HOLDER_KEY to shows,
            )

            AppViewModel.refreshStarredShowHolder(shows, "p3", starred = true)

            // Inbox holder and its LazyGridState are completely untouched
            assertSame(inbox, holders[AppViewModel.SUBS_INBOX_HOLDER_KEY])
            assertSame(inboxGridState, inbox.gridState)
            assertEquals(1, inboxCalls.get())

            // Shows holder and its LazyGridState are preserved, p3 is starred and moved to front, tail p2/p4 kept
            assertSame(shows, holders[AppViewModel.SUBS_SHOWS_HOLDER_KEY])
            assertSame(showsGridState, shows.gridState)
            assertEquals(listOf("p3", "p1", "p2", "p4"), shows.items.map { it.pid })
            assertTrue(shows.items.first { it.pid == "p3" }.starred)
        } finally {
            scope.cancel()
        }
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
