package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import com.ryan.xyzcar.ui.components.ChipGroup
import com.ryan.xyzcar.ui.components.rowMotion
import com.ryan.xyzcar.data.DiscoverySection
import com.ryan.xyzcar.ui.components.loadPhase
import com.ryan.xyzcar.ui.components.Swap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.data.CategoryFeed
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.DiscoverMode
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.components.Chip
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.PagedBody
import com.ryan.xyzcar.ui.components.RefreshErrorBanner
import com.ryan.xyzcar.ui.components.RoundIconButton
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.SectionTabHeader
import com.ryan.xyzcar.ui.components.SectionTitle
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal suspend fun runRecommendBatch(
    rec: RecommendState,
    prepend: Boolean,
    fetch: suspend () -> List<Episode>,
    onAuthExpired: () -> Unit,
) {
    if (rec.refreshing || rec.loadingMore) return
    rec.lastBatchPrepend = prepend
    rec.batchError = null
    if (prepend) rec.refreshing = true else rec.loadingMore = true
    try {
        val batch = fetch()
        if (batch.isNotEmpty()) {
            if (prepend) rec.prepended = (batch + rec.prepended).distinctBy { it.eid }.take(MAX_RECOMMEND)
            else rec.appended = (rec.appended + batch).distinctBy { it.eid }.take(MAX_RECOMMEND)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: AccountSwitchedException) {
        return
    } catch (e: Exception) {
        if (e is AuthExpiredException) onAuthExpired()
        rec.batchError = com.ryan.xyzcar.ui.errorText(e)
    } finally {
        rec.refreshing = false
        rec.loadingMore = false
    }
}

internal class DiscoverState {
    var mode by mutableStateOf(DiscoverMode.ForYou)
    var topTab by mutableStateOf(0)
    val categoryGridState = LazyGridState()
    /** 上次加载分类是哪一天，跨天后自动更新 */
    var categoryDay = ""
}

/** 发现页单行工具栏：合并原发现与推荐为「为你推荐 | 热门榜单 | 分类」，移除重复搜索与多余下拉框 */
@Composable
internal fun DiscoverTopBar(
    mode: DiscoverMode,
    refreshing: Boolean,
    onSelectMode: (DiscoverMode) -> Unit,
    onRefresh: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 560.dp
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        ) {
            ChipGroup {
                DiscoverMode.entries.forEach { m ->
                    val label = if (compact) {
                        when (m) {
                            DiscoverMode.ForYou -> "推荐"
                            DiscoverMode.Square -> "榜单"
                            DiscoverMode.Categories -> "分类"
                        }
                    } else m.label
                    Chip(label, selected = mode == m) { onSelectMode(m) }
                }
            }
            Spacer(Modifier.weight(1f))
            val refreshLabel = if (mode == DiscoverMode.ForYou) "换一批" else "刷新"
            // 分类每天自动更新，不需要手动刷新
            AnimatedVisibility(mode != DiscoverMode.Categories, enter = fadeIn(tween(220)), exit = fadeOut(tween(160))) {
                RoundIconButton(Icons.Filled.Refresh, refreshLabel, plain = true, enabled = !refreshing, onClick = onRefresh)
            }
        }
    }
}

