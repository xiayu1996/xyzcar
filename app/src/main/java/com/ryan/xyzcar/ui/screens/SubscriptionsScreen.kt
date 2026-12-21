package com.ryan.xyzcar.ui.screens

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.SubsFeedFilter
import com.ryan.xyzcar.ui.SubsView
import com.ryan.xyzcar.ui.components.AutoLoadGrid
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Chip
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.PagedGridBody
import com.ryan.xyzcar.ui.components.RoundIconButton
import com.ryan.xyzcar.ui.components.Swap
import com.ryan.xyzcar.ui.components.loadPhase
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.isCompactSubsBar
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

private class SubsState {
    var view by mutableStateOf(SubsView.Feed)
    var filter by mutableStateOf(SubsFeedFilter.Todo)
    var filterSheetOpen by mutableStateOf(false)
    var offline by mutableStateOf(false)
    var forceInbox = false
    var forceShows = false
    var lastInboxLoadElapsedMs = 0L
    var lastShowsLoadElapsedMs = 0L
}

internal const val SUBS_AUTO_REFRESH_MIN_INTERVAL_MS = 60_000L

internal fun shouldAutoRefreshSubs(
    loadedOnce: Boolean,
    lastLoadElapsedMs: Long,
    nowElapsedMs: Long,
    minIntervalMs: Long = SUBS_AUTO_REFRESH_MIN_INTERVAL_MS,
): Boolean = loadedOnce && (lastLoadElapsedMs == 0L || nowElapsedMs - lastLoadElapsedMs >= minIntervalMs)

