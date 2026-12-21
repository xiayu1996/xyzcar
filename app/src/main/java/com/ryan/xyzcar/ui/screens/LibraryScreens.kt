package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.SearchResult
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Chip
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.PagedBody
import com.ryan.xyzcar.ui.components.PodcastRow
import com.ryan.xyzcar.ui.components.RoundIconButton
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.SectionTitle
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.Swap
import com.ryan.xyzcar.ui.errorText
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class SearchTab(val label: String) { All("综合"), Podcasts("节目"), Episodes("单集") }

internal class SearchState {
    var query by mutableStateOf("")
    var submitted by mutableStateOf("")
    var result by mutableStateOf<SearchResult?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var tab by mutableStateOf(SearchTab.All)
    var recentVersion by mutableStateOf(0)
    var job: Job? = null

    fun search(vm: AppViewModel, scope: CoroutineScope, keyword: String) {
        val k = keyword.trim()
        if (k.isEmpty()) return
        query = k; submitted = k; tab = SearchTab.All
        job?.cancel()
        job = scope.launch {
            loading = true; error = null; result = null
            try {
                result = vm.repo.search(k).first
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is com.ryan.xyzcar.data.api.AuthExpiredException) vm.onAuthExpired()
                error = errorText(e)
            } finally {
                loading = false
                recentVersion++
            }
        }
    }

    fun onQueryChange(value: String) {
        if (value.isBlank()) clear() else query = value
    }

    fun clear() { job?.cancel(); query = ""; submitted = ""; result = null; error = null; loading = false }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, onSearch: () -> Unit, onClear: () -> Unit, modifier: Modifier) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.heightIn(min = Dims.touch).clip(RoundedCornerShape(18.dp)).background(x.fill).padding(start = 22.dp, end = 4.dp),
    ) {
        Icon(Icons.Filled.Search, null, tint = x.sub, modifier = Modifier.size(30.dp))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text("节目名、单集、主播", style = MaterialTheme.typography.titleMedium, color = x.sub)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.titleMedium.copy(color = x.text),
                cursorBrush = SolidColor(x.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        AnimatedVisibility(value.isNotEmpty(), enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
            RoundIconButton(Icons.Filled.Close, "清空", plain = true, tint = x.sub, onClick = onClear)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(vm: AppViewModel) {
    val st = vm.holder("tab:Search:state") { SearchState() }
    val presets = vm.loadHolder("tab:Search:presets") { _ -> vm.repo.searchPresets() }
    LaunchedEffect(Unit) { presets.ensureLoaded() }
    val scope = vm.viewModelScope
    val focus = LocalFocusManager.current
    fun go(k: String) { focus.clearFocus(); st.search(vm, scope, k) }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        SearchField(st.query, { st.onQueryChange(it) }, { go(st.query) }, { st.clear() }, Modifier.weight(1f))
        Spacer(Modifier.width(Dims.gap))
        BigButton("搜索", enabled = st.query.isNotBlank()) { go(st.query) }
    }
    Spacer(Modifier.padding(top = 12.dp))

    val result = st.result
    val phase = when {
        st.loading -> 0
        st.error != null -> 1
        result != null -> 2
        else -> 3
    }
    AnimatedContent(phase, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) }, label = "searchPhase") { p ->
        when (p) {
            0 -> SkeletonRows()
            1 -> ErrorBox(st.error.orEmpty()) { go(st.submitted) }
            2 -> if (result != null) SearchResults(vm, st, result)
            else -> {
                val recent = remember(st.recentVersion) { vm.repo.recentSearches }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (recent.isNotEmpty()) {
                        item { SectionTitle("最近搜索", "清除") { vm.repo.clearRecentSearches(); st.recentVersion++ } }
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                recent.forEach { k -> Chip(k) { go(k) } }
                            }
                        }
                    }
                    val hot = presets.data.orEmpty()
                    if (hot.isNotEmpty()) {
                        item { SectionTitle("大家在搜") }
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                hot.take(12).forEach { k -> Chip(k) { go(k) } }
                            }
                        }
                    }
                    if (recent.isEmpty() && hot.isEmpty() && !presets.loading) item { EmptyBox("输入关键词开始搜索") }
                }
            }
        }
    }
}

