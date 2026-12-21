package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.shadow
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
import com.ryan.xyzcar.ui.MotionEase
import com.ryan.xyzcar.ui.activeIndex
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
    Queue("列表"),
    Notes("简介"),
    Transcript("文字稿"),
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
    val openPodcastById: (String) -> Unit = {},
    val openEpisodeById: (String) -> Unit = {},
    val expand: () -> Unit = {},
    val collapse: () -> Unit = {},
    val toggleQueue: () -> Unit = {},
    val toggleNotes: () -> Unit = {},
    val toggleTranscript: () -> Unit = {},
    val selectPane: (PlayerPane) -> Unit = {},
    val cycleTranscriptSize: () -> Unit = {},
    val retryTranscript: () -> Unit = {},
    val playQueueItem: (Episode) -> Unit = {},
    val moveQueueTop: (Episode, Int) -> Unit = { _, _ -> },
    val moveQueueBy: (Episode, Int) -> Unit = { _, _ -> },
    val removeQueueItem: (Episode) -> Unit = {},
    val clearQueue: () -> Unit = {},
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
private fun SkipIcon(seconds: Int, forward: Boolean, tint: Color, size: Dp, kick: Float = 0f) {
    val numSize = with(LocalDensity.current) { (size * 0.3f).toSp() }
    val dir = if (forward) 1f else -1f
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) {
        Icon(
            Icons.Filled.Replay,
            null,
            tint = tint,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = if (forward) -1f else 1f
                rotationZ = dir * 32f * kick
            },
        )
        Text(
            "$seconds",
            color = tint,
            fontSize = numSize,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .padding(top = size * 0.09f)
                .graphicsLayer {
                    val s = 1f + 0.13f * kick
                    scaleX = s
                    scaleY = s
                    translationX = dir * 3.5.dp.toPx() * kick
                },
        )
    }
}

@Composable
private fun SkipButton(forward: Boolean, tint: Color, iconSize: Dp, enabled: Boolean, onClick: () -> Unit) {
    val seconds = if (forward) 30 else 15
    val scope = rememberCoroutineScope()
    val kick = remember { Animatable(0f) }
    val halo = remember { Animatable(0f) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size((iconSize * 1.4f).coerceAtLeast(Dims.touch))
            .clip(CircleShape)
            .semantics { contentDescription = if (forward) "前进 $seconds 秒" else "后退 $seconds 秒" }
            .pressable(enabled, pressedScale = 0.89f) {
                scope.launch {
                    kick.snapTo(1f)
                    kick.animateTo(0f, spring(dampingRatio = 0.68f, stiffness = 420f))
                }
                scope.launch {
                    halo.snapTo(1f)
                    halo.animateTo(0f, tween(300, easing = FastOutSlowInEasing))
                }
                onClick()
            },
    ) {
        if (halo.value > 0.01f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = halo.value * 0.18f }
                    .background(Color.White, CircleShape),
            )
        }
        SkipIcon(seconds, forward, if (enabled) tint else tint.copy(alpha = 0.3f), iconSize, kick.value)
    }
}

