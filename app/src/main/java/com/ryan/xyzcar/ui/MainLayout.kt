package com.ryan.xyzcar.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.ui.components.PlayerPane
import com.ryan.xyzcar.ui.components.TranscriptUi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.player.SyncNotice
import com.ryan.xyzcar.ui.components.FullPlayer
import com.ryan.xyzcar.ui.components.MiniPlayer
import com.ryan.xyzcar.ui.components.AutoNextBanner
import androidx.compose.foundation.layout.widthIn
import com.ryan.xyzcar.ui.components.PlayerActions
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.screens.ContentArea
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.LocalOnDarkBackdrop
import com.ryan.xyzcar.ui.theme.Xyz

internal val MotionEase = CubicBezierEasing(0.35f, 0f, 0.35f, 1f)
private val PlayerEase = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private const val UNDO_CLEAR_DURATION_MS = 6_000L

fun Tab.icon(selected: Boolean): ImageVector = when (this) {
    Tab.Subscriptions -> if (selected) Icons.Filled.Subscriptions else Icons.Outlined.Subscriptions
    Tab.Discover -> if (selected) Icons.Filled.Explore else Icons.Outlined.Explore
    Tab.Search -> if (selected) Icons.Filled.Search else Icons.Outlined.Search
    Tab.Me -> if (selected) Icons.Filled.Person else Icons.Outlined.Person
}

