package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.theme.Accented
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.errorText
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.components.AutoLoadList
import com.ryan.xyzcar.ui.components.Chip
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.Swap
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

internal class PodcastListState {
    var order by mutableStateOf("desc")
    var unplayedOnly by mutableStateOf(false)
}

internal fun podcastHeaderPhase(hasData: Boolean, loading: Boolean, hasError: Boolean): Int = when {
    hasData -> 0
    loading -> 1
    hasError -> 2
    else -> 3
}

internal fun shouldShowPodcastUnplayedEmpty(
    unplayedOnly: Boolean,
    loadedOnce: Boolean,
    totalItems: Int,
    shownCount: Int,
    loading: Boolean,
    end: Boolean,
    hasError: Boolean,
): Boolean {
    if (!unplayedOnly || !loadedOnce || totalItems == 0 || shownCount > 0 || loading || hasError) return false
    val willAutoPage = !end && totalItems < Repository.PODCAST_AUTO_FILL_CAP
    return !willAutoPage
}

internal fun shouldBlockPodcastAutoLoad(
    unplayedOnly: Boolean,
    totalItems: Int,
    hasError: Boolean,
): Boolean = hasError || (unplayedOnly && totalItems >= Repository.PODCAST_AUTO_FILL_CAP)

internal fun shouldShowPodcastManualLoadMore(
    unplayedOnly: Boolean,
    totalItems: Int,
    shownCount: Int,
    loading: Boolean,
    end: Boolean,
    hasError: Boolean,
): Boolean = unplayedOnly && shownCount > 0 && !loading && !end && !hasError && totalItems >= Repository.PODCAST_AUTO_FILL_CAP

