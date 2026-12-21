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

        @Synchronized
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        @Synchronized
        override fun getString(key: String, defValue: String?): String? =
            data[key] as? String ?: defValue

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
                apply()
                return true
            }

            override fun apply() {
                synchronized(this@InMemorySharedPreferences) {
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
