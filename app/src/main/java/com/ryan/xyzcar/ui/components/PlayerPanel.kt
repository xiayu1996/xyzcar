package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.parseHex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class PlayerPane(val label: String) {
    Cover("封面"),
    Transcript("文字稿"),
    Notes("简介"),
}

data class PlayerActions(
    val toggle: () -> Unit,
    val back: () -> Unit,
    val forward: () -> Unit,
    val seekTo: (Long) -> Unit,
    val cycleSpeed: () -> Unit,
    val openEpisode: () -> Unit,
    val openQueue: () -> Unit,
    val openPodcast: () -> Unit = {},
    val expand: () -> Unit = {},
    val collapse: () -> Unit = {},
    val toggleTranscript: () -> Unit = {},
    val selectPane: (PlayerPane) -> Unit = {},
    val cycleTranscriptSize: () -> Unit = {},
    val retryTranscript: () -> Unit = {},
)

/** null 表示文字稿没打开 */
sealed interface TranscriptUi {
    data object Loading : TranscriptUi
    data class None(val message: String, val retryable: Boolean = false) : TranscriptUi
    data class Ready(val lines: List<TranscriptLine>) : TranscriptUi
}

private fun speedText(speed: Float): String {
    val s = if (speed % 1f == 0f) "%.0f".format(speed) else "%.2f".format(speed).trimEnd('0').trimEnd('.')
    return "${s}x"
}

private val TRANSCRIPT_SIZE_LABELS = listOf("小", "中", "大")
private val TRANSCRIPT_FONT_SP = listOf(20.sp, 24.sp, 28.sp)
private val TRANSCRIPT_LINE_SP = listOf(30.sp, 35.sp, 40.sp)

/** 数字按图标尺寸换算、不跟系统字号缩放，免得放大字号后撑出圆圈 */
@Composable
private fun SkipIcon(seconds: Int, forward: Boolean, tint: Color, size: Dp) {
    val numSize = with(LocalDensity.current) { (size * 0.3f).toSp() }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) {
        Icon(Icons.Filled.Replay, null, tint = tint, modifier = Modifier.fillMaxSize().graphicsLayer { if (forward) scaleX = -1f })
        Text("$seconds", color = tint, fontSize = numSize, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = size * 0.09f))
    }
}

@Composable
private fun SkipButton(forward: Boolean, tint: Color, iconSize: Dp, enabled: Boolean, onClick: () -> Unit) {
    val seconds = if (forward) 30 else 15
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size((iconSize * 1.4f).coerceAtLeast(Dims.touch)).clip(CircleShape)
            .semantics { contentDescription = if (forward) "前进 $seconds 秒" else "后退 $seconds 秒" }
            .pressable(enabled, pressedScale = 0.88f) { onClick() },
    ) { SkipIcon(seconds, forward, if (enabled) tint else tint.copy(alpha = 0.3f), iconSize) }
}

