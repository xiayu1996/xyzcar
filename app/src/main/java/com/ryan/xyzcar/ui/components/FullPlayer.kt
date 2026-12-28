package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.util.lerp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.LocalRichMotion
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.theme.NumberStyle

/** 专注时文字大一档 */
private const val FOCUS_TEXT_SCALE = 1.125f
private val DOCK_SHAPE = RoundedCornerShape(28.dp)

/** 收起过程中，只在一种排布里出现的内容前段先淡完、后段才淡入，不和移动中的按钮叠在一起 */
private fun fadeAway(k: Float) = (1f - k * 3.4f).coerceIn(0f, 1f)
private fun fadeUp(k: Float) = ((k - 0.55f) / 0.45f).coerceIn(0f, 1f)

/**
 * 全屏播放页。大按钮 → 并排 → 专注是同一条线上的三个位置：横着拖动可以连续切换，点封面退回上一级。
 * 右侧放不下时跳过并排，直接从大按钮到专注。
 */
@Composable
fun FullPlayer(
    state: PlayerUi,
    a: PlayerActions,
    modifier: Modifier = Modifier,
    queue: List<Episode> = emptyList(),
    pane: PlayerPane = PlayerPane.Cover,
    focused: Boolean = false,
    transcript: TranscriptUi? = null,
    transcriptSize: Int = 1,
    positionMs: State<Long> = rememberUpdatedState(state.positionMs),
) {
    val ep = state.episode
    val rich = LocalRichMotion.current
    val accent by animateColorAsState(playerAccent(ep?.color), tween(600), label = "playerAccent")
    val chapters = remember(ep?.eid, ep?.shownotes, ep?.description) {
        if (ep == null) emptyList() else ShownotesParser.chapters(ep.shownotes.ifEmpty { ep.description })
    }
    var focusChapter by remember(ep?.eid) { mutableStateOf(false) }
    // 没有节目时只有播放列表可看
    val shown = if (ep == null && pane != PlayerPane.Queue) PlayerPane.Cover else pane
    // 收起文字区的途中仍显示刚才的内容
    var lastPane by remember { mutableStateOf(PlayerPane.Transcript) }
    if (shown != PlayerPane.Cover) lastPane = shown
    var lastTranscript by remember(ep?.eid) { mutableStateOf<TranscriptUi>(TranscriptUi.Loading) }
    if (transcript != null) lastTranscript = transcript

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { } }, // 吃掉点击，不穿透到下面的页面
    ) {
        AmbientBackdrop(ep?.color, state.isPlaying)
        val winWidth = maxWidth
        val winHeight = maxHeight
        val padH = if (winWidth < 500.dp) 20.dp else 32.dp
        val bounds = remember(winWidth, winHeight) { PlayerBounds(winWidth.value, winHeight.value, padH.value) }
        val target = when {
            shown == PlayerPane.Cover -> STOP_CONTROLS
            bounds.split && !focused -> STOP_SPLIT
            else -> STOP_FOCUS
        }
        val motion = remember(bounds.split) { PlayerMotion(target.toFloat()) }
        val home = if (bounds.split) STOP_SPLIT else STOP_CONTROLS
        var dragging by remember { mutableStateOf(false) }
        LaunchedEffect(motion, target, dragging, rich) { if (!dragging) motion.settle(target, rich) }

        val near by remember(motion, bounds) { derivedStateOf { bounds.nearest(motion.v) } }
        // 封面一动标题就让位，免得被它盖住
        val yielding by remember(motion) { derivedStateOf { motion.v > 0.12f } }
        val docking by remember(motion, home) { derivedStateOf { motion.v > home } }
        val docked by remember(motion) { derivedStateOf { motion.v >= STOP_FOCUS } }
        val opened by remember(motion) { derivedStateOf { motion.v > 0f } }
        val spots = remember(motion, home) { PlayerSpots { motion.v > home } }

        fun openPane(p: PlayerPane) = a.selectPane(p)
        val density = LocalDensity.current
        // 手指划过这么远正好走完一级，拖动时边缘大致跟着手指
        val perPx = (if (bounds.split) 1f / bounds.leftWidth else 2f / (bounds.width * 0.9f)) / density.density
        val current by rememberUpdatedState(shown)
        val scroll = remember(motion, perPx) { DraggableState { dx -> motion.drag(motion.v - dx * perPx) } }
        val drag = Modifier.draggable(
            state = scroll,
            orientation = Orientation.Horizontal,
            enabled = ep != null || shown == PlayerPane.Queue,
            onDragStarted = { dragging = true },
            onDragStopped = { speed ->
                val perSec = -speed * perPx
                val best = bounds.nearest(motion.v + perSec * 0.18f)
                motion.release(perSec)
                when {
                    best == STOP_CONTROLS -> openPane(PlayerPane.Cover)
                    current == PlayerPane.Cover -> openPane(lastPane)
                }
                // 小窗口是被迫专注，不改用户在大窗口里的习惯
                if (best != STOP_CONTROLS && bounds.split) a.setFocused(best == STOP_FOCUS)
                dragging = false
            },
        )

        Box(Modifier.fillMaxSize().onPlaced { spots.root = it }.then(drag)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val (_, b, k) = bounds.between(motion.v)
                        alpha = if (b == STOP_FOCUS) fadeAway(k) else 1f
                    }
                    .then(if (docked) Modifier.clearAndSetSemantics { } else Modifier),
            ) {
                PlayerHome(
                    state, a, bounds, padH, winWidth, winHeight, accent, chapters, positionMs, spots,
                    activePane = shown,
                    showThumb = ep != null && bounds.split && yielding,
                    coverGone = { motion.v != STOP_CONTROLS.toFloat() },
                    thumbGone = { motion.v != STOP_SPLIT.toFloat() },
                    onOpenChapters = { focusChapter = true; openPane(PlayerPane.Notes) },
                )
            }
            // 收起后下面的按钮看不见，也不能被点到
            if (docking) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } })

            if (opened || shown != PlayerPane.Cover) {
                PanePlate(bounds, motion) {
                    val shape = bounds.pane(if (near == STOP_CONTROLS) bounds.stops[1] else near)
                    val large = shape == bounds.focusPane && shape.width > 600f
                    PaneBody(shape, large) {
                        AnimatedContent(
                            lastPane,
                            Modifier.fillMaxSize(),
                            transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(140)) },
                            label = "playerPane",
                        ) { p ->
                            when (p) {
                                PlayerPane.Cover -> Unit
                                PlayerPane.Queue -> QueueCard(
                                    queue = queue,
                                    accent = accent,
                                    onPlay = a.playQueueItem,
                                    onTop = a.moveQueueTop,
                                    onRemove = a.removeQueueItem,
                                    onClear = a.clearQueue,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                PlayerPane.Transcript -> TranscriptCard(
                                    t = lastTranscript,
                                    positionMs = positionMs,
                                    accent = accent,
                                    sizeLevel = transcriptSize,
                                    onSeek = a.seekTo,
                                    onCycleSize = a.cycleTranscriptSize,
                                    onRetry = a.retryTranscript,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                PlayerPane.Notes -> if (ep != null) NotesCard(
                                    ep = ep,
                                    chapters = chapters,
                                    positionMs = positionMs,
                                    durationMs = state.durationMs,
                                    playing = state.isPlaying,
                                    accent = accent,
                                    onSeek = a.seekTo,
                                    onOpenEpisode = a.openEpisode,
                                    onOpenPodcastById = a.openPodcastById,
                                    onOpenEpisodeById = a.openEpisodeById,
                                    focusChapter = focusChapter,
                                    onChapterFocused = { focusChapter = false },
                                    sizeLevel = transcriptSize,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
                Grip(bounds, motion)
            }

            if (docking) {
                PlayerDock(state, a, bounds, motion, spots, accent, positionMs)
            }
            val back = { if (bounds.split && near == STOP_FOCUS) a.setFocused(false) else openPane(PlayerPane.Cover) }
            MovingCover(ep, bounds, motion, spots, coverSize(bounds, winWidth, winHeight), back)
        }
    }
}

private fun coverSize(b: PlayerBounds, w: Dp, h: Dp): Dp = when {
    b.landscape -> min(h * 0.60f, min(w, PlayerBounds.MAX_CONTENT.dp) * 0.34f)
    h >= 680.dp -> min(w * 0.58f, h * 0.32f)
    w < 500.dp -> 76.dp
    else -> 92.dp
}

/** 大按钮和并排两种排布共用的控制区；并排时封面缩到标题左边，右侧让给文字 */
@Composable
private fun PlayerHome(
    state: PlayerUi,
    a: PlayerActions,
    bounds: PlayerBounds,
    padH: Dp,
    winWidth: Dp,
    winHeight: Dp,
    accent: Color,
    chapters: List<ShownotesParser.Chapter>,
    positionMs: State<Long>,
    spots: PlayerSpots,
    activePane: PlayerPane,
    showThumb: Boolean,
    coverGone: () -> Boolean,
    thumbGone: () -> Boolean,
    onOpenChapters: () -> Unit,
) {
    val landscape = bounds.landscape
    val bigCover = landscape || winHeight >= 680.dp
    val shortWin = winHeight < 560.dp || LocalDensity.current.fontScale > 1.08f
    val ultraShort = winHeight < 460.dp
    val padV = when {
        ultraShort -> 6.dp
        shortWin || (!landscape && winWidth < 500.dp) -> 10.dp
        else -> 18.dp
    }
    val collapseSize = when {
        ultraShort -> 48.dp
        shortWin -> 56.dp
        else -> 72.dp
    }
    val size = coverSize(bounds, winWidth, winHeight)
    val cover = @Composable {
        val radius = if (bigCover) 22.dp else 14.dp
        Box(spots.mark(Spot.Cover, coverGone)) {
            AnimatedContent(state.episode, contentKey = { it?.eid }, transitionSpec = { fadeIn(tween(400)) togetherWith fadeOut(tween(250)) }, label = "bigCover") { e ->
                Box(
                    Modifier
                        .clip(RoundedCornerShape(radius))
                        .pressable(e != null, pressedScale = 0.98f) { a.selectPane(PlayerPane.Notes) },
                ) {
                    Cover(e?.coverUrl.orEmpty(), size, title = e?.podcastTitle.orEmpty(), color = e?.color, radius = radius)
                }
            }
        }
    }
    val collapse = @Composable {
        Box(spots.mark(Spot.Close)) {
            WhiteIcon(Icons.Filled.KeyboardArrowDown, "收起播放页", collapseSize, minTouch = collapseSize, onClick = a.collapse)
        }
    }
    if (landscape) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(Modifier.width(min(winWidth, PlayerBounds.MAX_CONTENT.dp)).fillMaxSize().padding(horizontal = padH, vertical = padV)) {
                Column(Modifier.width(bounds.leftWidth.dp).fillMaxSize()) {
                    collapse()
                    // 始终保留滚动兜底并按实际可用高度决策紧凑态，确保「大」档或系统字体放大时底部四键绝不被压扁
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val controlsHeight = maxHeight
                        Box(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = controlsHeight),
                            contentAlignment = Alignment.Center,
                        ) {
                            PlayerControls(
                                state = state,
                                accent = accent,
                                chapters = chapters,
                                a = a,
                                modifier = Modifier.fillMaxWidth(),
                                showLeftThumb = showThumb,
                                activePane = activePane,
                                onOpenChapters = onOpenChapters,
                                compactHeight = shortWin || controlsHeight < 475.dp,
                                availHeight = winHeight,
                                positionMs = positionMs,
                                spots = spots,
                                thumbGone = thumbGone,
                            )
                        }
                    }
                }
                Box(
                    Modifier.padding(start = (bounds.leftWidth + bounds.gap).dp).fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) { cover() }
            }
        }
    } else {
        Column(Modifier.fillMaxSize().padding(horizontal = padH, vertical = padV)) {
            collapse()
            // 窗口特别矮（分屏小窗）时可上下滑，不会把按钮挤出屏幕
            val viewport = (winHeight - padV * 2 - collapseSize).coerceAtLeast(240.dp)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (shortWin) 8.dp else 20.dp, Alignment.CenterVertically),
            ) {
                if (bigCover) cover()
                PlayerControls(
                    state = state,
                    accent = accent,
                    chapters = chapters,
                    a = a,
                    modifier = Modifier.fillMaxWidth(),
                    inlineCover = if (bigCover) null else cover,
                    activePane = activePane,
                    onOpenChapters = onOpenChapters,
                    compactHeight = shortWin,
                    availHeight = winHeight,
                    positionMs = positionMs,
                    spots = spots,
                )
            }
        }
    }
}

