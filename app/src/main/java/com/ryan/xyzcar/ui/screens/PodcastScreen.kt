package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.components.AutoLoadList
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.Swap
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

internal fun podcastHeaderPhase(hasData: Boolean, loading: Boolean, hasError: Boolean): Int = when {
    hasData -> 0
    loading -> 1
    hasError -> 2
    else -> 3
}

@Composable
fun PodcastScreen(vm: AppViewModel, pid: String, onBack: (() -> Unit)?) {
    val info = vm.loadHolder("pod:$pid:info") { force -> vm.repo.podcast(pid, force) }
    val eps = vm.pagedHolder<Episode>("pod:$pid:eps", { it.eid }) { key -> vm.repo.episodes(pid, key) }
    LaunchedEffect(pid) { info.ensureLoaded(); eps.ensureLoaded() }
    val playingEid by vm.player.playingEid.collectAsState()
    val liveProgress by vm.repo.progressFlow.collectAsState()
    val actions = EpisodeActions(vm)
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }

    Accented(info.data?.color) { Column {
    ScreenHeader(info.data?.title ?: "节目", onBack)
    AutoLoadList(eps.listState, eps.loading && eps.loadedOnce, eps.end, eps::loadMore) {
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
        when {
            !eps.loadedOnce && eps.loading -> item { SkeletonRows() }
            eps.error != null && eps.items.isEmpty() -> item { ErrorBox(eps.error!!) { eps.refresh() } }
            eps.loadedOnce && eps.items.isEmpty() -> item { EmptyBox("还没有单集") }
        }
        items(eps.items, key = { it.eid }) { raw ->
            val ep = raw.withLiveProgress(liveProgress)
            val e = if (ep.podcastTitle.isEmpty()) ep.copy(podcastTitle = info.data?.title.orEmpty(), coverUrl = ep.coverUrl.ifEmpty { info.data?.coverUrl.orEmpty() }, color = ep.color ?: info.data?.color) else ep
            EpisodeRow(
                e, onOpen = { actions.open(e) }, onPlay = { actions.play(e) },
                onEnqueue = { actions.enqueue(e) }, showPodcast = false, playing = playingEid == e.eid,
                queued = e.eid in queuedEids, onPlayNext = { actions.playNext(e) },
            )
        }
        if (eps.error != null && eps.items.isNotEmpty()) item { ErrorBox(eps.error!!) { eps.retry() } }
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
        val coverSize = if (compact) 112.dp else 168.dp
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(coverSize).clip(RoundedCornerShape(Dims.radius)).background(c))
                Spacer(Modifier.width(if (compact) 16.dp else 24.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(0.45f).height(24.dp).clip(RoundedCornerShape(6.dp)).background(c))
                    Box(Modifier.fillMaxWidth(0.35f).height(20.dp).clip(RoundedCornerShape(6.dp)).background(c))
                    Box(Modifier.width(148.dp).height(52.dp).clip(RoundedCornerShape(50)).background(c))
                }
            }
            Spacer(Modifier.height(Dims.gap))
            Box(Modifier.fillMaxWidth(0.92f).height(20.dp).clip(RoundedCornerShape(6.dp)).background(c))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.65f).height(20.dp).clip(RoundedCornerShape(6.dp)).background(c))
            Spacer(Modifier.height(Dims.gap))
        }
    }
}

@Composable
private fun PodcastHeader(vm: AppViewModel, p: Podcast, onUpdated: (Podcast) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 520.dp
        val coverSize = if (compact) 112.dp else 168.dp
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(p.coverUrl, coverSize, title = p.title, color = p.color)
                Spacer(Modifier.width(if (compact) 16.dp else 24.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p.author, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(p.episodeCount.takeIf { it > 0 }?.let { "$it 集" }, p.subscriptionCount.takeIf { it > 0 }?.let { "${Fmt.count(it)} 人订阅" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SubscribeButtons(vm, p, onUpdated)
                }
            }
            if (p.description.isNotEmpty()) {
                Spacer(Modifier.height(Dims.gap))
                Text(p.description, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(Dims.gap))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubscribeButtons(vm: AppViewModel, p: Podcast, onUpdated: (Podcast) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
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
        BigButton(if (p.subscribed) "已订阅 · 点击取消" else "订阅", enabled = !busy, secondary = p.subscribed) {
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