/** 订阅页单行工具栏：常规宽一字排开「未听 + 在听 / 全部 | 节目 | 刷新」，极窄屏自动折叠筛选为大触控单选面板 */
@Composable
internal fun SubscriptionsTopBar(
    view: SubsView,
    filter: SubsFeedFilter,
    filterSheetOpen: Boolean,
    showsCountText: String?,
    refreshing: Boolean,
    onSelectFilter: (SubsFeedFilter) -> Unit,
    onToggleFilterSheet: () -> Unit,
    onSelectShows: () -> Unit,
    onRefresh: () -> Unit,
) {
    val x = Xyz
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = isCompactSubsBar(maxWidth.value)
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                if (compact) {
                    val arrowIcon = if (filterSheetOpen && view == SubsView.Feed) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore
                    Chip(filter.label, selected = view == SubsView.Feed, icon = arrowIcon) {
                        if (view != SubsView.Feed) onSelectFilter(filter) else onToggleFilterSheet()
                    }
                    Chip("节目", selected = view == SubsView.Shows, icon = Icons.Filled.Layers) { onSelectShows() }
                } else {
                    SubsFeedFilter.entries.forEach { f ->
                        Chip(f.label, selected = view == SubsView.Feed && filter == f) { onSelectFilter(f) }
                    }
                    Box(Modifier.width(1.dp).height(28.dp).background(x.border))
                    val showsLabel = if (showsCountText != null) "节目 · $showsCountText" else "节目"
                    Chip(showsLabel, selected = view == SubsView.Shows, icon = Icons.Filled.Layers) { onSelectShows() }
                }
                Spacer(Modifier.weight(1f))
                RoundIconButton(Icons.Filled.Refresh, "刷新", plain = true, enabled = !refreshing, onClick = onRefresh)
            }

            AnimatedVisibility(
                visible = compact && filterSheetOpen && view == SubsView.Feed,
                enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(150)),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(x.card)
                        .border(1.dp, x.accentBorder, RoundedCornerShape(20.dp))
                        .padding(12.dp),
                ) {
                    SubsFilterOptionRow(
                        title = SubsFeedFilter.Todo.label,
                        subtitle = "订阅更新中尚未听完的单集",
                        selected = filter == SubsFeedFilter.Todo,
                        onClick = { onSelectFilter(SubsFeedFilter.Todo) },
                    )
                    SubsFilterOptionRow(
                        title = SubsFeedFilter.All.label,
                        subtitle = "包含已听完的历史订阅更新",
                        selected = filter == SubsFeedFilter.All,
                        onClick = { onSelectFilter(SubsFeedFilter.All) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SubsFilterOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val x = Xyz
    Column(
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dims.touch)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) x.accentFill else x.fill)
            .border(1.dp, if (selected) x.accentBorder else x.border, RoundedCornerShape(16.dp))
            .pressable(pressedScale = 0.98f, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) x.accentText else x.text,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) x.accentText else x.sub,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ShowsSkeletonGrid(count: Int = 10) {
    val t = rememberInfiniteTransition(label = "showsSkeleton")
    val a by t.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    val c = Xyz.fill
    LazyVerticalGrid(
        columns = GridCells.Adaptive(180.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp),
        userScrollEnabled = false,
        modifier = Modifier.fillMaxSize().alpha(a),
    ) {
        items(count) {
            Column(Modifier.padding(bottom = 20.dp).padding(4.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(c))
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth(0.8f).height(22.dp).clip(RoundedCornerShape(6.dp)).background(c))
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth(0.5f).height(18.dp).clip(RoundedCornerShape(6.dp)).background(c))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubscriptionsTodoEmptyBox(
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

internal fun shouldShowSubsTodoEmpty(
    filter: SubsFeedFilter,
    loadedOnce: Boolean,
    totalItems: Int,
    shownCount: Int,
    loading: Boolean,
    end: Boolean,
    hasError: Boolean,
): Boolean {
    if (filter != SubsFeedFilter.Todo || !loadedOnce || totalItems == 0 || shownCount > 0 || loading || hasError) return false
    val willAutoPage = !end && totalItems < Repository.INBOX_AUTO_FILL_CAP
    return !willAutoPage
}

@Composable
fun SubscriptionsScreen(vm: AppViewModel) {
    val st = vm.holder("tab:Subscriptions:state") { SubsState() }
    val inbox = vm.pagedHolder<Episode>(AppViewModel.SUBS_INBOX_HOLDER_KEY, { it.eid }) { key ->
        vm.repo.inbox(key, st.forceInbox).also {
            st.forceInbox = false
            if (key == null) st.lastInboxLoadElapsedMs = SystemClock.elapsedRealtime()
        }
    }
    val shows = vm.pagedHolder<Podcast>(AppViewModel.SUBS_SHOWS_HOLDER_KEY, { it.pid }) { key ->
        if (key == null) {
            val first = vm.repo.subscriptionsFirstPage(st.forceShows)
            st.forceShows = false
            st.lastShowsLoadElapsedMs = SystemClock.elapsedRealtime()
            st.offline = first.fromDisk
            Page(first.items, first.loadMoreKey)
        } else {
            val more = vm.repo.subscriptionsMore(key, emptySet())
            Page(more.items, more.loadMoreKey)
        }
    }
    val syncVersion by vm.player.syncVersion.collectAsState()
    val playingEid by vm.player.playingEid.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()

    fun maybeAutoRefresh() {
        val now = SystemClock.elapsedRealtime()
        if (st.view == SubsView.Shows) {
            if (!shows.loading && shouldAutoRefreshSubs(shows.loadedOnce, st.lastShowsLoadElapsedMs, now)) {
                st.lastShowsLoadElapsedMs = now
                st.forceShows = true
                shows.refreshSilent()
            }
        } else {
            if (!inbox.loading && shouldAutoRefreshSubs(inbox.loadedOnce, st.lastInboxLoadElapsedMs, now)) {
                st.lastInboxLoadElapsedMs = now
                st.forceInbox = true
                inbox.refreshSilent()
            }
        }
    }

    LaunchedEffect(Unit) { inbox.ensureLoaded() }
    LaunchedEffect(st.view) {
        if (st.view == SubsView.Shows) {
            if (!shows.loadedOnce) shows.ensureLoaded() else maybeAutoRefresh()
        } else if (inbox.loadedOnce) {
            maybeAutoRefresh()
        }
    }
    // 回到前台或同步完成后按 ≥60s 节流静默刷新当前视图，兼顾新集/新订阅自动更新与流量控制
    LifecycleStartEffect(Unit) {
        maybeAutoRefresh()
        onStopOrDispose {}
    }
    LaunchedEffect(syncVersion) {
        if (syncVersion > 0) maybeAutoRefresh()
    }

    val actions = EpisodeActions(vm)
    val queue by vm.repo.queueFlow.collectAsState()
    val queuedEids = remember(queue) { queue.mapTo(HashSet()) { it.eid } }
    val refreshing = if (st.view == SubsView.Shows) shows.loading else inbox.loading
    val showsCountText = if (shows.loadedOnce) "${shows.items.size}${if (shows.end) "" else "+"}" else null

    val x = Xyz
    Column(Modifier.fillMaxSize()) {
        SubscriptionsTopBar(
            view = st.view,
            filter = st.filter,
            filterSheetOpen = st.filterSheetOpen,
            showsCountText = showsCountText,
            refreshing = refreshing,
            onSelectFilter = { f ->
                st.view = SubsView.Feed
                st.filter = f
                st.filterSheetOpen = false
            },
            onToggleFilterSheet = { st.filterSheetOpen = !st.filterSheetOpen },
            onSelectShows = {
                st.view = SubsView.Shows
                st.filterSheetOpen = false
            },
            onRefresh = {
                if (st.view == SubsView.Shows) {
                    st.forceShows = true
                    shows.refresh()
                } else {
                    st.forceInbox = true
                    inbox.refresh()
                }
            },
        )

        AnimatedContent(
            targetState = st.view,
            transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(150)) },
            label = "subsView",
            modifier = Modifier.weight(1f),
        ) { view ->
            if (view == SubsView.Shows) {
                Column(Modifier.fillMaxSize()) {
                    AnimatedVisibility(st.offline) {
                        Text(
                            "当前离线，显示上次缓存",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    Swap(
                        loadPhase(!shows.loadedOnce && shows.loading, shows.error != null && shows.items.isEmpty(), shows.loadedOnce && shows.items.isEmpty()),
                        Modifier.weight(1f),
                    ) { phase ->
                        when (phase) {
                            0 -> ShowsSkeletonGrid()
                            1 -> ErrorBox(shows.error.orEmpty()) { st.forceShows = true; shows.refresh() }
                            2 -> EmptyBox("还没有订阅节目")
                            else -> AutoLoadGrid(shows, shows.gridState, 180.dp) {
                                items(shows.items, key = { it.pid }) { p ->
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
                                            if (p.starred) {
                                                Icon(
                                                    Icons.Filled.Star,
                                                    "星标",
                                                    tint = x.accent,
                                                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(10.dp))
                                        Text(p.title, style = MaterialTheme.typography.titleSmall, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Fmt.date(p.latestEpisodePubDate).takeIf { it.isNotEmpty() }?.let {
                                            Text("$it 更新", style = MaterialTheme.typography.bodySmall, color = x.sub, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val inboxSnapshot = rememberEpisodeSnapshot(inbox.items)
                val inboxProgress = vm.holder("${AppViewModel.SUBS_INBOX_HOLDER_KEY}:progress") { RetainedProgress() }
                val relevantProgress = rememberRelevantProgress(
                    progressFlow = vm.repo.progressFlow,
                    items = inboxSnapshot,
                    enabled = st.view == SubsView.Feed,
                    retained = inboxProgress,
                    refreshVersion = inbox.refreshVersion,
                    refreshedGen = inbox::refreshedGen,
                )
                val shownInbox = remember(inboxSnapshot, st.filter, relevantProgress) {
                    projectSubscriptionsInbox(inboxSnapshot, st.filter, relevantProgress)
                }
                // 只看未听时一页可能大半已听完：按波次批量拉取原始页再统一并发补进度，最多到 100 集
                LaunchedEffect(st.view, st.filter, shownInbox.size, inboxSnapshot.size, inbox.loading, inbox.end, inbox.error) {
                    if (st.view == SubsView.Feed && st.filter == SubsFeedFilter.Todo && inbox.loadedOnce && shownInbox.size < 8 && !inbox.end && !inbox.loading && inbox.error == null && inboxSnapshot.size < Repository.INBOX_AUTO_FILL_CAP) {
                        val remaining = Repository.INBOX_AUTO_FILL_CAP - inboxSnapshot.size
                        inbox.loadMoreBatch { key ->
                            vm.repo.inboxBatch(key, maxPages = Repository.FILTER_WAVE_PAGES, maxItems = remaining)
                        }
                    }
                }
                val showTodoEmpty = shouldShowSubsTodoEmpty(
                    filter = st.filter,
                    loadedOnce = inbox.loadedOnce,
                    totalItems = inboxSnapshot.size,
                    shownCount = shownInbox.size,
                    loading = inbox.loading,
                    end = inbox.end,
                    hasError = inbox.error != null,
                )
                Swap(if (showTodoEmpty) 0 else 1, Modifier.fillMaxSize()) { phase ->
                    if (phase == 0) {
                        SubscriptionsTodoEmptyBox(
                            loadedCount = inboxSnapshot.size,
                            end = inbox.end,
                            onShowAll = { st.filter = SubsFeedFilter.All },
                            onLoadMore = { inbox.loadMore() },
                        )
                    } else {
                        PagedGridBody(
                            h = inbox,
                            empty = "暂无更新",
                            minCell = 560.dp,
                            onRetry = { st.forceInbox = true; inbox.refresh() },
                        ) {
                            items(shownInbox, key = { it.eid }) { ep ->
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
        }
    }
}
