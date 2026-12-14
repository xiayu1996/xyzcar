package com.ryan.xyzcar.ui.screens

import com.ryan.xyzcar.ui.components.loadPhase
import com.ryan.xyzcar.ui.components.Swap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.PagedHolder
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Chip
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.RoundIconButton
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

private enum class SubsFilter(val label: String) {
    Todo("未听 + 在听"),
    Listening("正在听"),
    All("全部"),
}

private class SubsState {
    var filter by mutableStateOf(SubsFilter.Todo)
    var offline by mutableStateOf(false)
    var force = false
}

@Composable
fun <T> AutoLoadGrid(
    h: PagedHolder<T>,
    state: LazyGridState,
    minCell: androidx.compose.ui.unit.Dp,
    horizontalGap: androidx.compose.ui.unit.Dp = 28.dp,
    verticalGap: androidx.compose.ui.unit.Dp = 0.dp,
    content: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit,
) {
    val nearEnd by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, h.loading, h.end, h.error) { if (nearEnd && !h.loading && !h.end && h.error == null) h.loadMore() }
    LazyVerticalGrid(
        state = state,
        columns = GridCells.Adaptive(minCell),
        horizontalArrangement = Arrangement.spacedBy(horizontalGap),
        verticalArrangement = Arrangement.spacedBy(verticalGap),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        content()
        if (h.loading && h.loadedOnce) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Xyz.accent) }
        }
        if (h.error != null && h.items.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { ErrorBox(h.error!!) { h.retry() } }
    }
}

