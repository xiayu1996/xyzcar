package com.ryan.xyzcar.data

import com.ryan.xyzcar.data.api.XyzApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class Repository(
    val api: XyzApi,
    private val local: LocalStore,
    private val tokens: TokenStore,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /** accessOrder = true：按访问顺序淘汰；过期项在写入时清掉 */
    private val memCache = object : LinkedHashMap<String, Pair<Long, Any>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Any>>?) = size > MAX_CACHED
    }
    private val progressLock = Mutex()
    /** 记录每个账号最后一次上报到收听历史的 eid：切集再切回时会再次顶置，同一集暂停/恢复不重复刷接口 */
    private val lastHistoryEid = HashMap<String, String>()

    /** 全应用实时进度表（eid → 秒数 / 是否听完）：本端播放或远端同步后即时反映到所有列表页 */
    data class EpisodeProgress(val progressSec: Int, val finished: Boolean = false)
    private val _progressFlow = MutableStateFlow<Map<String, EpisodeProgress>>(emptyMap())
    val progressFlow: StateFlow<Map<String, EpisodeProgress>> = _progressFlow.asStateFlow()

    fun recordLocalProgress(eid: String, progressSec: Int, durationSec: Int = 0, finished: Boolean = false) {
        if (eid.isEmpty() || progressSec < 0) return
        val done = finished || (durationSec > 0 && progressSec >= durationSec - 30)
        val cur = _progressFlow.value
        val prev = cur[eid]
        if (prev != null && prev.finished == done && kotlin.math.abs(prev.progressSec - progressSec) < 5 && !done) return
        _progressFlow.value = cur + (eid to EpisodeProgress(progressSec, done))
    }

    private fun publishProgress(entries: Map<String, Int>, eps: List<Episode> = emptyList()) {
        if (entries.isEmpty()) return
        val byEid = eps.associateBy { it.eid }
        val next = _progressFlow.value.toMutableMap()
        entries.forEach { (eid, sec) ->
            val ep = byEid[eid]
            val done = ep != null && (ep.finished || (ep.durationSec > 0 && sec >= ep.durationSec - 30))
            next[eid] = EpisodeProgress(sec, done)
        }
        _progressFlow.value = next
    }

    /** 远端发现其他端有更新记录时重置顶置去重标记，保证本端下次继续播旧集也能重新顶置到历史首位 */
    fun resetHistoryMark(account: String? = tokens.activeId) {
        if (account == null) return
        synchronized(lastHistoryEid) { lastHistoryEid.remove(account) }
    }

    fun invalidateProgressCaches() = synchronized(memCache) {
        memCache.keys.removeAll { it == "inbox" || it == "history" || it == "listening" || it.startsWith("eps:") }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> cached(key: String, force: Boolean, load: suspend () -> T): T {
        val hit = synchronized(memCache) { memCache[key] }
        if (!force && hit != null && System.currentTimeMillis() - hit.first < CACHE_MS) return hit.second as T
        val v = load()
        val now = System.currentTimeMillis()
        synchronized(memCache) {
            memCache.entries.removeAll { now - it.value.first >= CACHE_MS }
            memCache[key] = now to v
        }
        return v
    }

    fun invalidate(prefix: String) = synchronized(memCache) {
        memCache.keys.removeAll { it.startsWith(prefix) }
    }

    /** 页面自己的状态还在，放掉列表缓存回来也不会白屏 */
    fun trimMemory() {
        synchronized(memCache) { memCache.clear() }
        transcriptCache = null
    }

    var demo = false

    val isLoggedIn get() = tokens.isLoggedIn

    val accountId: String? get() = tokens.activeId
    fun accounts(): List<Account> = tokens.accounts()

    /** null 用于添加账号的登录页；加锁让切换前发出的上报和 token 刷新落在旧账号上；不刷新 token */
    suspend fun switchAccount(id: String?) {
        progressLock.withLock { api.withAuthLock { tokens.activate(id) } }
        synchronized(memCache) { memCache.clear() }
        _progressFlow.value = emptyMap()
        profileCache = null
    }

    suspend fun removeAccount(id: String) {
        progressLock.withLock { api.withAuthLock { tokens.remove(id) } }
        synchronized(lastHistoryEid) { lastHistoryEid.remove(id) }
        local.dropAccount(id)
        synchronized(memCache) { memCache.clear() }
        _progressFlow.value = emptyMap()
        profileCache = null
    }

    /** 成功返回 null，失败返回原因 */
    suspend fun finishLogin(): Throwable? {
        val id = tokens.activeId ?: return null
        val user = runCatching { api.profile() }.getOrElse { return it }
        progressLock.withLock {
            api.withAuthLock {
                tokens.setProfile(id, user)
                tokens.mergeDuplicate(id)
            }
        }
        synchronized(memCache) { memCache.clear() }
        _progressFlow.value = emptyMap()
        profileCache = user
        return null
    }

    fun logout() {
        tokens.clear()
        synchronized(lastHistoryEid) { lastHistoryEid.clear() }
        synchronized(memCache) { memCache.clear() }
        _progressFlow.value = emptyMap()
        profileCache = null
    }

    data class SubscriptionPage(val items: List<Podcast>, val loadMoreKey: JsonElement?, val fromDisk: Boolean = false)

    suspend fun subscriptionsFirstPage(force: Boolean): SubscriptionPage = if (demo) SubscriptionPage(DemoData.podcasts, null) else try {
        cached("subs", force) {
            val page = api.subscriptions(null)
            local.putCache("subs", json.encodeToString(ListSerializer(Podcast.serializer()), page.items))
            SubscriptionPage(page.items, page.loadMoreKey)
        }
    } catch (e: Exception) {
        if (e is com.ryan.xyzcar.data.api.AuthExpiredException) throw e
        val disk = local.getCache("subs")?.first?.let { runCatching { json.decodeFromString(ListSerializer(Podcast.serializer()), it) }.getOrNull() }
        if (disk.isNullOrEmpty()) throw e
        SubscriptionPage(disk, null, fromDisk = true)
    }

    suspend fun subscriptionsMore(key: JsonElement, existing: Set<String>): SubscriptionPage {
        val page = api.subscriptions(key)
        return SubscriptionPage(page.items.filter { it.pid !in existing }, page.loadMoreKey)
    }

    suspend fun setSubscribed(pid: String, on: Boolean): Podcast? = if (demo) null else api.updateSubscription(pid, on).also { invalidate("subs") }
    suspend fun setStarred(pid: String, star: Boolean): Podcast? = if (demo) null else api.updateStar(pid, star).also { invalidate("subs") }

    suspend fun podcast(pid: String, force: Boolean = false): Podcast =
        if (demo) (DemoData.podcasts.firstOrNull { it.pid == pid } ?: DemoData.allEpisodes().firstOrNull { it.pid == pid }?.let { e -> Podcast(e.pid, e.podcastTitle, "", "", e.coverUrl, color = e.color) } ?: DemoData.podcasts.first()) else cached("pod:$pid", force) { api.podcast(pid) }

    suspend fun episodes(pid: String, key: JsonElement?): Page<Episode> {
        if (demo) return Page(DemoData.podcastEpisodes[pid] ?: DemoData.allEpisodes().filter { it.pid == pid }.ifEmpty { DemoData.episodes }, null)
        val page = if (key == null) cached("eps:$pid", false) { api.episodes(pid, null) } else api.episodes(pid, key)
        return Page(withProgress(page.items), page.loadMoreKey)
    }

    suspend fun withProgress(eps: List<Episode>): List<Episode> {
        if (eps.isEmpty()) return eps
        val map = runCatching { eps.chunked(50).flatMap { api.progress(it.map { e -> e.eid }).entries }.associate { it.key to it.value } }.getOrDefault(emptyMap())
        publishProgress(map, eps)
        return eps.map { e -> map[e.eid]?.let { e.copy(progressSec = it) } ?: e }
    }

    suspend fun episode(eid: String): Episode =
        if (demo) (DemoData.allEpisodes().firstOrNull { it.eid == eid } ?: DemoData.episodes.first()) else cached("ep:$eid", false) { api.episode(eid) }

    suspend fun serverProgress(ep: Episode): Int? =
        api.progress(listOf(ep.eid))[ep.eid]?.also { publishProgress(mapOf(ep.eid to it), listOf(ep)) }

    data class RemoteSyncSnapshot(
        val latest: PlaybackSync.RemotePlayed?,
        val currentRemote: Pair<Int, Long>?,
        val listening: List<Episode>,
    )

    /**
     * 一次只读同步快照：拉取历史第一页并连同当前单集 eid 一起批量查 progressWithTime。
     * 既能找到跨端真正最近收听的单集，也能拿到当前单集的最新进度与时间戳，以及全端「正在听」列表。
     */
    suspend fun remoteSyncSnapshot(currentEid: String?): RemoteSyncSnapshot {
        if (demo) {
            val listening = DemoData.episodes.filter { it.progressSec > 0 && it.isTodo() }
            return RemoteSyncSnapshot(null, null, listening)
        }
        val history = api.history(null).items
        val eids = (history.map { it.eid } + listOfNotNull(currentEid)).distinct()
        val progMap = if (eids.isEmpty()) emptyMap() else api.progressWithTime(eids)
        publishProgress(progMap.mapValues { it.value.first }, history)
        val latest = PlaybackSync.pickLatest(history, progMap)
        val curRemote = currentEid?.let { eid ->
            progMap[eid]?.let { (sec, at) -> sec to (PlaybackSync.parseIsoMs(at) ?: 0L) }
        }
        val listening = PlaybackSync.filterListening(history, progMap)
        return RemoteSyncSnapshot(latest, curRemote, listening)
    }

    /** 全端「正在听」列表：所有端已开始且未听完的单集（不限于已订阅），按最近收听时间倒序 */
    suspend fun listeningNow(force: Boolean = false): List<Episode> {
        if (demo) return DemoData.episodes.filter { it.progressSec > 0 && it.isTodo() }
        return cached("listening", force) {
            val collected = mutableListOf<Episode>()
            var key: JsonElement? = null
            var result: List<Episode> = emptyList()
            // 最多拉 2 页历史，尽量凑够未听完的「正在听」列表，同时控制请求数
            for (pageIdx in 0 until 2) {
                val page = api.history(key)
                collected += page.items
                val prog = if (collected.isEmpty()) emptyMap() else collected.chunked(50)
                    .flatMap { api.progressWithTime(it.map { e -> e.eid }).entries }
                    .associate { it.key to it.value }
                publishProgress(prog.mapValues { it.value.first }, collected)
                result = PlaybackSync.filterListening(collected, prog)
                key = page.loadMoreKey
                if (result.size >= 8 || key == null || page.items.isEmpty()) break
            }
            result
        }
    }

    /** 列表接口有时不带 enclosure 或 pid，播放前补齐（缺 pid 会导致进度无法上报） */
    suspend fun ensurePlayable(ep: Episode): Episode {
        // 列表单集不带 shownotes（见 lite()），但播放用不到，不多等一次请求
        if (ep.audioUrl.isNotEmpty() && ep.podcastTitle.isNotEmpty() && ep.pid.isNotEmpty()) return ep
        val full = runCatching { episode(ep.eid) }.getOrNull() ?: return ep
        return full.copy(
            pid = full.pid.ifEmpty { ep.pid },
            podcastTitle = full.podcastTitle.ifEmpty { ep.podcastTitle },
            coverUrl = full.coverUrl.ifEmpty { ep.coverUrl },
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

    /** 同步暂存到本地待补发队列：保证服务销毁 / 进程被杀前也不会丢最后进度 */
    fun stagePendingProgress(ep: Episode, progressSec: Int, account: String? = tokens.activeId) {
        if (demo || ep.pid.isEmpty() || progressSec < 0 || account == null || account !in tokens.ids) return
        val item = PendingProgress(ep.eid, ep.pid, progressSec, playedAtFmt.format(Instant.now()))
        local.setPendingProgressOf(account, (local.pendingProgressOf(account).filter { it.eid != ep.eid } + item).takeLast(50))
    }

    /** 通知服务端写入 / 顶置收听历史，让移动端能立即看到最新播放的单集 */
    suspend fun markPlayed(ep: Episode, account: String? = tokens.activeId) {
        if (demo || ep.eid.isEmpty() || account == null || account != tokens.activeId) return
        val same = synchronized(lastHistoryEid) { lastHistoryEid[account] == ep.eid }
        if (same) return
        try {
            api.markEpisodePlayed(ep.eid)
            synchronized(lastHistoryEid) { lastHistoryEid[account] = ep.eid }
            DebugLog.kv("sync", "history_ok", "eid" to ep.eid.take(8))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            DebugLog.kv("sync", "history_err", "eid" to ep.eid.take(8), "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
        }
    }

    /** [account] 是取到进度那一刻的账号；已经切走就记在它名下，切回来再补发 */
    suspend fun reportProgress(ep: Episode, progressSec: Int, account: String? = tokens.activeId) = progressLock.withLock {
        if (demo || ep.pid.isEmpty() || progressSec < 0 || account == null) return@withLock
        val item = PendingProgress(ep.eid, ep.pid, progressSec, playedAtFmt.format(Instant.now()))
        if (account != tokens.activeId) {
            if (account !in tokens.ids) return@withLock
            local.setPendingProgressOf(account, (local.pendingProgressOf(account).filter { it.eid != ep.eid } + item).takeLast(50))
            return@withLock
        }
        val batch = (local.pendingProgress.filter { it.eid != ep.eid } + item).takeLast(50)
        // 先落盘再发请求，避免中途取消或杀进程丢失进度
        local.pendingProgress = batch
        try {
            api.updateProgress(batch)
            local.pendingProgress = emptyList()
            recordLocalProgress(ep.eid, progressSec, ep.durationSec)
            invalidate("listening")
            invalidate("history")
            DebugLog.kv("sync", "progress_ok", "count" to batch.size, "sec" to progressSec)
            markPlayed(ep, account)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            DebugLog.kv("sync", "progress_err", "sec" to progressSec, "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
        }
    }

    suspend fun flushPendingProgress() = progressLock.withLock {
        if (demo) return@withLock
        val pending = local.pendingProgress
        if (pending.isEmpty() || !tokens.isLoggedIn) return@withLock
        val account = tokens.activeId
        try {
            api.updateProgress(pending)
            local.pendingProgress = emptyList()
            DebugLog.kv("sync", "flush_ok", "count" to pending.size)
            pending.lastOrNull()?.let { last ->
                if (account != null) markPlayed(Episode(last.eid, last.pid, ""), account)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            DebugLog.kv("sync", "flush_err", "count" to pending.size, "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
        }
    }

    /** 合并服务端进度，用来区分未听 / 在听 / 已听完 */
    suspend fun inbox(key: JsonElement?, force: Boolean = false): Page<Episode> {
        if (demo) return Page(DemoData.allEpisodes().take(12), null)
        val page = if (key == null) cached("inbox", force) { api.inbox(null) } else api.inbox(key)
        return Page(withProgress(page.items), page.loadMoreKey)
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
        val page = if (key == null) cached("history", force) { api.history(null) } else api.history(key)
        return Page(withProgress(page.items), page.loadMoreKey)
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
        if (demo) TopList("榜单", category, DemoData.topLists[category] ?: DemoData.episodes, emptyList()) else cached("top:$category", force) { api.topList(category) }
    suspend fun editorPicks(key: JsonElement?): Page<Episode> = if (demo) Page(DemoData.editorPicks, null) else api.editorPicks(key)
    suspend fun newEpisodes(): List<Episode> = if (demo) DemoData.episodes else cached("pilot", false) { api.newEpisodesSquare() }
    suspend fun categories(): List<Category> = if (demo) DemoData.categories else cached("cats", false) { api.categories() }
    /** 发现页（公共广场）：去掉个性化「为你推荐」，按 榜单 → 编辑精选 → 专题/精选节目 排布，与推荐页零重叠 */
    suspend fun discoverSquare(force: Boolean): List<DiscoverySection> {
        val all = discovery(force)
        val filtered = all.filterNot { it.topCategory.isEmpty() && it.podcasts.isEmpty() && it.title == "为你推荐" }
        val tops = filtered.filter { it.topCategory.isNotEmpty() }
        val picks = filtered.filter { it.topCategory.isEmpty() && it.title == "编辑精选" }
        val rest = filtered.filter { it.topCategory.isEmpty() && it.title != "编辑精选" }
        return tops + picks + rest
    }

    /** 推荐页「为你推荐」：首屏凑足至少 9 集（发现流 3 集 + 最多补拉 2 批换一批），走 5 分钟缓存 */
    suspend fun recommend(force: Boolean): List<Episode> =
        if (demo) DemoData.allEpisodes().take(12)
        else cached("recommend:all", force) {
            val out = LinkedHashMap<String, Episode>()
            discovery(force).firstOrNull { it.topCategory.isEmpty() && it.title == "为你推荐" && it.episodes.isNotEmpty() }
                ?.episodes?.forEach { out[it.eid] = it }
            repeat(2) {
                if (out.size >= RECOMMEND_TARGET) return@repeat
                val batch = runCatching { api.refreshRecommend() }.getOrNull().orEmpty()
                if (batch.isEmpty()) return@repeat
                batch.forEach { out.putIfAbsent(it.eid, it) }
            }
            out.values.toList()
        }

    /** 「换一批 / 加载更多」：每次补拉最多 2 批（6 集），避免只多出 3 张卡留下半行空白 */
    suspend fun refreshRecommendBatch(): List<Episode> {
        if (demo) return DemoData.allEpisodes().shuffled().take(6)
        val out = LinkedHashMap<String, Episode>()
        repeat(2) {
            val batch = if (it == 0) api.refreshRecommend() else runCatching { api.refreshRecommend() }.getOrDefault(emptyList())
            batch.forEach { e -> out.putIfAbsent(e.eid, e) }
        }
        return out.values.toList()
    }

    /** [tab]：RECOMMEND 为你推荐 / HOT 近期热门 / ALL 全部，支持翻页 */
    suspend fun categoryEpisodes(id: String, tab: String, key: JsonElement? = null, force: Boolean = false): Page<Episode> =
        if (demo) {
            val all = DemoData.allEpisodes()
            val offset = (id.hashCode() + tab.hashCode()).mod(maxOf(1, all.size))
            val rotated = all.drop(offset) + all.take(offset)
            Page(rotated.take(12), null)
        } else if (key == null) {
            cached("catEps:$id:$tab", force) { api.categoryEpisodes(id, tab, null) }
        } else {
            api.categoryEpisodes(id, tab, key)
        }

    suspend fun categoryTabs(id: String): List<Category> =
        if (demo) listOf(Category("hot", "热门"), Category("new", "最新")) else cached("cattabs:$id", false) { api.categoryTabs(id) }
    suspend fun categoryPodcasts(id: String, tab: String, key: JsonElement?): Page<Podcast> =
        if (demo) Page(DemoData.podcasts, null) else api.categoryPodcasts(id, tab, key)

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

    /** 不走缓存：刚听完的进度可能还没上报完，靠 [exclude] 排除 */
    suspend fun pickNext(finished: Episode, exclude: Set<String>): NextPicker.Pick? {
        if (demo) return DemoData.allEpisodes().firstOrNull { it.eid != finished.eid && it.eid !in exclude }?.let { NextPicker.Pick(it, NextPicker.Reason.InProgress) }
        val sameShow = runCatching { neighborsInShow(finished) }.getOrDefault(emptyList())
        val history = runCatching {
            val eps = api.history(null).items
            val prog = api.progressWithTime(eps.map { it.eid })
            eps.mapNotNull { e ->
                val (sec, at) = prog[e.eid] ?: return@mapNotNull null
                NextPicker.parseTime(at)?.let { NextPicker.Played(e.copy(progressSec = sec), it) }
            }
        }.getOrDefault(emptyList())
        val fresh = if (!local.autoFresh) emptyList() else runCatching { withProgress(api.inbox(null).items) }.getOrDefault(emptyList())
        return NextPicker.choose(
            finished, sameShow, history, fresh, System.currentTimeMillis(),
            local.autoRejected.toSet(), exclude, local.autoFresh,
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
    fun enqueue(ep: Episode) { local.queue = local.queue.filter { it.eid != ep.eid } + ep }
    fun removeFromQueue(eid: String) { local.queue = local.queue.filter { it.eid != eid } }
    fun moveInQueue(eid: String, delta: Int) {
        val q = local.queue.toMutableList()
        val i = q.indexOfFirst { it.eid == eid }
        val j = i + delta
        if (i < 0 || j !in q.indices) return
        q.add(j, q.removeAt(i))
        local.queue = q
    }
    fun clearQueue() { local.queue = emptyList() }

    companion object {
        const val CACHE_MS = 5 * 60 * 1000L
        /** 够来回切换几个分类、节目，又不会越积越多 */
        const val MAX_CACHED = 40
        private const val RECOMMEND_TARGET = 9
    }
}
