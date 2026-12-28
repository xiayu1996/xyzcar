package com.ryan.xyzcar.data

import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.ResponseFormatException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.data.api.isRetryableSyncError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class Repository(
    val api: XyzApi,
    private val local: RepoLocalStore,
    private val tokens: AccountStore,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private data class CacheKey(
        val accountId: String?,
        val accountEpoch: Long,
        val key: String,
    )

    private data class InFlightKey(
        val accountId: String?,
        val accountEpoch: Long,
        val cacheKey: String,
        val channel: String = "",
    )

    /** accessOrder = true：按访问顺序淘汰；过期项在写入时清掉 */
    private val memCache = object : LinkedHashMap<CacheKey, Pair<Long, Any>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Pair<Long, Any>>?) = size > MAX_CACHED
    }
    /** 账号切换代次（由 memCache 锁保护）：与 activeId 一起绑定缓存与在途请求，杜绝切号窗口跨账号命中或回写 */
    private var cacheAccountEpoch = 0L
    /** 缓存失效代际：在途请求返回时若所属键在请求期间被失效过，则跳过回写内存与磁盘缓存，防旧响应回灌 */
    private var cacheGen = 0L
    private var clearGen = 0L
    private val invalidatedPrefixGen = HashMap<String, Long>()
    private val invalidatedKeyGen = HashMap<String, Long>()
    /** 非强制读缓存的按 (account, epoch, key, channel) 单飞合并表（由 memCache 锁统一保护），单调用方取消不影响其他等待者 */
    private val inFlight: MutableMap<InFlightKey, Deferred<Any>> = HashMap()
    private val cacheFetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ryan.xyzcar.CrashLog.guard("cache"))
    private class AccountSyncSlot(
        val uploadLock: Mutex = Mutex(),
        val historyLock: Mutex = Mutex(),
        val job: CompletableJob = SupervisorJob(),
    )

    private val stateLock = Mutex()
    private val accountSlots = ConcurrentHashMap<String, AccountSyncSlot>()
    /** 记录每个账号最后一次上报到收听历史的 eid：切集再切回时会再次顶置，同一集暂停/恢复不重复刷接口 */
    private val lastHistoryEid = ConcurrentHashMap<String, String>()
    private val recentHistoryLock = Any()
    private var recentHistoryEpoch: Long = 1L
    private var recentHistoryAccount: String? = null
    private var recentHistoryItems: List<Episode>? = null
    private val recentHistoryListeners = CopyOnWriteArrayList<() -> Unit>()

    private fun currentAccountSnapshot(): Pair<String?, Long> = synchronized(recentHistoryLock) {
        tokens.activeId to recentHistoryEpoch
    }

    private fun currentAccountEpoch(): Long = synchronized(recentHistoryLock) {
        recentHistoryEpoch
    }

    private fun bumpRecentHistoryEpochLocked() {
        synchronized(recentHistoryLock) {
            recentHistoryEpoch++
            recentHistoryAccount = null
            recentHistoryItems = null
        }
    }

    fun addRecentHistoryListener(listener: () -> Unit) {
        recentHistoryListeners.addIfAbsent(listener)
    }

    fun removeRecentHistoryListener(listener: () -> Unit) {
        recentHistoryListeners.remove(listener)
    }

    /** 纯本地只读收听历史快照（不触发任何网络请求），供车机媒体库离线零等待返回 */
    fun cachedRecentHistory(): List<Episode> {
        if (demo) return DemoData.episodes.filter { it.progressSec > 0 } + DemoData.episodes.take(3)
        if (!tokens.isLoggedIn) return emptyList()
        return synchronized(recentHistoryLock) {
            val account = tokens.activeId ?: return@synchronized emptyList()
            cachedRecentHistoryLocked(account)
        }
    }

    private fun cachedRecentHistoryLocked(account: String): List<Episode> {
        if (recentHistoryAccount == account && recentHistoryItems != null) {
            return recentHistoryItems!!
        }
        val disk = local.getCacheForAccount(account, HISTORY_SNAPSHOT_CACHE_KEY)?.first?.let { raw ->
            runCatching { json.decodeFromString(ListSerializer(Episode.serializer()), raw) }.getOrNull()
        }.orEmpty()
        recentHistoryAccount = account
        recentHistoryItems = disk
        return disk
    }

    private fun sameHistorySummary(a: List<Episode>?, b: List<Episode>): Boolean {
        if (a == null || a.size != b.size) return false
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (x.eid != y.eid || x.title != y.title || x.podcastTitle != y.podcastTitle || x.coverUrl != y.coverUrl || x.paid != y.paid) {
                return false
            }
        }
        return true
    }

    private fun updateRecentHistorySnapshot(account: String?, expectedEpoch: Long, items: List<Episode>) {
        if (demo || account == null) return
        val lite = items.distinctBy { it.eid }.take(RECENT_HISTORY_SNAPSHOT_CAP).map { it.lite() }
        val changed = synchronized(recentHistoryLock) {
            if (recentHistoryEpoch != expectedEpoch || tokens.activeId != account) return@synchronized false
            val prev = if (recentHistoryAccount == account) recentHistoryItems else null
            recentHistoryAccount = account
            recentHistoryItems = lite
            local.putCacheForAccount(account, HISTORY_SNAPSHOT_CACHE_KEY, json.encodeToString(ListSerializer(Episode.serializer()), lite))
            !sameHistorySummary(prev, lite)
        }
        if (changed) {
            recentHistoryListeners.forEach { it() }
        }
    }

    /** 本端开始播放新单集时即时顶置到本地收听历史快照并通知媒体库 */
    fun recordRecentHistoryEpisode(ep: Episode, account: String? = tokens.activeId) {
        if (demo || ep.eid.isEmpty() || account == null) return
        val changed = synchronized(recentHistoryLock) {
            if (tokens.activeId != account) return@synchronized false
            val current = cachedRecentHistoryLocked(account)
            val updated = buildList(RECENT_HISTORY_SNAPSHOT_CAP) {
                add(ep.lite())
                for (item in current) {
                    if (item.eid != ep.eid && size < RECENT_HISTORY_SNAPSHOT_CAP) {
                        add(item)
                    }
                }
            }
            val diff = !sameHistorySummary(current, updated)
            recentHistoryAccount = account
            recentHistoryItems = updated
            if (diff) {
                local.putCacheForAccount(account, HISTORY_SNAPSHOT_CACHE_KEY, json.encodeToString(ListSerializer(Episode.serializer()), updated))
            }
            diff
        }
        if (changed) {
            recentHistoryListeners.forEach { it() }
        }
    }

    private suspend fun activeSlot(account: String?): AccountSyncSlot? {
        if (demo || account == null) return null
        return stateLock.withLock {
            if (tokens.activeId != account) return@withLock null
            accountSlots.computeIfAbsent(account) { AccountSyncSlot() }
        }
    }

    private fun isSlotActive(account: String, slot: AccountSyncSlot): Boolean =
        tokens.activeId == account && accountSlots[account] === slot && slot.job.isActive

    private suspend fun <T> withAccountJob(
        slot: AccountSyncSlot,
        block: suspend () -> T,
    ): T = coroutineScope {
        val scopeJob = coroutineContext[Job]!!
        // slot.job 无子 Job，cancel() 会立即进入 Cancelled 并同步触发回调；
        // 同时 coroutineScope 作为调用方结构化子协程，调用方超时/取消也会立即穿透到锁等待与 HTTP
        val handle = slot.job.invokeOnCompletion { cause ->
            scopeJob.cancel(
                cause as? CancellationException ?: CancellationException("Account sync cancelled", cause),
            )
        }
        try {
            if (!slot.job.isActive) {
                throw CancellationException("Account sync cancelled")
            }
            block()
        } finally {
            handle.dispose()
        }
    }

    /** 全应用实时进度表（eid → 秒数 / 是否听完 / 手动覆写 / 远端权威重置）：本端播放或远端同步后即时反映到所有列表页 */
    data class EpisodeProgress(
        val progressSec: Int,
        val finished: Boolean = false,
        val manualOverride: Boolean = false,
        val reset: Boolean = false,
    )
    data class RemoteBaseline(val playedAtMs: Long = 0L, val progressSec: Int = -1, val confirmedEmpty: Boolean = false)
    /** accessOrder = true：按最近访问/写入的 LRU 顺序淘汰，避免长会话无限增长；仅保护当前播放与本地活跃条目 */
    private val progressCache = LinkedHashMap<String, EpisodeProgress>(16, 0.75f, true)
    private var activeLocalEid: String? = null
    private val localProgressEids = LinkedHashSet<String>()
    private val _progressFlow = MutableStateFlow<Map<String, EpisodeProgress>>(emptyMap())
    val progressFlow: StateFlow<Map<String, EpisodeProgress>> = _progressFlow.asStateFlow()
    private val remoteBaselines = ConcurrentHashMap<String, RemoteBaseline>()

    fun knownRemoteBaseline(eid: String): RemoteBaseline? =
        if (eid.isEmpty()) null else remoteBaselines[eid]

    private fun recordRemoteBaselines(
        queriedEids: Collection<String>,
        progMap: Map<String, Pair<Int, String>>,
    ) {
        for (eid in queriedEids) {
            if (eid.isEmpty()) continue
            val entry = progMap[eid]
            if (entry != null) {
                val ts = PlaybackSync.parseIsoMs(entry.second) ?: 0L
                val sec = entry.first
                remoteBaselines.compute(eid) { _, prev ->
                    when {
                        ts > 0L && (prev == null || ts >= prev.playedAtMs) ->
                            RemoteBaseline(playedAtMs = ts, progressSec = sec, confirmedEmpty = false)
                        prev != null && prev.playedAtMs > 0L -> prev
                        else -> RemoteBaseline(playedAtMs = 0L, progressSec = sec, confirmedEmpty = false)
                    }
                }
            } else {
                remoteBaselines.computeIfAbsent(eid) {
                    RemoteBaseline(playedAtMs = 0L, progressSec = -1, confirmedEmpty = true)
                }
            }
        }
    }

    private fun advanceRemoteBaseline(eid: String, playedAtMs: Long, progressSec: Int) {
        if (eid.isEmpty() || playedAtMs <= 0L) return
        remoteBaselines.compute(eid) { _, prev ->
            if (prev == null || playedAtMs >= prev.playedAtMs) {
                RemoteBaseline(playedAtMs = playedAtMs, progressSec = progressSec, confirmedEmpty = false)
            } else {
                prev
            }
        }
    }

    fun recordLocalProgress(
        eid: String,
        progressSec: Int,
        durationSec: Int = 0,
        finished: Boolean = false,
        manualOverride: Boolean = false,
        force: Boolean = false,
    ) {
        if (eid.isEmpty() || progressSec < 0) return
        val done = isEpisodeCompleted(durationSec, progressSec, finished)
        synchronized(progressCache) {
            activeLocalEid = eid
            touchLocalProtectedLocked(eid)
            val prev = progressCache[eid]
            val keepUnplayedOverride = !manualOverride && prev != null && prev.manualOverride && !prev.finished && !done
            val nextManualOverride = manualOverride || keepUnplayedOverride
            val next = EpisodeProgress(progressSec, done, nextManualOverride)
            if (prev == next) return
            val stateBoundaryChanged =
                prev == null ||
                    prev.reset ||
                    prev.finished != done ||
                    prev.manualOverride != nextManualOverride ||
                    (prev.progressSec > 0) != (progressSec > 0)
            if (!force && !manualOverride && !stateBoundaryChanged && kotlin.math.abs(prev.progressSec - progressSec) < PROGRESS_EMIT_DELTA_SEC) {
                return
            }
            progressCache[eid] = next
            evictIfNeededLocked()
            _progressFlow.value = LinkedHashMap(progressCache)
        }
    }

    internal fun publishProgress(
        entries: Map<String, Int>,
        eps: List<Episode> = emptyList(),
        clearedEids: Set<String> = emptySet(),
    ) {
        if (entries.isEmpty() && clearedEids.isEmpty()) return
        val byEid = if (eps.isEmpty()) emptyMap() else eps.associateBy { it.eid }
        synchronized(progressCache) {
            var changed = false
            clearedEids.forEach { eid ->
                val next = EpisodeProgress(0, finished = false, reset = true)
                if (progressCache[eid] != next) {
                    progressCache[eid] = next
                    changed = true
                }
            }
            entries.forEach { (eid, sec) ->
                val prev = progressCache[eid]
                val next = if (prev != null && prev.manualOverride && !prev.finished) {
                    // 手动标记未听后，原列表条目可能仍带 finished=true；在远端按位置重新播满前必须保留 manualOverride
                    val doneByPos = byEid[eid]?.let { isEpisodeCompleted(it.durationSec, sec, finished = false) } == true
                    if (doneByPos) {
                        EpisodeProgress(sec, finished = true, manualOverride = false)
                    } else {
                        EpisodeProgress(sec, finished = false, manualOverride = true)
                    }
                } else {
                    EpisodeProgress(sec, byEid[eid]?.isCompletedAt(sec) == true)
                }
                if (progressCache[eid] != next) {
                    progressCache[eid] = next
                    changed = true
                }
            }
            if (changed) {
                evictIfNeededLocked()
                _progressFlow.value = LinkedHashMap(progressCache)
            }
        }
    }

    private fun touchLocalProtectedLocked(eid: String) {
        localProgressEids.remove(eid)
        localProgressEids.add(eid)
        while (localProgressEids.size > MAX_PROTECTED_LOCAL_ENTRIES) {
            val it = localProgressEids.iterator()
            it.next()
            it.remove()
        }
    }

    private fun evictIfNeededLocked() {
        if (progressCache.size <= MAX_PROGRESS_ENTRIES) return
        evictMatchingLocked { (eid, _) -> eid != activeLocalEid && eid !in localProgressEids }
        if (progressCache.size <= MAX_PROGRESS_ENTRIES) return
        evictMatchingLocked { (eid, _) -> eid != activeLocalEid }
        if (progressCache.size <= MAX_PROGRESS_ENTRIES) return
        evictMatchingLocked { true }
    }

    private fun evictMatchingLocked(predicate: (Map.Entry<String, EpisodeProgress>) -> Boolean) {
        val it = progressCache.entries.iterator()
        while (progressCache.size > MAX_PROGRESS_ENTRIES && it.hasNext()) {
            val entry = it.next()
            if (predicate(entry)) {
                it.remove()
                localProgressEids.remove(entry.key)
            }
        }
    }

    /** 远端发现其他端有更新记录时重置顶置去重标记，保证本端下次继续播旧集也能重新顶置到历史首位 */
    fun resetHistoryMark(account: String? = tokens.activeId) {
        if (account == null) return
        lastHistoryEid.remove(account)
    }

    private fun trimInvalidatedMapLocked(map: HashMap<String, Long>) {
        if (map.size > MAX_INVALIDATED_PREFIXES) {
            val cutoff = map.values.sorted()[map.size - MAX_CACHED]
            clearGen = maxOf(clearGen, cutoff)
            map.entries.removeAll { it.value <= cutoff }
        }
    }

    private fun markInvalidatedLocked(vararg prefixes: String) {
        val gen = ++cacheGen
        prefixes.forEach { invalidatedPrefixGen[it] = gen }
        trimInvalidatedMapLocked(invalidatedPrefixGen)
    }

    private fun markInvalidatedKeyLocked(key: String) {
        val gen = ++cacheGen
        invalidatedKeyGen[key] = gen
        trimInvalidatedMapLocked(invalidatedKeyGen)
    }

    private fun clearMemCacheLocked() {
        clearGen = ++cacheGen
        invalidatedPrefixGen.clear()
        invalidatedKeyGen.clear()
        memCache.clear()
        inFlight.clear()
    }

    private fun isInvalidatedSinceLocked(key: String, sinceGen: Long): Boolean =
        clearGen > sinceGen ||
            (invalidatedKeyGen[key] ?: 0L) > sinceGen ||
            invalidatedPrefixGen.any { (prefix, gen) -> gen > sinceGen && key.startsWith(prefix) }

    fun invalidateProgressCaches() = synchronized(memCache) {
        markInvalidatedLocked("inbox", "history", "listening", "eps:")
        memCache.keys.removeAll { it.key == "inbox" || it.key == "history" || it.key == "listening" || it.key.startsWith("eps:") }
        inFlight.keys.removeAll { it.cacheKey == "inbox" || it.cacheKey == "history" || it.cacheKey == "listening" || it.cacheKey.startsWith("eps:") }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> cached(
        key: String,
        force: Boolean,
        inFlightChannel: String = "",
        onCommit: ((T) -> Unit)? = null,
        load: suspend () -> T,
    ): T {
        if (force) {
            val (account, epoch, startGen) = synchronized(memCache) {
                val acc = tokens.activeId
                val ep = cacheAccountEpoch
                markInvalidatedKeyLocked(key)
                inFlight.keys.removeAll { it.accountId == acc && it.accountEpoch == ep && it.cacheKey == key }
                Triple(acc, ep, cacheGen)
            }
            val v = load()
            val now = System.currentTimeMillis()
            synchronized(memCache) {
                if (tokens.activeId != account || cacheAccountEpoch != epoch) throw AccountSwitchedException()
                if (!isInvalidatedSinceLocked(key, startGen)) {
                    memCache.entries.removeAll { now - it.value.first >= CACHE_MS }
                    memCache[CacheKey(account, epoch, key)] = now to v
                    onCommit?.invoke(v)
                }
            }
            return v
        }
        var created: Deferred<Any>? = null
        var capturedAccount: String? = null
        var capturedEpoch = 0L
        val deferred: Deferred<Any> = synchronized(memCache) {
            val account = tokens.activeId
            val epoch = cacheAccountEpoch
            capturedAccount = account
            capturedEpoch = epoch
            val cacheKey = CacheKey(account, epoch, key)
            val hit = memCache[cacheKey]
            if (hit != null && System.currentTimeMillis() - hit.first < CACHE_MS) {
                return hit.second as T
            }
            val flightKey = InFlightKey(account, epoch, key, inFlightChannel)
            inFlight[flightKey]?.takeIf { !it.isCompleted && !it.isCancelled }?.let { return@synchronized it }
            val startGen = cacheGen
            val d = cacheFetchScope.async(start = CoroutineStart.LAZY) {
                try {
                    val v = load()
                    val now = System.currentTimeMillis()
                    synchronized(memCache) {
                        if (tokens.activeId != account || cacheAccountEpoch != epoch) throw AccountSwitchedException()
                        if (!isInvalidatedSinceLocked(key, startGen)) {
                            memCache.entries.removeAll { now - it.value.first >= CACHE_MS }
                            memCache[cacheKey] = now to v
                            onCommit?.invoke(v)
                        }
                    }
                    v
                } finally {
                    synchronized(memCache) {
                        if (inFlight[flightKey] === created) {
                            inFlight.remove(flightKey)
                        }
                    }
                }
            }
            created = d
            inFlight[flightKey] = d
            d
        }
        if (created != null) {
            deferred.start()
        }
        val result = deferred.await() as T
        synchronized(memCache) {
            if (tokens.activeId != capturedAccount || cacheAccountEpoch != capturedEpoch) {
                throw AccountSwitchedException()
            }
        }
        return result
    }

    fun invalidate(prefix: String) = synchronized(memCache) {
        markInvalidatedLocked(prefix)
        memCache.keys.removeAll { it.key.startsWith(prefix) }
        inFlight.keys.removeAll { it.cacheKey.startsWith(prefix) }
    }

    /** 页面自己的状态还在，放掉列表缓存回来也不会白屏 */
    fun trimMemory() {
        synchronized(memCache) { clearMemCacheLocked() }
        transcriptCache = null
    }

    var demo = false

    val isLoggedIn get() = tokens.isLoggedIn

    val accountId: String? get() = tokens.activeId
    fun accounts(): List<Account> = tokens.accounts()

    private fun transitionAccountCacheLocked(profile: User? = null) {
        cacheAccountEpoch++
        clearMemCacheLocked()
        bumpRecentHistoryEpochLocked()
        synchronized(progressCache) {
            progressCache.clear()
            localProgressEids.clear()
            activeLocalEid = null
            _progressFlow.value = emptyMap()
        }
        remoteBaselines.clear()
        profileCache = profile
    }

    /** null 用于添加账号的登录页；在 authLock 内先取消旧账号任务再切换活跃 token 并原子推进缓存代次，杜绝切号窗口跨账号命中或回写 */
    suspend fun switchAccount(id: String?) {
        var prev: String? = null
        api.withAuthLock {
            prev = tokens.activeId
            if (prev != null && prev != id) {
                accountSlots.remove(prev)?.job?.cancel()
            }
            synchronized(memCache) {
                tokens.activate(id)
                transitionAccountCacheLocked()
            }
        }
        val outgoing2 = stateLock.withLock {
            val p = prev
            if (p != null && p != tokens.activeId) accountSlots.remove(p) else null
        }
        outgoing2?.job?.cancel()
        local.syncQueue()
    }

    suspend fun removeAccount(id: String) {
        api.withAuthLock {
            accountSlots.remove(id)?.job?.cancel()
            synchronized(memCache) {
                tokens.remove(id)
                transitionAccountCacheLocked()
            }
        }
        val removed2 = stateLock.withLock {
            lastHistoryEid.remove(id)
            if (id != tokens.activeId) accountSlots.remove(id) else null
        }
        removed2?.job?.cancel()
        local.dropAccount(id)
        local.syncQueue()
    }

    /** 成功返回 null，失败返回原因 */
    suspend fun finishLogin(): Throwable? {
        val id = tokens.activeId ?: return null
        val user = try {
            api.profile()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return e
        }
        var prev: String? = null
        api.withAuthLock {
            prev = tokens.activeId
            tokens.setProfile(id, user)
            synchronized(memCache) {
                val merged = tokens.mergeDuplicate(id)
                if (prev != null && prev != merged) accountSlots.remove(prev)?.job?.cancel()
                if (id != merged) accountSlots.remove(id)?.job?.cancel()
                transitionAccountCacheLocked(user)
            }
        }
        val outgoing2 = stateLock.withLock {
            buildList {
                val p = prev
                if (p != null && p != tokens.activeId) accountSlots.remove(p)?.let(::add)
                if (id != tokens.activeId) accountSlots.remove(id)?.let(::add)
            }
        }
        outgoing2.forEach { it.job.cancel() }
        local.syncQueue()
        return null
    }

    suspend fun logout() {
        var prev: String? = null
        api.withAuthLock {
            prev = tokens.activeId
            if (prev != null) {
                accountSlots.remove(prev)?.job?.cancel()
            }
            synchronized(memCache) {
                tokens.clear()
                transitionAccountCacheLocked()
            }
        }
        val removed2 = stateLock.withLock {
            lastHistoryEid.clear()
            val p = prev
            if (p != null && p != tokens.activeId) accountSlots.remove(p) else null
        }
        removed2?.job?.cancel()
        local.syncQueue()
    }

    data class SubscriptionPage(val items: List<Podcast>, val loadMoreKey: JsonElement?, val fromDisk: Boolean = false)

    suspend fun subscriptionsFirstPage(force: Boolean): SubscriptionPage = if (demo) SubscriptionPage(DemoData.podcasts, null) else try {
        cached(
            key = "subs",
            force = force,
            onCommit = { page ->
                local.putCache("subs", json.encodeToString(ListSerializer(Podcast.serializer()), page.items))
            },
        ) {
            val page = api.subscriptions(null)
            SubscriptionPage(page.items, page.loadMoreKey)
        }
    } catch (e: Exception) {
        if (e is CancellationException || e is AccountSwitchedException || e is AuthExpiredException) throw e
        val disk = local.getCache("subs")?.first?.let { runCatching { json.decodeFromString(ListSerializer(Podcast.serializer()), it) }.getOrNull() }
        if (disk.isNullOrEmpty()) throw e
        SubscriptionPage(disk, null, fromDisk = true)
    }

    suspend fun subscriptionsMore(key: JsonElement, existing: Set<String>): SubscriptionPage {
        val page = api.subscriptions(key)
        return SubscriptionPage(page.items.filter { it.pid !in existing }, page.loadMoreKey)
    }

    suspend fun setSubscribed(pid: String, on: Boolean): Podcast? = if (demo) null else api.updateSubscription(pid, on).also {
        invalidate("subs")
        invalidate("inbox")
    }
    suspend fun setStarred(pid: String, star: Boolean): Podcast? = if (demo) null else api.updateStar(pid, star).also { invalidate("subs") }

    suspend fun podcast(pid: String, force: Boolean = false): Podcast =
        if (demo) (DemoData.podcasts.firstOrNull { it.pid == pid } ?: DemoData.allEpisodes().firstOrNull { it.pid == pid }?.let { e -> Podcast(e.pid, e.podcastTitle, "", "", e.coverUrl, color = e.color) } ?: DemoData.podcasts.first()) else cached("pod:$pid", force) { api.podcast(pid) }

    suspend fun episodes(pid: String, key: JsonElement?, order: String = "desc"): Page<Episode> {
        if (demo) {
            val base = DemoData.podcastEpisodes[pid] ?: DemoData.allEpisodes().filter { it.pid == pid }.ifEmpty { DemoData.episodes }
            return Page(if (order == "asc") base.reversed() else base, null)
        }
        val account = tokens.activeId
        val page = if (key == null) cached("eps:$pid:$order", false) { api.episodes(pid, null, order) } else api.episodes(pid, key, order)
        if (tokens.activeId != account) throw AccountSwitchedException()
        return Page(withProgress(page.items, account), page.loadMoreKey)
    }

    private suspend fun <V> fetchProgressChunksParallel(
        eids: List<String>,
        chunkSize: Int = PROGRESS_CHUNK_SIZE,
        maxConcurrency: Int = PROGRESS_MAX_CONCURRENCY,
        fetch: suspend (List<String>) -> Map<String, V>,
    ): Map<String, V> {
        if (eids.isEmpty()) return emptyMap()
        val chunks = eids.chunked(chunkSize)
        if (chunks.size == 1) return fetch(chunks[0])
        val sem = Semaphore(maxConcurrency)
        val maps = coroutineScope {
            chunks.map { chunk ->
                async {
                    sem.withPermit { fetch(chunk) }
                }
            }.awaitAll()
        }
        val merged = LinkedHashMap<String, V>()
        maps.forEach { merged.putAll(it) }
        return merged
    }

    suspend fun withProgress(eps: List<Episode>, account: String? = tokens.activeId): List<Episode> {
        if (eps.isEmpty()) {
            if (tokens.activeId != account) throw AccountSwitchedException()
            return eps
        }
        if (tokens.activeId != account) throw AccountSwitchedException()
        val map = fetchProgressChunksParallel(eps.map { it.eid }.distinct()) { chunk ->
            if (tokens.activeId != account) throw AccountSwitchedException()
            catchNonCancel {
                val res = api.progress(chunk)
                if (tokens.activeId != account) throw AccountSwitchedException()
                res
            }.getOrDefault(emptyMap())
        }
        if (tokens.activeId != account) throw AccountSwitchedException()
        publishProgress(map, eps)
        return eps.map { e -> map[e.eid]?.let { e.copy(progressSec = it) } ?: e }
    }

    suspend fun episode(eid: String, fast: Boolean = false): Episode =
        if (demo) (DemoData.allEpisodes().firstOrNull { it.eid == eid } ?: DemoData.episodes.first())
        else cached("ep:$eid", false, inFlightChannel = if (fast) "fast" else "") { api.episode(eid, fast = fast) }

    /** 130 B 单集进度极速通道（短超时 + 自动重试），用于点播单集快速对齐进度 */
    suspend fun episodeRemoteProgressFast(
        ep: Episode,
        account: String? = tokens.activeId,
    ): Pair<Int, Long>? {
        if (demo || ep.eid.isEmpty()) return null
        if (account == null || account != tokens.activeId) throw AccountSwitchedException()
        val map = withSyncRetry(guard = { tokens.activeId == account }) {
            api.progressWithTime(listOf(ep.eid), fast = true, expectedAccount = account)
        }
        if (tokens.activeId != account) throw AccountSwitchedException()
        recordRemoteBaselines(listOf(ep.eid), map)
        val entry = map[ep.eid] ?: return null
        publishProgress(mapOf(ep.eid to entry.first), listOf(ep))
        return entry.first to (PlaybackSync.parseIsoMs(entry.second) ?: 0L)
    }

    data class RemoteSyncSnapshot(
        val latest: PlaybackSync.RemotePlayed?,
        val queriedEids: Set<String> = emptySet(),
        val rawProgressMap: Map<String, Pair<Int, String>> = emptyMap(),
        val historyEpisodes: List<Episode> = emptyList(),
    ) {
        /** 仅当该 eid 在本次快照中被真实查询覆盖过且存在远端记录时返回 (progressSec, playedAtMs) */
        fun remoteOf(eid: String): Pair<Int, Long>? =
            if (eid !in queriedEids) null
            else rawProgressMap[eid]?.let { (sec, at) -> sec to (PlaybackSync.parseIsoMs(at) ?: 0L) }
    }

    data class FlushOutcome(
        val uploaded: List<PendingProgress> = emptyList(),
        val dropped: List<PendingProgress> = emptyList(),
        val held: List<PendingProgress> = emptyList(),
    )

    private suspend fun fetchRemoteProgressChunked(
        eids: List<String>,
        account: String,
    ): Map<String, Pair<Int, String>> = fetchProgressChunksParallel(eids) { chunk ->
        withSyncRetry(guard = { tokens.activeId == account }) {
            api.progressWithTime(chunk, fast = true, expectedAccount = account)
        }
    }

    private suspend fun acknowledgeUploadedProgress(account: String, uploaded: List<PendingProgress>) {
        val byEid = uploaded.associate { it.eid to ((PlaybackSync.parseIsoMs(it.playedAt) ?: 0L) to it.progressSec) }
        byEid.forEach { (eid, pair) -> advanceRemoteBaseline(eid, pair.first, pair.second) }
        stateLock.withLock {
            local.updatePending(account) { q ->
                PlaybackSync.acknowledge(q, uploaded).map { cur ->
                    val adv = byEid[cur.eid]
                    if (adv != null && adv.first > cur.baseRemotePlayedAtMs) {
                        cur.copy(
                            baseRemotePlayedAtMs = adv.first,
                            baseRemoteProgressSec = adv.second,
                            baseConfirmedEmpty = false,
                        )
                    } else cur
                }
            }
        }
        invalidate("listening")
        invalidate("history")
    }

    /**
     * 高优先级只读同步快照（短超时 + 自动重试）：
     * - 并发拉取当前集 130 B 进度与历史首页，并补齐历史与本地 pending 的全部进度时间戳
     * - 严格保留 queriedEids，禁止将 A 集的查询结果张冠李戴给 B 集
     * - 发布到 progressFlow 前先校验账号未切换，防止旧账号数据串台污染
     */
    suspend fun remoteSyncSnapshot(
        currentEid: String?,
        account: String? = tokens.activeId,
    ): RemoteSyncSnapshot {
        if (demo) return RemoteSyncSnapshot(null, emptySet(), emptyMap())
        val (activeAccount, accountEpoch) = currentAccountSnapshot()
        if (account == null || account != activeAccount) throw AccountSwitchedException()
        val pendingEids = local.pendingProgress.map { it.eid }
        val (history, fastCurResult) = coroutineScope {
            val histJob = async {
                withSyncRetry(guard = { tokens.activeId == account && currentAccountEpoch() == accountEpoch }) {
                    api.history(null, fast = true, expectedAccount = account).items
                }
            }
            val curJob = async {
                if (currentEid.isNullOrEmpty()) Pair(emptySet<String>(), emptyMap<String, Pair<Int, String>>())
                else try {
                    val m = withSyncRetry(guard = { tokens.activeId == account && currentAccountEpoch() == accountEpoch }) {
                        api.progressWithTime(listOf(currentEid), fast = true, expectedAccount = account)
                    }
                    setOf(currentEid) to m
                } catch (e: Throwable) {
                    if (e is CancellationException || !isRetryableSyncError(e)) throw e
                    emptySet<String>() to emptyMap()
                }
            }
            histJob.await() to curJob.await()
        }
        if (tokens.activeId != account || currentAccountEpoch() != accountEpoch) throw AccountSwitchedException()
        val (fastQueried, fastCurMap) = fastCurResult
        val allEids = (history.map { it.eid } + pendingEids + listOfNotNull(currentEid)).distinct()
        val missingEids = allEids.filter { it !in fastQueried }
        val batchMap = fetchRemoteProgressChunked(missingEids, account)
        if (tokens.activeId != account || currentAccountEpoch() != accountEpoch) throw AccountSwitchedException()
        val progMap = fastCurMap + batchMap
        recordRemoteBaselines(allEids, progMap)
        val pendingSet = pendingEids.toSet()
        val clearedEids = history.mapNotNull { ep ->
            val remoteSec = progMap[ep.eid]?.first
            if ((remoteSec == null || remoteSec == 0) && ep.eid !in pendingSet && ep.progressSec == 0 && !ep.finished) {
                ep.eid
            } else null
        }.toSet()
        val activeEntries = progMap.filterKeys { it !in clearedEids }.mapValues { it.value.first }
        publishProgress(activeEntries, history, clearedEids)
        updateRecentHistorySnapshot(account, accountEpoch, history)
        val latest = PlaybackSync.pickLatest(history, progMap)
        return RemoteSyncSnapshot(latest, allEids.toSet(), progMap, history)
    }

    private data class ListeningNowPayload(
        val items: List<Episode>,
        val queriedEids: List<String>,
        val progMap: Map<String, Pair<Int, String>>,
        val collected: List<Episode>,
    )

    /** 全端「正在听」列表：所有端已开始且未听完的单集（不限于已订阅），按最近收听时间倒序 */
    suspend fun listeningNow(force: Boolean = false): List<Episode> {
        if (demo) return DemoData.episodes.filter { it.progressSec > 0 && it.isTodo() }
        val (account, accountEpoch) = currentAccountSnapshot()
        return cached(
            key = "listening",
            force = force,
            onCommit = { payload ->
                recordRemoteBaselines(payload.queriedEids, payload.progMap)
                publishProgress(payload.progMap.mapValues { it.value.first }, payload.collected)
            },
        ) {
            val collected = mutableListOf<Episode>()
            var key: JsonElement? = null
            var latestEids: List<String> = emptyList()
            var latestProg: Map<String, Pair<Int, String>> = emptyMap()
            var result: List<Episode> = emptyList()
            // 最多拉 2 页历史，尽量凑够未听完的「正在听」列表，同时控制请求数
            for (pageIdx in 0 until 2) {
                if (tokens.activeId != account || currentAccountEpoch() != accountEpoch) throw AccountSwitchedException()
                val page = api.history(key, expectedAccount = account)
                if (tokens.activeId != account || currentAccountEpoch() != accountEpoch) throw AccountSwitchedException()
                if (pageIdx == 0) updateRecentHistorySnapshot(account, accountEpoch, page.items)
                collected += page.items
                val eids = collected.map { it.eid }.distinct()
                val prog = fetchProgressChunksParallel(eids) { chunk ->
                    api.progressWithTime(chunk, expectedAccount = account)
                }
                if (tokens.activeId != account || currentAccountEpoch() != accountEpoch) throw AccountSwitchedException()
                latestEids = eids
                latestProg = prog
                result = PlaybackSync.filterListening(collected, prog)
                key = page.loadMoreKey
                if (result.size >= 8 || key == null || page.items.isEmpty()) break
            }
            ListeningNowPayload(
                items = result,
                queriedEids = latestEids,
                progMap = latestProg,
                collected = collected,
            )
        }.items
    }

    /** 列表接口有时不带 enclosure 或 pid，播放前补齐（M7: 已有 audioUrl 与 pid 且有时长时直接放行，不因缺标题卡 15 秒） */
    suspend fun ensurePlayable(ep: Episode, fast: Boolean = false): Episode {
        if (ep.audioUrl.isNotEmpty() && ep.pid.isNotEmpty() && ep.durationSec > 0) return ep
        val full = runCatching { episode(ep.eid, fast = fast) }.getOrNull() ?: return ep
        return full.copy(
            pid = full.pid.ifEmpty { ep.pid },
            podcastTitle = full.podcastTitle.ifEmpty { ep.podcastTitle },
            coverUrl = full.coverUrl.ifEmpty { ep.coverUrl },
            durationSec = if (full.durationSec > 0) full.durationSec else ep.durationSec,
            progressSec = ep.progressSec,
            color = full.color ?: ep.color,
        )
    }

    private class CachedTranscript(val eid: String, val lines: List<TranscriptLine>)
    /** 一集上百 KB，只留当前这一集，不进列表缓存 */
    @Volatile private var transcriptCache: CachedTranscript? = null

    /** mediaId 从单集详情取：播放器里的单集对象不一定带 */
    suspend fun transcript(eid: String): List<TranscriptLine> {
        if (demo) return DemoData.transcript()
        transcriptCache?.takeIf { it.eid == eid }?.let { return it.lines }
        val mediaId = episode(eid).transcriptMediaId
        val lines = if (mediaId.isEmpty()) emptyList() else api.transcript(eid, mediaId)
        transcriptCache = CachedTranscript(eid, lines)
        return lines
    }

    private val playedAtFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** 同步暂存到本地待补发队列（携带远端基线）：保证服务销毁 / 进程被杀前也不会丢已验证进度 */
    fun stagePendingProgress(
        ep: Episode,
        progressSec: Int,
        account: String?,
        baseRemotePlayedAtMs: Long = 0L,
        baseRemoteProgressSec: Int = -1,
        baseConfirmedEmpty: Boolean = false,
    ): PendingProgress? {
        if (demo || ep.pid.isEmpty() || progressSec < 0 || account == null || account !in tokens.ids) return null
        val item = PendingProgress(
            eid = ep.eid,
            pid = ep.pid,
            progressSec = progressSec,
            playedAt = playedAtFmt.format(Instant.now()),
            baseRemotePlayedAtMs = baseRemotePlayedAtMs,
            baseRemoteProgressSec = baseRemoteProgressSec,
            baseConfirmedEmpty = baseConfirmedEmpty && baseRemotePlayedAtMs == 0L,
            id = UUID.randomUUID().toString(),
        )
        local.updatePending(account) { PlaybackSync.stage(it, item) }
        return item
    }

    /** 通知服务端写入 / 顶置收听历史：脱离单账号 uploadLock，按账号 historyLock 串行保序并在账号取消令牌内执行 */
    suspend fun markPlayed(
        ep: Episode,
        account: String? = tokens.activeId,
        guard: () -> Boolean = { true },
    ) {
        if (demo || ep.eid.isEmpty() || account == null) return
        val slot = activeSlot(account) ?: return
        withAccountJob(slot) {
            slot.historyLock.withLock {
                val shouldSend = stateLock.withLock {
                    if (!isSlotActive(account, slot) || !guard()) return@withLock false
                    lastHistoryEid[account] != ep.eid
                }
                if (!shouldSend) return@withLock
                try {
                    api.markEpisodePlayed(ep.eid, expectedAccount = account)
                    // 服务端已落库该集历史：即使在途期间会话已切到下一集（guard 失效），只要账号未切走就必须更新
                    // lastHistoryEid，避免快速 A -> B（在途）-> A 时排队中的 A 误判重复跳过上报
                    stateLock.withLock {
                        if (isSlotActive(account, slot)) lastHistoryEid[account] = ep.eid
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    DebugLog.kv("sync", "history_err", "eid" to ep.eid.take(8), "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
                }
            }
        }
    }

    /**
     * 已验证活跃会话的实时单条上报：
     * - 进入账号 uploadLock 后必须复核该条仍是队列里该集的最新有效记录，防止已被仲裁淘汰或已被新进度替换的旧记录乱序复活
     * - 上传成功后精确 ACK，并同步推进同集在途新记录的远端基线
     */
    suspend fun uploadVerifiedProgress(
        item: PendingProgress,
        account: String? = tokens.activeId,
        guard: () -> Boolean = { true },
    ): Boolean {
        val slot = activeSlot(account) ?: return false
        val acct = account!!
        return withAccountJob(slot) {
            slot.uploadLock.withLock {
                val latestInQueue = stateLock.withLock {
                    if (!isSlotActive(acct, slot) || !tokens.isLoggedIn || !guard()) return@withLock null
                    local.pendingProgress.lastOrNull { it.eid == item.eid }
                } ?: return@withLock false
                // 按不可变记录身份匹配：基线推进复制新对象时 id 不变，绝不误杀有效 P2，也绝不复活被仲裁淘汰或被替换的 P1
                if (!PlaybackSync.sameRecord(latestInQueue, item)) return@withLock false
                try {
                    api.updateProgress(listOf(latestInQueue), expectedAccount = acct)
                    acknowledgeUploadedProgress(acct, listOf(latestInQueue))
                    true
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    DebugLog.kv("sync", "push_err", "eid" to latestInQueue.eid.take(8), "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
                    false
                }
            }
        }
    }

    /**
     * 先读云端再仲裁补发历史离线 pending（绝不盲写覆写手机，也不自动重新顶置历史）。
     * 查云端、仲裁撤销与上传全程在单账号 uploadLock 内串行，防止同账号实时上报抢跑跳过冲突检测。
     */
    suspend fun reconcileAndFlushPending(
        account: String? = tokens.activeId,
        knownRemoteMap: Map<String, Pair<Int, String>>? = null,
        knownQueriedEids: Set<String>? = null,
        onConflicts: (Set<String>) -> Unit = {},
    ): FlushOutcome {
        val slot = activeSlot(account) ?: return FlushOutcome()
        val acct = account!!
        return withAccountJob(slot) {
            slot.uploadLock.withLock {
                val initialPending = stateLock.withLock {
                    if (!isSlotActive(acct, slot) || !tokens.isLoggedIn) return@withLock null
                    local.pendingProgress
                } ?: return@withLock FlushOutcome()
                if (initialPending.isEmpty()) return@withLock FlushOutcome()
                try {
                    val missing = if (knownRemoteMap != null && knownQueriedEids != null) {
                        initialPending.map { it.eid }.distinct().filter { it !in knownQueriedEids }
                    } else {
                        initialPending.map { it.eid }.distinct()
                    }
                    val fetched = fetchRemoteProgressChunked(missing, acct)
                    val queriedEids = buildSet {
                        if (knownRemoteMap != null && knownQueriedEids != null) addAll(knownQueriedEids)
                        addAll(missing)
                    }
                    val remoteMap = if (knownRemoteMap != null) knownRemoteMap + fetched else fetched
                    recordRemoteBaselines(queriedEids, remoteMap)
                    val currentPending = stateLock.withLock {
                        if (!isSlotActive(acct, slot) || !tokens.isLoggedIn) return@withLock null
                        local.pendingProgress
                    } ?: return@withLock FlushOutcome()
                    if (currentPending.isEmpty()) return@withLock FlushOutcome()
                    val queriedPending = currentPending.filter { it.eid in queriedEids }
                    val res = PlaybackSync.resolvePending(queriedPending, remoteMap)
                    val conflictEids = (res.dropAsStale + res.hold).mapTo(HashSet()) { it.eid }
                    // B2: 发现冲突时在账号 uploadLock 内、发出任何后续上传之前，立即同步通知协调器撤销活跃会话写权限
                    if (conflictEids.isNotEmpty()) {
                        onConflicts(conflictEids)
                    }
                    if (res.dropAsStale.isNotEmpty()) {
                        stateLock.withLock {
                            local.updatePending(acct) { PlaybackSync.acknowledge(it, res.dropAsStale) }
                        }
                        DebugLog.kv("sync", "pending_drop_stale", "count" to res.dropAsStale.size)
                    }
                    var uploaded: List<PendingProgress> = emptyList()
                    if (res.safeToUpload.isNotEmpty()) {
                        api.updateProgress(res.safeToUpload, expectedAccount = acct)
                        uploaded = res.safeToUpload
                        acknowledgeUploadedProgress(acct, uploaded)
                        DebugLog.kv("sync", "flush_ok", "count" to uploaded.size)
                    }
                    // 未在本次查询范围（queriedEids）内的新暂存 pending 仅留在本地队列等待其自身上传或后续补查，
                    // 不混入表示“已查询但冲突/暂缓撤权”的 held，避免误撤销补查在途期间切集并已验证的新会话写权限
                    FlushOutcome(uploaded = uploaded, dropped = res.dropAsStale, held = res.hold)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    DebugLog.kv("sync", "flush_err", "count" to initialPending.size, "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
                    FlushOutcome(held = initialPending)
                }
            }
        }
    }

    /** 兼容入口：所有遗留补发统一强制先读云端再仲裁 */
    suspend fun flushPendingProgress(account: String? = tokens.activeId) {
        reconcileAndFlushPending(account, knownRemoteMap = null, knownQueriedEids = null)
    }

    /** 批量拉取多页原始列表后再统一并发补齐进度，减少筛选自动补页时的串行 RTT 与进度请求数 */
    private suspend fun fetchPagesAndHydrateProgress(
        startKey: JsonElement?,
        maxPages: Int,
        maxItems: Int,
        fetchPage: suspend (JsonElement?) -> Page<Episode>,
    ): Page<Episode> {
        if (maxPages <= 0 || maxItems <= 0) return Page(emptyList(), startKey)
        val account = tokens.activeId
        val collected = ArrayList<Episode>()
        val seen = HashSet<String>()
        var key = startKey
        var pagesFetched = 0
        while (pagesFetched < maxPages && collected.size < maxItems) {
            if (tokens.activeId != account) throw AccountSwitchedException()
            val page = fetchPage(key)
            if (tokens.activeId != account) throw AccountSwitchedException()
            pagesFetched++
            if (page.items.isEmpty()) {
                key = null
                break
            }
            collected.addAll(page.items.filter { seen.add(it.eid) })
            key = page.loadMoreKey
            if (key == null) break
        }
        if (tokens.activeId != account) throw AccountSwitchedException()
        val hydrated = withProgress(collected, account)
        if (tokens.activeId != account) throw AccountSwitchedException()
        return Page(hydrated, key)
    }

    /** 合并服务端进度，用来区分未听 / 在听 / 已听完 */
    suspend fun inbox(key: JsonElement?, force: Boolean = false): Page<Episode> {
        if (demo) return Page(DemoData.allEpisodes().take(12), null)
        val account = tokens.activeId
        val page = if (key == null) cached("inbox", force) { api.inbox(null) } else api.inbox(key)
        if (tokens.activeId != account) throw AccountSwitchedException()
        return Page(withProgress(page.items, account), page.loadMoreKey)
    }

    /** 筛选自动补页用：先连续拉取多页原始订阅更新，再一次并发补齐全部进度 */
    suspend fun inboxBatch(
        key: JsonElement?,
        maxPages: Int = FILTER_WAVE_PAGES,
        maxItems: Int = INBOX_AUTO_FILL_CAP,
        force: Boolean = false,
    ): Page<Episode> {
        if (demo) return Page(DemoData.allEpisodes().take(12), null)
        return fetchPagesAndHydrateProgress(key, maxPages, maxItems) { pageKey ->
            if (pageKey == null) cached("inbox", force) { api.inbox(null) } else api.inbox(pageKey)
        }
    }

    @Volatile private var profileCache: User? = null

    suspend fun profile(): User {
        profileCache?.let { return it }
        if (demo) return User("demo", "演示账号").also { profileCache = it }
        val id = tokens.activeId
        return api.profile().also { u ->
            if (id != null && id == tokens.activeId) { profileCache = u; tokens.setProfile(id, u) }
        }
    }

    suspend fun history(key: JsonElement?, force: Boolean = true): Page<Episode> {
        if (demo) return Page(DemoData.episodes.filter { it.progressSec > 0 } + DemoData.episodes.take(3), null)
        val (account, accountEpoch) = currentAccountSnapshot()
        val page = if (key == null) {
            cached("history", force, onCommit = { p -> updateRecentHistorySnapshot(account, accountEpoch, p.items) }) {
                api.history(null, expectedAccount = account)
            }
        } else {
            api.history(key, expectedAccount = account)
        }
        if (tokens.activeId != account || currentAccountEpoch() != accountEpoch) throw AccountSwitchedException()
        if (key == null) updateRecentHistorySnapshot(account, accountEpoch, page.items)
        return Page(withProgress(page.items, account), page.loadMoreKey)
    }

    /** 筛选自动补页用：先连续拉取多页原始收听历史，再一次并发补齐全部进度 */
    suspend fun historyBatch(
        key: JsonElement?,
        maxPages: Int = FILTER_WAVE_PAGES,
        maxItems: Int = HISTORY_AUTO_FILL_CAP,
        force: Boolean = true,
    ): Page<Episode> {
        if (demo) return Page(DemoData.episodes.filter { it.progressSec > 0 } + DemoData.episodes.take(3), null)
        val (account, accountEpoch) = currentAccountSnapshot()
        return fetchPagesAndHydrateProgress(key, maxPages, maxItems) { pageKey ->
            if (pageKey == null) {
                cached("history", force, onCommit = { p -> updateRecentHistorySnapshot(account, accountEpoch, p.items) }) {
                    api.history(null, expectedAccount = account)
                }.also {
                    if (tokens.activeId != account || currentAccountEpoch() != accountEpoch) throw AccountSwitchedException()
                    updateRecentHistorySnapshot(account, accountEpoch, it.items)
                }
            } else {
                api.history(pageKey, expectedAccount = account)
            }
        }
    }

    suspend fun discovery(force: Boolean): List<DiscoverySection> =
        if (demo) withFullLists(DemoData.sections, { DemoData.topLists[it].orEmpty() }, { DemoData.editorPicks })
        else cached("discovery", force) {
            val all = mutableListOf<DiscoverySection>()
            var key: String? = null
            // 发现流按区块 token 分段返回
            for (i in 0 until 4) {
                val (sections, next) = api.discovery(key)
                all += sections
                if (next == null || next == key) break
                key = next
            }
            withFullLists(all.distinctBy { it.title }, { topList(it, force).episodes }, { editorPicksFirst(force) })
        }

    /** 发现流里榜单、编辑精选只给 3 集（2026-11 实测），完整接口有 15 集；取不到就保留原来的 3 集 */
    private suspend fun withFullLists(
        sections: List<DiscoverySection>,
        top: suspend (String) -> List<Episode>,
        picks: suspend () -> List<Episode>,
    ): List<DiscoverySection> = coroutineScope {
        sections.map { s ->
            val cat = s.topCategory.ifEmpty { TOP_LIST_TITLES.entries.firstOrNull { it.value == s.title }?.key.orEmpty() }
            async {
                val full = try {
                    when {
                        cat.isNotEmpty() -> top(cat)
                        s.title == "编辑精选" -> picks()
                        else -> null
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    null
                }
                s.copy(topCategory = cat, episodes = full?.takeIf { it.size > s.episodes.size } ?: s.episodes)
            }
        }.awaitAll()
    }

    private suspend fun editorPicksFirst(force: Boolean): List<Episode> = cached("picks:first", force) { api.editorPicks(null).items }

    suspend fun topList(category: String, force: Boolean = false): TopList =
        if (demo) TopList("榜单", category, DemoData.topLists[category] ?: DemoData.episodes) else cached("top:$category", force) { api.topList(category) }
    suspend fun editorPicks(key: JsonElement?): Page<Episode> = if (demo) Page(DemoData.editorPicks, null) else api.editorPicks(key)
    suspend fun categories(force: Boolean = false): List<Category> = if (demo) DemoData.categories else cached("cats", force) { api.categories() }
    /** 发现页（公共广场）：去掉个性化「为你推荐」，按 榜单 → 编辑精选 → 专题/精选节目 排布，与推荐页零重叠 */
    suspend fun discoverSquare(force: Boolean): List<DiscoverySection> {
        val all = discovery(force)
        val filtered = all.filterNot { it.topCategory.isEmpty() && it.podcasts.isEmpty() && it.title == "为你推荐" }
        val tops = filtered.filter { it.topCategory.isNotEmpty() }
        val picks = filtered.filter { it.topCategory.isEmpty() && it.title == "编辑精选" }
        val rest = filtered.filter { it.topCategory.isEmpty() && it.title != "编辑精选" }
        return tops + picks + rest
    }

    private inline fun <T> catchNonCancel(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: AccountSwitchedException) {
        throw e
    } catch (e: AuthExpiredException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    /** 推荐页「为你推荐」：首屏并发拉发现流首屏 3 集 + 2 批换一批，去重不足 9 集时最多补拉 1 批，走 5 分钟缓存 */
    suspend fun recommend(force: Boolean): List<Episode> {
        if (demo) return DemoData.allEpisodes().take(12)
        val account = tokens.activeId
        return cached("recommend:all", force) {
            val (page1, batch1, batch2) = coroutineScope {
                val d = async {
                    catchNonCancel {
                        api.discovery(null).first
                            .firstOrNull { it.topCategory.isEmpty() && it.title == "为你推荐" && it.episodes.isNotEmpty() }
                            ?.episodes.orEmpty()
                    }
                }
                val r1 = async { catchNonCancel { api.refreshRecommend() } }
                val r2 = async { catchNonCancel { api.refreshRecommend() } }
                Triple(d.await(), r1.await(), r2.await())
            }
            if (tokens.activeId != account) throw AccountSwitchedException()
            val results = listOf(page1, batch1, batch2)
            if (results.all { it.isFailure }) {
                throw results.firstNotNullOf { it.exceptionOrNull() }
            }
            val out = LinkedHashMap<String, Episode>()
            results.forEach { res ->
                res.getOrNull()?.forEach { out.putIfAbsent(it.eid, it) }
            }
            if (out.size < RECOMMEND_TARGET) {
                if (tokens.activeId != account) throw AccountSwitchedException()
                val fallback = catchNonCancel { api.refreshRecommend() }
                if (tokens.activeId != account) throw AccountSwitchedException()
                fallback.getOrNull()?.forEach { out.putIfAbsent(it.eid, it) }
            }
            if (out.isEmpty()) {
                results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
            }
            if (tokens.activeId != account) throw AccountSwitchedException()
            out.values.toList()
        }
    }

    /** 「换一批 / 加载更多」：并发补拉 2 批（最多 6 集），避免只多出 3 张卡留下半行空白 */
    suspend fun refreshRecommendBatch(): List<Episode> {
        if (demo) return DemoData.allEpisodes().shuffled().take(6)
        val account = tokens.activeId
        val results = coroutineScope {
            val r1 = async { catchNonCancel { api.refreshRecommend() } }
            val r2 = async { catchNonCancel { api.refreshRecommend() } }
            listOf(r1.await(), r2.await())
        }
        if (tokens.activeId != account) throw AccountSwitchedException()
        if (results.all { it.isFailure }) {
            throw results.firstNotNullOf { it.exceptionOrNull() }
        }
        val out = LinkedHashMap<String, Episode>()
        results.forEach { res ->
            res.getOrNull()?.forEach { e -> out.putIfAbsent(e.eid, e) }
        }
        if (out.isEmpty()) {
            results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        }
        if (tokens.activeId != account) throw AccountSwitchedException()
        return out.values.toList()
    }

    /** 发现页分类：有每日推荐的在前。取不到每日推荐分类时退回只有无限流的分类 */
    suspend fun categoryEntries(force: Boolean = false): List<CategoryEntry> {
        if (demo) return DemoData.categoryEntries()
        return cached("catEntries", force) {
            coroutineScope {
                val daily = async { catchNonCancel { api.dailyCategories() } }
                val all = categories(force)
                val top = daily.await().getOrElse { e ->
                    if (e !is ApiException && e !is ResponseFormatException) throw e
                    DebugLog.kv("category", "daily_unavailable", "error" to e.javaClass.simpleName)
                    emptyList()
                }
                CategoryFeed.entries(top, all)
            }
        }
    }

    suspend fun categoryDaily(id: String): List<DailyPicks> =
        if (demo) DemoData.dailyPicks(id) else api.categoryDaily(id)

    /** 无限流不带时长和音频地址，按 ID 补齐；补不到就用原来的 */
    suspend fun categoryFeed(id: String, key: JsonElement?): Page<Episode> {
        if (demo) return DemoData.categoryFeed(id, key)
        val page = api.categoryFeed(id, key)
        if (page.items.isEmpty()) return page
        val full = catchNonCancel { api.episodesByIds(page.items.map { it.eid }) }.getOrNull().orEmpty().associateBy { it.eid }
        return page.copy(items = page.items.map { full[it.eid] ?: it })
    }

    /** type：ALL 综合（一页）/ PODCAST / EPISODE（可翻页）；服务端排序和官方一致（2026-11 实测），不自己重排 */
    suspend fun search(keyword: String, type: String = "ALL", key: JsonElement? = null): Pair<SearchResult, JsonElement?> {
        if (key == null && type == "ALL") local.recentSearches = (listOf(keyword) + local.recentSearches.filter { it != keyword })
        if (demo) {
            val pods = DemoData.podcasts.filter { keyword in it.title }.ifEmpty { DemoData.podcasts.take(2) }
            val eps = DemoData.allEpisodes().filter { keyword in it.title || keyword in it.podcastTitle }.ifEmpty { DemoData.episodes }
            return SearchResult(if (type == "EPISODE") emptyList() else pods, if (type == "PODCAST") emptyList() else eps, listOf(keyword)) to null
        }
        return api.search(keyword, type, key)
    }

    suspend fun searchPresets(): List<String> = if (demo) DemoData.searchPresets else cached("presets", false) { api.searchPresets() }
    val recentSearches: List<String> get() = local.recentSearches
    fun clearRecentSearches() { local.recentSearches = emptyList() }

    /** 不走缓存：刚听完的进度可能还没上报完，靠 [exclude] 排除；按优先级逐层短路由，命中即返回 */
    suspend fun pickNext(finished: Episode, exclude: Set<String>): NextPicker.Pick? {
        if (demo) return DemoData.allEpisodes().firstOrNull { it.eid != finished.eid && it.eid !in exclude }?.let { NextPicker.Pick(it, NextPicker.Reason.InProgress) }
        val nowMs = System.currentTimeMillis()
        val rejected = local.autoRejected.toSet()
        val includeFresh = local.autoFresh

        val sameShow = runCatching { neighborsInShow(finished) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        NextPicker.choose(
            finished, sameShow, emptyList(), emptyList(), nowMs,
            rejected, exclude, includeFresh = false,
        )?.let { return it }

        val history = runCatching {
            val eps = api.history(null).items
            val prog = api.progressWithTime(eps.map { it.eid })
            eps.mapNotNull { e ->
                val (sec, at) = prog[e.eid] ?: return@mapNotNull null
                NextPicker.parseTime(at)?.let { NextPicker.Played(e.copy(progressSec = sec), it) }
            }
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        NextPicker.choose(
            finished, emptyList(), history, emptyList(), nowMs,
            rejected, exclude, includeFresh = false,
        )?.let { return it }

        if (!includeFresh) return null
        val fresh = runCatching { withProgress(api.inbox(null).items) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        return NextPicker.choose(
            finished, emptyList(), emptyList(), fresh, nowMs,
            rejected, exclude, includeFresh = true,
        )
    }

    /** 返回比它新的一集和它自己（最新在前，带进度） */
    private suspend fun neighborsInShow(ep: Episode): List<Episode> {
        if (ep.pid.isEmpty()) return emptyList()
        var key: JsonElement? = null
        var prev: Episode? = null
        repeat(5) {
            val page = api.episodes(ep.pid, key)
            val list = listOfNotNull(prev) + page.items
            val i = list.indexOfFirst { it.eid == ep.eid }
            if (i == 0) return list.take(1)
            if (i > 0) return withProgress(list.subList(i - 1, i + 1))
            prev = page.items.lastOrNull()
            key = page.loadMoreKey ?: return emptyList()
        }
        return emptyList()
    }

    fun rejectAuto(eid: String) { local.autoRejected = local.autoRejected.filter { it != eid } + eid }

    val queue: List<Episode> get() = local.queue
    val queueFlow: StateFlow<List<Episode>> = local.queueFlow
    fun enqueue(ep: Episode) { local.queue = local.queue.filter { it.eid != ep.eid } + ep.lite() }
    fun playNext(ep: Episode, currentEid: String? = null): Boolean {
        if (ep.paid || (currentEid != null && ep.eid == currentEid)) return false
        putFirst(ep.lite(), currentEid)
        return true
    }
    fun removeFromQueue(eid: String) { local.queue = local.queue.filter { it.eid != eid } }
    fun moveToTop(eid: String, currentEid: String? = null) {
        local.queue.firstOrNull { it.eid == eid }?.let { putFirst(it, currentEid) }
    }

    /** 正在播的单集在清单里排第一时，插到它后面 */
    private fun putFirst(ep: Episode, currentEid: String?) {
        val rest = local.queue.filter { it.eid != ep.eid }
        val at = if (currentEid != null && rest.firstOrNull()?.eid == currentEid) 1 else 0
        local.queue = rest.take(at) + ep + rest.drop(at)
    }

    /** 正在播的单集听完才移出，清空时保留 */
    fun clearQueue(currentEid: String? = null) { local.queue = local.queue.filter { currentEid != null && it.eid == currentEid } }
    fun restoreQueue(items: List<Episode>) { local.queue = items.distinctBy { it.eid }.map { it.lite() } }

    companion object {
        const val CACHE_MS = 5 * 60 * 1000L
        /** 够来回切换几个分类、节目，又不会越积越多 */
        const val MAX_CACHED = 40
        const val MAX_PROGRESS_ENTRIES = 500
        internal const val MAX_PROTECTED_LOCAL_ENTRIES = 64
        const val PROGRESS_EMIT_DELTA_SEC = 15
        const val PROGRESS_CHUNK_SIZE = 50
        const val PROGRESS_MAX_CONCURRENCY = 4
        const val FILTER_WAVE_PAGES = 3
        const val INBOX_AUTO_FILL_CAP = 100
        const val PODCAST_AUTO_FILL_CAP = 100
        const val HISTORY_AUTO_FILL_CAP = 80
        private const val HISTORY_SNAPSHOT_CACHE_KEY = "history_snapshot"
        private const val RECENT_HISTORY_SNAPSHOT_CAP = 20
        private const val MAX_INVALIDATED_PREFIXES = 128
        private const val RECOMMEND_TARGET = 9
        private val SYNC_RETRY_DELAYS_MS = longArrayOf(400L, 800L)

        /** 同步高优先级重试器：仅对可恢复网络错误 / 408 / 5xx 重试，取消与账号切换立即中止 */
        suspend fun <T> withSyncRetry(
            delaysMs: LongArray = SYNC_RETRY_DELAYS_MS,
            guard: () -> Boolean = { true },
            block: suspend () -> T,
        ): T {
            var attempt = 0
            while (true) {
                if (!guard()) throw AccountSwitchedException()
                try {
                    return block()
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    if (attempt >= delaysMs.size || !isRetryableSyncError(e) || !guard()) throw e
                    delay(delaysMs[attempt++])
                }
            }
        }
    }
}
