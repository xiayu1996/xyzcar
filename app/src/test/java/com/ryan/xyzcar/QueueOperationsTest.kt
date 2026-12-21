package com.ryan.xyzcar

import android.content.SharedPreferences
import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.api.XyzApi
import org.junit.Assert.assertEquals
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

    private fun newRepo(): Repository {
        val tokens = AccountStore(InMemoryKv())
        val local = LocalStore(InMemorySharedPreferences(), account = { tokens.activeId })
        return Repository(XyzApi(tokens), local, tokens)
    }

    private fun ep(id: String, shownotes: String = "Notes $id") = Episode(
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
    fun moveInQueue_movesUpAndDownAndClampsAtBoundaries() {
        val repo = newRepo()
        repo.enqueue(ep("e1"))
        repo.enqueue(ep("e2"))
        repo.enqueue(ep("e3"))

        // Boundary clamp: moving index 0 up is a no-op
        repo.moveInQueue("e1", -1)
        assertEquals(listOf("e1", "e2", "e3"), repo.queue.map { it.eid })

        // Boundary clamp: moving lastIndex down is a no-op
        repo.moveInQueue("e3", 1)
        assertEquals(listOf("e1", "e2", "e3"), repo.queue.map { it.eid })

        // Step move up from index 2 -> 1
        repo.moveInQueue("e3", -1)
        assertEquals(listOf("e1", "e3", "e2"), repo.queue.map { it.eid })

        // Step move down from index 0 -> 1
        repo.moveInQueue("e1", 1)
        assertEquals(listOf("e3", "e1", "e2"), repo.queue.map { it.eid })

        // Unknown episode is a no-op
        repo.moveInQueue("missing", 1)
        assertEquals(listOf("e3", "e1", "e2"), repo.queue.map { it.eid })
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
}
