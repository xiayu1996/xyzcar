package com.ryan.xyzcar

import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.ui.PagedHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** 断网重试语义与并发分页序列化（refresh / loadMore / refreshSilent 交错时绝不污染列表） */
class PagedHolderTest {
    @Test
    fun failedLoadMoreWaitsForManualRetry() {
        var calls = 0
        var failNext = false
        val h = PagedHolder<String>(CoroutineScope(Dispatchers.Unconfined), {}, { it }) { _ ->
            calls++
            if (failNext) throw IOException("断网")
            Page(listOf("item$calls"), JsonPrimitive("k$calls"))
        }
        h.refresh()
        assertEquals(1, calls)

        failNext = true
        h.loadMore()
        assertEquals(2, calls)
        assertNotNull(h.error)

        // 模拟滚动到底、筛选不够一屏等自动触发
        repeat(5) { h.loadMore() }
        assertEquals(2, calls)

        failNext = false
        h.retry()
        assertEquals(3, calls)
        assertEquals(null, h.error)
        assertEquals(listOf("item1", "item3"), h.items.toList())
    }

    @Test
    fun refreshCancelsOlderRefreshAndDropsStaleResponse() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val firstStarted = CompletableDeferred<Unit>()
            val firstGate = CompletableDeferred<Page<String>>()
            val firstCancelled = CompletableDeferred<Unit>()
            val calls = AtomicInteger(0)

            val h = PagedHolder<String>(scope, {}, { it }) { _ ->
                when (calls.incrementAndGet()) {
                    1 -> {
                        firstStarted.complete(Unit)
                        try {
                            firstGate.await()
                        } catch (e: CancellationException) {
                            firstCancelled.complete(Unit)
                            // 模拟不配合取消的慢请求仍在取消后返回旧数据，由 epoch 兜底丢弃
                            Page(listOf("stale1"), JsonPrimitive("staleKey"))
                        }
                    }
                    else -> Page(listOf("fresh1", "fresh2"), JsonPrimitive("freshKey"))
                }
            }

            h.refresh()
            withTimeout(5_000) { firstStarted.await() }
            assertTrue(h.loading)

            // 第二次 refresh 取消旧任务并立即返回最新结果
            h.refresh()
            withTimeout(5_000) { firstCancelled.await() }