/** 播放 ⇄ 暂停矢量形变图标：圆角三角与双竖条弹性分裂/聚拢 */
@Composable
private fun MorphPlayPauseIcon(playing: Boolean, tint: Color, modifier: Modifier) {
    val t by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 360f),
        label = "playPauseMorph",
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val c = t.coerceIn(0f, 1f)
        // 轻微旋转带动形变节奏，静止态（0 或 1）角度归零
        val twist = (1f - kotlin.math.abs(c * 2f - 1f)) * 12f
        rotate(twist) {
            when {
                c <= 0.02f -> {
                    val path = Path().apply {
                        moveTo(w * 0.24f, h * 0.15f)
                        lineTo(w * 0.84f, h * 0.50f)
                        lineTo(w * 0.24f, h * 0.85f)
                        close()
                    }
                    drawPath(path, tint)
                    drawPath(path, tint, style = Stroke(width = w * 0.09f, join = StrokeJoin.Round, cap = StrokeCap.Round))
                }
                c >= 0.98f -> {
                    val barW = w * 0.21f
                    val barH = h * 0.68f
                    val r = CornerRadius(barW * 0.42f)
                    val top = (h - barH) / 2f
                    drawRoundRect(tint, Offset(w * 0.21f, top), Size(barW, barH), r)
                    drawRoundRect(tint, Offset(w * 0.58f, top), Size(barW, barH), r)
                }
                else -> {
                    fun lx(a: Float, b: Float) = w * (a + (b - a) * c)
                    fun ly(a: Float, b: Float) = h * (a + (b - a) * c)
                    val left = Path().apply {
                        moveTo(lx(0.24f, 0.21f), ly(0.15f, 0.16f))
                        lineTo(lx(0.55f, 0.42f), ly(0.325f, 0.16f))
                        lineTo(lx(0.55f, 0.42f), ly(0.675f, 0.84f))
                        lineTo(lx(0.24f, 0.21f), ly(0.85f, 0.84f))
                        close()
                    }
                    val right = Path().apply {
                        moveTo(lx(0.54f, 0.58f), ly(0.32f, 0.16f))
                        lineTo(lx(0.84f, 0.79f), ly(0.50f, 0.16f))
                        lineTo(lx(0.84f, 0.79f), ly(0.50f, 0.84f))
                        lineTo(lx(0.54f, 0.68f), ly(0.68f, 0.84f))
                        close()
                    }
                    val joinStroke = Stroke(width = w * 0.07f, join = StrokeJoin.Round, cap = StrokeCap.Round)
                    drawPath(left, tint)
                    drawPath(left, tint, style = joinStroke)
                    drawPath(right, tint)
                    drawPath(right, tint, style = joinStroke)
                }
            }
        }
    }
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
    resolving: Boolean = false,
    progressProvider: (() -> Float)? = null,
    instantProgressProvider: () -> Boolean = { false },
    minTouch: Dp = Dims.touch,
) {
    // 缓冲持续超过 600ms 才切转圈，避免拖动进度条或瞬时抖动时闪烁；主动起播同步等待（resolving）则立即反馈
    var showBuffering by remember { mutableStateOf(false) }
    LaunchedEffect(buffering, enabled) {
        if (buffering && enabled) {
            delay(600)
            showBuffering = true
        } else {
            showBuffering = false
        }
    }
    val showSpinner = resolving || showBuffering
    val scope = rememberCoroutineScope()
    val pulse = remember { Animatable(0f) }
    val bounce = remember { Animatable(1f) }
    val ringColor = remember(bg) { lerp(bg, Color.White, 0.30f) }
    val hasRing = progressProvider != null
    val breath = if (hasRing && playing && enabled) {
        rememberInfiniteTransition(label = "playBreath").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "breathVal",
        )
    } else null
    val ringAlpha = animateFloatAsState(if (playing) 1f else 0.62f, tween(350), label = "ringAlpha")
    val strokeDp = (size * 0.042f).coerceIn(3.dp, 5.dp)
    val gapDp = (size * 0.055f).coerceIn(4.dp, 7.dp)
    val innerSize = if (hasRing) (size - (strokeDp + gapDp) * 2).coerceAtLeast(size * 0.72f) else size
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(minTouch))
            .clip(CircleShape)
            .semantics {
                val base = if (playing) "暂停" else "播放"
                contentDescription = if (progressProvider != null) {
                    "$base，进度 ${(progressProvider().coerceIn(0f, 1f) * 100).toInt()}%"
                } else base
            }
            .pressable(enabled, pressedScale = 0.90f) {
                scope.launch {
                    pulse.snapTo(0f)
                    pulse.animateTo(1f, tween(460, easing = FastOutSlowInEasing))
                }
                scope.launch {
                    bounce.snapTo(0.92f)
                    bounce.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 420f))
                }
                onClick()
            },
    ) {
        if (progressProvider != null) {
            PlayFabRing(
                progressProvider = progressProvider,
                instantProgressProvider = instantProgressProvider,
                enabled = enabled,
                bg = bg,
                ringColor = ringColor,
                strokeDp = strokeDp,
                pulse = pulse,
                breath = breath,
                ringAlpha = ringAlpha,
            )
        }
        val discBrush = remember(bg, enabled) {
            val base = if (enabled) bg else bg.copy(alpha = 0.35f)
            Brush.verticalGradient(listOf(lerp(base, Color.White, 0.16f), base, lerp(base, Color.Black, 0.10f)))
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(innerSize)
                .graphicsLayer {
                    val s = bounce.value * (1f + 0.014f * (breath?.value ?: 0f))
                    scaleX = s
                    scaleY = s
                }
                .clip(CircleShape)
                .background(discBrush)
                .then(
                    if (hasRing && enabled) Modifier.border(1.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                    else Modifier,
                ),
        ) {
            androidx.compose.animation.Crossfade(showSpinner, animationSpec = tween(220), label = "fabBuf") { buf ->
                if (buf) CircularProgressIndicator(Modifier.size(innerSize * 0.42f), color = fg, strokeWidth = 3.dp)
                else MorphPlayPauseIcon(playing = playing, tint = fg, modifier = Modifier.size(innerSize * 0.48f))
            }
        }
    }
}

