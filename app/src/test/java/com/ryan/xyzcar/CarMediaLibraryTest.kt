package com.ryan.xyzcar

import android.content.SharedPreferences
import androidx.media3.common.MediaMetadata
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.player.CarMediaLibrary
import com.ryan.xyzcar.player.ExternalSelectionGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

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

    private fun episode(id: String, title: String = "Episode $id") = Episode(
        eid = id,
        pid = "pid-$id",
        title = title,
        podcastTitle = "Podcast $id",
        durationSec = 1800,
        audioUrl = "https://example.com/$id.m4a",
        coverUrl = "https://example.com/$id.jpg",
    )

    @Test
    fun rootListsThreeCategoriesAndLocalNodesRequireNoNetwork() {
        val prefs = InMemorySharedPreferences()
        val store = LocalStore(prefs)
        val resumeEp = episode("ep-resume")
        val queue1 = episode("ep-q1")
        val queue2 = episode("ep-q2")
        store.lastPlayed = LastPlayed(resumeEp, positionMs = 120_000L)
        store.queue = listOf(queue1, queue2)

        val historyCalls = AtomicInteger(0)
        val library = CarMediaLibrary(
            isAuthenticated = { true },
            activeAccountKey = { "main" },
            readLastPlayed = { store.lastPlayed },
            readQueue = { store.queue },
            loadRecentHistory = {
                historyCalls.incrementAndGet()
                emptyList()
            },
        )

        val root = library.rootItem()
        assertEquals(CarMediaLibrary.ROOT_ID, root.mediaId)
        assertEquals(true, root.mediaMetadata.isBrowsable)
        assertEquals(false, root.mediaMetadata.isPlayable)

        val categories = library.getLocalChildren(CarMediaLibrary.ROOT_ID, 0, Int.MAX_VALUE)!!
        assertEquals(
            listOf(CarMediaLibrary.RESUME_ID, CarMediaLibrary.QUEUE_ID, CarMediaLibrary.HISTORY_ID),
            categories.map { it.mediaId },
        )
        assertTrue(categories.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })

        val resumeItems = library.getLocalChildren(CarMediaLibrary.RESUME_ID, 0, Int.MAX_VALUE)!!
        assertEquals(listOf("ep-resume"), resumeItems.map { it.mediaId })
        assertEquals(true, resumeItems.first().mediaMetadata.isPlayable)
        assertEquals(false, resumeItems.first().mediaMetadata.isBrowsable)
        assertEquals(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE, resumeItems.first().mediaMetadata.mediaType)

        val queueItems = library.getLocalChildren(CarMediaLibrary.QUEUE_ID, 0, Int.MAX_VALUE)!!
        assertEquals(listOf("ep-q1", "ep-q2"), queueItems.map { it.mediaId })
        assertTrue(queueItems.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })

        // Pagination edge cases (including pageSize = Int.MAX_VALUE on page 1)
        assertEquals(listOf("ep-q2"), library.getLocalChildren(CarMediaLibrary.QUEUE_ID, 1, 1)!!.map { it.mediaId })
        assertTrue(library.getLocalChildren(CarMediaLibrary.QUEUE_ID, 1, Int.MAX_VALUE)!!.isEmpty())
        assertNull(library.getLocalChildren("unknown_parent", 0, 20))

        // Resume & Queue never triggered history network load
        assertEquals(0, historyCalls.get())
    }

    @Test
    fun recentHistoryFallsBackToCacheOrEmptyWhenOfflineAndClearsOnAccountSwitch() = runBlocking {
        var account = "acct-1"
        var offline = true
        val hist1 = episode("ep-h1")
        val hist2 = episode("ep-h2")

        val library = CarMediaLibrary(
            isAuthenticated = { true },
            activeAccountKey = { account },
            readLastPlayed = { null },
            readQueue = { emptyList() },
            loadRecentHistory = {
                if (offline) throw IOException("network unreachable")
                listOf(hist1, hist2)
            },
        )

        // Cold offline failure returns empty list cleanly (no exception)
        val coldOffline = library.getHistoryChildren(0, 20)
        assertTrue(coldOffline.isEmpty())

        // Online fetch populates recent history and exposes items via getItem
        offline = false
        val online = library.getHistoryChildren(0, 20)
        assertEquals(listOf("ep-h1", "ep-h2"), online.map { it.mediaId })
        assertNotNull(library.getItem("ep-h1"))

        // Subsequent offline failure falls back to cached items for the same account
        offline = true
        val warmOffline = library.getHistoryChildren(0, 20)
        assertEquals(listOf("ep-h1", "ep-h2"), warmOffline.map { it.mediaId })

        // Switching account clears previous account cache so items do not leak
        account = "acct-2"
        library.clearAccountCache()
        assertTrue(library.getHistoryChildren(0, 20).isEmpty())
        assertNull(library.getItem("ep-h1"))
    }

    @Test
    fun unauthenticatedSessionReturnsEmptyBrowseTreeAndRejectsSelection() = runBlocking {
        val ep = episode("ep-1")
        val library = CarMediaLibrary(
            isAuthenticated = { false },
            activeAccountKey = { null },
            readLastPlayed = { LastPlayed(ep, 60_000L) },
            readQueue = { listOf(ep) },
            loadRecentHistory = { listOf(ep) },
        )

        assertTrue(library.getLocalChildren(CarMediaLibrary.ROOT_ID, 0, 20)!!.isEmpty())
        assertTrue(library.getLocalChildren(CarMediaLibrary.RESUME_ID, 0, 20)!!.isEmpty())
        assertTrue(library.getLocalChildren(CarMediaLibrary.QUEUE_ID, 0, 20)!!.isEmpty())
        assertTrue(library.getHistoryChildren(0, 20).isEmpty())
        assertEquals(0, library.childCountHint(CarMediaLibrary.ROOT_ID))

        assertNotNull(library.getItem(CarMediaLibrary.ROOT_ID))
        assertNull(library.getItem(CarMediaLibrary.RESUME_ID))
        assertNull(library.getItem("ep-1"))

        var resumed = false
        var played = false
        val selected = library.dispatchSelection(
            mediaId = "ep-1",
            currentEid = null,
            requestResume = { resumed = true },
            requestPlayEpisode = { _, _, _ -> played = true },
            removeFromQueue = {},
        )
        assertNull(selected)
        assertFalse(resumed)
        assertFalse(played)
    }

    @Test
    fun externalSelectionDelegatesToPlaybackCoordinatorAndRejectsUnexposedIds() = runBlocking {
        val resumeEp = episode("ep-resume")
        val queueEp = episode("ep-queue")
        val historyEp = episode("ep-history")
        var queue = listOf(queueEp)

        val library = CarMediaLibrary(
            isAuthenticated = { true },
            activeAccountKey = { "main" },
            readLastPlayed = { LastPlayed(resumeEp, 45_000L) },
            readQueue = { queue },
            loadRecentHistory = { listOf(historyEp) },
        )
        // Populate history cache
        library.getHistoryChildren(0, 20)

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
        assertTrue(queue.isEmpty())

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

        // 4. Selecting unexposed item -> rejected cleanly
        val rejected = library.dispatchSelection(
            mediaId = "ep-unexposed",
            currentEid = "ep-history",
            requestResume = { resumeCount++ },
            requestPlayEpisode = { ep, origin, _ -> playCalls += ep.eid to origin },
            removeFromQueue = {},
        )
        assertNull(rejected)
        assertEquals(1, resumeCount)
        assertEquals(2, playCalls.size)
    }

    @Test
    fun externalSelectionGateAbsorbsImmediateHandoffWithoutBreakingNormalPlay() {
        var now = 1_000L
        val gate = ExternalSelectionGate(clockElapsedMs = { now }, windowMs = 1_500L)

        // Unarmed (e.g. onPlaybackResumption or normal steering wheel play)
        assertFalse(gate.consumeSetMediaItems())
        assertFalse(gate.shouldAbsorbPrepare())
        assertFalse(gate.consumePlay())

        // Armed after onSetMediaItems delegated to coordinator
        gate.arm()
        assertTrue(gate.consumeSetMediaItems())
        // Second setMediaItems is not absorbed
        assertFalse(gate.consumeSetMediaItems())
        assertTrue(gate.shouldAbsorbPrepare())
        // First follow-up play() is absorbed and clears window
        assertTrue(gate.consumePlay())
        assertFalse(gate.shouldAbsorbPrepare())
        // Subsequent user play() passes through normally
        assertFalse(gate.consumePlay())

        // Window expiration also releases gate cleanly
        gate.arm()
        now += 2_000L
        assertFalse(gate.shouldAbsorbPrepare())
        assertFalse(gate.consumePlay())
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