            assertFalse(h.loading)
            assertEquals(listOf("fresh1", "fresh2"), h.items.toList())
            assertNull(h.error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun refreshCancelsInFlightLoadMoreAndDropsStalePage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val loadMoreStarted = CompletableDeferred<Unit>()
            val loadMoreCancelled = CompletableDeferred<Unit>()
            val calls = AtomicInteger(0)

            val h = PagedHolder<String>(scope, {}, { it }) { key ->
                when (calls.incrementAndGet()) {
                    1 -> Page(listOf("old1"), JsonPrimitive("page2"))
                    2 -> {
                        assertEquals(JsonPrimitive("page2"), key)
                        loadMoreStarted.complete(Unit)
                        try {
                            CompletableDeferred<Page<String>>().await()
                        } catch (e: CancellationException) {
                            loadMoreCancelled.complete(Unit)
                            throw e
                        }
                    }
                    else -> {
                        assertNull(key)
                        Page(listOf("new1", "new2"), null)
                    }
                }
            }

            h.refresh()
            assertEquals(listOf("old1"), h.items.toList())

            h.loadMore()
            withTimeout(5_000) { loadMoreStarted.await() }
            assertTrue(h.loading)

            h.refresh()
            withTimeout(5_000) { loadMoreCancelled.await() }

            assertFalse(h.loading)
            assertTrue(h.end)
            assertEquals(listOf("new1", "new2"), h.items.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun refreshAndLoadMoreCancelStaleRefreshSilentAndNeverOverwriteNewerState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val silentStarted = CompletableDeferred<Unit>()
            val silentCancelled = CompletableDeferred<Unit>()
            val calls = AtomicInteger(0)

            val h = PagedHolder<String>(scope, {}, { it }) { key ->
                when (calls.incrementAndGet()) {
                    1 -> Page(listOf("p1a"), JsonPrimitive("k2"))
                    2 -> {
                        // refreshSilent 挂起，随后被 loadMore 取消
                        assertNull(key)
                        silentStarted.complete(Unit)
                        try {
                            CompletableDeferred<Page<String>>().await()
                        } catch (e: CancellationException) {
                            silentCancelled.complete(Unit)
                            // 即便忽略取消返回旧第一页，也绝不能覆盖 loadMore 的新结果
                            Page(listOf("staleSilent"), JsonPrimitive("staleKey"))
                        }
                    }
                    else -> {
                        assertEquals(JsonPrimitive("k2"), key)
                        Page(listOf("p2a"), null)
                    }
                }
            }

            h.refresh()
            assertEquals(listOf("p1a"), h.items.toList())

            h.refreshSilent()
            withTimeout(5_000) { silentStarted.await() }
            assertFalse(h.loading)

            h.loadMore()
            withTimeout(5_000) { silentCancelled.await() }

            assertFalse(h.loading)
            assertTrue(h.end)
            assertEquals(listOf("p1a", "p2a"), h.items.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun refreshSilentWithoutCancelSkipsWhileLoadMoreIsActive() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val loadMoreStarted = CompletableDeferred<Unit>()
            val loadMoreGate = CompletableDeferred<Page<String>>()
            val calls = AtomicInteger(0)

            val h = PagedHolder<String>(scope, {}, { it }) { _ ->
                when (calls.incrementAndGet()) {
                    1 -> Page(listOf("p1"), JsonPrimitive("k2"))
                    else -> {
                        loadMoreStarted.complete(Unit)
                        loadMoreGate.await()
                    }
                }
            }

            h.refresh()
            h.loadMore()
            withTimeout(5_000) { loadMoreStarted.await() }

            // loadMore 进行中时，默认 refreshSilent 不抢占、不发新请求
            h.refreshSilent(cancelInFlight = false)
            assertEquals(2, calls.get())

            loadMoreGate.complete(Page(listOf("p2"), null))
            assertFalse(h.loading)
            assertEquals(listOf("p1", "p2"), h.items.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryAfterFailedRefreshWhenEndReachedResendsFirstPageRefresh() {
        val seenKeys = mutableListOf<kotlinx.serialization.json.JsonElement?>()
        var failNext = false
        val h = PagedHolder<String>(CoroutineScope(Dispatchers.Unconfined), {}, { it }) { key ->
            seenKeys += key
            if (failNext) throw IOException("刷新断网")
            when (seenKeys.size) {
                1 -> Page(listOf("old1"), null)
                else -> Page(listOf("fresh1", "fresh2"), JsonPrimitive("k2"))
            }
        }
        h.refresh()
        assertTrue(h.end)
        assertEquals(listOf("old1"), h.items.toList())

        failNext = true
        h.refresh()
        assertNotNull(h.error)
        assertTrue(h.end)
        assertEquals(listOf("old1"), h.items.toList())

        failNext = false
        h.retry()
        assertEquals(listOf(null, null, null), seenKeys)
        assertNull(h.error)
        assertFalse(h.end)
        assertEquals(listOf("fresh1", "fresh2"), h.items.toList())
    }

    @Test
    fun retryAfterFailedRefreshWithCursorResendsFirstPageInsteadOfLoadMore() {
        val seenKeys = mutableListOf<kotlinx.serialization.json.JsonElement?>()
        var failNext = false
        val h = PagedHolder<String>(CoroutineScope(Dispatchers.Unconfined), {}, { it }) { key ->
            seenKeys += key
            if (failNext) throw IOException("刷新断网")
            when (seenKeys.size) {
                1 -> Page(listOf("old1"), JsonPrimitive("oldCursor"))
                else -> Page(listOf("fresh1"), JsonPrimitive("newCursor"))
            }
        }
        h.refresh()
        assertFalse(h.end)
        assertEquals(listOf("old1"), h.items.toList())

        failNext = true
        h.refresh()
        assertNotNull(h.error)
        assertEquals(listOf("old1"), h.items.toList())

        failNext = false
        h.retry()
        // 必须重发首页刷新（key == null），不能拿 oldCursor 去翻页
        assertEquals(listOf(null, null, null), seenKeys)
        assertNull(h.error)
        assertEquals(listOf("fresh1"), h.items.toList())
    }

    @Test
    fun retryAfterFailedLoadMoreContinuesWithExistingCursor() {
        val seenKeys = mutableListOf<kotlinx.serialization.json.JsonElement?>()
        var failNext = false
        val h = PagedHolder<String>(CoroutineScope(Dispatchers.Unconfined), {}, { it }) { key ->
            seenKeys += key
            if (failNext) throw IOException("翻页断网")
            when (key) {
                null -> Page(listOf("p1"), JsonPrimitive("k2"))
                JsonPrimitive("k2") -> Page(listOf("p2"), null)
                else -> error("unexpected key: $key")
            }
        }
        h.refresh()
        assertEquals(listOf("p1"), h.items.toList())

        failNext = true
        h.loadMore()
        assertNotNull(h.error)
        assertEquals(listOf(null, JsonPrimitive("k2")), seenKeys)

        failNext = false
        h.retry()
        assertEquals(listOf(null, JsonPrimitive("k2"), JsonPrimitive("k2")), seenKeys)
        assertNull(h.error)
        assertTrue(h.end)
        assertEquals(listOf("p1", "p2"), h.items.toList())
    }

    @Test
    fun cancelAbortsInFlightLoadAndDropsLateFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val h = PagedHolder<String>(scope, {}, { it }) { _ ->
                started.complete(Unit)
                try {
                    CompletableDeferred<Page<String>>().await()
                } catch (e: CancellationException) {
                    cancelled.complete(Unit)
                    throw IOException("late error after cancel")
                }
            }

            h.refresh()
            withTimeout(5_000) { started.await() }
            assertTrue(h.loading)

            h.cancel()
            withTimeout(5_000) { cancelled.await() }

            assertFalse(h.loading)
            assertNull(h.error)
            assertTrue(h.items.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