@Composable
private fun PlayFabRing(
    progressProvider: () -> Float,
    instantProgressProvider: () -> Boolean,
    enabled: Boolean,
    bg: Color,
    ringColor: Color,
    strokeDp: Dp,
    pulse: Animatable<Float, *>,
    breath: State<Float>?,
    ringAlpha: State<Float>,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progressProvider().coerceIn(0f, 1f),
        animationSpec = tween(if (instantProgressProvider()) 0 else 450),
        label = "fabProgress",
    )
    Canvas(Modifier.fillMaxSize()) {
        val strokePx = strokeDp.toPx()
        val inset = strokePx / 2f + 1.dp.toPx()
        val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
        val topLeft = Offset(inset, inset)
        // 点击扩散光波
        if (pulse.value in 0.01f..0.99f) {
            val p = pulse.value
            val r = (this.size.minDimension * 0.38f) + (this.size.minDimension * 0.16f * p)
            drawCircle(
                color = ringColor.copy(alpha = (1f - p) * 0.38f),
                radius = r,
                style = Stroke(width = (3.5.dp.toPx() * (1f - p * 0.6f))),
            )
        }
        // 轨道底环
        drawArc(
            color = Color.White.copy(alpha = 0.14f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        val sweep = 360f * animatedProgress
        if (enabled && sweep > 0.5f) {
            val glowAlpha = (0.18f + 0.14f * (breath?.value ?: 0f)) * ringAlpha.value
            drawArc(
                color = bg.copy(alpha = glowAlpha),
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx * 2.4f, cap = StrokeCap.Round),
            )
            drawArc(
                color = ringColor.copy(alpha = ringAlpha.value),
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

/** 控制组放最左：左舵车驾驶员离屏幕左侧最近 */
@Composable
fun MiniPlayer(
    state: PlayerUi,
    queueSize: Int,
    a: PlayerActions,
    modifier: Modifier = Modifier,
    positionMsProvider: () -> Long = { state.positionMs },
) {
    val x = Xyz
    val ep = state.episode
    val accent = MaterialTheme.colorScheme.primary
    val showSkeleton = state.syncingBar && !state.isPlaying && !state.buffering && !state.resolving
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val wide = maxWidth >= 760.dp
        val tight = maxWidth < 400.dp
        val fabSize = if (tight) 54.dp else 60.dp
        val coverSize = if (tight) 52.dp else 60.dp
        val qTouch = if (tight) 58.dp else Dims.touch
        Box(
            Modifier
                .fillMaxWidth()
                .height(Dims.miniPlayer)
                .card(RoundedCornerShape(24.dp), x.card, x.shadow, x.border, 18.dp)
                .pressable(enabled = ep != null && !showSkeleton, pressedScale = 0.985f) { a.expand() },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxSize().padding(start = 8.dp, end = if (tight) 6.dp else 10.dp)) {
                if (wide) SkipButton(false, x.text, 44.dp, ep != null && !showSkeleton, a.back)
                PlayFab(
                    playing = state.isPlaying,
                    buffering = state.buffering,
                    enabled = ep != null || showSkeleton || state.resolving,
                    size = fabSize,
                    bg = accent,
                    fg = MaterialTheme.colorScheme.onPrimary,
                    onClick = a.toggle,
                    resolving = state.resolving,
                    minTouch = if (state.errorMessage != null) 64.dp else qTouch,
                )
                if (wide) SkipButton(true, x.text, 44.dp, ep != null && !showSkeleton, a.forward)
                Spacer(Modifier.width(if (wide) 14.dp else if (tight) 8.dp else 10.dp))
                AnimatedContent(
                    targetState = showSkeleton,
                    transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(180)) },
                    modifier = Modifier.weight(1f),
                    label = "miniSyncBody",
                ) { skeleton ->
                    if (skeleton) {
                        MiniPlayerSkeletonBody(coverSize, tight)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            AnimatedContent(ep, contentKey = { it?.eid }, transitionSpec = { (fadeIn(tween(300)) + scaleIn(initialScale = 0.9f)) togetherWith fadeOut(tween(200)) }, label = "miniCover") { e ->
                                Cover(e?.coverUrl.orEmpty(), coverSize, title = e?.podcastTitle.orEmpty(), color = e?.color, radius = 10.dp)
                            }
                            Spacer(Modifier.width(if (tight) 10.dp else 14.dp))
                            Column(Modifier.weight(1f)) {
                                AnimatedContent(ep?.title, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "miniTitle") { title ->
                                    Text(
                                        title ?: "暂无播放", style = MaterialTheme.typography.titleSmall, color = if (title != null) x.text else x.sub,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                AnimatedContent(
                                    targetState = state.errorMessage,
                                    transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(180)) },
                                    label = "miniSub",
                                ) { err ->
                                    if (err != null) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                Icons.Outlined.ErrorOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                err,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                color = MaterialTheme.colorScheme.error,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    } else {
                                        MiniPlayerSubtitle(
                                            hasEpisode = ep != null,
                                            podcastTitle = ep?.podcastTitle.orEmpty(),
                                            durationMs = state.durationMs,
                                            positionMsProvider = positionMsProvider,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Box {
                    RoundIconButton(Icons.AutoMirrored.Filled.QueueMusic, "播放列表", size = qTouch, minTouch = qTouch, plain = true, tint = x.text, onClick = a.openQueue)
                    if (queueSize > 0) {
                        Text(
                            "$queueSize", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 6.dp).clip(CircleShape).background(x.accent).padding(horizontal = 7.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            if (!showSkeleton && ep != null && state.durationMs > 0) {
                MiniPlayerProgressBar(
                    durationMs = state.durationMs,
                    accent = accent,
                    positionMsProvider = positionMsProvider,
                    modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 24.dp, vertical = 5.dp).height(3.dp),
                )
            }
        }
    }
}

@Composable
private fun MiniPlayerSubtitle(
    hasEpisode: Boolean,
    podcastTitle: String,
    durationMs: Long,
    positionMsProvider: () -> Long,
) {
    Text(
        when {
            !hasEpisode -> "选择单集开始收听"
            durationMs > 0 -> "${Fmt.clock(positionMsProvider())} / ${Fmt.clock(durationMs)} · $podcastTitle"
            else -> podcastTitle
        },
        style = MaterialTheme.typography.bodyMedium.merge(NumberStyle).copy(fontWeight = FontWeight.Medium),
        color = Xyz.sub,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun MiniPlayerProgressBar(
    durationMs: Long,
    accent: Color,
    positionMsProvider: () -> Long,
    modifier: Modifier = Modifier,
) {
    val p by animateFloatAsState((positionMsProvider().toFloat() / durationMs).coerceIn(0f, 1f), tween(450), label = "miniProgress")
    val track = accent.copy(alpha = 0.28f)
    Canvas(modifier) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        drawRoundRect(accent, size = Size(size.width * p, size.height), cornerRadius = r)
    }
}

@Composable
private fun MiniPlayerSkeletonBody(coverSize: Dp, tight: Boolean) {
    val t = rememberInfiniteTransition(label = "miniSkeleton")
    val a by t.animateFloat(0.42f, 0.95f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "miniSkeletonAlpha")
    val fill = Xyz.fill
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().alpha(a)) {
        Box(Modifier.size(coverSize).clip(RoundedCornerShape(10.dp)).background(fill))
        Spacer(Modifier.width(if (tight) 10.dp else 14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth(0.62f).height(20.dp).clip(RoundedCornerShape(6.dp)).background(fill))
            Box(Modifier.fillMaxWidth(0.38f).height(16.dp).clip(RoundedCornerShape(6.dp)).background(fill))
        }
    }
}

private fun playerAccent(c: ThemeColor?): Color {
    val candidates = listOfNotNull(c?.light, c?.original).mapNotNull { parseHex(it) }
    return candidates.firstOrNull { it.luminance() > 0.28f } ?: Color(0xFF56BBE8)
}

/** 氛围背景：由服务端返回的封面三色（original / dark / light）合成多层柔光，切集平滑过渡 */
@Composable
private fun AmbientBackdrop(c: ThemeColor?, playing: Boolean, modifier: Modifier = Modifier) {
    val rawDark = parseHex(c?.dark ?: "") ?: parseHex(c?.original ?: "") ?: Color(0xFF233240)
    val rawOrig = parseHex(c?.original ?: "") ?: rawDark
    val rawLight = parseHex(c?.light ?: "") ?: rawOrig

    val base by animateColorAsState(lerp(rawDark, Color(0xFF0A0C10), 0.72f), tween(750), label = "bgBase")
    val orbPrimary by animateColorAsState(lerp(rawOrig, rawDark, 0.32f), tween(750), label = "bgOrb1")
    val orbHighlight by animateColorAsState(lerp(rawLight, rawOrig, 0.35f), tween(750), label = "bgOrb2")
    val orbDeep by animateColorAsState(lerp(rawDark, Color(0xFF0E131B), 0.45f), tween(750), label = "bgOrb3")

    val drift = if (playing) {
        rememberInfiniteTransition(label = "bgDrift").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Reverse),
            label = "driftPhase",
        )
    } else null

    Box(modifier.fillMaxSize().drawWithCache {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@drawWithCache onDrawBehind { drawRect(base) }
        // 渐变只跟随尺寸和主题重建。播放时仅平移画布，不逐帧创建 Shader。
        val primary = Brush.radialGradient(
            listOf(orbPrimary.copy(alpha = 0.52f), orbPrimary.copy(alpha = 0.16f), Color.Transparent),
            center = Offset.Zero, radius = w * 0.58f,
        )
        val highlight = Brush.radialGradient(
            listOf(orbHighlight.copy(alpha = 0.24f), orbPrimary.copy(alpha = 0.08f), Color.Transparent),
            center = Offset.Zero, radius = w * 0.52f,
        )
        val shadeCenter = Offset(w * 0.35f, h * 0.95f)
        val shade = Brush.radialGradient(
            listOf(orbDeep.copy(alpha = 0.42f), Color.Transparent), center = shadeCenter, radius = w * 0.55f,
        )
        val veil = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.10f), 0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.32f),
        )
        onDrawBehind {
            val t = drift?.value ?: 0.5f
            drawRect(base)
            translate(w * (0.16f + 0.05f * t), h * (0.20f + 0.04f * t)) {
                drawCircle(primary, w * 0.58f, Offset.Zero)
            }
            translate(w * (0.78f - 0.04f * t), h * (0.46f - 0.05f * t)) {
                drawCircle(highlight, w * 0.52f, Offset.Zero)
            }
            drawCircle(shade, w * 0.55f, shadeCenter)
            drawRect(veil)
        }
    })
}

@Composable
fun SeekBar(
    state: PlayerUi,
    accent: Color,
    track: Color,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    chapters: List<ShownotesParser.Chapter> = emptyList(),
    hitHeight: Dp = Dims.progressHit,
    onDraggingMs: ((Long?) -> Unit)? = null,
    positionMsProvider: () -> Long = { state.positionMs },
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = state.durationMs.coerceAtLeast(1)
    val posMs = positionMsProvider()
    val live = (posMs.toFloat() / dur).coerceIn(0f, 1f)
    val shown by animateFloatAsState(dragging ?: live, tween(if (dragging != null) 0 else 450), label = "seek")
    val enabled = state.episode != null && state.durationMs > 0
    val progressBrush = remember(accent) {
        Brush.horizontalGradient(listOf(accent.copy(alpha = 0.85f), lerp(accent, Color.White, 0.22f)))
    }
    val ticks = remember(chapters, state.durationMs) {
        chapters.map { it.seconds * 1000f / dur }.filter { it in 0.01f..0.99f }.toFloatArray()
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(hitHeight)
            .semantics { contentDescription = "播放进度 ${Fmt.clock(posMs)}" }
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
        val thumb by animateFloatAsState(if (dragging != null) 1.45f else 1f, spring(dampingRatio = 0.7f, stiffness = 420f), label = "thumb")
        val barH by animateDpAsState(if (dragging != null) 10.dp else 7.dp, spring(dampingRatio = 0.75f, stiffness = 420f), label = "barH")
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            val h = barH.toPx()
            val y = (size.height - h) / 2
            drawRoundRect(track, Offset(0f, y), Size(size.width, h), CornerRadius(h / 2))
            if (shown > 0.001f) {
                drawRoundRect(
                    progressBrush,
                    Offset(0f, y),
                    Size(size.width * shown, h),
                    CornerRadius(h / 2),
                )
            }
            val tickW = 2.dp.toPx()
            for (ratio in ticks) {
                drawRoundRect(
                    Color.White.copy(alpha = 0.55f),
                    Offset(size.width * ratio - tickW / 2, y),
                    Size(tickW, h),
                    CornerRadius(tickW / 2),
                )
            }
            val cx = size.width * shown
            val cy = size.height / 2
            val r = 9.dp.toPx() * thumb
            drawCircle(accent.copy(alpha = 0.28f), r * 1.45f, Offset(cx, cy))
            drawCircle(Color.White, r, Offset(cx, cy))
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
    DockButton(desc, accent, width, height, active, onClick) { fg ->
        Icon(icon, null, tint = fg, modifier = Modifier.size(iconSize))
    }
}

@Composable
private fun DockButton(
    desc: String, accent: Color, width: Dp, height: Dp, active: Boolean,
    onClick: () -> Unit, content: @Composable (Color) -> Unit,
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
    ) { content(fg) }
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
    DockButton("播放倍速 $label", accent, width, height, custom, onClick) { fg ->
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
private fun WhiteIcon(icon: ImageVector, desc: String, size: Dp, enabled: Boolean = true, alpha: Float = 1f, minTouch: Dp = Dims.touch, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size.coerceAtLeast(minTouch)).clip(CircleShape).pressable(enabled, pressedScale = 0.88f) { onClick() },
    ) {
        Icon(icon, desc, tint = Color.White.copy(alpha = if (enabled) alpha else 0.3f), modifier = Modifier.size(size * 0.66f))
    }
}

/** 横屏时控制在左（靠驾驶位一侧），默认右侧展示文字稿，底部图标可平滑切换封面 / 待播列表 / 简介与章节 / 文字稿 */
@Composable
fun FullPlayer(
    state: PlayerUi,
    a: PlayerActions,
    modifier: Modifier = Modifier,
    queue: List<Episode> = emptyList(),
    pane: PlayerPane = PlayerPane.Transcript,
    transcript: TranscriptUi? = null,
    transcriptSize: Int = 1,
    positionMs: State<Long> = rememberUpdatedState(state.positionMs),
) {
    val ep = state.episode
    val accent by animateColorAsState(playerAccent(ep?.color), tween(600), label = "playerAccent")
    val chapters = remember(ep?.eid, ep?.shownotes, ep?.description) {
        if (ep == null) emptyList() else ShownotesParser.chapters(ep.shownotes.ifEmpty { ep.description })
    }
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { } }, // 吃掉点击，不穿透到下面的页面
    ) {
        AmbientBackdrop(ep?.color, state.isPlaying)
        val landscape = maxWidth > maxHeight * 1.15f && maxWidth >= 720.dp
        val winWidth = maxWidth
        val winHeight = maxHeight
        // 准方形大窗（如 900×780）也允许展开大图与右侧面板，不落入矮分屏小窗
        val bigCover = landscape || maxHeight >= 680.dp
        val effectivePane = when {
            ep == null && pane != PlayerPane.Queue -> PlayerPane.Cover
            landscape -> pane
            bigCover && (pane == PlayerPane.Transcript || pane == PlayerPane.Queue) -> pane
            else -> PlayerPane.Cover
        }
        val coverSize = when {
            landscape -> min(maxHeight * 0.60f, min(maxWidth, 1520.dp) * 0.34f)
            bigCover -> min(maxWidth * 0.58f, maxHeight * 0.32f)
            maxWidth < 500.dp -> 76.dp
            else -> 92.dp
        }
        val shortWin = winHeight < 520.dp
        val ultraShort = winHeight < 460.dp
        val padH = if (!landscape && maxWidth < 500.dp) 20.dp else 32.dp
        val padV = when {
            ultraShort -> 6.dp
            shortWin || (!landscape && maxWidth < 500.dp) -> 10.dp
            else -> 18.dp
        }
        val collapseSize = when {
            ultraShort -> 48.dp
            shortWin -> 56.dp
            else -> 72.dp
        }
        val collapseTouch = if (shortWin) collapseSize else Dims.touch
        val cover = @Composable {
            val coverRadius = if (bigCover) 22.dp else 14.dp
            AnimatedContent(ep, contentKey = { it?.eid }, transitionSpec = { (fadeIn(tween(400)) + scaleIn(initialScale = 0.92f)) togetherWith fadeOut(tween(250)) }, label = "bigCover") { e ->
                Box(Modifier.clip(RoundedCornerShape(coverRadius)).pressable(e != null, pressedScale = 0.98f) { a.openEpisode() }) {
                    Cover(e?.coverUrl.orEmpty(), coverSize, title = e?.podcastTitle.orEmpty(), color = e?.color, radius = coverRadius)
                }
            }
        }
        val paneOffset = with(LocalDensity.current) { 10.dp.roundToPx() }
        val paneContent = @Composable { container: Modifier ->
            AnimatedContent(
                effectivePane, container,
                transitionSpec = {
                    (fadeIn(tween(320, easing = MotionEase)) +
                        slideInVertically(tween(320, easing = MotionEase)) { paneOffset }) togetherWith
                        fadeOut(tween(220, easing = MotionEase))
                },
                contentAlignment = Alignment.Center,
                label = "playerPane",
            ) { p ->
                val paneSize = if (landscape) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(coverSize + 40.dp)
                when (p) {
                    PlayerPane.Cover -> if (landscape) Box(paneSize, contentAlignment = Alignment.Center) { cover() } else cover()
                    PlayerPane.Queue -> QueueCard(
                        queue = queue,
                        accent = accent,
                        onPlay = a.playQueueItem,
                        onTop = a.moveQueueTop,
                        onMoveBy = a.moveQueueBy,
                        onRemove = a.removeQueueItem,
                        onClear = a.clearQueue,
                        modifier = paneSize,
                    )
                    PlayerPane.Transcript -> TranscriptCard(
                        t = transcript ?: TranscriptUi.Loading,
                        positionMs = positionMs,
                        accent = accent,
                        sizeLevel = transcriptSize,
                        onSeek = a.seekTo,
                        onCycleSize = a.cycleTranscriptSize,
                        onRetry = a.retryTranscript,
                        modifier = paneSize,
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
                        modifier = paneSize,
                    )
                }
            }
        }
        val canTranscript = landscape || bigCover
        if (landscape) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Row(
                    Modifier.widthIn(max = 1520.dp).fillMaxSize().padding(horizontal = padH, vertical = padV),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (winWidth < 900.dp) 28.dp else 44.dp),
                ) {
                    Column(Modifier.weight(0.95f).fillMaxHeight()) {
                        WhiteIcon(Icons.Filled.KeyboardArrowDown, "收起播放页", collapseSize, minTouch = collapseTouch, onClick = a.collapse)
                        Box(
                            Modifier.weight(1f).fillMaxWidth().then(if (shortWin) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            PlayerControls(
                                state = state,
                                accent = accent,
                                chapters = chapters,
                                a = a,
                                modifier = Modifier.fillMaxWidth(),
                                showLeftThumb = effectivePane != PlayerPane.Cover,
                                activePane = effectivePane,
                                landscape = true,
                                canTranscript = canTranscript,
                                compactHeight = shortWin,
                                availHeight = winHeight,
                                positionMs = positionMs,
                            )
                        }
                    }
                    paneContent(Modifier.weight(1.05f).fillMaxHeight())
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = padH, vertical = padV)) {
                WhiteIcon(Icons.Filled.KeyboardArrowDown, "收起播放页", collapseSize, minTouch = collapseTouch, onClick = a.collapse)
                // 窗口特别矮（分屏小窗）时可上下滑，不会把按钮挤出屏幕
                val viewport = (winHeight - padV * 2 - collapseSize).coerceAtLeast(240.dp)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (shortWin) 8.dp else 20.dp, Alignment.CenterVertically),
                ) {
                    if (bigCover) paneContent(Modifier)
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
                        availHeight = winHeight,
                        positionMs = positionMs,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerControls(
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
    availHeight: Dp = 600.dp,
    positionMs: State<Long> = rememberUpdatedState(state.positionMs),
) {
    val ep = state.episode
    val draggingMs = remember(ep?.eid) { mutableStateOf<Long?>(null) }

    val tight = inlineCover != null
    val positionMsProvider = remember(positionMs) { { positionMs.value } }
    val onDraggingMs = remember(draggingMs) { { ms: Long? -> draggingMs.value = ms } }
    val hasRing = ep != null && state.durationMs > 0
    val ringProgressProvider = remember(hasRing, state.durationMs, positionMs, draggingMs) {
        if (hasRing) {
            {
                val shownPos = draggingMs.value ?: positionMs.value
                (shownPos.toFloat() / state.durationMs).coerceIn(0f, 1f)
            }
        } else null
    }
    val instantProgressProvider = remember(draggingMs) { { draggingMs.value != null } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else if (tight) 8.dp else 10.dp)) {
        val titleBlock = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AnimatedContent(ep?.title, transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(200)) }, label = "bigTitle") { t ->
                    Text(
                        t ?: "暂无播放",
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
                        Box(
                            Modifier
                                .shadow(16.dp, RoundedCornerShape(16.dp), ambientColor = accent, spotColor = accent)
                                .clip(RoundedCornerShape(16.dp))
                                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
                                .pressable(ep != null, pressedScale = 0.96f) { a.selectPane(PlayerPane.Cover) },
                        ) {
                            Cover(ep?.coverUrl.orEmpty(), if (compactHeight) 74.dp else 92.dp, title = ep?.podcastTitle.orEmpty(), color = ep?.color, radius = 14.dp)
                        }
                        Spacer(Modifier.width(if (compactHeight) 12.dp else 16.dp))
                    }
                }
                Box(Modifier.weight(1f)) { titleBlock() }
            }
        }

        var shownError by remember { mutableStateOf<String?>(null) }
        if (state.errorMessage != null) shownError = state.errorMessage
        AnimatedVisibility(
            visible = state.errorMessage != null,
            enter = fadeIn(tween(240)),
            exit = fadeOut(tween(180)),
        ) {
            shownError?.let { err ->
                val errorTint = Color(0xFFFF8A80)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(errorTint.copy(alpha = 0.16f))
                        .border(1.dp, errorTint.copy(alpha = 0.40f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = errorTint, modifier = Modifier.size(20.dp))
                    Text(
                        err,
                        color = errorTint,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 有章节时间戳时展示当前所在章节（窄/矮分屏省出高度给播放控制），点击可切到右侧简介目录
        if (state.errorMessage == null && !tight && !compactHeight && chapters.isNotEmpty()) {
            ActiveChapterPill(
                chapters = chapters,
                positionMs = positionMs,
                accent = accent,
                landscape = landscape,
                onOpenNotes = { a.selectPane(PlayerPane.Notes) },
            )
        }

        Column {
            val seekH = when {
                availHeight < 460.dp -> 42.dp
                compactHeight -> 52.dp
                else -> Dims.progressHit
            }
            SeekBar(
                state = state,
                accent = accent,
                track = Color.White.copy(alpha = 0.18f),
                onSeek = a.seekTo,
                chapters = chapters,
                hitHeight = seekH,
                onDraggingMs = onDraggingMs,
                positionMsProvider = positionMsProvider,
            )
            SeekTimeLabels(
                durationMs = state.durationMs,
                accent = accent,
                positionMs = positionMs,
                draggingMs = draggingMs,
            )
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val ultraShort = availHeight < 460.dp
            val k = minOf(maxWidth / 560.dp, availHeight / 580.dp).coerceIn(if (compactHeight) 0.56f else if (tight) 0.64f else 0.72f, 1f)
            val actionCount = 2 + (if (ep != null) 1 else 0) + (if (ep != null && canTranscript) 1 else 0)
            val actionGap = if (compactHeight) 12.dp else 16.dp
            val btnHeight = when {
                ultraShort -> 46.dp
                compactHeight -> 52.dp
                else -> 60.dp
            }
            val btnWidth = ((maxWidth - actionGap * (actionCount - 1)) / actionCount).coerceIn(64.dp, 84.dp)
            val fabBase = when {
                ultraShort -> 88.dp
                compactHeight -> 98.dp
                tight -> 114.dp
                else -> 124.dp
            }
            Column(verticalArrangement = Arrangement.spacedBy(if (ultraShort) 8.dp else if (compactHeight) 10.dp else 14.dp)) {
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
                        enabled = ep != null || state.resolving,
                        size = fabBase * k,
                        bg = accent,
                        fg = Color(0xFF111217),
                        onClick = a.toggle,
                        resolving = state.resolving,
                        progressProvider = ringProgressProvider,
                        instantProgressProvider = instantProgressProvider,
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
                        active = canTranscript && activePane == PlayerPane.Queue,
                        iconSize = 32.dp,
                        onClick = { if (canTranscript) a.toggleQueue() else a.openQueue() },
                    )
                    if (ep != null) {
                        IconAction(
                            icon = Icons.Outlined.Info,
                            desc = "简介与章节",
                            accent = accent,
                            width = btnWidth,
                            height = btnHeight,
                            active = landscape && activePane == PlayerPane.Notes,
                            onClick = { if (landscape) a.toggleNotes() else a.openEpisode() },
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

@Composable
private fun ActiveChapterPill(
    chapters: List<ShownotesParser.Chapter>,
    positionMs: State<Long>,
    accent: Color,
    landscape: Boolean,
    onOpenNotes: () -> Unit,
) {
    val activeChapterIdx by remember(chapters, positionMs) {
        derivedStateOf { ShownotesParser.currentChapter(chapters, positionMs.value) }
    }
    if (activeChapterIdx < 0) return
    val ch = chapters[activeChapterIdx]
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .pressable(landscape, pressedScale = 0.98f) { onOpenNotes() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(Fmt.clock(ch.seconds * 1000L), color = accent, style = MaterialTheme.typography.bodySmall.merge(NumberStyle))
        AnimatedContent(ch.label, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "chapter") { l ->
            Text(l, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SeekTimeLabels(
    durationMs: Long,
    accent: Color,
    positionMs: State<Long>,
    draggingMs: State<Long?>,
) {
    val drag = draggingMs.value
    val shownPos = drag ?: positionMs.value
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val num = MaterialTheme.typography.bodyLarge.merge(NumberStyle)
        Text(
            if (drag != null) "跳至 ${Fmt.clock(shownPos)}" else Fmt.clock(shownPos),
            style = num,
            color = if (drag != null) accent else Color.White.copy(alpha = 0.85f),
        )
        Spacer(Modifier.weight(1f))
        if (durationMs > 0) {
            Text("-" + Fmt.clock((durationMs - shownPos).coerceAtLeast(0)), style = num, color = Color.White.copy(alpha = 0.85f))
        }
    }
}

/** 正在说的那一句：最后一个开始时间不晚于 [positionMs] 的句子；还没开始时是 -1 */
fun currentLine(lines: List<TranscriptLine>, positionMs: Long): Int =
    lines.activeIndex(positionMs) { it.startMs }

@Composable
private fun GlassPane(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.22f))
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.03f))))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.05f))), shape),
    ) { content() }
}