@Composable
fun SubscriptionsScreen(vm: AppViewModel) {
    val st = vm.holder("tab:Subscriptions:state") { SubsState() }
    val h = vm.pagedHolder<Episode>("tab:Subscriptions:inbox", { it.eid }) { key ->
        vm.repo.inbox(key, st.force).also { st.force = false }
    }
    val listening = vm.loadHolder("tab:Subscriptions:listening") { force -> vm.repo.listeningNow(force) }
    val syncVersion by vm.player.syncVersion.collectAsState()
    val liveProgress by vm.repo.progressFlow.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()
    val playingEid by vm.player.playingEid.collectAsState()

    LaunchedEffect(Unit) { h.ensureLoaded() }
    LaunchedEffect(st.filter) {
        if (st.filter == SubsFilter.Listening) listening.ensureLoaded()
    }
    // 回到前台 / 登录 / 切账号 / 网络恢复完成多端同步后，静默刷新最新列表与进度
    LaunchedEffect(syncVersion) {
        if (syncVersion > 0) {
            if (h.loadedOnce) { st.force = true; h.refreshSilent() }
            if (listening.data != null || st.filter == SubsFilter.Listening) listening.refreshSilent()
        }
    }

    val actions = EpisodeActions(vm)
    val inboxGrid = remember { LazyGridState() }
    val listeningGrid = remember { LazyGridState() }

    val refreshing = if (st.filter == SubsFilter.Listening) listening.loading else h.loading
    ScreenHeader("更新", onBack = null) {
        RoundIconButton(Icons.Filled.Refresh, "刷新", plain = true, enabled = !refreshing) {
            if (st.filter == SubsFilter.Listening) {
                listening.load(force = true)
            } else {
                st.force = true
                h.refresh()
            }
        }
        BigButton("我的订阅", tinted = true, icon = Icons.Filled.Layers) { vm.push(Route.SubsShows) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 8.dp)) {
        SubsFilter.entries.forEach { f ->
            Chip(f.label, selected = st.filter == f) { st.filter = f }
        }
    }

    val inboxWithLive = h.items.map { it.withLiveProgress(liveProgress) }
    val shownInbox = if (st.filter == SubsFilter.Todo) inboxWithLive.filter { it.isTodo() } else inboxWithLive
    // 只看未听时一页可能大半已听完：不满一屏就再拉一页，最多到 100 集
    LaunchedEffect(st.filter, shownInbox.size, h.loading, h.end) {
        if (st.filter == SubsFilter.Todo && h.loadedOnce && shownInbox.size < 8 && !h.end && !h.loading && h.error == null && h.items.size < 100) h.loadMore()
    }

    AnimatedContent(
        targetState = st.filter == SubsFilter.Listening,
        transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(150)) },
        label = "subsMode",
    ) { isListeningTab ->
        if (isListeningTab) {
            val remoteList = listening.data.orEmpty().map { it.withLiveProgress(liveProgress) }
            val currentEp = currentEid?.let {
                val snap = vm.player.state.value
                snap.episode?.takeIf { e -> e.eid == it }?.let { ep ->
                    val sec = (snap.positionMs / 1000).toInt().coerceAtLeast(ep.progressSec)
                    ep.copy(progressSec = sec).withLiveProgress(liveProgress)
                }
            }
            val merged = buildList {
                if (currentEp != null && currentEp.progressSec > 0 && currentEp.isTodo()) add(currentEp)
                remoteList.forEach { ep ->
                    if (ep.progressSec > 0 && ep.isTodo() && none { it.eid == ep.eid }) add(ep)
                }
            }
            Swap(loadPhase(listening.data == null && listening.loading, listening.error != null && merged.isEmpty(), listening.data != null && merged.isEmpty())) { phase ->
                when (phase) {
                    0 -> SkeletonRows()
                    1 -> ErrorBox(listening.error.orEmpty()) { listening.load(force = true) }
                    2 -> EmptyBox("暂无正在听的单集")
                    else -> LazyVerticalGrid(
                        state = listeningGrid,
                        columns = GridCells.Adaptive(560.dp),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(merged, key = { it.eid }) { ep ->
                            EpisodeRow(
                                ep, onOpen = { actions.open(ep) }, onPlay = { actions.play(ep) }, onEnqueue = { actions.enqueue(ep) },
                                playing = playingEid == ep.eid, modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        } else {
            Swap(loadPhase(!h.loadedOnce && h.loading, h.error != null && h.items.isEmpty(), h.loadedOnce && h.items.isEmpty())) { phase ->
                when (phase) {
                    0 -> SkeletonRows()
                    1 -> ErrorBox(h.error.orEmpty()) { h.refresh() }
                    2 -> EmptyBox("暂无更新")
                    else -> AutoLoadGrid(h, inboxGrid, 560.dp) {
                        if (shownInbox.isEmpty() && h.end) item(span = { GridItemSpan(maxLineSpan) }) { EmptyBox("暂无未听单集") }
                        items(shownInbox, key = { it.eid }) { ep ->
                            EpisodeRow(
                                ep, onOpen = { actions.open(ep) }, onPlay = { actions.play(ep) }, onEnqueue = { actions.enqueue(ep) },
                                playing = playingEid == ep.eid, modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 顺序沿用服务端：按最新单集时间（和官方一致） */
@Composable
fun SubsShowsScreen(vm: AppViewModel, onBack: (() -> Unit)?) {
    val st = vm.holder("subs-shows:state") { SubsState() }
    val h = vm.pagedHolder<Podcast>("subs-shows:list", { it.pid }) { key ->
        if (key == null) {
            val first = vm.repo.subscriptionsFirstPage(st.force)
            st.force = false
            st.offline = first.fromDisk
            Page(first.items, first.loadMoreKey)
        } else {
            val more = vm.repo.subscriptionsMore(key, emptySet())
            Page(more.items, more.loadMoreKey)
        }
    }
    LaunchedEffect(Unit) { h.ensureLoaded() }
    val grid = remember { LazyGridState() }
    val x = Xyz

    ScreenHeader("我的订阅", onBack) {
        RoundIconButton(Icons.Filled.Refresh, "刷新", plain = true, enabled = !h.loading) { st.force = true; h.refresh() }
    }
    Text(
        if (h.loadedOnce) "${h.items.size}${if (h.end) "" else "+"} 个订阅" else "",
        style = MaterialTheme.typography.bodyMedium, color = x.sub, modifier = Modifier.padding(bottom = 12.dp),
    )
    AnimatedVisibility(st.offline) {
        Text("当前离线，显示上次缓存", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 8.dp))
    }
    Swap(loadPhase(!h.loadedOnce && h.loading, h.error != null && h.items.isEmpty(), h.loadedOnce && h.items.isEmpty())) { phase -> when (phase) {
        0 -> SkeletonRows()
        1 -> ErrorBox(h.error.orEmpty()) { h.refresh() }
        2 -> EmptyBox("还没有订阅节目")
        else -> AutoLoadGrid(h, grid, 180.dp) {
            items(h.items, key = { it.pid }) { p ->
                Column(
                    Modifier
                        .animateItem()
                        .padding(bottom = 20.dp)
                        .clip(RoundedCornerShape(Dims.radius))
                        .pressable { vm.push(Route.PodcastDetail(p.pid)) }
                        .padding(4.dp),
                ) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        Cover(p.coverUrl, maxWidth, title = p.title, color = p.color)
                        if (p.starred) Icon(Icons.Filled.Star, "星标", tint = x.accent, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(p.title, style = MaterialTheme.typography.titleSmall, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Fmt.date(p.latestEpisodePubDate).takeIf { it.isNotEmpty() }?.let {
                        Text("$it 更新", style = MaterialTheme.typography.bodySmall, color = x.sub, maxLines = 1)
                    }
                }
            }
        }
    } }
}
