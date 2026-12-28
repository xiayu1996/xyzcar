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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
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
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Subtitles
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
import androidx.compose.ui.text.TextStyle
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
import com.ryan.xyzcar.ui.Motion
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
    val setFocused: (Boolean) -> Unit = {},
    val cycleTranscriptSize: () -> Unit = {},
    val retryTranscript: () -> Unit = {},
    val playQueueItem: (Episode) -> Unit = {},
    val moveQueueTop: (Episode, Int) -> Unit = { _, _ -> },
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
internal fun SkipButton(forward: Boolean, tint: Color, iconSize: Dp, enabled: Boolean, onClick: () -> Unit, minTouch: Dp = Dims.touch) {
    val seconds = if (forward) 30 else 15
    val scope = rememberCoroutineScope()
    val kick = remember { Animatable(0f) }
    val halo = remember { Animatable(0f) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size((iconSize * 1.4f).coerceAtLeast(minTouch))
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
internal fun MorphPlayPauseIcon(playing: Boolean, tint: Color, modifier: Modifier) {
    val t by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = Motion.move(),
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
                        lineTo(lx(0.54f, 0.58f), ly(0.68f, 0.84f))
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
internal fun PlayFab(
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
                                                modifier = Modifier.size(24.dp),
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
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 4.dp, end = 2.dp)
                                .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
                                .clip(CircleShape)
                                .background(x.accent)
                                .padding(horizontal = 5.dp),
                        ) {
                            RollingNumber(
                                queueSize,
                                TextStyle(fontSize = 13.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold),
                                MaterialTheme.colorScheme.onPrimary,
                            )
                        }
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

internal fun playerAccent(c: ThemeColor?): Color {
    val candidates = listOfNotNull(c?.light, c?.original).mapNotNull { parseHex(it) }
    return candidates.firstOrNull { it.luminance() > 0.28f } ?: Color(0xFF56BBE8)
}

/** 氛围背景：由服务端返回的封面三色（original / dark / light）合成多层柔光，切集平滑过渡 */
@Composable
internal fun AmbientBackdrop(c: ThemeColor?, playing: Boolean, modifier: Modifier = Modifier) {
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
            targetState = label,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
            contentAlignment = Alignment.Center,
            label = "speedDisplay",
        ) { text ->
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

@Composable
internal fun WhiteIcon(icon: ImageVector, desc: String, size: Dp, enabled: Boolean = true, alpha: Float = 1f, minTouch: Dp = Dims.touch, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size.coerceAtLeast(minTouch)).clip(CircleShape).pressable(enabled, pressedScale = 0.88f) { onClick() },
    ) {
        Icon(icon, desc, tint = Color.White.copy(alpha = if (enabled) alpha else 0.3f), modifier = Modifier.size(size * 0.66f))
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
    onOpenChapters: () -> Unit = {},
    compactHeight: Boolean = false,
    availHeight: Dp = 600.dp,
    positionMs: State<Long> = rememberUpdatedState(state.positionMs),
    spots: PlayerSpots? = null,
    thumbGone: () -> Boolean = { false },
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
                // 封面落脚的位置始终量着，标题让位时它不会跟着跑
                val thumb = if (compactHeight) 74.dp else 92.dp
                val room by animateDpAsState(if (showLeftThumb) thumb + 16.dp else 0.dp, Motion.move(), label = "thumbRoom")
                Box(Modifier.width(room).height(thumb)) {
                    Box(
                        Modifier
                            .wrapContentSize(Alignment.TopStart, unbounded = true)
                            .then(spots?.mark(Spot.Thumb, thumbGone) ?: Modifier)
                            .size(thumb),
                    ) {
                        if (showLeftThumb) {
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .pressable(pressedScale = 0.96f) { a.selectPane(PlayerPane.Cover) },
                            ) {
                                Cover(ep?.coverUrl.orEmpty(), thumb, title = ep?.podcastTitle.orEmpty(), color = ep?.color, radius = 16.dp)
                            }
                        }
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
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = errorTint, modifier = Modifier.size(NoticeDims.icon))
                    Text(
                        err,
                        color = errorTint,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 有章节时间戳时展示当前所在章节（窄/矮分屏省出高度给播放控制），点击右侧直接滚到当前章节
        if (state.errorMessage == null && !tight && !compactHeight && chapters.isNotEmpty()) {
            ActiveChapterPill(
                chapters = chapters,
                positionMs = positionMs,
                accent = accent,
                onOpenNotes = onOpenChapters,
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
            val actionCount = 2 + (if (ep != null) 2 else 0)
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
            val fabSize = if (compactHeight || ultraShort) {
                (fabBase * k).coerceAtLeast(if (ultraShort) 82.dp else 94.dp)
            } else {
                (fabBase * k).coerceAtLeast(98.dp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(if (ultraShort) 8.dp else if (compactHeight) 10.dp else 14.dp)) {
                // 车机主控三件套：对称居中；常规高度外环平滑映射播放进度，矮窗口/特大档省去重复外环把尺寸留给主播放键
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy((if (compactHeight) 24.dp else 38.dp) * k, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(spots?.mark(Spot.Back) ?: Modifier) { SkipButton(false, Color.White, 66.dp * k, ep != null, a.back) }
                    Box(spots?.mark(Spot.Play) ?: Modifier) { PlayFab(
                        playing = state.isPlaying,
                        buffering = state.buffering,
                        enabled = ep != null || state.resolving,
                        size = fabSize,
                        bg = accent,
                        fg = Color(0xFF111217),
                        onClick = a.toggle,
                        resolving = state.resolving,
                        progressProvider = if (compactHeight || ultraShort) null else ringProgressProvider,
                        instantProgressProvider = instantProgressProvider,
                    ) }
                    Box(spots?.mark(Spot.Forward) ?: Modifier) { SkipButton(true, Color.White, 66.dp * k, ep != null, a.forward) }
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
                        active = activePane == PlayerPane.Queue,
                        iconSize = 32.dp,
                        onClick = a.toggleQueue,
                    )
                    if (ep != null) {
                        IconAction(
                            icon = Icons.Outlined.Info,
                            desc = "简介与章节",
                            accent = accent,
                            width = btnWidth,
                            height = btnHeight,
                            active = activePane == PlayerPane.Notes,
                            onClick = a.toggleNotes,
                        )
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
            .pressable(pressedScale = 0.98f) { onOpenNotes() }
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

@Composable
internal fun GlassPane(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.22f))
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.03f))))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.05f))), shape),
    ) { content() }
}