@Composable
private fun TranscriptCard(
    t: TranscriptUi,
    positionMs: State<Long>,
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
internal fun TranscriptLines(
    lines: List<TranscriptLine>,
    positionMs: State<Long>,
    accent: Color,
    sizeLevel: Int,
    onSeek: (Long) -> Unit,
    onCycleSize: () -> Unit,
) {
    // 进度每 0.5 秒变一次而句子几秒才换，只在换句时重组
    val current by remember(lines, positionMs) { derivedStateOf { currentLine(lines, positionMs.value) } }
    val initialIndex = remember(lines) { (current - 1).coerceAtLeast(0) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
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
        val vh = list.layoutInfo.viewportSize.height
        val targetOffset = (vh * 0.28f).toInt().coerceAtLeast(0)
        val itemInfo = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == current }
        if (itemInfo != null && vh > 0) {
            val delta = (itemInfo.offset - targetOffset).toFloat()
            if (kotlin.math.abs(delta) > 2f) {
                list.animateScrollBy(delta, tween(durationMillis = 680, easing = FastOutSlowInEasing))
            }
        } else {
            list.animateScrollToItem(current, -targetOffset)
        }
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
        // 仅保留实际交互控件（回到当前 + 字号），不堆无意义标题或状态说明
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        ) {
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
                Icon(Icons.Filled.FormatSize, "字号", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(18.dp))
                Text(TRANSCRIPT_SIZE_LABELS[lvl], color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
            }
        }

        LazyColumn(
            state = list,
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f).fillMaxWidth()
                .verticalEdgeFade(42.dp, 1f / 5f),
        ) {
            items(lines.size, key = { i -> "${lines[i].startMs}_$i" }) { i ->
                val line = lines[i]
                val on = i == current
                val past = current >= 0 && i < current
                val dist = if (current >= 0) kotlin.math.abs(i - current) else 0
                val bg by animateColorAsState(
                    if (on) accent.copy(alpha = 0.18f) else Color.Transparent,
                    tween(380, easing = FastOutSlowInEasing),
                    label = "lineBg",
                )
                val borderColor by animateColorAsState(
                    if (on) accent.copy(alpha = 0.30f) else Color.Transparent,
                    tween(380, easing = FastOutSlowInEasing),
                    label = "lineBorder",
                )
                val targetAlpha = when {
                    on -> 1f
                    past && dist == 1 -> 0.42f
                    past -> 0.28f
                    dist == 1 -> 0.72f
                    dist == 2 -> 0.54f
                    else -> 0.40f
                }
                val textAlpha by animateFloatAsState(targetAlpha, tween(420, easing = FastOutSlowInEasing), label = "lineAlpha")
                val focusScale by animateFloatAsState(
                    if (on) 1.02f else 0.985f,
                    spring(dampingRatio = 0.72f, stiffness = 260f),
                    label = "lineScale",
                )
                val focusShift by animateDpAsState(
                    if (on) 2.dp else 0.dp,
                    spring(dampingRatio = 0.72f, stiffness = 260f),
                    label = "lineShift",
                )
                val barHeight by animateDpAsState(
                    if (on) 30.dp else 0.dp,
                    spring(dampingRatio = 0.68f, stiffness = 280f),
                    label = "barHeight",
                )
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = focusScale
                            scaleY = focusScale
                            translationX = focusShift.toPx()
                        }
                        .clip(RoundedCornerShape(18.dp))
                        .background(bg)
                        .border(1.dp, borderColor, RoundedCornerShape(18.dp))
                        .pressable(pressedScale = 0.985f) {
                            manualBrowse = false
                            touchedAt = 0L
                            onSeek(line.startMs)
                        }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                ) {
                    // 当前句左侧弹性展开指示条
                    Box(
                        Modifier
                            .padding(top = 4.dp, end = 12.dp)
                            .width(4.dp)
                            .height(barHeight)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (on) accent else Color.Transparent),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            Fmt.clock(line.startMs),
                            color = if (on) accent else Color.White.copy(alpha = textAlpha * 0.55f),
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
        }
    }
}

