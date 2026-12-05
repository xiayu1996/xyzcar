package com.ryan.xyzcar.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.theme.Accented
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.components.AutoLoadList
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.SkeletonRows
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.components.McIcons
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.parseHex
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign

@Composable
fun PodcastScreen(vm: AppViewModel, pid: String, onBack: (() -> Unit)?) {
    val info = vm.loadHolder("pod:$pid:info") { force -> vm.repo.podcast(pid, force) }
    val eps = vm.pagedHolder<Episode>("pod:$pid:eps", { it.eid }) { key -> vm.repo.episodes(pid, key) }
    LaunchedEffect(pid) { info.ensureLoaded(); eps.ensureLoaded() }
    val currentEid by vm.player.currentEid.collectAsState()
    val actions = EpisodeActions(vm)
    // 选集排序：接口顺序是「新 → 旧」，点一下翻成「旧 → 新」
    var oldestFirst by remember(pid) { mutableStateOf(false) }

    Accented(info.data?.color) {
        Column {
            // 骨架照车机版喜马拉雅：顶部只有一个返回箭头，标题让给下方 hero 区
            ScreenHeader("", onBack)
            AutoLoadList(eps.listState, eps.loading && eps.loadedOnce, eps.end, eps::loadMore) {
                item("hero") {
                    info.data?.let { p ->
                        PodcastHero(vm, p, { updated -> info.data = updated }, onPlayFirst = {
                            eps.items.firstOrNull()?.let { actions.play(it) }
                        })
                    } ?: info.error?.let { ErrorBox(it) { info.load(true) } }
                }
                item("bar") {
                    EpisodeBar(count = eps.items.size, oldestFirst = oldestFirst) { oldestFirst = !oldestFirst }
                }
                when {
                    !eps.loadedOnce && eps.loading -> item { SkeletonRows() }
                    eps.error != null && eps.items.isEmpty() -> item { ErrorBox(eps.error!!) { eps.refresh() } }
                    eps.loadedOnce && eps.items.isEmpty() -> item { EmptyBox("还没有单集") }
                }
                val ordered = if (oldestFirst) eps.items.reversed() else eps.items
                itemsIndexed(ordered, key = { _, ep -> ep.eid }) { i, ep ->
                    val e = if (ep.podcastTitle.isEmpty()) ep.copy(podcastTitle = info.data?.title.orEmpty(), coverUrl = ep.coverUrl.ifEmpty { info.data?.coverUrl.orEmpty() }, color = ep.color ?: info.data?.color) else ep
                    EpisodeRow(
                        e, onOpen = { actions.open(e) }, onPlay = { actions.play(e) },
                        onEnqueue = { actions.enqueue(e) }, showPodcast = false,
                        playing = currentEid == e.eid, index = i + 1,
                    )
                }
                if (eps.error != null && eps.items.isNotEmpty()) item { ErrorBox(eps.error!!) { eps.retry() } }
            }
        }
    }
}

/**
 * 节目头 = 车机版喜马拉雅的骨架：左边一张方封面，右边标题 + 作者 + 播放/订阅/集数数据 + 主次按钮。
 * 配色和圆角沿用本 App 的暖白 + 淡灰，不跟截图里的红。
 */
@Composable
private fun PodcastHero(vm: AppViewModel, p: Podcast, onUpdated: (Podcast) -> Unit, onPlayFirst: () -> Unit) {
    val ps by vm.player.state.collectAsState()
    val x = Xyz
    val tint = p.color?.original?.let(::parseHex) ?: Xyz.accent

    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dims.radius))
            .background(Brush.horizontalGradient(listOf(tint.copy(alpha = 0.14f), tint.copy(alpha = 0f))))
            // 图一反馈：封面贴住内容区左沿。这里左右各留 20dp（40px），封面不再贴边。
            .padding(horizontal = 20.dp, vertical = Dims.gapLarge),
    ) {
        Cover(p.coverUrl, 150.dp, title = p.title, color = p.color, radius = 16.dp)
        Spacer(Modifier.width(Dims.gapLarge))
        Column(Modifier.weight(1f)) {
            Text(
                p.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = x.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (p.author.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(McIcons.user, null, tint = x.sub, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(p.author, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(Dims.gapLarge)) {
                if (p.subscriptionCount > 0) Stat("订阅量", Fmt.count(p.subscriptionCount))
                if (p.episodeCount > 0) Stat("连载集数", "${p.episodeCount}")
            }
            Spacer(Modifier.height(14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dims.gap),
            ) {
                val playingThis = ps.isPlaying && ps.episode?.pid == p.pid
                BigButton(if (playingThis) "正在播放" else "继续播放", tinted = true) {
                    if (ps.episode != null) vm.player.togglePlay() else onPlayFirst()
                }
                SubscribeButtons(vm, p, onUpdated)
            }
            if (p.description.isNotEmpty()) {
                Spacer(Modifier.height(Dims.gapSmall))
                Text(
                    p.description, style = MaterialTheme.typography.bodySmall,
                    color = x.sub, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Xyz.sub)
        Spacer(Modifier.width(6.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = Xyz.text, fontWeight = FontWeight.SemiBold)
    }
}

/** 选集条：左侧「选集 / n 集」，右侧可点排序（从新到旧 ⇄ 从旧到新） */
@Composable
private fun EpisodeBar(count: Int, oldestFirst: Boolean, onToggle: () -> Unit) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = Dims.gapLarge, bottom = Dims.gapSmall),
    ) {
        Icon(McIcons.list, null, tint = x.sub, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(8.dp))
        Text("选集", style = MaterialTheme.typography.titleMedium, color = x.text, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Text("$count 集", style = MaterialTheme.typography.bodySmall, color = x.sub)
        Spacer(Modifier.weight(1f))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = Dims.touch)
                .clip(RoundedCornerShape(Dims.radiusPill))
                .pressable(pressedScale = 0.94f) { onToggle() }
                .padding(horizontal = 16.dp),
        ) {
            Text(
                if (oldestFirst) "从旧到新" else "从新到旧",
                style = MaterialTheme.typography.labelLarge, color = x.sub,
            )
            Spacer(Modifier.width(6.dp))
            Icon(McIcons.sync, null, tint = x.sub, modifier = Modifier.size(22.dp))
        }
    }
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubscribeButtons(vm: AppViewModel, p: Podcast, onUpdated: (Podcast) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun run(block: suspend () -> Podcast?, fallback: Podcast) {
        scope.launch {
            busy = true
            runCatching { block() }
                .onSuccess { updated ->
                    onUpdated(updated?.let { u -> u.copy(coverUrl = u.coverUrl.ifEmpty { p.coverUrl }) } ?: fallback)
                    vm.repo.invalidate("pod:${p.pid}")
                    if (p.subscribed && fallback.subscribed != p.subscribed) vm.player.messages.value = "已取消订阅：${p.title}"
                    vm.dropHolder("subs-shows:list")
                }
                .onFailure { vm.player.messages.value = errorText(it) }
            busy = false
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Dims.gap), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BigButton(if (p.subscribed) "已订阅 · 点击取消" else "订阅", enabled = !busy, secondary = p.subscribed) {
            run({ vm.repo.setSubscribed(p.pid, !p.subscribed) }, p.copy(subscribed = !p.subscribed, starred = false))
        }
        if (p.subscribed) {
            BigButton(if (p.starred) "★ 已星标" else "☆ 星标", enabled = !busy, secondary = true) {
                run({ vm.repo.setStarred(p.pid, !p.starred) }, p.copy(starred = !p.starred))
            }
        }
    }
}
