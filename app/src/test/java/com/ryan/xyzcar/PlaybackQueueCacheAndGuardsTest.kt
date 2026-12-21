package com.ryan.xyzcar

import android.content.SharedPreferences
import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.player.AutoNext
import com.ryan.xyzcar.player.shouldPlanAutoNext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PlaybackQueueCacheAndGuardsTest {

    private class CountingSharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any>()
        val getStringCounts = HashMap<String, AtomicInteger>()

        @Synchronized
        fun getStringCount(key: String): Int = getStringCounts[key]?.get() ?: 0

        @Synchronized
        fun resetCounts() {
            getStringCounts.clear()
        }

        @Synchronized
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        @Synchronized
        override fun getString(key: String, defValue: String?): String? {
            getStringCounts.getOrPut(key) { AtomicInteger(0) }.incrementAndGet()
            return data[key] as? String ?: defValue
        }

        @Synchronized
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        @Synchronized
        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue

        @Synchronized
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue

        @Synchronized
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue

        @Synchronized
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue

        @Synchronized
        override fun contains(key: String): Boolean = data.containsKey(key)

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
                synchronized(this@CountingSharedPreferences) {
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

    private class InMemoryKv : KeyValue {
        private val map = HashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(vararg pairs: Pair<String, String?>) {
            pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
        }
    }

    private fun sampleEpisode(
        id: String,
        description: String = "Description $id",
        shownotes: String = "",
    ) = Episode(
        eid = id,
        pid = "pid-$id",
        title = "Title $id",
        podcastTitle = "Podcast $id",
        description = description,
        shownotes = shownotes,
        durationSec = 1800,
        pubDate = "2026-12-01T00:00:00.000Z",
        audioUrl = "https://example.com/$id.m4a",
        coverUrl = "https://example.com/$id.jpg",
        color = ThemeColor("#112233", "#aabbcc", "#223344"),
    )

    // --- Guard short-circuiting tests ---

    @Test
    fun shouldPlanAutoNextShortCircuitsOutsideWindowWithoutReadingQueueOrSettings() {
        val dur = 3_600_000L
        val posOutside = dur - AutoNext.PLAN_AHEAD_MS - 1L
        val result = shouldPlanAutoNext(
            durationMs = dur,
            positionMs = posOutside,
            episodeId = "ep-1",
            plannedFor = null,
            autoContinue = { fail("autoContinue must not be read outside PLAN_AHEAD_MS window"); true },
            hasQueue = { fail("queue must not be read outside PLAN_AHEAD_MS window"); false },
        )
        assertFalse(result)
    }

    @Test
    fun shouldPlanAutoNextShortCircuitsWhenAlreadyPlannedEvenInsideWindow() {
        val dur = 3_600_000L
        val posInside = dur - 10_000L
        val result = shouldPlanAutoNext(
            durationMs = dur,
            positionMs = posInside,
            episodeId = "ep-1",
            plannedFor = "ep-1",
            autoContinue = { fail("autoContinue must not be read when plannedFor == ep.eid"); true },
            hasQueue = { fail("queue must not be read when plannedFor == ep.eid"); false },
        )
        assertFalse(result)
    }

    @Test
    fun shouldPlanAutoNextShortCircuitsWhenDurationNonPositive() {
        for (dur in listOf(-1L, 0L)) {
            val result = shouldPlanAutoNext(
                durationMs = dur,
                positionMs = 0L,
                episodeId = "ep-1",
                plannedFor = null,
                autoContinue = { fail("autoContinue must not be read when duration <= 0"); true },
                hasQueue = { fail("queue must not be read when duration <= 0"); false },
            )
            assertFalse(result)
        }
    }

    @Test
    fun shouldPlanAutoNextSkipsQueueCheckWhenAutoContinueDisabled() {
        val dur = 3_600_000L
        val posInside = dur - AutoNext.PLAN_AHEAD_MS
        var autoContinueReads = 0
        val result = shouldPlanAutoNext(
            durationMs = dur,
            positionMs = posInside,
            episodeId = "ep-1",
            plannedFor = null,
            autoContinue = { autoContinueReads++; false },
            hasQueue = { fail("queue must not be read when autoContinue is false"); false },
        )
        assertFalse(result)
        assertEquals(1, autoContinueReads)
    }

    @Test
    fun shouldPlanAutoNextChecksQueueInsideWindowAndAllowsPlanningOnlyWhenEmpty() {
        val dur = 3_600_000L
        val posAtBoundary = dur - AutoNext.PLAN_AHEAD_MS

        var queueReads = 0
        assertFalse(
            shouldPlanAutoNext(
                durationMs = dur,
                positionMs = posAtBoundary,
                episodeId = "ep-1",
                plannedFor = "ep-other",
                autoContinue = { true },
                hasQueue = { queueReads++; true },
            ),
        )
        assertEquals(1, queueReads)

        assertTrue(
            shouldPlanAutoNext(
                durationMs = dur,
                positionMs = posAtBoundary,
                episodeId = "ep-1",
                plannedFor = "ep-other",
                autoContinue = { true },
                hasQueue = { queueReads++; false },
            ),
        )
        assertEquals(2, queueReads)
    }

    // --- LocalStore queue cache tests ---

    @Test
    fun localStoreQueueCachesColdReadAndServesSubsequentReadsFromMemory() {
        val prefs = CountingSharedPreferences()
        val writer = LocalStore(prefs) { AccountStore.MAIN }
        val expected = listOf(sampleEpisode("e1"), sampleEpisode("e2"))
        writer.queue = expected

        prefs.resetCounts()
        val reader = LocalStore(prefs) { AccountStore.MAIN }
        assertEquals(expected, reader.queue)
        assertEquals(1, prefs.getStringCount("queue"))

        repeat(200) {
            assertEquals(expected, reader.queue)
        }
        assertEquals(1, prefs.getStringCount("queue"))
    }

    @Test
    fun localStoreQueueSetterUpdatesCacheWithImmutableCopy() {
        val prefs = CountingSharedPreferences()
        val store = LocalStore(prefs) { AccountStore.MAIN }
        val mutableInput = mutableListOf(sampleEpisode("e1"), sampleEpisode("e2"))

        store.queue = mutableInput
        mutableInput.add(sampleEpisode("e3"))
        mutableInput.removeAt(0)

        prefs.resetCounts()
        val cached = store.queue
        assertEquals(listOf("e1", "e2"), cached.map { it.eid })
        assertEquals(0, prefs.getStringCount("queue"))

        // Verify persisted copy matches too
        val freshReader = LocalStore(prefs) { AccountStore.MAIN }
        assertEquals(listOf("e1", "e2"), freshReader.queue.map { it.eid })
    }

    @Test
    fun localStoreQueueCacheIsolatesAccountsAndInvalidatesOnDropAccount() {
        val prefs = CountingSharedPreferences()
        var activeAccount: String? = AccountStore.MAIN
        val store = LocalStore(prefs) { activeAccount }

        val mainEps = listOf(sampleEpisode("main-1"))
        val slot2Eps = listOf(sampleEpisode("slot2-1"), sampleEpisode("slot2-2"))
        val noneEps = listOf(sampleEpisode("none-1"))

        // Seed persisted data via a separate instance to test cold reads per account
        val seeder = LocalStore(prefs) { activeAccount }
        activeAccount = AccountStore.MAIN
        seeder.queue = mainEps
        activeAccount = "slot2"
        seeder.queue = slot2Eps
        activeAccount = null
        seeder.queue = noneEps
        prefs.resetCounts()

        // Cold read each account once, then verify repeated reads hit cache
        activeAccount = AccountStore.MAIN
        assertEquals(mainEps, store.queue)
        assertEquals(mainEps, store.queue)
        assertEquals(1, prefs.getStringCount("queue"))

        activeAccount = "slot2"
        assertEquals(slot2Eps, store.queue)
        assertEquals(slot2Eps, store.queue)
        assertEquals(1, prefs.getStringCount("queue@slot2"))

        activeAccount = null
        assertEquals(noneEps, store.queue)
        assertEquals(noneEps, store.queue)
        assertEquals(1, prefs.getStringCount("queue@none"))

        // Switching back hits cache with 0 extra prefs reads
        activeAccount = AccountStore.MAIN
        assertEquals(mainEps, store.queue)
        assertEquals(1, prefs.getStringCount("queue"))

        // dropAccount invalidates only the dropped account's cache and prefs
        store.dropAccount("slot2")
        activeAccount = "slot2"
        assertEquals(emptyList<Episode>(), store.queue)
        assertEquals(2, prefs.getStringCount("queue@slot2"))

        // MAIN and null remain cached with 0 extra prefs reads
        activeAccount = AccountStore.MAIN
        assertEquals(mainEps, store.queue)
        assertEquals(1, prefs.getStringCount("queue"))

        activeAccount = null
        assertEquals(noneEps, store.queue)
        assertEquals(1, prefs.getStringCount("queue@none"))

        // Dropping MAIN invalidates MAIN cache
        store.dropAccount(AccountStore.MAIN)
        activeAccount = AccountStore.MAIN
        assertEquals(emptyList<Episode>(), store.queue)
        assertEquals(2, prefs.getStringCount("queue"))
    }

    @Test
    fun localStoreQueueCacheIsThreadSafeAcrossReadsWritesAndDropAccount() {
        val prefs = CountingSharedPreferences()
        val store = LocalStore(prefs) { "acct1" }
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val done = CountDownLatch(4)
        val errors = AtomicInteger(0)

        try {
            pool.execute {
                start.await()
                runCatching {
                    repeat(100) { i -> store.queue = listOf(sampleEpisode("w-$i")) }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            pool.execute {
                start.await()
                runCatching {
                    repeat(200) { store.queue.size }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            pool.execute {
                start.await()
                runCatching {
                    repeat(50) { store.dropAccount("acct1") }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            pool.execute {
                start.await()
                runCatching {
                    repeat(200) { store.queue.isNotEmpty() }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals(0, errors.get())
        } finally {
            pool.shutdownNow()
        }
    }

    // --- Repository.enqueue lite() tests ---

    @Test
    fun repositoryEnqueueStripsShownotesTruncatesDescriptionAndPreservesOrderAndDedup() {
        val prefs = CountingSharedPreferences()
        val accounts = AccountStore(InMemoryKv())
        val store = LocalStore(prefs) { AccountStore.MAIN }
        val repo = Repository(XyzApi(accounts, base = "http://127.0.0.1:1", webBase = "http://127.0.0.1:1"), store, accounts)

        val longDesc = "D".repeat(600)
        val htmlNotes = "<p>Rich HTML shownotes</p>" + "<li>Item</li>".repeat(200)
        val ep1 = sampleEpisode("e1", description = longDesc, shownotes = htmlNotes)
        val ep2 = sampleEpisode("e2", description = "Short desc", shownotes = "<p>Notes 2</p>")

        repo.enqueue(ep1)
        repo.enqueue(ep2)
        // Re-enqueue e1 to verify deduplication moves it to the end and keeps lite form
        repo.enqueue(ep1)

        val queue = repo.queue
        assertEquals(listOf("e2", "e1"), queue.map { it.eid })

        val stored1 = queue[1]
        assertEquals("", stored1.shownotes)
        assertEquals(300, stored1.description.length)
        assertEquals(longDesc.take(300), stored1.description)
        assertEquals(ep1.title, stored1.title)
        assertEquals(ep1.podcastTitle, stored1.podcastTitle)
        assertEquals(ep1.coverUrl, stored1.coverUrl)
        assertEquals(ep1.color, stored1.color)
        assertEquals(ep1.durationSec, stored1.durationSec)
        assertEquals(ep1.audioUrl, stored1.audioUrl)

        val stored2 = queue[0]
        assertEquals("", stored2.shownotes)
        assertEquals("Short desc", stored2.description)

        val rawJson = prefs.getString("queue", "")!!
        assertFalse("Persisted queue JSON should not contain shownotes HTML", rawJson.contains("Rich HTML shownotes"))
    }
}