private fun Modifier.verticalEdgeFade(fadeHeight: Dp, maxFraction: Float): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (size.height <= 0f) return@drawWithContent
            val fade = fadeHeight.toPx().coerceAtMost(size.height * maxFraction)
            val stop = fade / size.height
            drawRect(
                Brush.verticalGradient(0f to Color.Transparent, stop to Color.Black, 1f - stop to Color.Black, 1f to Color.Transparent),
                blendMode = BlendMode.DstIn,
            )
        }

/**
 * Spotify 风格一体化节目详情面板：
 * 无冗余顶栏切换按钮，统一单流顺滑阅读（单集元信息抬头卡 → 图文 Shownotes 正文 → 同源风格章节列表），
 * 上下柔和边缘渐隐，与文字稿 / 播放列表 100% 家族视觉统一。
 */
@Composable
private fun NotesCard(
    ep: Episode,
    chapters: List<ShownotesParser.Chapter>,
    positionMs: State<Long>,
    durationMs: Long,
    playing: Boolean,
    accent: Color,
    onSeek: (Long) -> Unit,
    onOpenEpisode: () -> Unit,
    onOpenPodcastById: (String) -> Unit = {},
    onOpenEpisodeById: (String) -> Unit = {},
    modifier: Modifier,
) {
    val meta = remember(ep.pubDate, ep.durationSec, ep.playCount) {
        listOfNotNull(
            Fmt.date(ep.pubDate).takeIf { it.isNotEmpty() },
            Fmt.minutes(ep.durationSec).takeIf { it.isNotEmpty() },
            ep.playCount.takeIf { it > 0 }?.let { "${Fmt.count(it)} 次播放" },
        ).joinToString(" · ")
    }
    GlassPane(modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .fillMaxSize()
                .verticalEdgeFade(30.dp, 1f / 6f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 22.dp),
        ) {
            // Spotify 风格单集抬头卡：点击可直达单集完整页，免去多余按钮
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                    .pressable(pressedScale = 0.985f) { onOpenEpisode() }
                    .padding(14.dp),
            ) {
                Cover(ep.coverUrl, 54.dp, title = ep.podcastTitle.ifEmpty { ep.title }, color = ep.color, radius = 10.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        ep.podcastTitle.ifEmpty { ep.title },
                        color = accent,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (meta.isNotEmpty()) {
                        Text(
                            meta,
                            color = Color.White.copy(alpha = 0.62f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color.White.copy(alpha = 0.45f), modifier = Modifier.size(22.dp))
            }

            com.ryan.xyzcar.ui.screens.ShownotesView(
                ep, chapters, positionMs, durationMs, playing, accent, darkGlass = true,
                onSeek, onOpenPodcastById, onOpenEpisodeById,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun QueueCard(
    queue: List<Episode>,
    accent: Color,
    onPlay: (Episode) -> Unit,
    onTop: (Episode, Int) -> Unit,
    onMoveBy: (Episode, Int) -> Unit,
    onRemove: (Episode) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier,
) {
    GlassPane(modifier) {
        Column(Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(
                    "接下来播放",
                    color = Color.White.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(visible = queue.isNotEmpty(), enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.10f))
                            .pressable(pressedScale = 0.94f) { onClear() }
                            .padding(horizontal = 16.dp),
                    ) {
                        Text("清空", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (queue.isEmpty()) {
                Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null, tint = Color.White.copy(alpha = 0.28f), modifier = Modifier.size(56.dp))
                    Text("暂无待播单集", color = Color.White.copy(alpha = 0.72f), style = MaterialTheme.typography.titleMedium)
                }
            } else {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val stackedActions = maxWidth < 560.dp
                    // LazyColumn horizontal padding (16dp * 2) + card horizontal padding (12dp * 2) = 56dp;
                    // single row of 4 * 64dp buttons with 3 * 4dp gaps needs 268dp.
                    val twoRowActions = (maxWidth - 56.dp) < 268.dp
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(queue, key = { _, ep -> ep.eid }) { i, ep ->
                            val nextUp = i == 0
                            val upSlot: @Composable () -> Unit = {
                                Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                                    androidx.compose.animation.AnimatedVisibility(i > 0, enter = fadeIn(tween(180)), exit = fadeOut(tween(140))) {
                                        QueueCardActionButton(Icons.Filled.KeyboardArrowUp, "上移") { onMoveBy(ep, -1) }
                                    }
                                }
                            }
                            val downSlot: @Composable () -> Unit = {
                                Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                                    androidx.compose.animation.AnimatedVisibility(i < queue.lastIndex, enter = fadeIn(tween(180)), exit = fadeOut(tween(140))) {
                                        QueueCardActionButton(Icons.Filled.KeyboardArrowDown, "下移") { onMoveBy(ep, 1) }
                                    }
                                }
                            }
                            val topSlot: @Composable () -> Unit = {
                                Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                                    androidx.compose.animation.AnimatedVisibility(i > 0, enter = fadeIn(tween(180)), exit = fadeOut(tween(140))) {
                                        QueueCardActionButton(Icons.Filled.VerticalAlignTop, "移到最前") { onTop(ep, i) }
                                    }
                                }
                            }
                            val removeButton: @Composable () -> Unit = {
                                QueueCardActionButton(Icons.Filled.Close, "移出播放列表", tint = Color.White.copy(alpha = 0.72f)) { onRemove(ep) }
                            }
                            val controls: @Composable () -> Unit = {
                                if (twoRowActions) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            upSlot()
                                            downSlot()
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            topSlot()
                                            removeButton()
                                        }
                                    }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        upSlot()
                                        downSlot()
                                        topSlot()
                                        removeButton()
                                    }
                                }
                            }
                            val cardModifier = Modifier
                                .animateItem()
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (nextUp) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.04f))
                                .then(
                                    if (nextUp) Modifier.border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                                    else Modifier,
                                )
                                .pressable(pressedScale = 0.985f) { onPlay(ep) }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                            if (stackedActions) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = cardModifier) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Cover(ep.coverUrl, 56.dp, title = ep.podcastTitle, color = ep.color, radius = 10.dp)
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(
                                                ep.title,
                                                color = Color.White.copy(alpha = 0.94f),
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = if (nextUp) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                buildString {
                                                    append(ep.podcastTitle)
                                                    if (ep.durationSec > 0) append(" · ").append(Fmt.minutes(ep.durationSec))
                                                },
                                                color = if (nextUp) accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.52f),
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { controls() }
                                }
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = cardModifier,
                                ) {
                                    Cover(ep.coverUrl, 56.dp, title = ep.podcastTitle, color = ep.color, radius = 10.dp)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(
                                            ep.title,
                                            color = Color.White.copy(alpha = 0.94f),
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (nextUp) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            buildString {
                                                append(ep.podcastTitle)
                                                if (ep.durationSec > 0) append(" · ").append(Fmt.minutes(ep.durationSec))
                                            },
                                            color = if (nextUp) accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.52f),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    controls()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueCardActionButton(
    icon: ImageVector,
    description: String,
    tint: Color = Color.White.copy(alpha = 0.8f),
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .semantics { contentDescription = description }
            .pressable(pressedScale = 0.9f, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f)),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
        }
    }
}