private fun LazyListScope.searchPodcastSection(
    podcasts: List<Podcast>,
    words: List<String>,
    onMore: () -> Unit,
    onOpenPodcast: (String) -> Unit,
) {
    item { SectionTitle("相关节目", "更多") { onMore() } }
    items(podcasts, key = { "p-${it.pid}" }) { p ->
        PodcastRow(p, words) { onOpenPodcast(p.pid) }
    }
}

private fun LazyListScope.searchEpisodeSection(
    episodes: List<Episode>,
    playingEid: String?,
    currentEid: String?,
    queuedEids: Set<String>,
    words: List<String>,
    actions: EpisodeActions,
    onMore: () -> Unit,
) {
    if (episodes.isEmpty()) return
    item { SectionTitle("单集", "更多") { onMore() } }
    items(episodes, key = { "e-${it.eid}" }) { ep ->
        EpisodeRow(
            ep,
            onOpen = { actions.open(ep) },
            onPlay = { actions.play(ep) },
            onEnqueue = { actions.enqueue(ep) },
            playing = playingEid == ep.eid,
            currentEid = currentEid,
            highlightWords = words,
            queued = ep.eid in queuedEids,
            onPlayNext = { actions.playNext(ep) },
        )
    }
}

@Composable
private fun SearchResults(vm: AppViewModel, st: SearchState, result: SearchResult) {
    val playingEid by vm.player.playingEid.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()
    val actions = EpisodeActions(vm)
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }
    val words = result.highlight.ifEmpty { listOf(st.submitted) }
    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            SearchTab.entries.forEach { t -> Chip(t.label, selected = st.tab == t) { st.tab = t } }
        }
        AnimatedContent(st.tab, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) }, label = "searchTab") { tab ->
            when (tab) {
                SearchTab.All -> {
                    if (result.podcasts.isEmpty() && result.episodes.isEmpty()) { EmptyBox("没有找到「${st.submitted}」相关内容"); return@AnimatedContent }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        if (maxWidth >= Dims.wide && result.podcasts.isNotEmpty() && result.episodes.isNotEmpty()) {
                            val gap = if (maxWidth < 1120.dp) 20.dp else 32.dp
                            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                LazyColumn(Modifier.weight(0.38f)) {
                                    searchPodcastSection(result.podcasts, words, { st.tab = SearchTab.Podcasts }) { vm.push(Route.PodcastDetail(it)) }
                                }
                                LazyColumn(Modifier.weight(0.62f), contentPadding = PaddingValues(bottom = 24.dp)) {
                                    if (result.episodes.isNotEmpty()) {
                                        searchEpisodeSection(result.episodes, playingEid, currentEid, queuedEids, words, actions) { st.tab = SearchTab.Episodes }
                                    }
                                }
                            }
                        } else {
                            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                                if (result.podcasts.isNotEmpty()) {
                                    searchPodcastSection(result.podcasts, words, { st.tab = SearchTab.Podcasts }) { vm.push(Route.PodcastDetail(it)) }
                                }
                                if (result.episodes.isNotEmpty()) {
                                    searchEpisodeSection(result.episodes, playingEid, currentEid, queuedEids, words, actions) { st.tab = SearchTab.Episodes }
                                }
                            }
                        }
                    }
                }
                SearchTab.Podcasts -> {
                    val h = vm.pagedHolder<Podcast>("tab:Search:p:${st.submitted}", { it.pid }) { key ->
                        val (r, next) = vm.repo.search(st.submitted, "PODCAST", key); Page(r.podcasts, next)
                    }
                    LaunchedEffect(st.submitted) { h.ensureLoaded() }
                    PagedBody(h, "没有找到相关节目") {
                        items(h.items, key = { it.pid }) { p -> PodcastRow(p, words) { vm.push(Route.PodcastDetail(p.pid)) } }
                    }
                }
                SearchTab.Episodes -> {
                    val h = vm.pagedHolder<Episode>("tab:Search:e:${st.submitted}", { it.eid }) { key ->
                        val (r, next) = vm.repo.search(st.submitted, "EPISODE", key); Page(r.episodes, next)
                    }
                    LaunchedEffect(st.submitted) { h.ensureLoaded() }
                    PagedBody(h, "没有找到相关单集") {
                        items(h.items, key = { it.eid }) { ep ->
                            EpisodeRow(
                                ep,
                                onOpen = { actions.open(ep) },
                                onPlay = { actions.play(ep) },
                                onEnqueue = { actions.enqueue(ep) },
                                playing = playingEid == ep.eid,
                                currentEid = currentEid,
                                highlightWords = words,
                                queued = ep.eid in queuedEids,
                                onPlayNext = { actions.playNext(ep) },
                            )
                        }
                    }
                }
            }
        }
    }
}