internal fun Modifier.verticalEdgeFade(fadeHeight: Dp, maxFraction: Float): Modifier =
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
internal fun NotesCard(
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
    focusChapter: Boolean = false,
    onChapterFocused: () -> Unit = {},
    sizeLevel: Int = 1,
    modifier: Modifier,
) {
    val meta = remember(ep.pubDate, ep.durationSec, ep.playCount) {
        listOfNotNull(
            Fmt.date(ep.pubDate).takeIf { it.isNotEmpty() },
            Fmt.minutes(ep.durationSec).takeIf { it.isNotEmpty() },
            ep.playCount.takeIf { it > 0 }?.let { "${Fmt.count(it)} 次播放" },
        ).joinToString(" · ")
    }
    Box(modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier
                .fillMaxSize()
                .verticalEdgeFade(30.dp, 1f / 6f)
                .verticalScroll(rememberScrollState())
                .wrapContentWidth()
                .widthIn(max = READING_MAX_WIDTH + 44.dp)
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 20.dp),
        ) {
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    color = Color.White.copy(alpha = 0.58f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            com.ryan.xyzcar.ui.screens.ShownotesView(
                ep, chapters, positionMs, durationMs, playing, accent, darkGlass = true,
                onSeek, onOpenPodcastById, onOpenEpisodeById, focusChapter, onChapterFocused, sizeLevel,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun QueueCard(
    queue: List<Episode>,
    accent: Color,
    onPlay: (Episode) -> Unit,
    onTop: (Episode, Int) -> Unit,
    onRemove: (Episode) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier,
) {
    Box(modifier) {
        Column(Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    "接下来播放",
                    color = Color.White.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(visible = queue.isNotEmpty(), enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 64.dp)
                            .clip(RoundedCornerShape(50))
                            .pressable(pressedScale = 0.94f) { onClear() }
                            .padding(vertical = 10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color.White.copy(alpha = 0.10f))
                                .padding(horizontal = 16.dp),
                        ) {
                            Text("清空", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
                        }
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
                val list = rememberLazyListState()
                val lift = rememberLiftedRow()
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f).fillMaxSize(),
                ) {
                    itemsIndexed(queue, key = { _, ep -> ep.eid }) { i, ep ->
                        val nextUp = i == 0
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .lifted(lift.eid == ep.eid, Color(0xFF2B3036), 16.dp)
                                .then(rowMotion())
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (nextUp) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.04f))
                                .then(
                                    if (nextUp) Modifier.border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                                    else Modifier,
                                )
                                .pressable(pressedScale = 0.985f) { onPlay(ep) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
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
                            if (!nextUp) {
                                QueueCardActionButton(Icons.Filled.VerticalAlignTop, "移到最前") { lift.lift(ep.eid, list); onTop(ep, i) }
                            }
                            QueueCardActionButton(Icons.Filled.Close, "移出播放列表", tint = Color.White.copy(alpha = 0.72f)) { onRemove(ep) }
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
                .size(46.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f)),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        }
    }
}