@Composable
private fun PlayFab(
    playing: Boolean,
    buffering: Boolean,
    enabled: Boolean,
    size: Dp,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
    progress: Float? = null,
    instantProgress: Boolean = false,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(if (instantProgress) 0 else 450),
        label = "fabProgress",
    )
    val ringColor = remember(bg) { lerp(bg, Color.White, 0.28f) }
    val hasRing = progress != null
    val strokeDp = (size * 0.042f).coerceIn(3.dp, 5.dp)
    val gapDp = (size * 0.055f).coerceIn(4.dp, 7.dp)
    val innerSize = if (hasRing) (size - (strokeDp + gapDp) * 2).coerceAtLeast(size * 0.72f) else size
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(Dims.touch))
            .semantics {
                val base = if (playing) "暂停" else "播放"
                contentDescription = if (hasRing) "$base，进度 ${(animatedProgress * 100).toInt()}%" else base
            }
            .pressable(enabled, pressedScale = 0.9f) { onClick() },
    ) {
        if (hasRing) {
            Canvas(Modifier.fillMaxSize()) {
                val strokePx = strokeDp.toPx()
                val inset = strokePx / 2f + 1.dp.toPx()
                val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
                val topLeft = Offset(inset, inset)
                drawArc(
                    color = Color.White.copy(alpha = 0.16f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
                val sweep = 360f * animatedProgress
                if (enabled && sweep > 0.5f) {
                    drawArc(
                        color = bg.copy(alpha = 0.24f),
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx * 2.1f, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = ringColor,
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
            }
        }
        Box(
            Modifier
                .size(innerSize)
                .clip(CircleShape)
                .background(if (enabled) bg else bg.copy(alpha = 0.35f))
                .then(
                    if (hasRing && enabled) Modifier.border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                    else Modifier,
                ),
        )
        androidx.compose.animation.Crossfade(if (buffering && enabled) null else playing, animationSpec = tween(200), label = "fab") { s ->
            if (s == null) CircularProgressIndicator(Modifier.size(innerSize * 0.42f), color = fg, strokeWidth = 3.dp)
            else Icon(if (s) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, tint = fg, modifier = Modifier.size(innerSize * 0.5f))
        }
    }
}

/** 控制组放最左：左舵车驾驶员离屏幕左侧最近 */
@Composable
fun MiniPlayer(state: PlayerUi, queueSize: Int, a: PlayerActions, modifier: Modifier = Modifier) {
    val x = Xyz
    val ep = state.episode
    val accent = MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val wide = maxWidth >= 760.dp
        Box(
            Modifier
                .fillMaxWidth()
                .height(Dims.miniPlayer)
                .card(RoundedCornerShape(24.dp), x.card, x.shadow, x.border, 18.dp)
                .pressable(enabled = ep != null, pressedScale = 0.985f) { a.expand() },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxSize().padding(start = 8.dp, end = 10.dp)) {
                if (wide) SkipButton(false, x.text, 44.dp, ep != null, a.back)
                PlayFab(state.isPlaying, state.buffering, ep != null, 60.dp, accent, MaterialTheme.colorScheme.onPrimary, a.toggle)
                if (wide) SkipButton(true, x.text, 44.dp, ep != null, a.forward)
                Spacer(Modifier.width(if (wide) 14.dp else 10.dp))
                AnimatedContent(ep, contentKey = { it?.eid }, transitionSpec = { (fadeIn(tween(300)) + scaleIn(initialScale = 0.9f)) togetherWith fadeOut(tween(200)) }, label = "miniCover") { e ->
                    Cover(e?.coverUrl.orEmpty(), 60.dp, title = e?.podcastTitle.orEmpty(), color = e?.color, radius = 10.dp)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    AnimatedContent(ep?.title, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "miniTitle") { title ->
                        Text(
                            title ?: "还没有播放的单集", style = MaterialTheme.typography.titleSmall, color = if (title != null) x.text else x.sub,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        when {
                            ep == null -> "从推荐或订阅里选一集开始听"
                            state.durationMs > 0 -> "${Fmt.clock(state.positionMs)} / ${Fmt.clock(state.durationMs)} · ${ep.podcastTitle}"
                            else -> ep.podcastTitle
                        },
                        style = MaterialTheme.typography.bodyMedium.merge(NumberStyle).copy(fontWeight = FontWeight.Medium), color = x.sub,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Box {
                    RoundIconButton(Icons.AutoMirrored.Filled.QueueMusic, "播放列表", plain = true, tint = x.text, onClick = a.openQueue)
                    if (queueSize > 0) {
                        Text(
                            "$queueSize", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 6.dp).clip(CircleShape).background(x.accent).padding(horizontal = 7.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            if (ep != null && state.durationMs > 0) {
                val p by animateFloatAsState((state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f), tween(450), label = "miniProgress")
                val track = accent.copy(alpha = 0.28f)
                Canvas(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 24.dp, vertical = 5.dp).height(3.dp)) {
                    val r = CornerRadius(size.height / 2)
                    drawRoundRect(track, cornerRadius = r)
                    drawRoundRect(accent, size = Size(size.width * p, size.height), cornerRadius = r)
                }
            }
        }
    }
}

private fun playerAccent(c: ThemeColor?): Color {
    val candidates = listOfNotNull(c?.light, c?.original).mapNotNull { parseHex(it) }
    return candidates.firstOrNull { it.luminance() > 0.28f } ?: Color(0xFF56BBE8)
}

private fun playerBackground(c: ThemeColor?): Brush {
    val base = parseHex(c?.dark ?: "") ?: parseHex(c?.original ?: "") ?: Color(0xFF2A3542)
    val top = lerp(base, Color(0xFF15171C), 0.55f)
    return Brush.linearGradient(listOf(top, lerp(top, Color(0xFF111217), 0.5f), Color(0xFF111217)))
}

@Composable
fun SeekBar(
    state: PlayerUi,
    accent: Color,
    track: Color,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    chapters: List<ShownotesParser.Chapter> = emptyList(),
    onDraggingMs: ((Long?) -> Unit)? = null,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = state.durationMs.coerceAtLeast(1)
    val live = (state.positionMs.toFloat() / dur).coerceIn(0f, 1f)
    val shown by animateFloatAsState(dragging ?: live, tween(if (dragging != null) 0 else 450), label = "seek")
    val enabled = state.episode != null && state.durationMs > 0
    Box(
        modifier
            .fillMaxWidth()
            .height(Dims.progressHit)
            .semantics { contentDescription = "播放进度 ${Fmt.clock(state.positionMs)}" }
            .pointerInput(enabled, dur) {
                if (!enabled) return@pointerInput
                detectTapGestures { o -> onSeek(((o.x / size.width).coerceIn(0f, 1f) * dur).toLong()) }
            }
            .pointerInput(enabled, dur) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { o ->
                        val f = (o.x / size.width).coerceIn(0f, 1f)
                        dragging = f
                        onDraggingMs?.invoke((f * dur).toLong())
                    },
                    onDragEnd = {
                        dragging?.let { onSeek((it * dur).toLong()) }
                        dragging = null
                        onDraggingMs?.invoke(null)
                    },
                    onDragCancel = {
                        dragging = null
                        onDraggingMs?.invoke(null)
                    },
                ) { change, _ ->
                    val f = (change.position.x / size.width).coerceIn(0f, 1f)
                    dragging = f
                    onDraggingMs?.invoke((f * dur).toLong())
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val thumb by animateFloatAsState(if (dragging != null) 1.35f else 1f, label = "thumb")
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            val h = 10.dp.toPx()
            val y = (size.height - h) / 2
            drawRoundRect(track, Offset(0f, y), Size(size.width, h), CornerRadius(h / 2))
            drawRoundRect(accent, Offset(0f, y), Size(size.width * shown, h), CornerRadius(h / 2))
            if (chapters.isNotEmpty() && state.durationMs > 0) {
                val tickW = 2.dp.toPx()
                chapters.forEach { ch ->
                    val ratio = (ch.seconds * 1000f / state.durationMs).coerceIn(0f, 1f)
                    if (ratio in 0.01f..0.99f) {
                        drawRoundRect(
                            Color.White.copy(alpha = 0.55f),
                            Offset(size.width * ratio - tickW / 2, y),
                            Size(tickW, h),
                            CornerRadius(tickW / 2),
                        )
                    }
                }
            }
            drawCircle(Color.White, 12.dp.toPx() * thumb, Offset(size.width * shown, size.height / 2))
        }
    }
}

@Composable
private fun IconAction(
    icon: ImageVector,
    desc: String,
    accent: Color,
    width: Dp,
    height: Dp,
    active: Boolean = false,
    iconSize: Dp = 28.dp,
    onClick: () -> Unit,
) {
    val fg by animateColorAsState(if (active) accent else Color.White.copy(alpha = 0.88f), tween(220), label = "actFg")
    val bg by animateColorAsState(if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f), tween(220), label = "actBg")
    val border by animateColorAsState(if (active) accent.copy(alpha = 0.48f) else Color.White.copy(alpha = 0.09f), tween(220), label = "actBorder")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(20.dp))
            .semantics { contentDescription = desc }
            .pressable(pressedScale = 0.92f) { onClick() },
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(iconSize))
    }
}

@Composable
private fun SpeedAction(
    speed: Float,
    accent: Color,
    width: Dp,
    height: Dp,
    onClick: () -> Unit,
) {
    val custom = kotlin.math.abs(speed - 1f) >= 0.01f
    val label = speedText(speed)
    val fg by animateColorAsState(if (custom) accent else Color.White.copy(alpha = 0.88f), tween(220), label = "spdFg")
    val bg by animateColorAsState(if (custom) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f), tween(220), label = "spdBg")
    val border by animateColorAsState(if (custom) accent.copy(alpha = 0.48f) else Color.White.copy(alpha = 0.09f), tween(220), label = "spdBorder")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(20.dp))
            .semantics { contentDescription = "播放倍速 $label" }
            .pressable(pressedScale = 0.92f) { onClick() },
    ) {
        AnimatedContent(
            targetState = if (custom) label else null,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
            contentAlignment = Alignment.Center,
            label = "speedDisplay",
        ) { text ->
            if (text == null) {
                Icon(Icons.Rounded.Speed, null, tint = fg, modifier = Modifier.size(28.dp))
            } else {
                Text(
                    text,
                    color = fg,
                    style = MaterialTheme.typography.titleSmall.merge(NumberStyle),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun WhiteIcon(icon: ImageVector, desc: String, size: Dp, enabled: Boolean = true, alpha: Float = 1f, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size.coerceAtLeast(Dims.touch)).clip(CircleShape).pressable(enabled, pressedScale = 0.88f) { onClick() },
    ) {
        Icon(icon, desc, tint = Color.White.copy(alpha = if (enabled) alpha else 0.3f), modifier = Modifier.size(size * 0.66f))
    }
}

@Composable
private fun PaneSwitcher(pane: PlayerPane, accent: Color, onSelect: (PlayerPane) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(22.dp))
            .padding(4.dp),
    ) {
        PlayerPane.entries.forEach { p ->
            val on = p == pane
            val bg by animateColorAsState(if (on) accent.copy(alpha = 0.26f) else Color.Transparent, tween(220), label = "segBg")
            val fg by animateColorAsState(if (on) accent else Color.White.copy(alpha = 0.72f), tween(220), label = "segFg")
            val icon = when (p) {
                PlayerPane.Cover -> Icons.Rounded.Album
                PlayerPane.Transcript -> Icons.Outlined.Subtitles
                PlayerPane.Notes -> Icons.Outlined.Info
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(bg)
                    .pressable(!on, pressedScale = 0.94f) { onSelect(p) }
                    .padding(horizontal = 18.dp),
            ) {
                Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
                Text(p.label, color = fg, style = MaterialTheme.typography.labelMedium, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

/** 横屏时控制在左（靠驾驶位一侧），右侧可平滑切换封面 / 文字稿 / 简介与章节 */
@Composable
fun FullPlayer(
    state: PlayerUi,
    a: PlayerActions,
    modifier: Modifier = Modifier,
    pane: PlayerPane = PlayerPane.Cover,
    transcript: TranscriptUi? = null,
    transcriptSize: Int = 1,
) {
    val ep = state.episode
    val accent by animateColorAsState(playerAccent(ep?.color), tween(500), label = "playerAccent")
    val chapters = remember(ep?.eid, ep?.shownotes, ep?.description) {
        if (ep == null) emptyList() else ShownotesParser.chapters(ep.shownotes.ifEmpty { ep.description })
    }
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(playerBackground(ep?.color))
            .pointerInput(Unit) { detectTapGestures { } }, // 吃掉点击，不穿透到下面的页面
    ) {
        val landscape = maxWidth > maxHeight * 1.15f && maxWidth >= 720.dp
        val winHeight = maxHeight
        val bigCover = landscape || maxHeight >= 860.dp
        val effectivePane = when {
            ep == null -> PlayerPane.Cover
            landscape -> pane
            bigCover && pane == PlayerPane.Transcript -> PlayerPane.Transcript
            else -> PlayerPane.Cover
        }
        val coverSize = when {
            landscape -> min(maxHeight * 0.60f, maxWidth * 0.34f)
            bigCover -> min(maxWidth * 0.62f, maxHeight * 0.34f)
            maxWidth < 500.dp -> 76.dp
            else -> 92.dp
        }
        val shortWin = !landscape && winHeight < 480.dp
        val padH = if (!landscape && maxWidth < 500.dp) 20.dp else 32.dp
        val padV = if (shortWin || (!landscape && maxWidth < 500.dp)) 8.dp else 14.dp
        val collapseSize = if (shortWin) 56.dp else 72.dp
        Column(Modifier.fillMaxSize().padding(horizontal = padH, vertical = padV)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                WhiteIcon(Icons.Filled.KeyboardArrowDown, "收起播放页", collapseSize, onClick = a.collapse)
                Spacer(Modifier.weight(1f))
                if (landscape && ep != null) {
                    PaneSwitcher(effectivePane, accent, a.selectPane)
                }
            }
            val cover = @Composable {
                AnimatedContent(ep, contentKey = { it?.eid }, transitionSpec = { (fadeIn(tween(400)) + scaleIn(initialScale = 0.92f)) togetherWith fadeOut(tween(250)) }, label = "bigCover") { e ->
                    Box(Modifier.pressable(e != null, pressedScale = 0.98f) { a.openEpisode() }) {
                        Cover(e?.coverUrl.orEmpty(), coverSize, title = e?.podcastTitle.orEmpty(), color = e?.color, radius = if (bigCover) 22.dp else 14.dp)
                    }
                }
            }
            val canTranscript = landscape || bigCover
            if (landscape) {
                Row(
                    Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(44.dp),
                ) {
                    PlayerControls(
                        state = state,
                        accent = accent,
                        chapters = chapters,
                        a = a,
                        modifier = Modifier.weight(0.95f),
                        showLeftThumb = effectivePane != PlayerPane.Cover,
                        activePane = effectivePane,
                        landscape = true,
                        canTranscript = canTranscript,
                    )
                    AnimatedContent(
                        effectivePane,
                        Modifier.weight(1.05f).fillMaxHeight(),
                        transitionSpec = { (fadeIn(tween(320)) + scaleIn(tween(320), initialScale = 0.97f)) togetherWith fadeOut(tween(180)) },
                        contentAlignment = Alignment.Center,
                        label = "rightPane",
                    ) { p ->
                        when (p) {
                            PlayerPane.Cover -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { cover() }
                            PlayerPane.Transcript -> TranscriptCard(
                                t = transcript ?: TranscriptUi.Loading,
                                positionMs = state.positionMs,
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
                                positionMs = state.positionMs,
                                accent = accent,
                                onSeek = a.seekTo,
                                onOpenEpisode = a.openEpisode,
                                onOpenPodcast = a.openPodcast,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            } else {
                // 窗口特别矮（分屏小窗）时可上下滑，不会把按钮挤出屏幕
                val viewport = (winHeight - padV * 2 - collapseSize).coerceAtLeast(240.dp)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (shortWin) 8.dp else 20.dp, Alignment.CenterVertically),
                ) {
                    if (bigCover) {
                        AnimatedContent(
                            effectivePane == PlayerPane.Transcript,
                            transitionSpec = { (fadeIn(tween(320)) + scaleIn(tween(320), initialScale = 0.97f)) togetherWith fadeOut(tween(180)) },
                            contentAlignment = Alignment.Center,
                            label = "coverOrTranscriptV",
                        ) { on ->
                            if (on) TranscriptCard(
                                t = transcript ?: TranscriptUi.Loading,
                                positionMs = state.positionMs,
                                accent = accent,
                                sizeLevel = transcriptSize,
                                onSeek = a.seekTo,
                                onCycleSize = a.cycleTranscriptSize,
                                onRetry = a.retryTranscript,
                                modifier = Modifier.fillMaxWidth().height(coverSize + 40.dp),
                            ) else cover()
                        }
                    }
                    PlayerControls(
                        state = state,
                        accent = accent,
                        chapters = chapters,
                        a = a,
                        modifier = Modifier.fillMaxWidth(),
                        inlineCover = if (bigCover) null else cover,
                        showLeftThumb = false,
                        activePane = effectivePane,
                        landscape = false,
                        canTranscript = canTranscript,
                        compactHeight = shortWin,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerControls(
    state: PlayerUi,
    accent: Color,
    chapters: List<ShownotesParser.Chapter>,
    a: PlayerActions,
    modifier: Modifier,
    inlineCover: (@Composable () -> Unit)? = null,
    showLeftThumb: Boolean = false,
    activePane: PlayerPane = PlayerPane.Cover,
    landscape: Boolean = true,
    canTranscript: Boolean = true,
    compactHeight: Boolean = false,
) {
    val ep = state.episode
    var draggingMs by remember(ep?.eid) { mutableStateOf<Long?>(null) }
    val activeChapterIdx = remember(chapters, state.positionMs / 1000L) {
        ShownotesParser.currentChapter(chapters, state.positionMs)
    }

    val tight = inlineCover != null
    val shownPos = draggingMs ?: state.positionMs
    val ringProgress = if (ep != null && state.durationMs > 0) (shownPos.toFloat() / state.durationMs).coerceIn(0f, 1f) else null
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else if (tight) 8.dp else 10.dp)) {
        val titleBlock = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AnimatedContent(ep?.title, transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(200)) }, label = "bigTitle") { t ->
                    Text(
                        t ?: "还没有播放的单集",
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = if (inlineCover != null || showLeftThumb) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    )
                }
                if (ep != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .pressable(ep.pid.isNotEmpty(), pressedScale = 0.97f) { a.openPodcast() }
                            .padding(vertical = 2.dp),
                    ) {
                        Text(
                            ep.podcastTitle,
                            color = accent,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (ep.pid.isNotEmpty()) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = accent.copy(alpha = 0.8f), modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }
        }

        if (inlineCover != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                inlineCover()
                Box(Modifier.weight(1f)) { titleBlock() }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(
                    visible = showLeftThumb && ep != null,
                    enter = fadeIn(tween(260)) + expandHorizontally(tween(280)),
                    exit = fadeOut(tween(180)) + shrinkHorizontally(tween(240)),
                ) {
                    Row {
                        Box(Modifier.pressable(ep != null, pressedScale = 0.96f) { a.selectPane(PlayerPane.Cover) }) {
                            Cover(ep?.coverUrl.orEmpty(), 88.dp, title = ep?.podcastTitle.orEmpty(), color = ep?.color, radius = 14.dp)
                        }
                        Spacer(Modifier.width(16.dp))
                    }
                }
                Box(Modifier.weight(1f)) { titleBlock() }
            }
        }

        // 有章节时间戳时展示当前所在章节（窄分屏省出高度给播放控制），点击可切到右侧简介目录
        if (!tight && chapters.isNotEmpty() && activeChapterIdx >= 0) {
            val ch = chapters[activeChapterIdx]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .pressable(landscape, pressedScale = 0.98f) { a.selectPane(PlayerPane.Notes) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(Fmt.clock(ch.seconds * 1000L), color = accent, style = MaterialTheme.typography.bodySmall.merge(NumberStyle))
                AnimatedContent(ch.label, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "chapter") { l ->
                    Text(l, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        Column {
            SeekBar(state, accent, Color.White.copy(alpha = 0.18f), a.seekTo, chapters = chapters) { draggingMs = it }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val num = MaterialTheme.typography.bodyLarge.merge(NumberStyle)
                Text(
                    if (draggingMs != null) "跳至 ${Fmt.clock(shownPos)}" else Fmt.clock(shownPos),
                    style = num,
                    color = if (draggingMs != null) accent else Color.White.copy(alpha = 0.85f),
                )
                Spacer(Modifier.weight(1f))
                if (state.durationMs > 0) {
                    Text("-" + Fmt.clock((state.durationMs - shownPos).coerceAtLeast(0)), style = num, color = Color.White.copy(alpha = 0.85f))
                }
            }
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val k = (maxWidth / 560.dp).coerceIn(if (compactHeight) 0.56f else if (tight) 0.64f else 0.72f, 1f)
            val actionCount = 2 + (if (ep != null) 1 else 0) + (if (ep != null && canTranscript) 1 else 0)
            val actionGap = if (compactHeight) 12.dp else 16.dp
            val btnHeight = if (compactHeight) 52.dp else 60.dp
            val btnWidth = ((maxWidth - actionGap * (actionCount - 1)) / actionCount).coerceIn(64.dp, 84.dp)
            val fabBase = when {
                compactHeight -> 98.dp
                tight -> 114.dp
                else -> 124.dp
            }
            Column(verticalArrangement = Arrangement.spacedBy(if (compactHeight) 10.dp else 14.dp)) {
                // 车机主控三件套：对称居中，外环平滑映射播放进度（一圈 = 100%）
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy((if (compactHeight) 24.dp else 38.dp) * k, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SkipButton(false, Color.White, 66.dp * k, ep != null, a.back)
                    PlayFab(
                        playing = state.isPlaying,
                        buffering = state.buffering,
                        enabled = ep != null,
                        size = fabBase * k,
                        bg = accent,
                        fg = Color(0xFF111217),
                        onClick = a.toggle,
                        progress = ringProgress,
                        instantProgress = draggingMs != null,
                    )
                    SkipButton(true, Color.White, 66.dp * k, ep != null, a.forward)
                }
                // 纯图标次级操作栏（仅非 1x 倍速时显示数值），居中与主控区等宽呼应
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(actionGap, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SpeedAction(
                        speed = state.speed,
                        accent = accent,
                        width = btnWidth,
                        height = btnHeight,
                        onClick = a.cycleSpeed,
                    )
                    IconAction(
                        icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                        desc = "播放列表",
                        accent = accent,
                        width = btnWidth,
                        height = btnHeight,
                        iconSize = 32.dp,
                        onClick = a.openQueue,
                    )
                    if (ep != null) {
                        IconAction(
                            icon = Icons.Outlined.Info,
                            desc = "简介与章节",
                            accent = accent,
                            width = btnWidth,
                            height = btnHeight,
                            active = landscape && activePane == PlayerPane.Notes,
                            onClick = {
                                if (landscape && activePane != PlayerPane.Notes) a.selectPane(PlayerPane.Notes)
                                else a.openEpisode()
                            },
                        )
                    }
                    if (ep != null && canTranscript) {
                        IconAction(
                            icon = Icons.Outlined.Subtitles,
                            desc = "文字稿",
                            accent = accent,
                            width = btnWidth,
                            height = btnHeight,
                            active = activePane == PlayerPane.Transcript,
                            onClick = a.toggleTranscript,
                        )
                    }
                }
            }
        }
    }
}

/** 正在说的那一句：最后一个开始时间不晚于 [positionMs] 的句子；还没开始时是 -1 */
fun currentLine(lines: List<TranscriptLine>, positionMs: Long): Int {
    var lo = 0
    var hi = lines.size - 1
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].startMs <= positionMs) { ans = mid; lo = mid + 1 } else hi = mid - 1
    }
    return ans
}

@Composable
private fun GlassPane(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(28.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(28.dp)),
    ) { content() }
}

@Composable
private fun TranscriptCard(
    t: TranscriptUi,
    positionMs: Long,
    accent: Color,
    sizeLevel: Int,
    onSeek: (Long) -> Unit,
    onCycleSize: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    GlassPane(modifier) {
        androidx.compose.animation.Crossfade(t, Modifier.fillMaxSize(), animationSpec = tween(280), label = "transcriptState") { s ->
            when (s) {
                TranscriptUi.Loading -> Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                ) {
                    CircularProgressIndicator(Modifier.size(44.dp), color = accent, strokeWidth = 3.5.dp)
                    Text("正在加载文字稿…", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.titleSmall)
                }
                is TranscriptUi.None -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                ) {
                    Icon(Icons.Outlined.Subtitles, null, tint = Color.White.copy(alpha = 0.3f), modifier = Modifier.size(48.dp))
                    Text(s.message, color = Color.White.copy(alpha = 0.78f), style = MaterialTheme.typography.titleMedium)
                    if (s.retryable) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .heightIn(min = Dims.touch)
                                .clip(RoundedCornerShape(20.dp))
                                .background(accent.copy(alpha = 0.22f))
                                .border(1.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(20.dp))
                                .pressable(pressedScale = 0.93f) { onRetry() }
                                .padding(horizontal = 20.dp),
                        ) {
                            Icon(Icons.Filled.Refresh, null, tint = accent, modifier = Modifier.size(22.dp))
                            Text("重试", color = accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                is TranscriptUi.Ready -> TranscriptLines(s.lines, positionMs, accent, sizeLevel, onSeek, onCycleSize)
            }
        }
    }
}

@Composable
private fun TranscriptLines(
    lines: List<TranscriptLine>,
    positionMs: Long,
    accent: Color,
    sizeLevel: Int,
    onSeek: (Long) -> Unit,
    onCycleSize: () -> Unit,
) {
    val pos by rememberUpdatedState(positionMs)
    // 进度每 0.5 秒变一次而句子几秒才换，只在换句时重组
    val current by remember(lines) { derivedStateOf { currentLine(lines, pos) } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (currentLine(lines, positionMs) - 1).coerceAtLeast(0))
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var manualBrowse by remember { mutableStateOf(false) }
    var touchedAt by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(dragged) {
        if (dragged) {
            manualBrowse = true
            touchedAt = android.os.SystemClock.elapsedRealtime()
        }
    }
    LaunchedEffect(current, dragged) {
        if (dragged || current < 0) return@LaunchedEffect
        val idle = android.os.SystemClock.elapsedRealtime() - touchedAt
        if (manualBrowse && idle < 6_000) delay(6_000 - idle)
        manualBrowse = false
        val lead = (list.layoutInfo.viewportSize.height / 4).coerceAtLeast(0)
        list.animateScrollToItem(current, -lead)
    }

    val currentOffScreen by remember(list, current) {
        derivedStateOf {
            val vis = list.layoutInfo.visibleItemsInfo
            current >= 0 && vis.isNotEmpty() && vis.none { it.index == current }
        }
    }

    val lvl = sizeLevel.coerceIn(0, TRANSCRIPT_FONT_SP.lastIndex)
    val fontSize = TRANSCRIPT_FONT_SP[lvl]
    val lineHeight = TRANSCRIPT_LINE_SP[lvl]

    Column(Modifier.fillMaxSize()) {
        // 顶部工具栏：跟随状态 + 回到当前 + 字号切换
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (manualBrowse) Color.White.copy(alpha = 0.35f) else accent))
            Text(
                if (manualBrowse) "手动浏览 · 点句跳转" else "文字稿 · 跟随播放",
                color = Color.White.copy(alpha = 0.72f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AnimatedVisibility(
                visible = (manualBrowse || currentOffScreen) && current >= 0,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(150)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(accent.copy(alpha = 0.24f))
                        .pressable(pressedScale = 0.94f) {
                            manualBrowse = false
                            touchedAt = 0L
                            scope.launch {
                                val lead = (list.layoutInfo.viewportSize.height / 4).coerceAtLeast(0)
                                list.animateScrollToItem(current.coerceAtLeast(0), -lead)
                            }
                        }
                        .padding(horizontal = 14.dp),
                ) {
                    Icon(Icons.Filled.MyLocation, null, tint = accent, modifier = Modifier.size(18.dp))
                    Text("回到当前", color = accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.10f))
                    .pressable(pressedScale = 0.94f) { onCycleSize() }
                    .padding(horizontal = 14.dp),
            ) {
                Icon(Icons.Filled.FormatSize, "文字稿字号", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(18.dp))
                Text(TRANSCRIPT_SIZE_LABELS[lvl], color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))

        LazyColumn(
            state = list,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f).fillMaxWidth()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val fade = 42.dp.toPx().coerceAtMost(size.height / 5)
                    drawRect(
                        Brush.verticalGradient(0f to Color.Transparent, fade / size.height to Color.Black, 1f - fade / size.height to Color.Black, 1f to Color.Transparent),
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            items(lines.size) { i ->
                val line = lines[i]
                val on = i == current
                val past = current >= 0 && i < current
                val bg by animateColorAsState(if (on) accent.copy(alpha = 0.17f) else Color.Transparent, tween(280), label = "lineBg")
                val textAlpha by animateFloatAsState(when { on -> 1f; past -> 0.44f; else -> 0.72f }, tween(280), label = "lineAlpha")
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(bg)
                        .pressable(pressedScale = 0.985f) {
                            manualBrowse = false
                            touchedAt = 0L
                            onSeek(line.startMs)
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    // 当前句左侧高亮指示条
                    Box(
                        Modifier
                            .padding(top = 4.dp, end = 12.dp)
                            .width(4.dp)
                            .height(24.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (on) accent else Color.Transparent),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            Fmt.clock(line.startMs),
                            color = if (on) accent else Color.White.copy(alpha = 0.42f),
                            style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
                            fontSize = 15.sp,
                        )
                        Text(
                            line.text,
                            color = Color.White.copy(alpha = textAlpha),
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
            item {
                Text(
                    "* 文稿由小宇宙自动生成，点击任意一句可立即跳转",
                    color = Color.White.copy(alpha = 0.42f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun NotesCard(
    ep: Episode,
    chapters: List<ShownotesParser.Chapter>,
    positionMs: Long,
    accent: Color,
    onSeek: (Long) -> Unit,
    onOpenEpisode: () -> Unit,
    onOpenPodcast: () -> Unit,
    modifier: Modifier,
) {
    val activeIdx = remember(chapters, positionMs / 1000L) { ShownotesParser.currentChapter(chapters, positionMs) }
    val bodyText = remember(ep.eid, ep.shownotes, ep.description, chapters) {
        val raw = ShownotesParser.plainText(ep.shownotes.ifEmpty { ep.description })
        if (chapters.isEmpty()) raw
        else raw.lines().filter { line -> ShownotesParser.timestamps(line).isEmpty() }.joinToString("\n")
    }
    GlassPane(modifier) {
        Column(Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(
                    if (chapters.isNotEmpty()) "章节与简介 · ${chapters.size} 个时间点" else "单集简介",
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (ep.pid.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.10f))
                            .pressable(pressedScale = 0.94f) { onOpenPodcast() }
                            .padding(horizontal = 14.dp),
                    ) {
                        Text("节目主页", color = Color.White.copy(alpha = 0.88f), style = MaterialTheme.typography.labelMedium)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(accent.copy(alpha = 0.22f))
                        .pressable(pressedScale = 0.94f) { onOpenEpisode() }
                        .padding(horizontal = 14.dp),
                ) {
                    Text("完整详情", color = accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))

            LazyColumn(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                if (chapters.isNotEmpty()) {
                    items(chapters.size) { i ->
                        val ch = chapters[i]
                        val on = i == activeIdx
                        val bg by animateColorAsState(if (on) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.04f), tween(240), label = "chBg")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(bg)
                                .pressable(pressedScale = 0.985f) { onSeek(ch.seconds * 1000L) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Text(
                                Fmt.clock(ch.seconds * 1000L),
                                color = if (on) accent else Color.White.copy(alpha = 0.65f),
                                style = MaterialTheme.typography.bodyMedium.merge(NumberStyle),
                                modifier = Modifier.width(76.dp),
                            )
                            Text(
                                ch.label,
                                color = if (on) Color.White else Color.White.copy(alpha = 0.82f),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
                if (bodyText.isNotEmpty()) {
                    item {
                        Text(
                            bodyText,
                            color = Color.White.copy(alpha = 0.78f),
                            style = MaterialTheme.typography.bodyLarge,
                            lineHeight = 32.sp,
                        )
                    }
                } else if (chapters.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                            Text("这一集还没有简介", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ProgressRing(progress: Float, color: Color, size: Dp) {
    Canvas(Modifier.size(size).rotate(-90f)) {
        val w = 3.dp.toPx()
        drawArc(color.copy(alpha = 0.2f), 0f, 360f, false, style = Stroke(w))
        drawArc(color, 0f, 360f * progress.coerceIn(0f, 1f), false, style = Stroke(w, cap = StrokeCap.Round))
    }
}