internal class HistoryState {
    var listeningOnly by mutableStateOf(false)
}

internal fun shouldShowHistoryListeningEmpty(
    listeningOnly: Boolean,
    loadedOnce: Boolean,
    totalItems: Int,
    shownCount: Int,
    loading: Boolean,
    end: Boolean,
    hasError: Boolean,
): Boolean {
    if (!listeningOnly || !loadedOnce || totalItems == 0 || shownCount > 0 || loading || hasError) return false
    val willAutoPage = !end && totalItems < Repository.HISTORY_AUTO_FILL_CAP
    return !willAutoPage
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryListeningEmptyBox(
    loadedCount: Int,
    end: Boolean,
    onShowAll: () -> Unit,
    onLoadMore: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(32.dp),
    ) {
        Text(
            if (end) "暂无正在听的单集" else "已加载的 $loadedCount 条记录中暂无正在听的单集",
            style = MaterialTheme.typography.titleMedium,
            color = Xyz.sub,
        )
        Spacer(Modifier.height(Dims.gap))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Dims.gap, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BigButton("查看全部", onClick = onShowAll)
            if (!end) {
                BigButton("加载更多", secondary = true, onClick = onLoadMore)
            }
        }
    }
}

@Composable
fun HistoryScreen(vm: AppViewModel, onBack: (() -> Unit)?) {
    val h = vm.pagedHolder<Episode>("history:list", { it.eid }) { key -> vm.repo.history(key) }
    val st = vm.holder("history:state") { HistoryState() }
    val historyRevision by vm.player.historyRevision.collectAsState()
    val historySnapshot = rememberEpisodeSnapshot(h.items)
    val historyProgress = vm.holder("history:progress") { RetainedProgress() }
    val relevantProgress = rememberRelevantProgress(
        progressFlow = vm.repo.progressFlow,
        items = historySnapshot,
        retained = historyProgress,
        refreshVersion = h.refreshVersion,
        refreshedGen = h::refreshedGen,
    )
    LaunchedEffect(Unit) { h.ensureLoaded() }
    LaunchedEffect(historyRevision) { if (historyRevision > 0 && h.loadedOnce) h.refreshSilent() }
    val playingEid by vm.player.playingEid.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()
    val actions = EpisodeActions(vm)
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }
    ScreenHeader("收听历史", onBack) {
        RoundIconButton(Icons.Filled.Refresh, "刷新", plain = true, enabled = !h.loading) { h.refresh() }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 8.dp)) {
        Chip("全部", selected = !st.listeningOnly) { st.listeningOnly = false }
        Chip("正在听", selected = st.listeningOnly) { st.listeningOnly = true }
    }
    val shown = remember(historySnapshot, st.listeningOnly, relevantProgress) {
        projectHistoryItems(historySnapshot, st.listeningOnly, relevantProgress)
    }
    LaunchedEffect(st.listeningOnly, shown.size, historySnapshot.size, h.loading, h.end, h.error) {
        if (st.listeningOnly && h.loadedOnce && shown.size < 6 && !h.end && !h.loading && h.error == null && historySnapshot.size < Repository.HISTORY_AUTO_FILL_CAP) {
            val remaining = Repository.HISTORY_AUTO_FILL_CAP - historySnapshot.size
            h.loadMoreBatch { key ->
                vm.repo.historyBatch(key, maxPages = Repository.FILTER_WAVE_PAGES, maxItems = remaining)
            }
        }
    }
    val showListeningEmpty = shouldShowHistoryListeningEmpty(
        listeningOnly = st.listeningOnly,
        loadedOnce = h.loadedOnce,
        totalItems = historySnapshot.size,
        shownCount = shown.size,
        loading = h.loading,
        end = h.end,
        hasError = h.error != null,
    )
    Swap(if (showListeningEmpty) 0 else 1, Modifier.fillMaxSize()) { phase ->
        if (phase == 0) {
            HistoryListeningEmptyBox(
                loadedCount = historySnapshot.size,
                end = h.end,
                onShowAll = { st.listeningOnly = false },
                onLoadMore = { h.loadMore() },
            )
        } else {
            PagedBody(h, "还没有收听记录") {
                items(shown, key = { it.eid }) { ep ->
                    EpisodeRow(
                        ep,
                        onOpen = { actions.open(ep) },
                        onPlay = { actions.play(ep) },
                        onEnqueue = { actions.enqueue(ep) },
                        playing = playingEid == ep.eid,
                        currentEid = currentEid,
                        queued = ep.eid in queuedEids,
                        onPlayNext = { actions.playNext(ep) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
fun QueueScreen(vm: AppViewModel, onBack: (() -> Unit)?) {
    val q by vm.repo.queueFlow.collectAsState()

    ScreenHeader("播放列表", onBack) {
        if (q.isNotEmpty()) BigButton("清空", secondary = true) { vm.clearQueueWithUndo() }
    }
    Swap(if (q.isEmpty()) 0 else 1, Modifier.fillMaxSize()) { phase ->
        if (phase == 0) {
            EmptyBox("暂无待播单集")
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                itemsIndexed(q, key = { _, ep -> ep.eid }) { i, ep ->
                    Box(Modifier.animateItem()) {
                        QueueRow(
                            ep = ep,
                            first = i == 0,
                            onOpen = { vm.push(Route.EpisodeDetail(ep)) },
                            onPlay = { vm.player.playFromQueue(ep) { vm.repo.removeFromQueue(ep.eid) } },
                            onTop = { vm.repo.moveInQueue(ep.eid, -i) },
                            onRemove = { vm.repo.removeFromQueue(ep.eid) },
                            last = i == q.lastIndex,
                            onMoveUp = { vm.repo.moveInQueue(ep.eid, -1) },
                            onMoveDown = { vm.repo.moveInQueue(ep.eid, 1) },
                        )
                    }
                }
            }
        }
    }
}

/** 支持逐格上/下移、移到最前与移除；首尾越界按钮隐藏并占位对齐，窄屏自动折行 */
@Composable
internal fun QueueRow(
    ep: Episode,
    first: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onTop: () -> Unit,
    onRemove: () -> Unit,
    last: Boolean = false,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < QUEUE_ROW_INLINE_MIN
        val x = Xyz
        val tools: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onMoveUp != null) {
                    Box(Modifier.size(Dims.touch)) {
                        androidx.compose.animation.AnimatedVisibility(!first, enter = fadeIn(), exit = fadeOut()) {
                            RoundIconButton(Icons.Filled.KeyboardArrowUp, "上移", size = 56.dp, tint = x.sub, onClick = onMoveUp)
                        }
                    }
                }
                if (onMoveDown != null) {
                    Box(Modifier.size(Dims.touch)) {
                        androidx.compose.animation.AnimatedVisibility(!last, enter = fadeIn(), exit = fadeOut()) {
                            RoundIconButton(Icons.Filled.KeyboardArrowDown, "下移", size = 56.dp, tint = x.sub, onClick = onMoveDown)
                        }
                    }
                }
                Box(Modifier.size(Dims.touch)) {
                    androidx.compose.animation.AnimatedVisibility(!first, enter = fadeIn(), exit = fadeOut()) {
                        RoundIconButton(Icons.Filled.VerticalAlignTop, "移到最前", size = 56.dp, tint = x.sub, onClick = onTop)
                    }
                }
                RoundIconButton(Icons.Filled.Close, "移出播放列表", size = 56.dp, tint = x.sub, onClick = onRemove)
            }
        }
        if (stacked) {
            Column {
                EpisodeRow(ep, onOpen = onOpen, onPlay = onPlay)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { tools() }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { EpisodeRow(ep, onOpen = onOpen, onPlay = onPlay) }
                tools()
            }
        }
    }
}

/** 封面 96 + 标题至少 260 + 播放键 72 + 4 个按钮 312 */
private val QUEUE_ROW_INLINE_MIN = 800.dp
