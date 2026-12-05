package com.ryan.xyzcar.ui.screens

import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.components.SeekBar
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.ryan.xyzcar.ui.components.pressable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.ryan.xyzcar.ui.theme.Accented
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.AutoLoadList
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.SkeletonRows
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.fillMaxHeight
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import androidx.compose.foundation.background
import com.ryan.xyzcar.ui.components.Vinyl
import com.ryan.xyzcar.ui.theme.parseHex
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.ui.components.TranscriptUi
import com.ryan.xyzcar.ui.components.currentLine

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EpisodeScreen(vm: AppViewModel, initial: Episode, onBack: (() -> Unit)?) {
    val h = vm.loadHolder("ep:${initial.eid}") { _ -> vm.repo.episode(initial.eid) }
    LaunchedEffect(initial.eid) { h.ensureLoaded() }
    val ep = h.data?.let { it.copy(progressSec = initial.progressSec) } ?: initial
    val actions = EpisodeActions(vm)
    val ps by vm.player.state.collectAsState()

    Accented(ep.color) {
        Column {
            ScreenHeader("单集详情", onBack)
            // 两栏骨架（照图五）：左栏 = 黑胶头图 + 操作 + 简介；右栏 = 这个节目的集数列表
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(Dims.gapLarge),
            ) {
                LazyColumn(
                    Modifier.weight(1.15f).fillMaxHeight(),
                    // 图二反馈：标题卡、播放按钮、进度条、节目简介全都贴着内容区左沿。
                    // 左栏整体再加 20dp（40px）内边距，卡片和文字都不再顶边。
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 20.dp, end = 20.dp, bottom = 20.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Dims.gapSmall),
                ) {
                    item { EpisodeHero(ep, playing = ps.isPlaying && ps.episode?.eid == ep.eid, vm = vm) }
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Dims.gap), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            BigButton(if (ep.progressSec > 0) "继续播放" else "播放") { actions.play(ep) }
                            BigButton("加入队列", secondary = true) { actions.enqueue(ep) }
                            if (ep.pid.isNotEmpty()) BigButton("查看节目", secondary = true) { vm.push(Route.PodcastDetail(ep.pid)) }
                        }
                    }
                    item { NowPlayingSeek(vm, ep.eid) }
                    item { Shownotes(vm, ep) }
                }
                if (ep.pid.isNotEmpty()) {
                    val eps = vm.pagedHolder<Episode>("pod:${ep.pid}:eps", { it.eid }) { key -> vm.repo.episodes(ep.pid, key) }
                    LaunchedEffect(ep.pid) { eps.ensureLoaded() }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        AutoLoadList(eps.listState, eps.loading && eps.loadedOnce, eps.end, eps::loadMore) {
                            // 标题放进列表里当第一项，避免和列表首行叠在一起被裁掉
                            item("bar") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(top = Dims.gapSmall, bottom = Dims.gapSmall),
                                ) {
                                    Text("节目单集", style = MaterialTheme.typography.titleMedium, color = Xyz.text, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.width(8.dp))
                                    Text("${eps.items.size} 集", style = MaterialTheme.typography.bodySmall, color = Xyz.sub)
                                }
                            }
                            when {
                                !eps.loadedOnce && eps.loading -> item { SkeletonRows() }
                                eps.error != null && eps.items.isEmpty() -> item { ErrorBox(eps.error!!) { eps.refresh() } }
                                eps.loadedOnce && eps.items.isEmpty() -> item { EmptyBox("还没有单集") }
                            }
                            items(eps.items.filter { it.eid != ep.eid }, key = { it.eid }) { e ->
                                val full = if (e.podcastTitle.isEmpty()) e.copy(podcastTitle = ep.podcastTitle, coverUrl = e.coverUrl.ifEmpty { ep.coverUrl }) else e
                                EpisodeRow(
                                    full,
                                    onOpen = { actions.open(full) },
                                    onPlay = { actions.play(full) },
                                    onEnqueue = { actions.enqueue(full) },
                                    showPodcast = false,
                                    playing = ps.episode?.eid == full.eid,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 单独成块，只有这里跟着进度重组 */
@Composable
private fun NowPlayingSeek(vm: AppViewModel, eid: String) {
    val currentEid by vm.player.currentEid.collectAsState()
    AnimatedVisibility(
        currentEid == eid,
        enter = expandVertically(tween(320)) + fadeIn(tween(280)),
        exit = shrinkVertically(tween(280)) + fadeOut(tween(180)),
    ) {
        val ps by vm.player.state.collectAsState()
        Column {
            SeekBar(ps, MaterialTheme.colorScheme.primary, Xyz.fill, vm.player::seekTo)
            Row(Modifier.fillMaxWidth()) {
                val num = MaterialTheme.typography.bodyLarge.merge(NumberStyle)
                Text(Fmt.clock(ps.positionMs), style = num, color = Xyz.sub)
                Spacer(Modifier.weight(1f))
                if (ps.durationMs > 0) Text("-" + Fmt.clock(ps.durationMs - ps.positionMs), style = num, color = Xyz.sub)
            }
        }
    }
}

/** 详情页头图：黑胶大封面 + 标题/来源/时长；正在播放这一集时唱片转起来 */
@Composable
private fun EpisodeHero(ep: Episode, playing: Boolean, vm: AppViewModel) {
    val tint = ep.color?.original?.let(::parseHex) ?: Xyz.accent
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dims.radiusSmall))
            .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.18f), tint.copy(alpha = 0f))))
            // 用户反复提的「详情页卡片内间距」：原来只有上下留白，左右是 0，标题直接顶到卡片边。
            // 现在左右各 28dp、上下 24dp。
            .padding(horizontal = 28.dp, vertical = 24.dp),
    ) {
        Vinyl(ep.coverUrl, ep.podcastTitle, ep.color?.original, playing, 170.dp)
        Spacer(Modifier.height(Dims.gapLarge))
        Text(
            ep.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (ep.podcastTitle.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                ep.podcastTitle,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .pressable(ep.pid.isNotEmpty(), pressedScale = 0.97f) { vm.push(Route.PodcastDetail(ep.pid)) }
                    .padding(vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            listOf(Fmt.minutes(ep.durationSec), Fmt.date(ep.pubDate)).filter { it.isNotEmpty() }.joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun Shownotes(vm: AppViewModel, ep: Episode) {
    Column {
        Text("节目简介", style = MaterialTheme.typography.titleLarge)
        Text("点击时间戳可以跳到对应位置", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        ShownotesView(vm, ep)
    }
}