internal fun podcastListStatePhase(
    loadedOnce: Boolean,
    loading: Boolean,
    hasError: Boolean,
    totalItems: Int,
    showUnplayedEmpty: Boolean,
): Int = when {
    !loadedOnce && loading -> 0
    hasError && totalItems == 0 -> 1
    loadedOnce && totalItems == 0 -> 2
    showUnplayedEmpty -> 3
    else -> 4
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PodcastFilterBar(
    order: String,
    unplayedOnly: Boolean,
    onSelectOrder: (String) -> Unit,
    onToggleUnplayed: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = Dims.gap),
    ) {
        Chip("最新", selected = order == "desc") { onSelectOrder("desc") }
        Chip("最早", selected = order == "asc") { onSelectOrder("asc") }
        Chip(
            "只看未听",
            selected = unplayedOnly,
            icon = if (unplayedOnly) Icons.Filled.Check else null,
            onClick = onToggleUnplayed,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastUnplayedEmptyBox(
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
            if (end) "暂无未听单集" else "已加载的 $loadedCount 集均已听完",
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
fun PodcastScreen(vm: AppViewModel, pid: String, onBack: (() -> Unit)?) {
    val st = vm.holder("pod:$pid:state") { PodcastListState() }
    val info = vm.loadHolder("pod:$pid:info") { force -> vm.repo.podcast(pid, force) }
    LaunchedEffect(pid) { info.ensureLoaded() }
    val playingEid by vm.player.playingEid.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()
    val actions = EpisodeActions(vm)
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }

    Accented(info.data?.color) { Column {
    ScreenHeader(info.data?.title ?: "节目", onBack)
    AnimatedContent(
        targetState = st.order,
        transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(150)) },
        label = "podcastOrder",
        modifier = Modifier.weight(1f),
    ) { order ->
        val eps = vm.pagedHolder<Episode>("pod:$pid:eps:$order", { it.eid }) { key ->
            vm.repo.episodes(pid, key, order)
        }
        LaunchedEffect(pid, order) { eps.ensureLoaded() }

        val epsSnapshot = rememberEpisodeSnapshot(eps.items)
        val epsProgress = vm.holder("pod:$pid:eps:$order:progress") { RetainedProgress() }
        val relevantProgress = rememberRelevantProgress(
            progressFlow = vm.repo.progressFlow,
            items = epsSnapshot,
            retained = epsProgress,
            refreshVersion = eps.refreshVersion,
            refreshedGen = eps::refreshedGen,
        )
        val shownEps = remember(epsSnapshot, st.unplayedOnly, relevantProgress, info.data) {
            val withLive = projectPodcastEpisodes(epsSnapshot, relevantProgress, info.data)
            if (st.unplayedOnly) withLive.filter { it.isTodo() } else withLive
        }
        // 只看未听时一页可能大半已听完：自动向后补页，最多到 PODCAST_AUTO_FILL_CAP 集
        LaunchedEffect(order, st.unplayedOnly, shownEps.size, epsSnapshot.size, eps.loading, eps.end, eps.error, eps.loadedOnce) {
            if (st.unplayedOnly && eps.loadedOnce && shownEps.size < 8 && !eps.end && !eps.loading && eps.error == null && epsSnapshot.size < Repository.PODCAST_AUTO_FILL_CAP) {
                eps.loadMore()
            }
        }
        val showUnplayedEmpty = shouldShowPodcastUnplayedEmpty(
            unplayedOnly = st.unplayedOnly,
            loadedOnce = eps.loadedOnce,
            totalItems = epsSnapshot.size,
            shownCount = shownEps.size,
            loading = eps.loading,
            end = eps.end,
            hasError = eps.error != null,
        )
        val blockAutoLoad = shouldBlockPodcastAutoLoad(
            unplayedOnly = st.unplayedOnly,
            totalItems = epsSnapshot.size,
            hasError = eps.error != null,
        )
        val showManualLoadMore = shouldShowPodcastManualLoadMore(
            unplayedOnly = st.unplayedOnly,
            totalItems = epsSnapshot.size,
            shownCount = shownEps.size,
            loading = eps.loading,
            end = eps.end,
            hasError = eps.error != null,
        )
        val listStatePhase = podcastListStatePhase(
            loadedOnce = eps.loadedOnce,
            loading = eps.loading,
            hasError = eps.error != null,
            totalItems = epsSnapshot.size,
            showUnplayedEmpty = showUnplayedEmpty,
        )

        AutoLoadList(
            state = eps.listState,
            loading = eps.loading && eps.loadedOnce,
            end = eps.end,
            onLoadMore = eps::loadMore,
            blocked = blockAutoLoad,
        ) {
            item("header") {
                Swap(podcastHeaderPhase(info.data != null, info.loading, info.error != null)) { phase ->
                    when (phase) {
                        0 -> info.data?.let { PodcastHeader(vm, it) { updated -> info.data = updated } }
                        1 -> PodcastHeaderSkeleton()
                        2 -> info.error?.let { ErrorBox(it) { info.load(true) } }
                        else -> Unit
                    }
                }
            }
            item("filters") {
                PodcastFilterBar(
                    order = st.order,
                    unplayedOnly = st.unplayedOnly,
                    onSelectOrder = { st.order = it },
                    onToggleUnplayed = { st.unplayedOnly = !st.unplayedOnly },
                )
            }
            item("list_state") {
                Swap(listStatePhase, Modifier.animateItem()) { phase ->
                    when (phase) {
                        0 -> SkeletonRows()
                        1 -> ErrorBox(eps.error.orEmpty()) { eps.refresh() }
                        2 -> EmptyBox("还没有单集")
                        3 -> PodcastUnplayedEmptyBox(
                            loadedCount = epsSnapshot.size,
                            end = eps.end,
                            onShowAll = { st.unplayedOnly = false },
                            onLoadMore = { eps.loadMore() },
                        )
                        else -> Unit
                    }
                }
            }
            items(shownEps, key = { it.eid }) { e ->
                EpisodeRow(
                    e,
                    onOpen = { actions.open(e) },
                    onPlay = { actions.play(e) },
                    onEnqueue = { actions.enqueue(e) },
                    onTogglePlayed = { actions.togglePlayed(e) },
                    showPodcast = false,
                    playing = playingEid == e.eid,
                    currentEid = currentEid,
                    queued = e.eid in queuedEids,
                    modifier = Modifier.animateItem(),
                )
            }
            if (showManualLoadMore) {
                item("manual_load_more") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).animateItem(),
                    ) {
                        Text(
                            "已加载 ${epsSnapshot.size} 集",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Xyz.sub,
                        )
                        Spacer(Modifier.height(12.dp))
                        BigButton("加载更多", secondary = true, onClick = { eps.loadMore() })
                    }
                }
            }
            if (eps.error != null && epsSnapshot.isNotEmpty()) item { ErrorBox(eps.error!!) { eps.retry() } }
        }
    }
    } }
}

