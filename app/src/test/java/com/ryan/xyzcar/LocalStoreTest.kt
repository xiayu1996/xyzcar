package com.ryan.xyzcar

import android.content.SharedPreferences
import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.AuthExpiryNotice
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.PendingProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LocalStoreTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any>()
        private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()
        val putStringLog = mutableListOf<Pair<String, String?>>()
        var writeCount = 0
            private set
        var readCount = 0
            private set
        var failCommits = false

        @Synchronized
        fun resetWriteStats() {
            putStringLog.clear()
            writeCount = 0
        }

        @Synchronized
        fun resetReadStats() {
            readCount = 0
        }

        @Synchronized
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        @Synchronized
        override fun getString(key: String, defValue: String?): String? {
            readCount++
            return data[key] as? String ?: defValue
        }

        @Synchronized
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        @Synchronized
        override fun getInt(key: String, defValue: Int): Int =
            data[key] as? Int ?: defValue

        @Synchronized
        override fun getLong(key: String, defValue: Long): Long =
            data[key] as? Long ?: defValue

        @Synchronized
        override fun getFloat(key: String, defValue: Float): Float =
            data[key] as? Float ?: defValue

        @Synchronized
        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            data[key] as? Boolean ?: defValue

        @Synchronized
        override fun contains(key: String): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl()

        @Synchronized
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            listeners.add(listener)
        }

        @Synchronized
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            listeners.remove(listener)
        }

        private inner class EditorImpl : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private var clearRequested = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor {
                updates[key] = value
                synchronized(this@InMemorySharedPreferences) {
                    putStringLog.add(key to value)
                }
                return this
            }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
                updates[key] = values?.toSet()
                return this
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor {
                updates[key] = value
                return this
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor {
                updates[key] = value
                return this
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
                updates[key] = value
                return this
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
                updates[key] = value
                return this
            }

            override fun remove(key: String): SharedPreferences.Editor {
                updates[key] = null
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearRequested = true
                return this
            }

            override fun commit(): Boolean {
                if (failCommits) return false
                apply()
                return true
            }

            override fun apply() {
                synchronized(this@InMemorySharedPreferences) {
                    if (clearRequested || updates.isNotEmpty()) {
                        writeCount++
                    }
                    if (clearRequested) data.clear()
                    for ((k, v) in updates) {
                        if (v == null) data.remove(k) else data[k] = v
                    }
                }
            }
        }
    }

    private fun sampleEpisode(id: String) = Episode(
        eid = id,
        pid = "pid-$id",
        title = "Episode $id",
        podcastTitle = "Podcast $id",
        durationSec = 1800,
        progressSec = 120,
    )

    private fun samplePending(id: String) = PendingProgress(
        eid = "eid-$id",
        pid = "pid-$id",
        progressSec = 300,
        playedAt = "2026-01-01T00:00:00.000Z",
        baseRemotePlayedAtMs = 1000L,
        baseRemoteProgressSec = 100,
        baseConfirmedEmpty = false,
        id = id,
    )

    @Test
    fun roundTripAllFiveScopedJsonEntries() {
        val prefs = InMemorySharedPreferences()
        val store = LocalStore(prefs) { AccountStore.MAIN }

        val played = LastPlayed(
            episode = sampleEpisode("e1"),
            positionMs = 45_000L,
            speed = 1.5f,
            savedAt = 123_456L,
            remotePlayedAtMs = 120_000L,
            remoteProgressSec = 40,
            verified = false,
            remoteConfirmedEmpty = true,
        )
        store.lastPlayed = played
        assertEquals(played, store.lastPlayed)

        val episodes = listOf(sampleEpisode("q1"), sampleEpisode("q2"))
        store.queue = episodes
        assertEquals(episodes, store.queue)

        val pending = listOf(samplePending("p1"), samplePending("p2"))
        store.updatePending(AccountStore.MAIN) { pending }
        assertEquals(pending, store.pendingProgress)

        val searches = listOf("kotlin", "podcast", "android")
        store.recentSearches = searches
        assertEquals(searches, store.recentSearches)

        val rejected = listOf("r1", "r2", "r3")
        store.autoRejected = rejected
        assertEquals(rejected, store.autoRejected)
    }

    @Test
    fun missingAndCorruptJsonFallbackToDefaults() {
        val prefs = InMemorySharedPreferences()
        val store = LocalStore(prefs) { AccountStore.MAIN }

        // Missing keys
        assertNull(store.lastPlayed)
        assertEquals(emptyList<Episode>(), store.queue)
        assertEquals(emptyList<PendingProgress>(), store.pendingProgress)
        assertEquals(emptyList<String>(), store.recentSearches)
        assertEquals(emptyList<String>(), store.autoRejected)

        // Corrupt JSON payloads
        prefs.edit()
            .putString("last_played", "{not-valid-json")
            .putString("queue", "not-a-json-array")
            .putString("pending_progress", "[{\"broken\": true}]")
            .putString("recent_searches", "{}")
            .putString("auto_rejected", "12345")
            .apply()

        assertNull(store.lastPlayed)
        assertEquals(emptyList<Episode>(), store.queue)
        assertEquals(emptyList<PendingProgress>(), store.pendingProgress)
        assertEquals(emptyList<String>(), store.recentSearches)
        assertEquals(emptyList<String>(), store.autoRejected)
    }

    @Test
    fun writingNullLastPlayedPassesNullInsteadOfLiteralJsonNull() {
        val prefs = InMemorySharedPreferences()
        val store = LocalStore(prefs) { AccountStore.MAIN }

        store.lastPlayed = LastPlayed(episode = sampleEpisode("e1"), positionMs = 10_000L, savedAt = 1L)
        assertTrue(prefs.contains("last_played"))

        prefs.putStringLog.clear()
        store.lastPlayed = null

        assertEquals(listOf("last_played" to null), prefs.putStringLog)
        assertFalse(prefs.contains("last_played"))
        assertNull(prefs.getString("last_played", null))
        assertNull(store.lastPlayed)
    }

    @Test
    fun accountScopingIsolatesMainNullAndCustomIds() {
        val prefs = InMemorySharedPreferences()
        var activeAccount: String? = AccountStore.MAIN
        val store = LocalStore(prefs) { activeAccount }

        val mainEp = sampleEpisode("main")
        val noneEp = sampleEpisode("none")
        val customEp = sampleEpisode("u2")

        store.lastPlayed = LastPlayed(mainEp, 100L, savedAt = 1L)
        store.queue = listOf(mainEp)
        store.recentSearches = listOf("main-q")
        store.autoRejected = listOf("main-r")
        store.updatePending(AccountStore.MAIN) { listOf(samplePending("main-p")) }

        activeAccount = null
        store.lastPlayed = LastPlayed(noneEp, 200L, savedAt = 2L)
        store.queue = listOf(noneEp)
        store.recentSearches = listOf("none-q")
        store.autoRejected = listOf("none-r")
        prefs.edit().putString("pending_progress@none", "[${"{\"eid\":\"eid-n\",\"pid\":\"pid-n\",\"progressSec\":1,\"playedAt\":\"2026-01-01T00:00:00.000Z\"}"}]").apply()

        activeAccount = "slot2"
        store.lastPlayed = LastPlayed(customEp, 300L, savedAt = 3L)
        store.queue = listOf(customEp)
        store.recentSearches = listOf("slot2-q")
        store.autoRejected = listOf("slot2-r")
        store.updatePending("slot2") { listOf(samplePending("slot2-p")) }

        // Verify exact preference key naming rules
        assertTrue(prefs.contains("last_played"))
        assertTrue(prefs.contains("queue"))
        assertTrue(prefs.contains("pending_progress"))
        assertTrue(prefs.contains("recent_searches"))
        assertTrue(prefs.contains("auto_rejected"))

        assertTrue(prefs.contains("last_played@none"))
        assertTrue(prefs.contains("queue@none"))
        assertTrue(prefs.contains("pending_progress@none"))
        assertTrue(prefs.contains("recent_searches@none"))
        assertTrue(prefs.contains("auto_rejected@none"))

        assertTrue(prefs.contains("last_played@slot2"))
        assertTrue(prefs.contains("queue@slot2"))
        assertTrue(prefs.contains("pending_progress@slot2"))
        assertTrue(prefs.contains("recent_searches@slot2"))
        assertTrue(prefs.contains("auto_rejected@slot2"))

        // Verify reads match active account
        assertEquals(customEp, store.lastPlayed?.episode)
        assertEquals(listOf(customEp), store.queue)
        assertEquals(listOf("slot2-q"), store.recentSearches)
        assertEquals(listOf("slot2-r"), store.autoRejected)
        assertEquals(listOf("slot2-p"), store.pendingProgress.map { it.id })

        activeAccount = null
        assertEquals(noneEp, store.lastPlayed?.episode)
        assertEquals(listOf(noneEp), store.queue)
        assertEquals(listOf("none-q"), store.recentSearches)
        assertEquals(listOf("none-r"), store.autoRejected)
        assertEquals(listOf("eid-n"), store.pendingProgress.map { it.eid })

        activeAccount = AccountStore.MAIN
        assertEquals(mainEp, store.lastPlayed?.episode)
        assertEquals(listOf(mainEp), store.queue)
        assertEquals(listOf("main-q"), store.recentSearches)
        assertEquals(listOf("main-r"), store.autoRejected)
        assertEquals(listOf("main-p"), store.pendingProgress.map { it.id })
    }

    @Test
    fun updatePendingTargetsExplicitAccountAndIsSynchronized() {
        val prefs = InMemorySharedPreferences()
        var activeAccount: String? = AccountStore.MAIN
        val store = LocalStore(prefs) { activeAccount }

        // Updating another account while MAIN is active should not affect MAIN
        store.updatePending("other") { it + samplePending("other-1") }
        assertEquals(emptyList<PendingProgress>(), store.pendingProgress)

        activeAccount = "other"
        assertEquals(listOf("other-1"), store.pendingProgress.map { it.id })

        // Concurrent read-modify-write updates on the same account must not lose updates
        val threads = 4
        val perThread = 25
        val pool = Executors.newFixedThreadPool(threads)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threads)
        try {
            repeat(threads) { t ->
                pool.execute {
                    startLatch.await()
                    repeat(perThread) { i ->
                        store.updatePending("concurrent") { current ->
                            current + samplePending("t$t-i$i")
                        }
                    }
                    doneLatch.countDown()
                }
            }
            startLatch.countDown()
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        activeAccount = "concurrent"
        assertEquals(threads * perThread, store.pendingProgress.size)
        assertEquals(threads * perThread, store.pendingProgress.map { it.id }.toSet().size)
    }

    @Test
    fun recentSearchesCapsAtFirstTenAndAutoRejectedCapsAtLastHundred() {
        val prefs = InMemorySharedPreferences()
        val store = LocalStore(prefs) { AccountStore.MAIN }

        val searches = (1..15).map { "query-$it" }
        store.recentSearches = searches
        assertEquals((1..10).map { "query-$it" }, store.recentSearches)

        val rejected = (1..120).map { "ep-$it" }
        store.autoRejected = rejected
        assertEquals((21..120).map { "ep-$it" }, store.autoRejected)
    }

    @Test
    fun lastPlayedMigratesOnceFromLocalStateToPlaybackStateAcrossAllScopes() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        var activeAccount: String? = AccountStore.MAIN

        // Seed legacy entries in local_state only
        val legacyStore = LocalStore(localPrefs) { activeAccount }
        val mainPlayed = LastPlayed(sampleEpisode("main"), 11_000L, savedAt = 100L)
        val nonePlayed = LastPlayed(sampleEpisode("none"), 22_000L, savedAt = 200L)
        val slot2Played = LastPlayed(sampleEpisode("slot2"), 33_000L, savedAt = 300L)
        activeAccount = AccountStore.MAIN
        legacyStore.lastPlayed = mainPlayed
        legacyStore.putCache("subs", """[{"pid":"p1"}]""")
        activeAccount = null
        legacyStore.lastPlayed = nonePlayed
        activeAccount = "slot2"
        legacyStore.lastPlayed = slot2Played

        val store = LocalStore(localPrefs, playbackPrefs) { activeAccount }

        // MAIN migrates on first read
        activeAccount = AccountStore.MAIN
        assertEquals(mainPlayed, store.lastPlayed)
        assertTrue(playbackPrefs.contains("last_played"))
        assertFalse(localPrefs.contains("last_played"))
        localPrefs.resetWriteStats()
        assertEquals(mainPlayed, store.lastPlayed)
        assertEquals(0, localPrefs.writeCount)

        // @none migrates on first read
        activeAccount = null
        assertEquals(nonePlayed, store.lastPlayed)
        assertTrue(playbackPrefs.contains("last_played@none"))
        assertFalse(localPrefs.contains("last_played@none"))
        localPrefs.resetWriteStats()
        assertEquals(nonePlayed, store.lastPlayed)
        assertEquals(0, localPrefs.writeCount)

        // @slot2 migrates on first read
        activeAccount = "slot2"
        assertEquals(slot2Played, store.lastPlayed)
        assertTrue(playbackPrefs.contains("last_played@slot2"))
        assertFalse(localPrefs.contains("last_played@slot2"))
        localPrefs.resetWriteStats()
        assertEquals(slot2Played, store.lastPlayed)
        assertEquals(0, localPrefs.writeCount)

        // Cached subscriptions in local_state remain intact
        activeAccount = AccountStore.MAIN
        assertEquals("""[{"pid":"p1"}]""", store.getCache("subs")?.first)
    }

    @Test
    fun lastPlayedWritesOnlyToPlaybackStateWithoutTouchingLocalState() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        val store = LocalStore(localPrefs, playbackPrefs) { AccountStore.MAIN }

        store.putCache("subs", """[{"pid":"p1","title":"Podcast"}]""")
        localPrefs.resetWriteStats()
        playbackPrefs.resetWriteStats()

        val ep = sampleEpisode("e1")
        repeat(5) { i ->
            store.lastPlayed = LastPlayed(ep, positionMs = (i + 1) * 5_000L, savedAt = 1000L + i)
        }
        assertEquals(0, localPrefs.writeCount)
        assertTrue(localPrefs.putStringLog.isEmpty())
        assertEquals(5, playbackPrefs.writeCount)
        assertEquals(25_000L, store.lastPlayed?.positionMs)
        assertEquals("""[{"pid":"p1","title":"Podcast"}]""", store.getCache("subs")?.first)

        store.lastPlayed = null
        assertEquals(0, localPrefs.writeCount)
        assertNull(store.lastPlayed)
        assertFalse(playbackPrefs.contains("last_played"))
    }

    @Test
    fun writingNullLastPlayedClearsUnmigratedLegacyKeySoItCannotResurrect() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        LocalStore(localPrefs) { AccountStore.MAIN }.lastPlayed =
            LastPlayed(sampleEpisode("legacy"), 5_000L, savedAt = 10L)
        assertTrue(localPrefs.contains("last_played"))

        val store = LocalStore(localPrefs, playbackPrefs) { AccountStore.MAIN }
        store.lastPlayed = null

        assertFalse(localPrefs.contains("last_played"))
        assertFalse(playbackPrefs.contains("last_played"))
        assertNull(store.lastPlayed)
    }

    @Test
    fun dropAccountClearsBothLocalStateAndPlaybackStateWithoutAffectingOtherAccounts() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        var activeAccount: String? = AccountStore.MAIN
        val store = LocalStore(localPrefs, playbackPrefs) { activeAccount }

        activeAccount = AccountStore.MAIN
        store.lastPlayed = LastPlayed(sampleEpisode("main"), 1_000L, savedAt = 1L)
        store.queue = listOf(sampleEpisode("main-q"))
        store.putCache("subs", "main-subs")

        activeAccount = "slot2"
        store.lastPlayed = LastPlayed(sampleEpisode("slot2"), 2_000L, savedAt = 2L)
        store.queue = listOf(sampleEpisode("slot2-q"))
        store.putCache("subs", "slot2-subs")

        // Unmigrated legacy entry for slot3 in local_state
        localPrefs.edit().putString("last_played@slot3", """{"episode":{"eid":"s3"},"positionMs":3000}""").apply()

        store.dropAccount("slot2")
        assertFalse(playbackPrefs.contains("last_played@slot2"))
        assertFalse(localPrefs.contains("queue@slot2"))
        assertFalse(localPrefs.contains("cache_subs@slot2"))
        assertTrue(playbackPrefs.contains("last_played"))
        assertTrue(localPrefs.contains("queue"))
        assertTrue(localPrefs.contains("cache_subs"))

        store.dropAccount("slot3")
        assertFalse(localPrefs.contains("last_played@slot3"))

        store.dropAccount(AccountStore.MAIN)
        assertFalse(playbackPrefs.contains("last_played"))
        assertFalse(localPrefs.contains("queue"))
        assertFalse(localPrefs.contains("cache_subs"))
    }

    @Test
    fun lastPlayedMigrationFailureKeepsLegacyEntryAndRetriesLater() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        val mainPlayed = LastPlayed(sampleEpisode("main"), 15_000L, savedAt = 100L)
        LocalStore(localPrefs) { AccountStore.MAIN }.lastPlayed = mainPlayed

        playbackPrefs.failCommits = true
        val store = LocalStore(localPrefs, playbackPrefs) { AccountStore.MAIN }

        // First read decodes legacy entry, fails to commit to playback_state, and keeps legacy key intact
        assertEquals(mainPlayed, store.lastPlayed)
        assertFalse(playbackPrefs.contains("last_played"))
        assertTrue(localPrefs.contains("last_played"))

        // Simulated restart with fresh playback_state still recovers the legacy resume point
        val freshPlaybackPrefs = InMemorySharedPreferences()
        val restartedStore = LocalStore(localPrefs, freshPlaybackPrefs) { AccountStore.MAIN }
        assertEquals(mainPlayed, restartedStore.lastPlayed)
        assertTrue(freshPlaybackPrefs.contains("last_played"))
        assertFalse(localPrefs.contains("last_played"))

        // Also verify transient commit failure on the same store recovers once commits succeed
        val retryLocalPrefs = InMemorySharedPreferences()
        val retryPlaybackPrefs = InMemorySharedPreferences()
        LocalStore(retryLocalPrefs) { AccountStore.MAIN }.lastPlayed = mainPlayed
        retryPlaybackPrefs.failCommits = true
        val retryStore = LocalStore(retryLocalPrefs, retryPlaybackPrefs) { AccountStore.MAIN }

        assertEquals(mainPlayed, retryStore.lastPlayed)
        assertTrue(retryLocalPrefs.contains("last_played"))

        retryPlaybackPrefs.failCommits = false
        assertEquals(mainPlayed, retryStore.lastPlayed)
        assertTrue(retryPlaybackPrefs.contains("last_played"))
        assertFalse(retryLocalPrefs.contains("last_played"))
    }

    @Test
    fun lastPlayedWriteFailureWithUnmigratedLegacyKeepsLegacyEntry() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        val legacyPlayed = LastPlayed(sampleEpisode("legacy"), 10_000L, savedAt = 100L)
        LocalStore(localPrefs) { AccountStore.MAIN }.lastPlayed = legacyPlayed

        playbackPrefs.failCommits = true
        val store = LocalStore(localPrefs, playbackPrefs) { AccountStore.MAIN }
        store.lastPlayed = LastPlayed(sampleEpisode("new"), 20_000L, savedAt = 200L)

        // Commit to playback_state failed, so legacy key must remain intact rather than being deleted
        assertFalse(playbackPrefs.contains("last_played"))
        assertTrue(localPrefs.contains("last_played"))
    }

    @Test
    fun corruptLegacyLastPlayedIsNotDeletedOnReadAndClearedOnExplicitClearOrDrop() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        localPrefs.edit()
            .putString("last_played", "{corrupt-json-main")
            .putString("last_played@slot2", "{corrupt-json-slot2")
            .apply()

        var activeAccount: String? = AccountStore.MAIN
        val store = LocalStore(localPrefs, playbackPrefs) { activeAccount }

        // Reading corrupt legacy JSON returns null without deleting the legacy key
        assertNull(store.lastPlayed)
        assertFalse(playbackPrefs.contains("last_played"))
        assertTrue(localPrefs.contains("last_played"))

        // Subsequent reads hit the null memory cache without re-reading SharedPreferences
        localPrefs.resetReadStats()
        playbackPrefs.resetReadStats()
        assertNull(store.lastPlayed)
        assertEquals(0, localPrefs.readCount)
        assertEquals(0, playbackPrefs.readCount)

        // Explicit clear removes legacy key to prevent resurrection
        store.lastPlayed = null
        assertFalse(localPrefs.contains("last_played"))

        // dropAccount removes corrupt legacy key for that account
        store.dropAccount("slot2")
        assertFalse(localPrefs.contains("last_played@slot2"))
    }

    @Test
    fun lastPlayedMemoryCacheEliminatesRepeatedReadsAndIsolatesAccounts() {
        val localPrefs = InMemorySharedPreferences()
        val playbackPrefs = InMemorySharedPreferences()
        var activeAccount: String? = AccountStore.MAIN

        val mainPlayed = LastPlayed(sampleEpisode("main"), 11_000L, savedAt = 100L)
        val slot2Played = LastPlayed(sampleEpisode("slot2"), 22_000L, savedAt = 200L)

        // Seed playback_state directly via a separate writer instance
        val writer = LocalStore(localPrefs, playbackPrefs) { activeAccount }
        activeAccount = AccountStore.MAIN
        writer.lastPlayed = mainPlayed
        activeAccount = "slot2"
        writer.lastPlayed = slot2Played

        val store = LocalStore(localPrefs, playbackPrefs) { activeAccount }
        playbackPrefs.resetReadStats()
        localPrefs.resetReadStats()

        // First read for MAIN hydrates memory cache from playback_state
        activeAccount = AccountStore.MAIN
        assertEquals(mainPlayed, store.lastPlayed)
        assertEquals(1, playbackPrefs.readCount)
        assertEquals(0, localPrefs.readCount)

        // Repeated reads for MAIN hit memory cache (0 SharedPreferences reads)
        playbackPrefs.resetReadStats()
        repeat(5) {
            assertEquals(mainPlayed, store.lastPlayed)
        }
        assertEquals(0, playbackPrefs.readCount)
        assertEquals(0, localPrefs.readCount)

        // Switching to slot2 hydrates slot2 independently without affecting MAIN cache
        activeAccount = "slot2"
        assertEquals(slot2Played, store.lastPlayed)
        assertEquals(1, playbackPrefs.readCount)
        playbackPrefs.resetReadStats()
        assertEquals(slot2Played, store.lastPlayed)
        assertEquals(0, playbackPrefs.readCount)

        activeAccount = AccountStore.MAIN
        assertEquals(mainPlayed, store.lastPlayed)
        assertEquals(0, playbackPrefs.readCount)

        // Writing updates the memory cache immediately (0 reads on subsequent get)
        val updatedMain = mainPlayed.copy(positionMs = 99_000L, savedAt = 300L)
        store.lastPlayed = updatedMain
        playbackPrefs.resetReadStats()
        assertEquals(updatedMain, store.lastPlayed)
        assertEquals(0, playbackPrefs.readCount)

        // Explicit clear updates the memory cache to null (0 reads on subsequent get)
        store.lastPlayed = null
        playbackPrefs.resetReadStats()
        assertNull(store.lastPlayed)
        assertEquals(0, playbackPrefs.readCount)

        // dropAccount evicts slot2 from memory cache and disk without disturbing MAIN
        store.lastPlayed = updatedMain
        store.dropAccount("slot2")
        activeAccount = "slot2"
        assertNull(store.lastPlayed)
        activeAccount = AccountStore.MAIN
        playbackPrefs.resetReadStats()
        assertEquals(updatedMain, store.lastPlayed)
        assertEquals(0, playbackPrefs.readCount)
    }

    @Test
    fun audioEnhancementDefaultsAndGlobalPersistence() {
        val prefs = InMemorySharedPreferences()
        var activeAccount: String? = AccountStore.MAIN
        val store = LocalStore(prefs) { activeAccount }

        assertFalse(store.skipSilence)
        assertFalse(store.voiceBoost)

        store.skipSilence = true
        store.voiceBoost = true
        assertTrue(store.skipSilence)
        assertTrue(store.voiceBoost)

        // Device-wide settings remain shared across account switches and dropAccount
        activeAccount = "slot2"
        assertTrue(store.skipSilence)
        assertTrue(store.voiceBoost)

        store.dropAccount(AccountStore.MAIN)
        store.dropAccount("slot2")
        assertTrue(store.skipSilence)
        assertTrue(store.voiceBoost)

        store.skipSilence = false
        store.voiceBoost = false
        assertFalse(store.skipSilence)
        assertFalse(store.voiceBoost)
    }

    @Test
    fun authExpiryNoticeAndNotificationFlagPersistAcrossAccountsAndRestarts() {
        val prefs = InMemorySharedPreferences()
        var activeAccount: String? = AccountStore.MAIN
        val store = LocalStore(prefs) { activeAccount }

        assertNull(store.authExpiryNotice)
        assertFalse(store.notificationPermissionRequested)

        val notice = AuthExpiryNotice(accountNickname = "小明", expiredAtMs = 1_700_000_000_000L)
        store.authExpiryNotice = notice
        store.notificationPermissionRequested = true

        // Survives switching to null account (logged-out LoginScreen) and new LocalStore instance (activity/process restart)
        activeAccount = null
        val recreated = LocalStore(prefs) { activeAccount }
        assertEquals(notice, recreated.authExpiryNotice)
        assertTrue(recreated.notificationPermissionRequested)

        // Clearing notice removes preference entry
        recreated.authExpiryNotice = null
        assertNull(recreated.authExpiryNotice)
        assertFalse(prefs.contains("auth_expiry_notice"))

        // Corrupt JSON falls back to null
        prefs.edit().putString("auth_expiry_notice", "{broken-json").apply()
        assertNull(recreated.authExpiryNotice)
    }
}
