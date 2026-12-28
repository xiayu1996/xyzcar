package com.ryan.xyzcar

import com.ryan.xyzcar.data.CloudQueue
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.QueueBase
import com.ryan.xyzcar.data.QueueDiff
import com.ryan.xyzcar.data.QueueOp
import com.ryan.xyzcar.data.QueuePatchResult
import com.ryan.xyzcar.data.QueueRemote
import com.ryan.xyzcar.data.QueueStore
import com.ryan.xyzcar.data.QueueSync
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ryan.xyzcar.data.QueueSyncState
import kotlin.random.Random

class QueueSyncTest {
    private val me = "u1"
    private fun ep(id: String) = Episode(eid = id, pid = "p", title = id)

    private class Store(ids: List<Episode>) : QueueStore {
        var queue = ids
        var base: QueueBase? = null
        val ids get() = queue.map { it.eid }
        override fun queueOf(accountId: String) = queue
        override fun queueBase(accountId: String) = base
        override fun commitQueue(accountId: String, base: QueueBase, change: (List<Episode>) -> List<Episode>) {
            queue = change(queue); this.base = base
        }
    }

    /** 模拟服务端：版本不符就拒绝 */
    private inner class Server(var ids: List<String>) : QueueRemote {
        var sha = 0
        var patches = 0
        var gone = emptySet<String>()
        var beforePatch: () -> Unit = {}
        var beforeEpisodes: () -> Unit = {}
        fun phone(next: List<String>) { ids = next; sha++ }
        override suspend fun pull(accountId: String) = CloudQueue("$sha", ids)
        override suspend fun patch(accountId: String, base: String, ops: List<QueueOp>): QueuePatchResult {
            beforePatch()
            if (base != "$sha") return QueuePatchResult.Rejected(CloudQueue("$sha", ids))
            patches++
            ids = QueueDiff.apply(ids, ops); sha++
            return QueuePatchResult.Accepted("$sha")
        }
        override suspend fun episodes(accountId: String, eids: List<String>): List<Episode> {
            beforeEpisodes()
            return eids.filter { it !in gone }.map(::ep)
        }
    }

    private fun sync(store: Store, server: Server) = runBlocking {
        QueueSync(store, server, CoroutineScope(Dispatchers.Unconfined), { me }).sync(me)
    }

    private fun q(s: String) = s.map { it.toString() }

    @Test fun firstSyncAppendsLocalToCloudEndWithoutDuplicates() {
        val store = Store(q("xby").map(::ep)); val server = Server(q("abc"))
        assertTrue(sync(store, server))
        assertEquals(q("abcxy"), server.ids)
        assertEquals(q("abcxy"), store.ids)
        assertEquals("${server.sha}", store.base!!.sha)
    }

    @Test fun firstSyncWithEmptyLocalNeverWrites() {
        val store = Store(emptyList()); val server = Server(q("abc"))
        assertTrue(sync(store, server))
        assertEquals(0, server.patches)
        assertEquals(q("abc"), store.ids)
    }

    @Test fun bothSidesEditedKeepsBothChanges() {
        val store = Store(emptyList()); val server = Server(q("abcd"))
        sync(store, server)
        server.phone(q("eacd")) // 手机：加 e，删 b
        store.queue = q("cabdz").map(::ep) // 车机：置顶 c，末尾加 z
        assertTrue(sync(store, server))
        assertEquals(server.ids, store.ids)
        assertEquals(q("ceadz"), server.ids)
    }

    @Test fun phoneEditDuringWriteIsRetriedNotOverwritten() {
        val store = Store(emptyList()); val server = Server(q("ab"))
        sync(store, server)
        store.queue = q("b").map(::ep)
        server.beforePatch = { server.beforePatch = {}; server.phone(q("abn")) }
        assertTrue(sync(store, server))
        assertEquals(q("bn"), server.ids)
        assertEquals(q("bn"), store.ids)
    }

    @Test fun localEditDuringRequestSurvivesAndIsUploaded() {
        val store = Store(emptyList()); val server = Server(q("ab"))
        sync(store, server)
        server.phone(q("abc"))
        server.beforeEpisodes = { server.beforeEpisodes = {}; store.queue = q("abz").map(::ep) }
        assertTrue(sync(store, server))
        assertEquals(q("abcz"), server.ids)
        assertEquals(q("abcz"), store.ids)
    }

    @Test fun unavailableEpisodesAreHiddenButStayInCloud() {
        val store = Store(emptyList()); val server = Server(q("abc")).apply { gone = setOf("b") }
        assertTrue(sync(store, server))
        assertEquals(q("ac"), store.ids)
        store.queue = q("a").map(::ep)
        assertTrue(sync(store, server))
        assertEquals(q("ab"), server.ids)
    }

    @Test fun networkFailureChangesNothing() {
        val store = Store(q("x").map(::ep)); val server = Server(q("ab"))
        server.beforeEpisodes = { throw IOException() }
        assertTrue(runCatching { sync(store, server) }.isFailure)
        assertEquals(q("x"), store.ids)
        assertNull(store.base)
        assertEquals(0, server.patches)
    }

    @Test fun failedSyncRetriesByItselfAndThenStops() = runBlocking {
        val store = Store(emptyList()); val server = Server(q("ab"))
        var offline = true; var calls = 0
        val flaky = object : QueueRemote by server {
            override suspend fun pull(accountId: String): CloudQueue { calls++; if (offline) throw IOException("offline"); return server.pull(accountId) }
        }
        val job = kotlinx.coroutines.Job()
        val sync = QueueSync(store, flaky, CoroutineScope(coroutineContext + job), { me }, clockMs = { 0L }, retryDelaysMs = listOf(20L, 20L))
        suspend fun settle() = kotlinx.coroutines.withTimeout(5_000) { while (job.children.any()) kotlinx.coroutines.delay(5) }
        sync.refresh(0L)
        settle()
        assertEquals("首次加两次重试", 3, calls)
        assertEquals(QueueSyncState.Failed, sync.state.value)
        sync.refresh(0L)
        kotlinx.coroutines.delay(5)
        offline = false
        settle()
        assertEquals("恢复后不再重试", 5, calls)
        assertEquals(q("ab"), store.ids)
        assertEquals(QueueSyncState.Idle, sync.state.value)
        job.cancel()
    }

    @Test fun givesUpAfterRepeatedConflicts() {
        val store = Store(q("x").map(::ep)); val server = Server(q("ab"))
        server.beforePatch = { server.sha++ }
        assertFalse(sync(store, server))
        assertEquals(q("ab"), server.ids)
        assertEquals(q("x"), store.ids)
    }

    @Test fun mergeProperties() {
        val rnd = Random(7)
        repeat(5000) {
            val pool = (0 until 10).map { "e$it" }
            fun pick() = pool.shuffled(rnd).take(rnd.nextInt(0, 11))
            val base = pick(); val local = pick(); val remote = pick()
            assertEquals(local, QueueDiff.merge(base, local, base))
            assertEquals(remote, QueueDiff.merge(base, base, remote))
            val m = QueueDiff.merge(base, local, remote)
            assertEquals(m.size, m.toSet().size)
            val expected = (remote - (base - local.toSet()).toSet()).toSet() + (local - base.toSet())
            assertEquals(expected, m.toSet())
        }
    }
}
