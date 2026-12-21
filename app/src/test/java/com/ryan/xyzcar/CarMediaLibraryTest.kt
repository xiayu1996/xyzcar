package com.ryan.xyzcar

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.player.CarLibraryAccessPolicy
import com.ryan.xyzcar.player.CarMediaLibrary
import com.ryan.xyzcar.player.PendingExternalSelection
import com.ryan.xyzcar.player.PlaybackService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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

class CarMediaLibraryTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any>()

        @Synchronized override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        @Synchronized override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue
        @Synchronized @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        @Synchronized override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        @Synchronized override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        @Synchronized override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        @Synchronized override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        @Synchronized override fun contains(key: String): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private var clearRequested = false
            override fun putString(key: String, value: String?): SharedPreferences.Editor { updates[key] = value; return this }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor { updates[key] = values?.toSet(); return this }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor { updates[key] = value; return this }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor { updates[key] = value; return this }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor { updates[key] = value; return this }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { updates[key] = value; return this }
            override fun remove(key: String): SharedPreferences.Editor { updates[key] = null; return this }
            override fun clear(): SharedPreferences.Editor { clearRequested = true; return this }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                synchronized(this@InMemorySharedPreferences) {
                    if (clearRequested) data.clear()
                    for ((k, v) in updates) {
                        if (v == null) data.remove(k) else data[k] = v
                    }
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    }

    private fun inMemoryAccountStore(): AccountStore {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = map[key]
            override fun put(vararg pairs: Pair<String, String?>) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        return AccountStore(memKv)
    }

    private fun episode(id: String, title: String = "Episode $id", paid: Boolean = false) = Episode(
        eid = id,
        pid = "pid-$id",
        title = title,
        podcastTitle = "Podcast $id",
        durationSec = 1800,
        audioUrl = "https://secret.example.com/$id.m4a",
        coverUrl = "https://example.com/$id.jpg",
        paid = paid,
    )

    @Test
    fun rootListsThreeCategoriesAndAllNodesAreLocalAndRedacted() {
        val prefs = InMemorySharedPreferences()
        val store = LocalStore(prefs)
        val resumeEp = episode("ep-resume")
        val queue1 = episode("ep-q1")
        val queue2 = episode("ep-q2")
        val paidEp = episode("ep-paid", paid = true)
        val hist1 = episode("ep-h1")
        store.lastPlayed = LastPlayed(resumeEp, positionMs = 120_000L)
        store.queue = listOf(queue1, queue2, paidEp)

        val library = CarMediaLibrary(
            isAuthenticated = { true },
            readLastPlayed = { store.lastPlayed },
            readQueue = { store.queue },
            readRecentHistory = { listOf(hist1) },
        )

        val root = library.rootItem()
        assertEquals(CarMediaLibrary.ROOT_ID, root.mediaId)
        assertEquals(true, root.mediaMetadata.isBrowsable)
        assertEquals(false, root.mediaMetadata.isPlayable)

        val categories = library.getChildren(CarMediaLibrary.ROOT_ID, 0, Int.MAX_VALUE)!!
        assertEquals(
            listOf(CarMediaLibrary.RESUME_ID, CarMediaLibrary.QUEUE_ID, CarMediaLibrary.HISTORY_ID),
            categories.map { it.mediaId },
        )
        assertTrue(categories.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })

        val resumeItems = library.getChildren(CarMediaLibrary.RESUME_ID, 0, Int.MAX_VALUE)!!
        assertEquals(listOf("ep-resume"), resumeItems.map { it.mediaId })
        val resumeItem = resumeItems.first()
        assertEquals(true, resumeItem.mediaMetadata.isPlayable)
        assertEquals(false, resumeItem.mediaMetadata.isBrowsable)
        assertEquals(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE, resumeItem.mediaMetadata.mediaType)
        // Browse items must NOT expose audioUrl or full Episode JSON extras
        assertNull(resumeItem.localConfiguration)
        assertNull(resumeItem.mediaMetadata.extras)
        assertNull(resumeItem.requestMetadata.extras)

        val queueItems = library.getChildren(CarMediaLibrary.QUEUE_ID, 0, Int.MAX_VALUE)!!
        assertEquals(listOf("ep-q1", "ep-q2", "ep-paid"), queueItems.map { it.mediaId })
        assertEquals(true, queueItems[0].mediaMetadata.isPlayable)
        assertEquals(true, queueItems[1].mediaMetadata.isPlayable)
        // Paid episodes must NOT be marked playable in the browse tree
        assertEquals(false, queueItems[2].mediaMetadata.isPlayable)

        val historyItems = library.getChildren(CarMediaLibrary.HISTORY_ID, 0, Int.MAX_VALUE)!!
        assertEquals(listOf("ep-h1"), historyItems.map { it.mediaId })
        assertNull(historyItems.first().localConfiguration)
        assertNull(historyItems.first().mediaMetadata.extras)

        // Pagination edge cases (including pageSize = Int.MAX_VALUE on page 1)
        assertEquals(listOf("ep-q2"), library.getChildren(CarMediaLibrary.QUEUE_ID, 1, 1)!!.map { it.mediaId })
        assertTrue(library.getChildren(CarMediaLibrary.QUEUE_ID, 1, Int.MAX_VALUE)!!.isEmpty())
        assertNull(library.getChildren("unknown_parent", 0, 20))
    }

    @Test
    fun accountMountStateAndEpochBlockBrowseDuringSwitchWindowAndAfterLogout() {
        val ep = episode("ep-1")
        var loggedIn = true
        val library = CarMediaLibrary(
            isAuthenticated = { loggedIn },
            readLastPlayed = { LastPlayed(ep, 60_000L) },
            readQueue = { listOf(ep) },
            readRecentHistory = { listOf(ep) },
        )

        val epoch0 = library.currentAccountEpoch
        assertEquals(3, library.getChildren(CarMediaLibrary.ROOT_ID, 0, 20)!!.size)
        assertNotNull(library.resolveSelection("ep-1", null))

        // Account switch starts: even while tokens.isLoggedIn is still true during 5s flush,
        // browsing and selection are immediately disabled.
        val epoch1 = library.beginAccountChange()
        assertTrue(epoch1 > epoch0)
        assertFalse(library.isAccountMounted)
        assertTrue(library.getChildren(CarMediaLibrary.ROOT_ID, 0, 20)!!.isEmpty())
        assertTrue(library.getChildren(CarMediaLibrary.RESUME_ID, 0, 20)!!.isEmpty())
        assertTrue(library.getChildren(CarMediaLibrary.QUEUE_ID, 0, 20)!!.isEmpty())
        assertTrue(library.getChildren(CarMediaLibrary.HISTORY_ID, 0, 20)!!.isEmpty())
        assertEquals(0, library.childCountHint(CarMediaLibrary.ROOT_ID))
        assertNotNull(library.getItem(CarMediaLibrary.ROOT_ID))
        assertNull(library.getItem(CarMediaLibrary.RESUME_ID))
        assertNull(library.getItem("ep-1"))
        assertNull(library.resolveSelection("ep-1", null))

        // Last account logged out: remains unmounted & empty
        loggedIn = false
        val epoch2 = library.finishAccountChange(mounted = false)
        assertTrue(epoch2 > epoch1)
        assertTrue(library.getChildren(CarMediaLibrary.ROOT_ID, 0, 20)!!.isEmpty())

        // New account mounted & logged in: browsing resumes
        loggedIn = true
        val epoch3 = library.finishAccountChange(mounted = true)
        assertTrue(epoch3 > epoch2)
        assertTrue(library.isAccountMounted)
        assertEquals(3, library.getChildren(CarMediaLibrary.ROOT_ID, 0, 20)!!.size)
        assertNotNull(library.resolveSelection("ep-1", null))
    }

    @Test
    fun externalSelectionDelegatesToCoordinatorAndValidatesParametersStrictly() {
        val resumeEp = episode("ep-resume")
        val queueEp = episode("ep-queue")
        val historyEp = episode("ep-history")
        val paidEp = episode("ep-paid", paid = true)
        var queue = listOf(queueEp, paidEp)

        val library = CarMediaLibrary(
            isAuthenticated = { true },
            readLastPlayed = { LastPlayed(resumeEp, 45_000L) },
            readQueue = { queue },
            readRecentHistory = { listOf(historyEp) },
        )

        // 1. Selecting Resume item while idle -> requestResume
        var resumeCount = 0
        val playCalls = mutableListOf<Pair<String, PlaybackSync.PlayOrigin>>()
        val resumedEp = library.dispatchSelection(
            mediaId = "ep-resume",
            currentEid = null,
            requestResume = { resumeCount++ },
            requestPlayEpisode = { ep, origin, _ -> playCalls += ep.eid to origin },
            removeFromQueue = {},
        )
        assertEquals("ep-resume", resumedEp?.eid)
        assertEquals(1, resumeCount)
        assertTrue(playCalls.isEmpty())

        // 2. Selecting Queue item -> requestPlayEpisode(QueueNext) and removes from queue on accept
        var capturedOnAccepted: (() -> Unit)? = null
        val selectedQueue = library.dispatchSelection(
            mediaId = "ep-queue",
            currentEid = "ep-resume",
            requestResume = { resumeCount++ },
            requestPlayEpisode = { ep, origin, onAccepted ->
                playCalls += ep.eid to origin
                capturedOnAccepted = onAccepted
            },
            removeFromQueue = { eid -> queue = queue.filterNot { it.eid == eid } },
        )
        assertEquals("ep-queue", selectedQueue?.eid)
        assertEquals(listOf("ep-queue" to PlaybackSync.PlayOrigin.QueueNext), playCalls)
        assertNotNull(capturedOnAccepted)
        capturedOnAccepted!!.invoke()
        assertEquals(listOf("ep-paid"), queue.map { it.eid })

        // 3. Selecting History item -> requestPlayEpisode(ExplicitEpisode)
        val selectedHistory = library.dispatchSelection(
            mediaId = "ep-history",
            currentEid = "ep-queue",
            requestResume = { resumeCount++ },
            requestPlayEpisode = { ep, origin, onAccepted ->
                playCalls += ep.eid to origin
                assertNull(onAccepted)
            },
            removeFromQueue = {},
        )
        assertEquals("ep-history", selectedHistory?.eid)
        assertEquals("ep-history" to PlaybackSync.PlayOrigin.ExplicitEpisode, playCalls.last())

        // 4. Paid episode and unexposed episode -> rejected cleanly
        assertNull(library.resolveSelection("ep-paid", null))
        assertNull(library.resolveSelection("ep-unexposed", null))

        // 5. resolveExternalSetMediaItems strict parameter validation
        val validItem1 = MediaItem.Builder().setMediaId("ep-resume").build()
        val validItem2 = MediaItem.Builder().setMediaId("ep-history").build()
        val paidItem = MediaItem.Builder().setMediaId("ep-paid").build()
        val unexposedItem = MediaItem.Builder().setMediaId("ep-unexposed").build()

        // Empty list rejected
        assertNull(library.resolveExternalSetMediaItems(emptyList(), 0, null))
        // C.INDEX_UNSET defaults to index 0
        assertEquals("ep-resume", library.resolveExternalSetMediaItems(listOf(validItem1, validItem2), C.INDEX_UNSET, null)?.episode?.eid)
        // Valid index selects that item
        assertEquals("ep-history", library.resolveExternalSetMediaItems(listOf(validItem1, validItem2), 1, null)?.episode?.eid)
        // Out-of-bounds startIndex rejected (no silent fallback to index 0)
        assertNull(library.resolveExternalSetMediaItems(listOf(validItem1), 5, null))
        assertNull(library.resolveExternalSetMediaItems(listOf(validItem1), -2, null))
        // Multi-item list with any unexposed or paid item rejected even if startIndex points to valid item
        assertNull(library.resolveExternalSetMediaItems(listOf(validItem1, unexposedItem), 0, null))
        assertNull(library.resolveExternalSetMediaItems(listOf(validItem1, paidItem), 0, null))
    }

    @Test
    fun pendingExternalSelectionDefersPlayAndNeverSwallowsSteeringWheelPlay() {
        var now = 1_000L
        val pending = PendingExternalSelection(clockElapsedMs = { now })
        val byd = "com.byd.mediacenter:1000"
        val bt = "com.android.bluetooth:1002"

        // Unarmed: never absorbs setMediaItems / prepare / play
        assertFalse(pending.consumeSetMediaItems(byd, accountEpoch = 1L))
        assertFalse(pending.consumePrepare(byd, accountEpoch = 1L))
        assertNull(pending.consumeForPlay(byd, accountEpoch = 1L))

        // Case 1: playFromMediaId from BYD media center (immediate handoff)
        pending.arm(controllerKey = byd, mediaId = "ep-1", accountEpoch = 1L)
        // Foreign controller / null controller must NOT consume setMediaItems or prepare
        assertFalse(pending.consumeSetMediaItems(bt, accountEpoch = 1L))
        assertFalse(pending.consumeSetMediaItems(null, accountEpoch = 1L))
        assertFalse(pending.consumePrepare(bt, accountEpoch = 1L))
        assertFalse(pending.consumePrepare(null, accountEpoch = 1L))
        // Matching controller consumes setMediaItems and prepare one-shot
        assertTrue(pending.consumeSetMediaItems(byd, accountEpoch = 1L))
        assertFalse(pending.consumeSetMediaItems(byd, accountEpoch = 1L)) // one-shot
        assertTrue(pending.consumePrepare(byd, accountEpoch = 1L))
        assertFalse(pending.consumePrepare(byd, accountEpoch = 1L)) // one-shot
        // Matching controller & epoch within timeout returns mediaId to dispatch to coordinator
        assertEquals("ep-1", pending.consumeForPlay(byd, accountEpoch = 1L))
        // Already consumed: subsequent play returns null -> normal coordinator.onExternalPlayCommand()
        assertNull(pending.consumeForPlay(byd, accountEpoch = 1L))

        // Case 2: prepareFromMediaId followed by independent steering wheel PLAY from another controller
        pending.arm(controllerKey = byd, mediaId = "ep-2", accountEpoch = 1L)
        assertTrue(pending.consumeSetMediaItems(byd, accountEpoch = 1L))
        assertTrue(pending.consumePrepare(byd, accountEpoch = 1L))
        // Steering wheel / Bluetooth PLAY arrives -> returns null (so caller runs normal resume, NOT swallowed!)
        assertNull(pending.consumeForPlay(bt, accountEpoch = 1L))
        // Pending entry was cleared by the unrelated PLAY
        assertNull(pending.consumeForPlay(byd, accountEpoch = 1L))

        // Case 3: Same-origin (same packageName:uid) prepareFromMediaId followed by steering-wheel media button PLAY
        pending.arm(controllerKey = byd, mediaId = "ep-same-origin-btn", accountEpoch = 1L)
        assertTrue(pending.consumeSetMediaItems(byd, accountEpoch = 1L))
        assertTrue(pending.consumePrepare(byd, accountEpoch = 1L))
        now += 50L
        pending.onMediaButtonEvent()
        assertNull(pending.consumeForPlay(byd, accountEpoch = 1L))

        // Case 4: Same-origin (same packageName:uid) prepareFromMediaId followed by independent PLAY 500ms later
        pending.arm(controllerKey = byd, mediaId = "ep-same-origin-delayed", accountEpoch = 1L)
        assertTrue(pending.consumeSetMediaItems(byd, accountEpoch = 1L))
        assertTrue(pending.consumePrepare(byd, accountEpoch = 1L))
        now += 500L // exceeds DEFAULT_WINDOW_MS (300ms)
        assertNull(pending.consumeForPlay(byd, accountEpoch = 1L))

        // Case 5: consumePrepare rejects expired entry and clears it
        pending.arm(controllerKey = byd, mediaId = "ep-exp-prepare", accountEpoch = 1L)
        now += PendingExternalSelection.DEFAULT_WINDOW_MS + 1L
        assertFalse(pending.consumePrepare(byd, accountEpoch = 1L))
        assertNull(pending.consumeForPlay(byd, accountEpoch = 1L))

        // Case 6: consumePrepare rejects mismatched accountEpoch and clears it
        pending.arm(controllerKey = byd, mediaId = "ep-epoch-prepare", accountEpoch = 1L)
        assertFalse(pending.consumePrepare(byd, accountEpoch = 2L))
        assertNull(pending.consumeForPlay(byd, accountEpoch = 1L))

        // Case 7: accountEpoch changed -> consumeForPlay invalidated
        pending.arm(controllerKey = byd, mediaId = "ep-3", accountEpoch = 1L)
        assertNull(pending.consumeForPlay(byd, accountEpoch = 2L))
    }

    @Test
    fun buildMediaItemRedactsExtrasAndUntrustedControllersLoseMetadataCommands() {
        PlaybackService.episodeRegistry.clear()
        val ep = episode("ep-secret", title = "Secret Episode").copy(
            shownotes = "internal shownotes",
        )
        val item = PlaybackService.buildMediaItem(ep)
        assertEquals("ep-secret", item.mediaId)
        assertEquals("Secret Episode", item.mediaMetadata.title?.toString())
        assertEquals("Podcast ep-secret", item.mediaMetadata.artist?.toString())
        // Cross-process visible MediaItem must NOT carry full Episode JSON or audioUrl in extras
        assertNull(item.mediaMetadata.extras)
        assertNull(item.requestMetadata.extras)
        // Same-process PlaybackService / PlayerConnection resolves full Episode via in-memory registry
        val resolved = PlaybackService.resolveEpisode(item)
        assertEquals(ep, resolved)
        assertEquals("https://secret.example.com/ep-secret.m4a", resolved?.audioUrl)

        // Updating metadata for same eid replaces the registry entry
        val updated = ep.copy(title = "Updated Title")
        val updatedItem = PlaybackService.buildMediaItem(updated)
        assertEquals("Updated Title", PlaybackService.resolveEpisode(updatedItem)?.title)

        // Clearing registry (on account switch/logout/destroy) removes cached episodes
        PlaybackService.episodeRegistry.clear()
        assertNull(PlaybackService.resolveEpisode(updatedItem))

        // Untrusted controllers must have current media item / timeline / metadata read commands stripped
        val allBase = Player.Commands.Builder().addAllCommands().build()
        val untrusted = CarLibraryAccessPolicy.filterPlayerCommands(allBase, libraryAllowed = false)
        assertFalse(untrusted.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        assertFalse(untrusted.contains(Player.COMMAND_SET_MEDIA_ITEM))
        assertFalse(untrusted.contains(Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
        assertFalse(untrusted.contains(Player.COMMAND_GET_TIMELINE))
        assertFalse(untrusted.contains(Player.COMMAND_GET_METADATA))
        assertFalse(untrusted.contains(Player.COMMAND_GET_TRACKS))
        assertFalse(untrusted.contains(Player.COMMAND_GET_TEXT))

        val trusted = CarLibraryAccessPolicy.filterPlayerCommands(allBase, libraryAllowed = true)
        assertFalse(trusted.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        assertTrue(trusted.contains(Player.COMMAND_SET_MEDIA_ITEM))
        assertTrue(trusted.contains(Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
        assertTrue(trusted.contains(Player.COMMAND_GET_TIMELINE))
        assertTrue(trusted.contains(Player.COMMAND_GET_METADATA))
    }

    @Test
    fun delayedHistoryResponseAcrossAccountSwitchNeverPollutesTargetMemoryOrDiskCache() = runBlocking {
        val prefs = InMemorySharedPreferences()
        val accounts = inMemoryAccountStore().apply {
            save("tok-a", "ref-a")
        }
        val acctA = accounts.activeId!!
        accounts.activate(null)
        accounts.save("tok-b", "ref-b")
        val acctB = accounts.activeId!!
        assertTrue(acctA != acctB)
        accounts.activate(acctA)

        val local = LocalStore(prefs, prefs) { accounts.activeId }
        val inFlight = CountDownLatch(1)
        val release = CountDownLatch(1)
        val historyPayload = """
            {
              "data": [
                {
                  "episode": {
                    "eid": "ep-from-acct-a",
                    "pid": "pid-a",
                    "title": "Account A Episode",
                    "duration": 1800,
                    "podcast": { "pid": "pid-a", "title": "Podcast A" }
                  }
                }
              ]
            }
        """.trimIndent()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.contains("/v1/episode-played/list-history") == true) {
                    inFlight.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    return MockResponse().setResponseCode(200).setBody(historyPayload)
                }
                return MockResponse().setResponseCode(200).setBody("""{"data":[]}""")
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = baseUrl, webBase = baseUrl), local, accounts)

            // Start listeningNow() under Account A and hold its history HTTP response in flight
            val deferred = async(Dispatchers.IO) {
                runCatching { repo.listeningNow(force = true) }
            }
            assertTrue("Account A history request should reach server", inFlight.await(3, TimeUnit.SECONDS))

            // Switch to Account B while Account A's response is still in flight
            repo.switchAccount(acctB)
            assertEquals(acctB, accounts.activeId)

            // Release Account A's delayed HTTP response
            release.countDown()
            val result = deferred.await()
            assertTrue("Delayed response should fail with AccountSwitchedException", result.exceptionOrNull() is AccountSwitchedException)

            // Account B's in-memory snapshot must remain empty
            assertTrue(repo.cachedRecentHistory().isEmpty())

            // Re-read from disk via a fresh Repository instance to prove Account B's disk cache was NOT polluted
            val freshRepo = Repository(XyzApi(accounts, base = baseUrl, webBase = baseUrl), local, accounts)
            assertTrue(freshRepo.cachedRecentHistory().isEmpty())

            // Explicit-account disk write does not cross-contaminate even when active account differs
            local.putCacheForAccount(acctA, "test_explicit", "value-a")
            assertEquals("value-a", local.getCacheForAccount(acctA, "test_explicit")?.first)
            assertNull(local.getCacheForAccount(acctB, "test_explicit"))
        } finally {
            release.countDown()
            server.shutdown()
        }
    }

    @Test
    fun accessPolicyRestrictsUntrustedThirdPartyClients() {
        val selfPkg = "com.ryan.xyzcar"
        val selfUid = 10123

        // Same app allowed
        assertTrue(
            CarLibraryAccessPolicy.isAllowed(
                packageName = selfPkg,
                uid = selfUid,
                selfPackageName = selfPkg,
                selfUid = selfUid,
                isTrusted = false,
                isSystemApp = { false },
            ),
        )
        // Trusted system controller allowed
        assertTrue(
            CarLibraryAccessPolicy.isAllowed(
                packageName = "com.android.systemui",
                uid = 1000,
                selfPackageName = selfPkg,
                selfUid = selfUid,
                isTrusted = true,
                isSystemApp = { false },
            ),
        )
        // Preinstalled BYD media center allowed even when isTrusted is false
        assertTrue(
            CarLibraryAccessPolicy.isAllowed(
                packageName = "com.byd.mediacenter",
                uid = 10050,
                selfPackageName = selfPkg,
                selfUid = selfUid,
                isTrusted = false,
                isSystemApp = { it == "com.byd.mediacenter" },
            ),
        )
        // Non-system spoofed BYD package rejected
        assertFalse(
            CarLibraryAccessPolicy.isAllowed(
                packageName = "com.byd.mediacenter",
                uid = 10200,
                selfPackageName = selfPkg,
                selfUid = selfUid,
                isTrusted = false,
                isSystemApp = { false },
            ),
        )
        // Random untrusted third-party app rejected
        assertFalse(
            CarLibraryAccessPolicy.isAllowed(
                packageName = "com.evil.scraper",
                uid = 10300,
                selfPackageName = selfPkg,
                selfUid = selfUid,
                isTrusted = false,
                isSystemApp = { false },
            ),
        )
    }

    @Test
    fun repositoryCachedRecentHistoryIsStrictlyLocalAndNotifiesOnUpdates() = runBlocking {
        val prefs = InMemorySharedPreferences()
        val accounts = inMemoryAccountStore().apply { save("tok-1", "ref-1") }
        val acct1 = accounts.activeId!!
        val local = LocalStore(prefs, prefs) { accounts.activeId }
        // Use an unreachable URL to prove cachedRecentHistory never touches the network
        val repo = Repository(XyzApi(accounts, base = "http://127.0.0.1:1", webBase = "http://127.0.0.1:1"), local, accounts)

        var notifications = 0
        val listener: () -> Unit = { notifications++ }
        repo.addRecentHistoryListener(listener)

        // Cold offline returns empty immediately with zero network calls
        assertTrue(repo.cachedRecentHistory().isEmpty())

        // Playing a new episode records into local snapshot and notifies listener
        val ep1 = episode("ep-1")
        val ep2 = episode("ep-2")
        repo.recordRecentHistoryEpisode(ep1, acct1)
        assertEquals(1, notifications)
        assertEquals(listOf("ep-1"), repo.cachedRecentHistory().map { it.eid })

        // Recording same episode at head does not spam notifications
        repo.recordRecentHistoryEpisode(ep1, acct1)
        assertEquals(1, notifications)

        // Playing a second episode prepends it and notifies listener
        repo.recordRecentHistoryEpisode(ep2, acct1)
        assertEquals(2, notifications)
        assertEquals(listOf("ep-2", "ep-1"), repo.cachedRecentHistory().map { it.eid })

        // Switching to a second account isolates snapshot
        repo.switchAccount(null)
        accounts.save("tok-2", "ref-2")
        val acct2 = accounts.activeId!!
        assertTrue(acct2 != acct1)
        assertTrue(repo.cachedRecentHistory().isEmpty())

        // Switching back to acct1 restores persisted disk snapshot without network
        repo.switchAccount(acct1)
        assertEquals(listOf("ep-2", "ep-1"), repo.cachedRecentHistory().map { it.eid })

        // Logged out returns empty
        repo.logout()
        assertTrue(repo.cachedRecentHistory().isEmpty())

        repo.removeRecentHistoryListener(listener)
    }

    @Test
    fun localStoreNotifiesListenersOnEpisodeAndQueueChangesButNotPositionTicks() {
        val store = LocalStore(InMemorySharedPreferences())
        var lastPlayedEvents = 0
        var queueEvents = 0
        val listener = object : LocalStore.PlaybackDataListener {
            override fun onLastPlayedChanged() { lastPlayedEvents++ }
            override fun onQueueChanged() { queueEvents++ }
        }
        store.addPlaybackDataListener(listener)

        val ep1 = episode("ep-1")
        val ep2 = episode("ep-2")

        // First write fires notification
        store.lastPlayed = LastPlayed(ep1, positionMs = 10_000L)
        assertEquals(1, lastPlayedEvents)

        // Position-only update on same episode must NOT spam notifyChildrenChanged
        store.lastPlayed = LastPlayed(ep1, positionMs = 15_000L)
        assertEquals(1, lastPlayedEvents)

        // Switching to a different episode fires notification
        store.lastPlayed = LastPlayed(ep2, positionMs = 0L)
        assertEquals(2, lastPlayedEvents)

        // Queue change fires notification, identical write does not
        store.queue = listOf(ep1)
        assertEquals(1, queueEvents)
        store.queue = listOf(ep1)
        assertEquals(1, queueEvents)
        store.queue = listOf(ep1, ep2)
        assertEquals(2, queueEvents)

        // Removing listener stops notifications
        store.removePlaybackDataListener(listener)
        store.queue = emptyList()
        assertEquals(2, queueEvents)
    }
}
