package com.ryan.xyzcar.data

import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.XyzApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** 上次同步成功时的云端清单；[hidden] 是查不到详情、车机不显示但要在云端保留的单集 */
@Serializable
data class QueueBase(val sha: String, val eids: List<String>, val hidden: List<String> = emptyList()) {
    val visible: List<String> get() = if (hidden.isEmpty()) eids else hidden.toHashSet().let { h -> eids.filter { it !in h } }
}

/** 同步用到的按账号读写，与当前活跃账号无关，切号途中不会写错账号 */
interface QueueStore {
    fun queueOf(accountId: String): List<Episode>
    /** 没同步过，或本地清单读不出来时返回 null，按首次同步处理，不会误判成用户清空 */
    fun queueBase(accountId: String): QueueBase?
    /** 原子地更新基准与本地清单 */
    fun commitQueue(accountId: String, base: QueueBase, change: (List<Episode>) -> List<Episode>)
}

interface QueueRemote {
    suspend fun pull(accountId: String): CloudQueue
    suspend fun patch(accountId: String, base: String, ops: List<QueueOp>): QueuePatchResult
    suspend fun episodes(accountId: String, eids: List<String>): List<Episode>
}

class ApiQueueRemote(private val api: XyzApi, private val deviceName: String) : QueueRemote {
    override suspend fun pull(accountId: String) = api.pullQueue(expectedAccount = accountId)
    override suspend fun patch(accountId: String, base: String, ops: List<QueueOp>) =
        api.patchQueue(base, ops, deviceName, expectedAccount = accountId)
    override suspend fun episodes(accountId: String, eids: List<String>) = coroutineScope {
        eids.chunked(EPISODES_PER_CALL).map { async { api.episodesByIds(it, expectedAccount = accountId) } }.awaitAll().flatten()
    }

    private companion object {
        /** 实测 100 可以、165 报错，留一半余量 */
        const val EPISODES_PER_CALL = 50
    }
}

enum class QueueSyncState { Idle, Running, Failed }

class QueueSync(
    private val store: QueueStore,
    private val remote: QueueRemote,
    private val scope: CoroutineScope,
    private val activeAccount: () -> String?,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val retryDelaysMs: List<Long> = listOf(15_000L, 60_000L, 180_000L),
) {
    private val _state = MutableStateFlow(QueueSyncState.Idle)
    val state: StateFlow<QueueSyncState> = _state
    private val mutex = Mutex()
    private var debounce: Job? = null
    private var retry: Job? = null
    private var failures = 0
    @Volatile private var lastAttempt: Pair<String, Long>? = null
    /** 本次进程内已确认查不到详情的单集，不再反复查 */
    private val unavailable = HashSet<String>()

    private fun dirty(id: String): Boolean {
        val base = store.queueBase(id) ?: return true
        return store.queueOf(id).map { it.eid } != base.visible
    }

    /** 本地增删后调用：攒一小会儿一起提交；清空时等撤销提示消失再提交 */
    fun onLocalChanged() {
        val id = activeAccount() ?: return
        if (!dirty(id)) return
        val wait = if (store.queueOf(id).size <= 1) CLEAR_DELAY_MS else EDIT_DELAY_MS
        synchronized(this) {
            debounce?.cancel()
            debounce = scope.launch {
                delay(wait)
                // 另起任务，后续改动取消的只是等待，不会打断已经发出的写入
                scope.launch { run(id) }
            }
        }
    }

    /** 回前台、联网、打开播放列表时调用 */
    fun refresh(minIntervalMs: Long = PASSIVE_INTERVAL_MS) {
        val id = activeAccount() ?: return
        lastAttempt?.let { (who, at) -> if (who == id && clockMs() - at < minIntervalMs) return }
        // 有改动正在等待提交（尤其是可撤销的清空），由那次提交顺带拉取
        if (synchronized(this) { debounce?.isActive == true }) return
        lastAttempt = id to clockMs()
        scope.launch { run(id) }
    }

    private suspend fun run(id: String) {
        if (activeAccount() != id) return
        _state.value = QueueSyncState.Running
        var result = QueueSyncState.Idle
        var canRetry = true
        try {
            val done = sync(id)
            if (!done) result = QueueSyncState.Failed
            DebugLog.kv("queue", if (done) "sync_ok" else "sync_conflict", "n" to store.queueOf(id).size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 本地改动仍在，下次触发时重试
            DebugLog.kv("queue", "sync_err", "error" to e.javaClass.simpleName)
            result = QueueSyncState.Failed
            // 登录过期由统一的重新登录流程处理，重试没有意义
            canRetry = e !is AuthExpiredException
        } finally {
            _state.value = result
        }
        scheduleRetry(id, canRetry && result == QueueSyncState.Failed)
    }

    /** 失败后自己重试几次，不打扰用户；仍不成功就等下次回前台、联网或改动 */
    private fun scheduleRetry(id: String, failed: Boolean) = synchronized(this) {
        retry?.cancel()
        retry = null
        if (!failed) {
            failures = 0
            return@synchronized
        }
        val wait = retryDelaysMs.getOrNull(failures++) ?: run { failures = 0; return@synchronized }
        retry = scope.launch {
            delay(wait)
            // 另起任务，重试任务自身被取消时不会打断已经发出的写入
            scope.launch { run(id) }
        }
    }

    /** 返回 false 表示多次遇到其他设备同时修改，留待下次 */
    internal suspend fun sync(id: String): Boolean = mutex.withLock {
        repeat(MAX_ROUNDS) {
            val cloud = remote.pull(id)
            val snapshot = store.queueOf(id)
            val localIds = snapshot.map { it.eid }
            val base = store.queueBase(id)
            val desired = if (base == null) (cloud.eids + localIds).distinct() else QueueDiff.merge(base.visible, localIds, cloud.eids)

            val known = snapshot.associateBy { it.eid }
            val missing = desired.filter { it !in known && it !in unavailable }
            val fetched = if (missing.isEmpty()) emptyMap() else remote.episodes(id, missing).associateBy { it.eid }
            missing.filterTo(unavailable) { it !in fetched }
            val hidden = desired.filter { it !in known && it !in fetched }

            val ops = QueueDiff.diff(cloud.eids, desired)
            val sha = if (ops.isEmpty()) cloud.sha else when (val r = remote.patch(id, cloud.sha, ops)) {
                is QueuePatchResult.Accepted -> r.sha
                QueuePatchResult.Merged, is QueuePatchResult.Rejected -> return@repeat
            }

            val next = QueueBase(sha, desired, hidden)
            store.commitQueue(id, next) { current ->
                // 请求期间用户又改了清单：把这部分改动保留下来，下一轮再提交
                val ids = QueueDiff.merge(localIds, current.map { it.eid }, next.visible)
                val all = known + fetched + current.associateBy { it.eid }
                ids.mapNotNull { all[it] }
            }
            if (!dirty(id)) return@withLock true
        }
        false
    }

    companion object {
        const val PASSIVE_INTERVAL_MS = 30_000L
        const val OPEN_INTERVAL_MS = 5_000L
        internal const val EDIT_DELAY_MS = 1_500L
        /** 比 6 秒撤销提示长 */
        internal const val CLEAR_DELAY_MS = 8_000L
        private const val MAX_ROUNDS = 4
    }
}