/** 文字区的底板，位置和大小跟着 [motion] 连续变化 */
@Composable
private fun PanePlate(bounds: PlayerBounds, motion: PlayerMotion, content: @Composable () -> Unit) {
    GlassPane(
        Modifier
            .layout { m, c ->
                val r = bounds.paneAt(motion.v)
                val p = m.measure(fixedSize(r))
                layout(c.maxWidth, c.maxHeight) { p.place(r.left.dp.roundToPx(), r.top.dp.roundToPx()) }
            }
            .graphicsLayer {
                val (from, _, k) = bounds.between(motion.v)
                alpha = if (from == STOP_CONTROLS) (k * 2f).coerceAtMost(1f) else 1f
            },
        content,
    )
}

/** 内容按就近那种排布的尺寸排一次，拖动时不逐帧换行；换排版的一瞬用轻微模糊带过 */
@Composable
private fun PaneBody(shape: Rect, large: Boolean, content: @Composable () -> Unit) {
    val first = remember { booleanArrayOf(true) }
    val clear = remember(shape.width) { Animatable(if (first[0]) 1f else 0f).also { first[0] = false } }
    LaunchedEffect(clear) { clear.animateTo(1f, tween(220)) }
    val rich = LocalRichMotion.current
    val base = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides if (large) Density(base.density, base.fontScale * FOCUS_TEXT_SCALE) else base,
    ) {
        Box(
            Modifier
                .layout { m, c ->
                    val p = m.measure(fixedSize(shape))
                    layout(c.maxWidth, c.maxHeight) { p.place(0, 0) }
                }
                .graphicsLayer {
                    val t = clear.value
                    alpha = 0.25f + 0.75f * t
                    renderEffect = if (rich && t < 0.99f) ((1f - t) * 5.dp.toPx()).let { BlurEffect(it, it) } else null
                },
        ) { content() }
    }
}

