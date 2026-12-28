package com.ryan.xyzcar

import android.content.SharedPreferences
import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.data.isCompletedAt
import com.ryan.xyzcar.player.nextQueued
import com.ryan.xyzcar.ui.AppViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueOperationsTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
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
                if (clearRequested) data.clear()
                for ((k, v) in updates) {
                    if (v == null) data.remove(k) else data[k] = v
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

    private data class RepoFixture(
        val tokens: AccountStore,
        val local: LocalStore,
        val repo: Repository,
    )

    private fun newFixture(): RepoFixture {
        val tokens = AccountStore(InMemoryKv())
        val local = LocalStore(InMemorySharedPreferences(), account = { tokens.activeId })
        val repo = Repository(XyzApi(tokens), local, tokens)
        return RepoFixture(tokens, local, repo)
    }

    private fun newRepo(): Repository = newFixture().repo

    private fun ep(id: String, shownotes: String = "Notes $id", paid: Boolean = false) = Episode(
        eid = id,
        pid = "pid-$id",
        title = "Title $id",
        podcastTitle = "Podcast $id",
        description = "Desc $id",
        shownotes = shownotes,
        durationSec = 1800,
        pubDate = "2026-12-01T00:00:00.000Z",
        audioUrl = "https://example.com/$id.m4a",
        coverUrl = "https://example.com/$id.jpg",
        color = ThemeColor("#112233", "#aabbcc", "#223344"),
        paid = paid,
    )

    @Test
    fun playNext_insertsAtFrontAndDeduplicates() {
        val repo = newRepo()
        repo.enqueue(ep("e1"))
        repo.enqueue(ep("e2"))
        repo.enqueue(ep("e3"))

        // New episode inserted at index 0
        repo.playNext(ep("e4"))
        assertEquals(listOf("e4", "e1", "e2", "e3"), repo.queue.map { it.eid })
        assertEquals("", repo.queue.first().shownotes)
        assertEquals("Desc e4", repo.queue.first().description)

        // Existing episode moved to index 0 without duplication
        repo.playNext(ep("e2"))
        assertEquals(listOf("e2", "e4", "e1", "e3"), repo.queue.map { it.eid })

        // Already at index 0 stays at index 0 without duplication
        repo.playNext(ep("e2"))
        assertEquals(listOf("e2", "e4", "e1", "e3"), repo.queue.map { it.eid })
    }

    @Test
    fun moveToTop_keepsPlayingEpisodeFirst() {
        val repo = newRepo()
        listOf("e1", "e2", "e3").forEach { repo.enqueue(ep(it)) }

        repo.moveToTop("e3")
        assertEquals(listOf("e3", "e1", "e2"), repo.queue.map { it.eid })
        // e3 正在播：置顶与下一集播放都插到它后面
        repo.moveToTop("e2", currentEid = "e3")
        assertEquals(listOf("e3", "e2", "e1"), repo.queue.map { it.eid })
        repo.playNext(ep("e4"), currentEid = "e3")
        assertEquals(listOf("e3", "e4", "e2", "e1"), repo.queue.map { it.eid })
        repo.moveToTop("missing")
        assertEquals(listOf("e3", "e4", "e2", "e1"), repo.queue.map { it.eid })
        repo.clearQueue(currentEid = "e3")
        assertEquals(listOf("e3"), repo.queue.map { it.eid })
        repo.clearQueue()
        assertTrue(repo.queue.isEmpty())
    }

    @Test
    fun nextQueued_skipsPlayingPaidAndCompleted() {
        val list = listOf(ep("now"), ep("paid", paid = true), ep("done").copy(finished = true), ep("tail").copy(progressSec = 1_790), ep("half").copy(progressSec = 600), ep("new"))
        assertEquals("half", nextQueued(list, "now") { it.isCompletedAt() }?.eid)
        assertEquals("new", nextQueued(list, "half") { it.eid != "new" }?.eid)
        assertNull(nextQueued(list.take(4), "now") { it.isCompletedAt() })
    }

    @Test
    fun clearQueue_followedByRestoreQueue_restoresOrderAndDeduplicates() {
        val repo = newRepo()
        repo.enqueue(ep("e1"))
        repo.enqueue(ep("e2"))
        repo.enqueue(ep("e3"))

        val snapshot = repo.queue
        repo.clearQueue()
        assertTrue(repo.queue.isEmpty())

        repo.restoreQueue(snapshot)
        assertEquals(listOf("e1", "e2", "e3"), repo.queue.map { it.eid })

        // Restoring a list with duplicate eids preserves first-seen order and strips heavy fields
        repo.restoreQueue(listOf(ep("e3"), ep("e1"), ep("e3")))
        assertEquals(listOf("e3", "e1"), repo.queue.map { it.eid })
        assertEquals("", repo.queue.first().shownotes)
    }

    @Test
    fun playNext_blocksCurrentlyPlayingAndPaidEpisodes() {
        val repo = newRepo()
        repo.enqueue(ep("e1"))
        repo.enqueue(ep("e2"))

        // Currently playing episode is rejected without mutating queue
        assertFalse(repo.playNext(ep("e2"), currentEid = "e2"))
        assertFalse(repo.playNext(ep("e3"), currentEid = "e3"))
        assertEquals(listOf("e1", "e2"), repo.queue.map { it.eid })

        // Paid episode is rejected without mutating queue
        assertFalse(repo.playNext(ep("paid1", paid = true), currentEid = "e9"))
        assertEquals(listOf("e1", "e2"), repo.queue.map { it.eid })

        // Different free episode succeeds
        assertTrue(repo.playNext(ep("e3"), currentEid = "e9"))
        assertEquals(listOf("e3", "e1", "e2"), repo.queue.map { it.eid })
    }

    private fun addAccount(tokens: AccountStore, access: String, refresh: String): String {
        tokens.activate(null)
        tokens.save(access, refresh)
        return tokens.activeId!!
    }

    @Test
    fun queueFlow_reflectsDirectLocalDequeueAndAccountSwitch() = runBlocking {
        val fixture = newFixture()
        val idA = addAccount(fixture.tokens, "accA", "refA")
        val idB = addAccount(fixture.tokens, "accB", "refB")
        fixture.repo.switchAccount(idA)

        assertEquals(emptyList<String>(), fixture.repo.queueFlow.value.map { it.eid })
        fixture.repo.enqueue(ep("a1"))
        fixture.repo.enqueue(ep("a2"))
        assertEquals(listOf("a1", "a2"), fixture.repo.queueFlow.value.map { it.eid })

        // Simulate PlaybackService auto-next direct write to local.queue
        fixture.local.queue = fixture.local.queue.filterNot { it.eid == "a1" }
        assertEquals(listOf("a2"), fixture.repo.queueFlow.value.map { it.eid })

        // Account switch updates queueFlow to target account's queue
        fixture.repo.switchAccount(idB)
        assertEquals(emptyList<String>(), fixture.repo.queueFlow.value.map { it.eid })
        fixture.repo.enqueue(ep("b1"))
        assertEquals(listOf("b1"), fixture.repo.queueFlow.value.map { it.eid })

        fixture.repo.switchAccount(idA)
        assertEquals(listOf("a2"), fixture.repo.queueFlow.value.map { it.eid })
    }

    @Test
    fun undoClear_accountSwitchBlocksCrossAccountRestore() = runBlocking {
        val fixture = newFixture()
        val idA = addAccount(fixture.tokens, "accA", "refA")
        val idB = addAccount(fixture.tokens, "accB", "refB")

        fixture.repo.switchAccount(idB)
        fixture.repo.enqueue(ep("b1"))
        fixture.repo.enqueue(ep("b2"))

        fixture.repo.switchAccount(idA)
        fixture.repo.enqueue(ep("a1"))
        fixture.repo.enqueue(ep("a2"))

        var switching = false
        val undo = AppViewModel.QueueUndoController(
            currentAccountId = { fixture.repo.accountId },
            isDemo = { fixture.repo.demo },
            isSwitching = { switching },
            readQueue = { fixture.repo.queue },
            clearQueue = { fixture.repo.clearQueue() },
            restoreQueue = { fixture.repo.restoreQueue(it) },
        )

        // Account A clears queue -> snapshot bound to A
        assertTrue(undo.clearWithUndo())
        assertTrue(fixture.repo.queue.isEmpty())
        assertEquals(idA, undo.pending?.accountId)

        // Switch to Account B (even before dismiss() runs) -> undo must be rejected and B's queue untouched
        fixture.repo.switchAccount(idB)
        assertFalse(undo.undo())
        assertNull(undo.pending)
        assertEquals(listOf("b1", "b2"), fixture.repo.queue.map { it.eid })

        // Verify in-flight switch state also blocks clear and undo
        switching = true
        assertFalse(undo.clearWithUndo())
        assertEquals(listOf("b1", "b2"), fixture.repo.queue.map { it.eid })

        switching = false
        assertTrue(undo.clearWithUndo())
        assertTrue(fixture.repo.queue.isEmpty())
        switching = true
        assertFalse(undo.undo())
        assertTrue(fixture.repo.queue.isEmpty())

        // Normal same-account clear -> undo succeeds
        switching = false
        fixture.repo.enqueue(ep("b3"))
        assertTrue(undo.clearWithUndo())
        assertTrue(fixture.repo.queue.isEmpty())
        assertTrue(undo.undo())
        assertEquals(listOf("b3"), fixture.repo.queue.map { it.eid })
    }
}