@Composable
fun MainLayout(vm: AppViewModel) {
    // 进度只在播放控件内读取，避免每 500ms 使整个导航布局失效。
    val player = vm.player.state.collectAsState()
    val discretePlayer = remember { derivedStateOf { player.value.copy(positionMs = 0L) } }
    val positionMsState = remember { derivedStateOf { player.value.positionMs } }
    val positionMsProvider = remember { { positionMsState.value } }
    val queue by vm.repo.queueFlow.collectAsState()
    val queueSize = queue.size
    val snackbar = remember { SnackbarHostState() }
    val msg by vm.player.messages.collectAsState()
    val notice by vm.player.notice.collectAsState()
    var shownNotice by remember { mutableStateOf<SyncNotice?>(null) }
    if (notice != null) shownNotice = notice
    val undoClear = vm.pendingUndoClear
    var shownUndoClear by remember { mutableStateOf<AppViewModel.QueueClearUndo?>(null) }
    if (undoClear != null) shownUndoClear = undoClear
    LaunchedEffect(msg) {
        msg?.let { snackbar.showSnackbar(it); vm.player.messages.value = null }
    }
    LaunchedEffect(notice?.id) {
        val cur = notice ?: return@LaunchedEffect
        kotlinx.coroutines.delay(cur.durationMs)
        vm.player.dismissNotice(cur.id, userInitiated = false)
    }
    LaunchedEffect(undoClear?.id) {
        val cur = undoClear ?: return@LaunchedEffect
        kotlinx.coroutines.delay(UNDO_CLEAR_DURATION_MS)
        vm.dismissUndoClear(cur.id)
    }

    BackHandler(enabled = vm.playerExpanded || vm.stack.size > 1) { vm.back() }

    // 回到前台的检查在 MainActivity.onStart，两处共用同一个节流
    LaunchedEffect(Unit) { vm.checkUpdate(silent = true) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(vm.pendingAutoInstall) {
        val apk = vm.pendingAutoInstall ?: return@LaunchedEffect
        vm.consumePendingAutoInstall()
        vm.launchDirectInstall(ctx, apk)
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        DebugLog.kv("perm", "post_notifications", "granted" to granted)
    }
    LaunchedEffect(vm.pendingNotificationPermission) {
        if (!vm.pendingNotificationPermission) return@LaunchedEffect
        vm.consumePendingNotificationPermission()
        if (Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val actions = remember {
        PlayerActions(
            toggle = vm.player::togglePlay,
            back = vm.player::seekBack,
            forward = vm.player::seekForward,
            seekTo = vm.player::seekTo,
            cycleSpeed = vm.player::cycleSpeed,
            openEpisode = { vm.player.state.value.episode?.let { vm.playerExpanded = false; vm.push(Route.EpisodeDetail(it)) } },
            openPodcast = { vm.player.state.value.episode?.pid?.takeIf { it.isNotEmpty() }?.let { vm.openPodcast(it) } },
            openPodcastById = vm::openPodcast,
            openEpisodeById = vm::openEpisodeById,
            openQueue = { vm.playerExpanded = false; vm.push(Route.Queue) },
            expand = { vm.playerExpanded = true },
            collapse = { vm.playerExpanded = false },
            toggleQueue = vm::toggleQueue,
            toggleNotes = vm::toggleNotes,
            toggleTranscript = vm::toggleTranscript,
            selectPane = vm::selectPlayerPane,
            cycleTranscriptSize = vm::cycleTranscriptSize,
            retryTranscript = vm::retryTranscript,
            playQueueItem = { ep -> vm.player.playFromQueue(ep) { vm.repo.removeFromQueue(ep.eid) } },
            moveQueueTop = { ep, idx -> vm.repo.moveInQueue(ep.eid, -idx) },
            moveQueueBy = { ep, delta -> vm.repo.moveInQueue(ep.eid, delta) },
            removeQueueItem = { ep -> vm.repo.removeFromQueue(ep.eid) },
            clearQueue = vm::clearQueueWithUndo,
        )
    }
    // 旋转、分屏改宽度时内容区整体搬家，不丢状态、不重放转场
    // 根级 CarDisplayScale 已施加整屏归一化与外框倍率，这里叠加内容区相对比例
    val content = remember { movableContentOf { ContentScale(vm.uiScale) { ContentArea(vm) } } }

    val contentWithSnackbar = @Composable { m: Modifier ->
        Box(m) {
            content()
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)) { data ->
                Snackbar(data, shape = RoundedCornerShape(50), containerColor = Xyz.text, contentColor = Xyz.bg)
            }
        }
    }

    // 常规布局底部统一纵向排布：撤销条、同步提示条、自动连播条与迷你播放条顺次叠放，彻底消除硬编码偏移重叠
    val playbackBar = @Composable { modifier: Modifier ->
        val ps = discretePlayer.value
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier.fillMaxWidth(),
        ) {
            AnimatedVisibility(
                visible = !vm.playerExpanded && undoClear != null,
                enter = expandVertically(tween(260, easing = PlayerEase)) + fadeIn(tween(220)),
                exit = shrinkVertically(tween(200, easing = PlayerEase)) + fadeOut(tween(160)),
            ) {
                shownUndoClear?.let { cur ->
                    Box(Modifier.padding(bottom = 10.dp)) {
                        UndoClearPill(
                            count = cur.items.size,
                            onUndo = vm::undoClearQueue,
                            onDismiss = { vm.dismissUndoClear(cur.id) },
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = !vm.playerExpanded && notice != null,
                enter = expandVertically(tween(260, easing = PlayerEase)) + fadeIn(tween(220)),
                exit = shrinkVertically(tween(200, easing = PlayerEase)) + fadeOut(tween(160)),
            ) {
                shownNotice?.let { cur ->
                    Box(Modifier.padding(bottom = 10.dp)) {
                        SyncNoticePill(
                            notice = cur,
                            onAction = { vm.player.applyNoticeAction(cur.id) },
                            onDismiss = { vm.player.dismissNotice(cur.id, userInitiated = true) },
                        )
                    }
                }
            }
            AutoNextBanner(
                ps,
                queueSize,
                vm.player::cancelAutoNext,
                vm.player::swapAutoNext,
                Modifier.fillMaxWidth(),
                positionMsProvider = positionMsProvider,
            )
            MiniPlayer(ps, queueSize, actions, Modifier, positionMsProvider = positionMsProvider)
        }
    }
    val badgedTabs = if (vm.update.hasBadge) setOf(Tab.Me) else emptySet()
    BoxWithConstraints(Modifier.fillMaxSize().background(Xyz.bg).safeDrawingPadding()) {
        val narrow = maxWidth < Dims.narrow
        val medium = maxWidth < 780.dp
        if (narrow) {
            Column(Modifier.fillMaxSize()) {
                contentWithSnackbar(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp))
                playbackBar(Modifier.padding(horizontal = 12.dp))
                BottomNav(vm.currentTab, badgedTabs = badgedTabs, onTab = vm::selectTab)
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                NavRail(vm.currentTab, compact = medium, badgedTabs = badgedTabs, onTab = vm::selectTab)
                Column(Modifier.weight(1f).fillMaxHeight().padding(end = if (medium) 14.dp else 24.dp, bottom = 16.dp)) {
                    contentWithSnackbar(Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, top = 12.dp))
                    Spacer(Modifier.height(12.dp))
                    playbackBar(Modifier)
                }
            }
        }
        AnimatedVisibility(
            vm.playerExpanded,
            enter = slideInVertically(tween(300, easing = PlayerEase)) { it * 12 / 100 } + fadeIn(tween(220, easing = PlayerEase)),
            exit = slideOutVertically(tween(220, easing = PlayerEase)) { it * 12 / 100 } + fadeOut(tween(180, easing = PlayerEase)),
        ) {
            CompositionLocalProvider(LocalOnDarkBackdrop provides true) {
                Box(Modifier.fillMaxSize()) {
                val ps = discretePlayer.value
                val curEp = ps.episode
                val trEid = curEp?.eid
                // 补齐完整 shownotes 用于章节刻度与右侧简介面板（走 5 分钟缓存，不重复请求）
                val fullEp by androidx.compose.runtime.produceState(curEp, trEid) {
                    value = curEp
                    if (trEid != null && curEp.shownotes.isEmpty()) {
                        runCatching { vm.repo.episode(trEid) }.onSuccess { full ->
                            if (full.eid == trEid) value = full.copy(
                                podcastTitle = full.podcastTitle.ifEmpty { curEp.podcastTitle },
                                coverUrl = full.coverUrl.ifEmpty { curEp.coverUrl },
                                color = full.color ?: curEp.color,
                            )
                        }
                    }
                }
                val transcript by androidx.compose.runtime.produceState<TranscriptUi?>(null, vm.playerPane, trEid, vm.transcriptRetry) {
                    if (vm.playerPane != PlayerPane.Transcript || trEid == null) { value = null; return@produceState }
                    value = TranscriptUi.Loading
                    value = vm.loadTranscript(trEid)
                }
                FullPlayer(
                    state = if (fullEp != null && fullEp?.eid == curEp?.eid) ps.copy(episode = fullEp) else ps,
                    a = actions,
                    queue = queue,
                    pane = vm.playerPane,
                    transcript = transcript,
                    transcriptSize = vm.transcriptSize,
                    positionMs = positionMsState,
                )
                // 全屏顶部叠加列：AutoNextBanner 与 SyncNoticePill 纵向协同排布，互不遮挡且让开左上角「收起」按钮
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(start = if (narrow) 96.dp else 120.dp, end = if (narrow) 16.dp else 32.dp, top = 16.dp)
                        .widthIn(max = 720.dp),
                ) {
                    AutoNextBanner(
                        ps, queueSize, vm.player::cancelAutoNext, vm.player::swapAutoNext,
                        Modifier.fillMaxWidth(),
                        positionMsProvider = positionMsProvider,
                    )
                    AnimatedVisibility(
                        visible = notice != null,
                        enter = slideInVertically(tween(260, easing = PlayerEase)) { -(it / 2) } + fadeIn(tween(220)),
                        exit = slideOutVertically(tween(200, easing = PlayerEase)) { -(it / 2) } + fadeOut(tween(160)),
                    ) {
                        shownNotice?.let { cur ->
                            SyncNoticePill(
                                notice = cur,
                                onAction = { vm.player.applyNoticeAction(cur.id) },
                                onDismiss = { vm.player.dismissNotice(cur.id, userInitiated = true) },
                            )
                        }
                    }
                }
                }
            }
        }
        // 全屏播放页底部清空撤销条：顶部已放置 AutoNextBanner 与 SyncNoticePill，底部互不遮挡
        AnimatedVisibility(
            visible = vm.playerExpanded && undoClear != null,
            enter = slideInVertically(tween(260, easing = PlayerEase)) { it / 2 } + fadeIn(tween(220)),
            exit = slideOutVertically(tween(200, easing = PlayerEase)) { it / 2 } + fadeOut(tween(160)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
        ) {
            shownUndoClear?.let { cur ->
                UndoClearPill(
                    count = cur.items.size,
                    onUndo = vm::undoClearQueue,
                    onDismiss = { vm.dismissUndoClear(cur.id) },
                )
            }
        }
    }
}

@Composable
internal fun UndoClearPill(count: Int, onUndo: () -> Unit, onDismiss: () -> Unit) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .widthIn(max = 680.dp)
            .clip(RoundedCornerShape(50))
            .background(x.text.copy(alpha = 0.94f))
            .pressable(pressedScale = 0.985f) { onDismiss() }
            .padding(start = 8.dp, end = 24.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = 88.dp, minHeight = Dims.touch)
                .clip(RoundedCornerShape(50))
                .background(x.accent)
                .pressable(pressedScale = 0.94f) { onUndo() }
                .padding(horizontal = 22.dp),
        ) {
            Text(
                "撤销",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            "已清空播放列表（$count 集）",
            style = MaterialTheme.typography.bodyLarge,
            color = x.bg,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 10.dp),
        )
    }
}