/** 文字区左缘的小竖条，提示这里可以横着拖 */
@Composable
private fun Grip(bounds: PlayerBounds, motion: PlayerMotion) {
    Box(
        Modifier
            .size(5.dp, 56.dp)
            .graphicsLayer {
                val r = bounds.paneAt(motion.v)
                val (from, _, k) = bounds.between(motion.v)
                translationX = (r.left - if (bounds.tall) 9f else 14f).dp.toPx()
                translationY = r.center.y.dp.toPx() - size.height / 2
                alpha = if (from == STOP_CONTROLS) k else 1f
            }
            .background(Color.White.copy(alpha = 0.34f), RoundedCornerShape(3.dp)),
    )
}

private fun Density.fixedSize(r: Rect) = Constraints.fixed(r.width.dp.roundToPx().coerceAtLeast(0), r.height.dp.roundToPx().coerceAtLeast(0))

private fun Rect.px(d: Float) = Rect(left * d, top * d, right * d, bottom * d)

/** 从大按钮原来的位置移到控制栏。按钮只排版一次，途中只平移和缩放 */
@Composable
private fun Flying(spot: Spot, bounds: PlayerBounds, motion: PlayerMotion, spots: PlayerSpots, content: @Composable (Dp) -> Unit) {
    val end = bounds.dockSpot(spot)
    Box(
        Modifier
            .graphicsLayer {
                val (_, _, k) = bounds.between(motion.v)
                val to = end.px(density)
                val r = spots[spot]?.let { lerp(it, to, k) } ?: to
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = r.left
                translationY = r.top
                scaleX = r.width / to.width
                scaleY = r.height / to.height
                alpha = if (spots[spot] == null) k else 1f
            }
            .size(end.width.dp),
        contentAlignment = Alignment.Center,
    ) { content(end.width.dp) }
}