/** 合并后的发现页：默认「为你推荐」，页内单行切换「热门榜单（原公共广场）」与「分类」 */
@Composable
fun DiscoverScreen(vm: AppViewModel) {
    val st = vm.holder("tab:Discover:state") { DiscoverState() }
    val rec = vm.holder("tab:Discover:rec") { RecommendState() }
    val forYou = vm.loadHolder("tab:Discover:forYou") { force -> vm.repo.recommend(force) }
    val square = vm.loadHolder("tab:Discover:data") { force -> vm.repo.discoverSquare(force) }
    val cats = vm.loadHolder("tab:Discover:cats") { force -> vm.repo.categoryEntries(force) }
    val playingEid by vm.player.playingEid.collectAsState()
    val actions = EpisodeActions(vm)

    LaunchedEffect(st.mode) {
        when (st.mode) {
            DiscoverMode.ForYou -> forYou.ensureLoaded()
            DiscoverMode.Square -> square.ensureLoaded()
            DiscoverMode.Categories -> {
                val today = CategoryFeed.day()
                if (st.categoryDay != today && cats.data != null) cats.refreshSilent() else cats.ensureLoaded()
                st.categoryDay = today
            }
        }
    }

    fun fetchRecommendBatch(prepend: Boolean) {
        if (rec.refreshing || rec.loadingMore) return
        vm.uiScope.launch {
            runRecommendBatch(
                rec = rec,
                prepend = prepend,
                fetch = { vm.repo.refreshRecommendBatch() },
                onAuthExpired = vm::onAuthExpired,
            )
        }
    }

    val refreshing = when (st.mode) {
        DiscoverMode.ForYou -> forYou.loading || rec.refreshing || rec.loadingMore
        DiscoverMode.Square -> square.loading
        DiscoverMode.Categories -> cats.loading
    }

    Column(Modifier.fillMaxSize()) {
        DiscoverTopBar(
            mode = st.mode,
            refreshing = refreshing,
            onSelectMode = { st.mode = it },
            onRefresh = {
                when (st.mode) {
                    DiscoverMode.ForYou -> if (forYou.data == null) forYou.load(true) else fetchRecommendBatch(prepend = true)
                    DiscoverMode.Square -> square.load(true)
                    DiscoverMode.Categories -> cats.load(true)
                }
            },
        )

        AnimatedContent(
            targetState = st.mode,
            transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(150)) },
            label = "discoverMode",
            modifier = Modifier.weight(1f),
        ) { mode ->
            when (mode) {
                DiscoverMode.ForYou -> ForYouBody(
                    vm = vm,
                    h = forYou,
                    st = rec,
                    onLoadMore = { fetchRecommendBatch(prepend = false) },
                    onRetryBatch = { fetchRecommendBatch(prepend = rec.lastBatchPrepend) },
                )
                DiscoverMode.Square -> DiscoverSquareBody(vm, square, st, playingEid, actions)
                DiscoverMode.Categories -> {
                    val list = cats.data.orEmpty()
                    Column(Modifier.fillMaxSize()) {
                        RefreshErrorBanner(
                            message = cats.error.takeIf { cats.data != null },
                            onRetry = { cats.load(true) },
                            retrying = cats.loading,
                        )
                        Swap(
                            loadPhase(cats.data == null && cats.loading, cats.data == null && cats.error != null, cats.data != null && list.isEmpty()),
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        ) { phase ->
                            when (phase) {
                                0 -> CategoryGridSkeleton()
                                1 -> ErrorBox(cats.error.orEmpty()) { cats.load(true) }
                                2 -> EmptyBox("暂时没有分类内容")
                                else -> CategoryGrid(list, state = st.categoryGridState) { c -> vm.push(Route.CategoryDetail(c)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverSquareBody(
    vm: AppViewModel,
    h: com.ryan.xyzcar.ui.LoadHolder<List<DiscoverySection>>,
    st: DiscoverState,
    playingEid: String?,
    actions: EpisodeActions,
) {
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }
    Column(Modifier.fillMaxSize()) {
        RefreshErrorBanner(
            message = h.error.takeIf { h.data != null },
            onRetry = { h.load(true) },
            retrying = h.loading,
        )
        LazyColumn(state = h.listState, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.weight(1f).fillMaxWidth()) {
            val sections = h.data
            val phase = loadPhase(sections == null && h.loading, sections == null && h.error != null, sections != null && sections.isEmpty())
            if (phase < 3) item("state") {
                Swap(phase, rowMotion()) { p ->
                    when (p) {
                        0 -> SkeletonRows()
                        1 -> ErrorBox(h.error.orEmpty()) { h.load(true) }
                        else -> EmptyBox("暂时没有广场内容")
                    }
                }
            }
            val tops = sections.orEmpty().filter { it.topCategory.isNotEmpty() && it.episodes.isNotEmpty() }
            var topsShown = false
            sections?.forEachIndexed { i, sec ->
                if (sec.topCategory.isNotEmpty()) {
                    if (!topsShown && tops.isNotEmpty()) {
                        topsShown = true
                        item("tops") {
                            TopListsBlock(
                                modifier = rowMotion(),
                                tops = tops,
                                selected = st.topTab,
                                onSelect = { st.topTab = it },
                                playingEid = playingEid,
                                queuedEids = queuedEids,
                                onOpen = actions::open,
                                onPlay = actions::play,
                            ) { t -> vm.push(Route.TopListRoute(t.topCategory, t.title)) }
                        }
                    }
                    return@forEachIndexed
                }
                item("sec-$i-title") {
                    Box(rowMotion()) {
                        if (sec.title == "编辑精选") SectionTitle(sec.title, "全部") { vm.push(Route.EditorPicks) }
                        else SectionTitle(sec.title)
                    }
                }
                if (sec.podcasts.isNotEmpty()) item("sec-$i-pods") { PodcastCards(sec.podcasts) { vm.push(Route.PodcastDetail(it.pid)) } }
                if (sec.episodes.isNotEmpty()) {
                    item("sec-$i-pager") {
                        Box(rowMotion()) { EpisodePager(sec.episodes, playingEid, actions::open, actions::play, queuedEids = queuedEids) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TopListsBlock(
    tops: List<DiscoverySection>,
    selected: Int,
    onSelect: (Int) -> Unit,
    playingEid: String?,
    onOpen: (Episode) -> Unit,
    onPlay: (Episode) -> Unit,
    modifier: Modifier = Modifier,
    queuedEids: Set<String> = emptySet(),
    onOpenFull: (DiscoverySection) -> Unit,
) {
    val sel = selected.coerceIn(0, tops.lastIndex)
    val cur = tops[sel]
    Column(modifier) {
        SectionTabHeader(
            tabs = tops.map { it.title },
            selected = sel,
            onSelect = onSelect,
            action = "完整榜单",
            onAction = { onOpenFull(cur) },
        )
        AnimatedContent(
            sel,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { dir * it / 5 } + fadeIn(tween(300))) togetherWith
                    (slideOutHorizontally(tween(340, easing = FastOutSlowInEasing)) { -dir * it / 5 } + fadeOut(tween(180)))
            },
            label = "topTab",
        ) { i ->
            // 刷新后榜单变少时，退场中的旧页可能拿到越界的序号
            tops.getOrNull(i)?.let { EpisodePager(it.episodes, playingEid, onOpen, onPlay, ranked = true, queuedEids = queuedEids) }
        }
    }
}

internal fun episodeColumns(widthDp: Float): Int = when {
    widthDp >= 1760f -> 3
    widthDp >= 880f -> 2
    else -> 1
}

/** 一屏只放整数列：露出下一列半截时只剩一排播放键，像每集有两个播放键 */
@Composable
fun EpisodePager(
    eps: List<Episode>,
    playingEid: String?,
    onOpen: (Episode) -> Unit,
    onPlay: (Episode) -> Unit,
    ranked: Boolean = false,
    queuedEids: Set<String> = emptySet(),
) {
    val cols = remember(eps) { eps.chunked(3) }
    val state = rememberLazyListState()
    val gap = 28.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val perScreen = episodeColumns(maxWidth.value)
        val colWidth = (maxWidth - gap * (perScreen - 1)) / perScreen
        Column {
            LazyRow(state = state, flingBehavior = rememberSnapFlingBehavior(state), horizontalArrangement = Arrangement.spacedBy(gap)) {
                items(cols.size) { c ->
                    Column(Modifier.width(colWidth)) {
                        cols[c].forEachIndexed { r, ep ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (ranked) {
                                    val n = c * 3 + r + 1
                                    Text(
                                        "$n", style = MaterialTheme.typography.titleLarge, color = if (n <= 3) Xyz.accent else Xyz.sub,
                                        modifier = Modifier.width(44.dp),
                                    )
                                }
                                EpisodeRow(ep, onOpen = { onOpen(ep) }, onPlay = { onPlay(ep) }, playing = playingEid == ep.eid, queued = ep.eid in queuedEids, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            val pages = (cols.size - perScreen + 1).coerceAtLeast(1)
            if (pages > 1) {
                val current by remember(state, pages) {
                    derivedStateOf { if (state.canScrollForward) state.firstVisibleItemIndex.coerceAtMost(pages - 1) else pages - 1 }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    repeat(pages) { i ->
                        val on = i == current
                        val w by animateDpAsState(if (on) 22.dp else 8.dp, label = "dotW")
                        val c by animateColorAsState(if (on) Xyz.accent else Xyz.border, label = "dotC")
                        Box(Modifier.width(w).height(8.dp).clip(CircleShape).background(c))
                    }
                }
            }
        }
    }
}

@Composable
fun PodcastCards(pods: List<Podcast>, onOpen: (Podcast) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        items(pods, key = { it.pid }) { p ->
            Column(Modifier.width(176.dp).clip(RoundedCornerShape(Dims.radius)).pressable { onOpen(p) }.padding(4.dp)) {
                Cover(p.coverUrl, 168.dp, title = p.title, color = p.color)
                Spacer(Modifier.height(10.dp))
                Text(p.title, style = MaterialTheme.typography.titleSmall, color = Xyz.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun EpisodeListScreen(vm: AppViewModel, title: String, onBack: (() -> Unit)?, holderKey: String, load: suspend (Boolean) -> List<Episode>) {
    val h = vm.loadHolder(holderKey, load)
    LaunchedEffect(holderKey) { h.ensureLoaded() }
    val playingEid by vm.player.playingEid.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()
    val actions = EpisodeActions(vm)
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title, onBack) {
            RoundIconButton(Icons.Filled.Refresh, "刷新", plain = true, enabled = !h.loading) { h.load(true) }
        }
        RefreshErrorBanner(
            message = h.error.takeIf { h.data != null },
            onRetry = { h.load(true) },
            retrying = h.loading,
        )
        val list = h.data.orEmpty()
        Swap(
            loadPhase(h.data == null && h.loading, h.data == null && h.error != null, list.isEmpty()),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { phase -> when (phase) {
            0 -> SkeletonRows()
            1 -> ErrorBox(h.error.orEmpty()) { h.load(true) }
            2 -> EmptyBox("暂时没有内容")
            else -> LazyColumn(state = h.listState, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                items(list.size, key = { list[it].eid }) { i ->
                    val ep = list[i]
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = rowMotion()) {
                        Text(
                            "${i + 1}", style = MaterialTheme.typography.titleLarge, color = if (i < 3) Xyz.accent else Xyz.sub,
                            modifier = Modifier.width(56.dp),
                        )
                        EpisodeRow(
                            ep,
                            onOpen = { actions.open(ep) },
                            onPlay = { actions.play(ep) },
                            onEnqueue = { actions.toggleQueued(ep) },
                            playing = playingEid == ep.eid,
                            currentEid = currentEid,
                            queued = ep.eid in queuedEids,
                        )
                    }
                }
            }
        } }
    }
}

@Composable
fun TopListScreen(vm: AppViewModel, category: String, title: String, onBack: (() -> Unit)?) =
    EpisodeListScreen(vm, title, onBack, "top:$category:data") { force -> vm.repo.topList(category, force).episodes }

@Composable
fun EditorPicksScreen(vm: AppViewModel, onBack: (() -> Unit)?) {
    val h = vm.pagedHolder<Episode>("picks:data", { it.eid }) { key -> vm.repo.editorPicks(key) }
    LaunchedEffect(Unit) { h.ensureLoaded() }
    val playingEid by vm.player.playingEid.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()
    val actions = EpisodeActions(vm)
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }
    ScreenHeader("编辑精选", onBack)
    PagedBody(h, "暂时没有内容") {
        items(h.items, key = { it.eid }) { ep ->
            EpisodeRow(
                ep,
                onOpen = { actions.open(ep) },
                onPlay = { actions.play(ep) },
                onEnqueue = { actions.toggleQueued(ep) },
                playing = playingEid == ep.eid,
                currentEid = currentEid,
                queued = ep.eid in queuedEids,
                modifier = rowMotion(),
            )
        }
    }
}