/** 按钮在左（驾驶位一侧，遵循 AutoNextBanner 规范），触控高度 ≥ 72dp，深浅主题均采用 onPrimary 保证对比度 */
@Composable
internal fun SyncNoticePill(notice: SyncNotice, onAction: () -> Unit, onDismiss: () -> Unit) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .widthIn(max = 680.dp)
            .clip(RoundedCornerShape(50))
            .background(x.text.copy(alpha = 0.94f))
            .pressable(pressedScale = 0.985f) { onDismiss() }
            .padding(start = if (notice.actionLabel != null) 8.dp else 24.dp, end = 24.dp, top = 6.dp, bottom = 6.dp),
    ) {
        notice.actionLabel?.let { label ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 88.dp, minHeight = Dims.touch)
                    .clip(RoundedCornerShape(50))
                    .background(x.accent)
                    .pressable(pressedScale = 0.94f) { onAction() }
                    .padding(horizontal = 22.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Text(
            notice.message,
            style = MaterialTheme.typography.bodyLarge,
            color = x.bg,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 10.dp),
        )
    }
}

@Composable
fun ContentScale(scale: Float, content: @Composable () -> Unit) {
    val s by androidx.compose.animation.core.animateFloatAsState(scale, tween(300), label = "contentScale")
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density * s, base.fontScale), content = content)
}