/** 专注时的控制栏：窗口横长在左侧，竖长在底部 */
@Composable
private fun PlayerDock(
    state: PlayerUi,
    a: PlayerActions,
    bounds: PlayerBounds,
    motion: PlayerMotion,
    spots: PlayerSpots,
    accent: Color,
    positionMs: State<Long>,
) {
    val ep = state.episode
    val fade = Modifier.graphicsLayer { alpha = fadeUp(bounds.between(motion.v).third) }
    val dock = bounds.dock
    GlassPane(Modifier.offset(dock.left.dp, dock.top.dp).size(dock.width.dp, dock.height.dp).then(fade).clip(DOCK_SHAPE)) { }
    bounds.clock?.let { r ->
        DockClock(positionMs, accent, Modifier.offset(r.left.dp, r.top.dp).width(r.width.dp).then(fade))
    }
    bounds.title?.let { r ->
        Column(
            Modifier.offset(r.left.dp, r.top.dp).size(r.width.dp, r.height.dp).then(fade),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(ep?.title ?: "暂无播放", color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            DockProgress(positionMs, state.durationMs, accent)
        }
    }
    Flying(Spot.Close, bounds, motion, spots) { WhiteIcon(Icons.Filled.KeyboardArrowDown, "收起播放页", it, minTouch = it, onClick = a.collapse) }
    Flying(Spot.Back, bounds, motion, spots) { SkipButton(false, Color.White, it / 1.4f, ep != null, a.back, minTouch = it) }
    Flying(Spot.Play, bounds, motion, spots) {
        val hasRing = ep != null && state.durationMs > 0
        PlayFab(
            playing = state.isPlaying,
            buffering = state.buffering,
            enabled = ep != null || state.resolving,
            size = it,
            bg = accent,
            fg = Color(0xFF111217),
            onClick = a.toggle,
            resolving = state.resolving,
            progressProvider = remember(hasRing, state.durationMs, positionMs) {
                if (hasRing) ({ (positionMs.value.toFloat() / state.durationMs).coerceIn(0f, 1f) }) else null
            },
            minTouch = it,
        )
    }
    Flying(Spot.Forward, bounds, motion, spots) { SkipButton(true, Color.White, it / 1.4f, ep != null, a.forward, minTouch = it) }
}

@Composable
private fun DockClock(positionMs: State<Long>, accent: Color, modifier: Modifier) {
    Text(
        Fmt.clock(positionMs.value),
        color = accent,
        style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = modifier,
    )
}

@Composable
private fun DockProgress(positionMs: State<Long>, durationMs: Long, accent: Color) {
    Text(
        if (durationMs > 0) "${Fmt.clock(positionMs.value)} / ${Fmt.clock(durationMs)}" else "",
        color = accent,
        style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
        maxLines = 1,
    )
}

/** 移动中的封面。按最大尺寸加载一次，停在大按钮或并排时由原位的封面接手，专注时留在控制栏里 */
@Composable
private fun MovingCover(ep: Episode?, bounds: PlayerBounds, motion: PlayerMotion, spots: PlayerSpots, large: Dp, onBack: () -> Unit) {
    val end = bounds.dockSpot(Spot.Cover)
    val moving by remember(motion, bounds) { derivedStateOf { motion.v > 0f && motion.v != STOP_SPLIT.toFloat() } }
    val docking by remember(motion, bounds) { derivedStateOf { motion.v > bounds.stops[bounds.stops.size - 2] } }
    val docked by remember(motion) { derivedStateOf { motion.v >= STOP_FOCUS } }
    Box(
        Modifier
            .graphicsLayer {
                val (from, to, k) = bounds.between(motion.v)
                val dock = end.px(density)
                val r0 = (if (from == STOP_CONTROLS) spots[Spot.Cover] else spots[Spot.Thumb]) ?: dock
                val r1 = (if (to == STOP_FOCUS) dock else spots[Spot.Thumb]) ?: dock
                val r = lerp(r0, r1, k)
                val s = r.width / size.width
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = r.left
                translationY = r.top
                scaleX = s
                scaleY = s
                alpha = if (moving && !docked) 1f else 0f
                clip = true
                val from0 = if (from == STOP_CONTROLS) 22.dp.toPx() else 16.dp.toPx()
                shape = RoundedCornerShape(lerp(from0, 16.dp.toPx(), k) / s)
            }
            .clearAndSetSemantics { },
    ) {
        Cover(ep?.coverUrl.orEmpty(), large, title = ep?.podcastTitle.orEmpty(), color = ep?.color, radius = 0.dp)
    }
    // 停稳后换成按实际大小解码的一张，缩得再小也清楚；提前放好，换的时候不闪
    if (docking) {
        Box(
            Modifier
                .offset(end.left.dp, end.top.dp)
                .graphicsLayer { alpha = if (docked) 1f else 0f }
                .clip(RoundedCornerShape(16.dp))
                .semantics { contentDescription = "展开播放控制" }
                .pressable(pressedScale = 0.94f, onClick = onBack),
        ) {
            Cover(ep?.coverUrl.orEmpty(), end.width.dp, title = ep?.podcastTitle.orEmpty(), color = ep?.color, radius = 16.dp)
        }
    }
}