@Composable
internal fun PodcastHeaderSkeleton() {
    val t = rememberInfiniteTransition(label = "podcastHeaderSkeleton")
    val a by t.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    val c = Xyz.fill
    BoxWithConstraints(Modifier.fillMaxWidth().alpha(a)) {
        val compact = maxWidth < 520.dp
        val coverSize = if (compact) 96.dp else 120.dp
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(coverSize).clip(RoundedCornerShape(Dims.radius)).background(c))
                Spacer(Modifier.width(if (compact) 16.dp else 20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(0.45f).height(24.dp).clip(RoundedCornerShape(6.dp)).background(c))
                    Box(Modifier.fillMaxWidth(0.35f).height(20.dp).clip(RoundedCornerShape(6.dp)).background(c))
                    Box(Modifier.width(148.dp).height(52.dp).clip(RoundedCornerShape(50)).background(c))
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth(0.82f).height(20.dp).clip(RoundedCornerShape(6.dp)).background(c))
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PodcastHeader(vm: AppViewModel, p: Podcast, onUpdated: (Podcast) -> Unit) {
    var descExpanded by remember(p.pid) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 520.dp
        val coverSize = if (compact) 96.dp else 120.dp
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(p.coverUrl, coverSize, title = p.title, color = p.color)
                Spacer(Modifier.width(if (compact) 16.dp else 20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(p.author, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(p.episodeCount.takeIf { it > 0 }?.let { "$it 集" }, p.subscriptionCount.takeIf { it > 0 }?.let { "${Fmt.count(it)} 人订阅" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SubscribeButtons(vm, p, onUpdated)
                }
            }
            if (p.description.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    p.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Xyz.sub,
                    maxLines = if (descExpanded) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .pressable(pressedScale = 0.99f) { descExpanded = !descExpanded }
                        .animateContentSize(tween(240))
                        .padding(vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubscribeButtons(vm: AppViewModel, p: Podcast, onUpdated: (Podcast) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirmUnsub by remember(p.pid, p.subscribed) { mutableStateOf(false) }
    LaunchedEffect(confirmUnsub) {
        if (confirmUnsub) {
            kotlinx.coroutines.delay(3_000L)
            confirmUnsub = false
        }
    }
    fun run(block: suspend () -> Podcast?, fallback: Podcast, onAfter: (Podcast) -> Unit) {
        scope.launch {
            busy = true
            runCatching { block() }
                .onSuccess { updated ->
                    val resolved = updated?.let { u -> u.copy(coverUrl = u.coverUrl.ifEmpty { p.coverUrl }) } ?: fallback
                    onUpdated(resolved)
                    vm.repo.invalidate("pod:${p.pid}")
                    onAfter(resolved)
                }
                .onFailure { vm.player.messages.value = errorText(it) }
            busy = false
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Dims.gap), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val subLabel = when {
            !p.subscribed -> "订阅"
            confirmUnsub -> "确认取消"
            else -> "已订阅"
        }
        BigButton(
            text = subLabel,
            enabled = !busy,
            secondary = p.subscribed && !confirmUnsub,
            containerColor = if (confirmUnsub) MaterialTheme.colorScheme.error.copy(alpha = 0.14f) else null,
            contentColor = if (confirmUnsub) MaterialTheme.colorScheme.error else null,
        ) {
            if (p.subscribed && !confirmUnsub) {
                confirmUnsub = true
                return@BigButton
            }
            confirmUnsub = false
            val nextSubscribed = !p.subscribed
            run(
                block = { vm.repo.setSubscribed(p.pid, nextSubscribed) },
                fallback = p.copy(subscribed = nextSubscribed, starred = false),
            ) {
                if (p.subscribed && !nextSubscribed) vm.player.messages.value = "已取消订阅：${p.title}"
                vm.invalidateSubscriptions()
            }
        }
        if (p.subscribed) {
            BigButton(if (p.starred) "★ 已星标" else "☆ 星标", enabled = !busy, secondary = true) {
                val nextStarred = !p.starred
                run(
                    block = { vm.repo.setStarred(p.pid, nextStarred) },
                    fallback = p.copy(starred = nextStarred),
                ) { resolved ->
                    vm.refreshStarredShow(p.pid, resolved.starred)
                }
            }
        }
    }
}