@Composable
private fun NavItem(
    tab: Tab,
    selected: Boolean,
    modifier: Modifier,
    height: Dp,
    showLabel: Boolean,
    iconSize: Dp = 34.dp,
    showBadge: Boolean = false,
    onClick: () -> Unit,
) {
    val x = Xyz
    val fg by animateColorAsState(if (selected) x.accent else x.sub, tween(250), label = "navFg")
    val bg by animateColorAsState(if (selected) x.accentFill else Color.Transparent, tween(250), label = "navBg")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(20.dp))
            .semantics { this.selected = selected }
            .pressable(pressedScale = 0.92f) { onClick() },
    ) {
        Box(Modifier.clip(RoundedCornerShape(14.dp)).background(bg).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Icon(tab.icon(selected), contentDescription = tab.label, tint = fg, modifier = Modifier.size(iconSize))
            if (showBadge) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error),
                )
            }
        }
        if (showLabel) {
            Spacer(Modifier.height(2.dp))
            Text(tab.label, style = MaterialTheme.typography.labelMedium, color = fg, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
        }
    }
}

@Composable
fun NavRail(selected: Tab?, compact: Boolean = false, badgedTabs: Set<Tab> = emptySet(), onTab: (Tab) -> Unit) {
    val railW = if (compact) 92.dp else Dims.railWidth
    BoxWithConstraints(Modifier.width(railW).fillMaxHeight().padding(vertical = 16.dp, horizontal = if (compact) 6.dp else 8.dp)) {
        val count = Tab.entries.size
        val gap = 6.dp
        val itemH = ((maxHeight - gap * (count - 1)) / count).coerceIn(Dims.touch, 104.dp)
        val showLabel = itemH >= 84.dp
        val fits = itemH * count + gap * (count - 1) <= maxHeight
        Column(
            Modifier.fillMaxSize().then(if (fits) Modifier else Modifier.verticalScroll(rememberScrollState())),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
        ) {
            Tab.entries.forEach { t ->
                NavItem(t, selected == t, Modifier.fillMaxWidth(), itemH, showLabel, iconSize = if (compact) 30.dp else 34.dp, showBadge = t in badgedTabs) { onTab(t) }
            }
        }
    }
}

@Composable
fun BottomNav(selected: Tab?, badgedTabs: Set<Tab> = emptySet(), onTab: (Tab) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
        val tight = maxWidth < 400.dp
        val h = if (tight) 68.dp else 76.dp
        val icon = if (tight) 28.dp else 34.dp
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Tab.entries.forEach { t ->
                NavItem(t, selected == t, Modifier.weight(1f), h, true, iconSize = icon, showBadge = t in badgedTabs) { onTab(t) }
            }
        }
    }
}
