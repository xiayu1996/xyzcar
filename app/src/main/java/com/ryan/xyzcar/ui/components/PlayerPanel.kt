package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.TranscriptLine
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.draw.drawWithContent
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.parseHex
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter

data class PlayerActions(
    val toggle: () -> Unit,
    val back: () -> Unit,
    val forward: () -> Unit,
    val seekTo: (Long) -> Unit,
    val cycleSpeed: () -> Unit,
    /** 倍速长按菜单直接指定 */
    val setSpeed: (Float) -> Unit = {},
    val openEpisode: () -> Unit,
    val openQueue: () -> Unit,
    /** 上一个 / 下一个单集：左列卡片两侧的外圈键用它们（原来的这两格是设置和点赞） */
    val prevEpisode: () -> Unit = {},
    val nextEpisode: () -> Unit = {},
    val expand: () -> Unit = {},
    val collapse: () -> Unit = {},
    val cycleSleep: () -> Unit = {},
    val toggleTranscript: () -> Unit = {},
)

/** null 表示文字稿没打开 */
sealed interface TranscriptUi {
    data object Loading : TranscriptUi
    data class None(val message: String) : TranscriptUi
    data class Ready(val lines: List<TranscriptLine>) : TranscriptUi
}

private fun speedText(speed: Float) = (if (speed % 1f == 0f) "%.1f".format(speed) else "%.2f".format(speed).trimEnd('0')) + "x"

/** 数字按图标尺寸换算、不跟系统字号缩放，免得放大字号后撑出圆圈 */
@Composable
private fun SkipIcon(seconds: Int, forward: Boolean, tint: Color, size: Dp) {
    val numSize = with(LocalDensity.current) { (size * 0.3f).toSp() }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) {
        Icon(rememberVectorPainter(Icons.Filled.Replay), null, tint = tint, modifier = Modifier.fillMaxSize().graphicsLayer { if (forward) scaleX = -1f })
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
private fun PlayFab(playing: Boolean, buffering: Boolean, enabled: Boolean, size: Dp, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size.coerceAtLeast(Dims.touch))
            .semantics { contentDescription = if (playing) "暂停" else "播放" }
            .pressable(enabled, pressedScale = 0.9f) { onClick() },
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(if (enabled) bg else bg.copy(alpha = 0.35f)))
        androidx.compose.animation.Crossfade(if (buffering && enabled) null else playing, animationSpec = tween(200), label = "fab") { s ->
            if (s == null) CircularProgressIndicator(Modifier.size(size * 0.4f), color = fg, strokeWidth = 3.dp)
            else Icon(if (s) McIcons.pause else McIcons.play, null, tint = fg, modifier = Modifier.size(size * 0.5f))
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
                .card(RoundedCornerShape(Dims.radius), x.card, x.shadow, x.border, 18.dp)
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
                    RoundIconButton(McIcons.queue, "播放列表", plain = true, tint = x.text, onClick = a.openQueue)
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
    // 兜底用暖灰（原来兜的是 WT 主蓝 #2A75FE，浅色改造后全站不再出现正蓝）
    return candidates.firstOrNull { it.luminance() > 0.28f } ?: Color(0xFFA39C97)
}

private fun playerBackground(c: ThemeColor?): Brush {
    // 播放页底色：跟主界面同一套暖白玻璃（原来是 #1B1E20 深色面板，和浅色主题打架）
    val base = parseHex(c?.light ?: "") ?: parseHex(c?.original ?: "") ?: Color(0xFFF1EEEB)
    val top = lerp(base, Color(0xFFF1EEEB), 0.70f)
    return Brush.linearGradient(listOf(top, lerp(top, Color(0xFFE9E4E0), 0.5f), Color(0xFFE9E4E0)))
}

@Composable
fun SeekBar(state: PlayerUi, accent: Color, track: Color, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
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
                    onDragStart = { o -> dragging = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let { onSeek((it * dur).toLong()) }; dragging = null },
                    onDragCancel = { dragging = null },
                ) { change, _ -> dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
        contentAlignment = Alignment.Center,
    ) {
        val thumb by animateFloatAsState(if (dragging != null) 1.35f else 1f, label = "thumb")
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            val h = 10.dp.toPx()
            val y = (size.height - h) / 2
            drawRoundRect(track, Offset(0f, y), Size(size.width, h), CornerRadius(h / 2))
            drawRoundRect(accent, Offset(0f, y), Size(size.width * shown, h), CornerRadius(h / 2))
            drawCircle(Color.White, 12.dp.toPx() * thumb, Offset(size.width * shown, size.height / 2))
        }
    }
}

@Composable
private fun PillAction(
    icon: Painter, text: String, accent: Color, stacked: Boolean,
    modifier: Modifier = Modifier, active: Boolean = false, label: (@Composable (Color) -> Unit)? = null, onClick: () -> Unit,
) {
    val fg = if (active) accent else Color.White.copy(alpha = 0.9f)
    val bg by animateColorAsState(if (active) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.09f), label = "pillBg")
    val content: @Composable () -> Unit = {
        Icon(icon, null, tint = fg, modifier = Modifier.size(28.dp))
        if (label != null) label(fg) else Text(text, color = fg, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val m = modifier.heightIn(min = Dims.touch).clip(RoundedCornerShape(Dims.radius)).background(bg)
        .semantics { contentDescription = text }.pressable { onClick() }
    if (stacked) {
        Column(m.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) { content() }
    } else {
        Row(m.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) { content() }
    }
}

@Composable
private fun WhiteIcon(icon: Painter, desc: String, size: Dp, enabled: Boolean = true, alpha: Float = 1f, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size.coerceAtLeast(Dims.touch)).clip(CircleShape).pressable(enabled, pressedScale = 0.88f) { onClick() },
    ) {
        Icon(icon, desc, tint = Color.White.copy(alpha = if (enabled) alpha else 0.3f), modifier = Modifier.size(size * 0.66f))
    }
}

/** 横屏时控制在左，靠驾驶位一侧 */
@Composable
fun FullPlayer(state: PlayerUi, sleepMinutesLeft: Int?, a: PlayerActions, modifier: Modifier = Modifier, transcript: TranscriptUi? = null) {
    val ep = state.episode
    val accent by animateColorAsState(playerAccent(ep?.color), tween(500), label = "playerAccent")
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(playerBackground(ep?.color))
            .pointerInput(Unit) { detectTapGestures { } }, // 吃掉点击，不穿透到下面的页面
    ) {
        val landscape = maxWidth > maxHeight * 1.15f && maxWidth >= 720.dp
        // 分屏这类矮窗口改成小封面和标题并排，保证控制一屏放得下
        val winHeight = maxHeight
        val bigCover = landscape || maxHeight >= 860.dp
        val coverSize = when {
            landscape -> min(maxHeight * 0.62f, maxWidth * 0.34f)
            bigCover -> min(maxWidth * 0.62f, maxHeight * 0.34f)
            else -> 104.dp
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp)) {
            WhiteIcon(rememberVectorPainter(Icons.Filled.KeyboardArrowDown), "收起播放页", 72.dp, onClick = a.collapse)
            val cover = @Composable {
                AnimatedContent(ep, contentKey = { it?.eid }, transitionSpec = { (fadeIn(tween(400)) + scaleIn(initialScale = 0.92f)) togetherWith fadeOut(tween(250)) }, label = "bigCover") { e ->
                    Box(Modifier.pressable(e != null, pressedScale = 0.98f) { a.openEpisode() }) {
                        Cover(e?.coverUrl.orEmpty(), coverSize, title = e?.podcastTitle.orEmpty(), color = e?.color, radius = if (bigCover) 20.dp else 14.dp)
                    }
                }
            }
            val canTranscript = landscape || bigCover
            val showTranscript = canTranscript && transcript != null
            if (landscape) {
                Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(56.dp)) {
                    PlayerControls(state, sleepMinutesLeft, accent, a, Modifier.weight(1f), transcriptOn = if (canTranscript) showTranscript else null)
                    AnimatedContent(
                        showTranscript, Modifier.then(if (showTranscript) Modifier.weight(1.1f) else Modifier).fillMaxHeight(),
                        transitionSpec = { (fadeIn(tween(350)) + scaleIn(tween(350), initialScale = 0.96f)) togetherWith fadeOut(tween(200)) },
                        contentAlignment = Alignment.Center, label = "coverOrTranscript",
                    ) { on ->
                        if (on && transcript != null) TranscriptPane(transcript, state.positionMs, accent, a.seekTo, Modifier.fillMaxSize())
                        else Box(Modifier.fillMaxHeight().padding(end = 16.dp), contentAlignment = Alignment.Center) { cover() }
                    }
                }
            } else {
                // 窗口特别矮（分屏小窗）时可上下滑，不会把按钮挤出屏幕
                val viewport = winHeight - 32.dp - 72.dp
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                ) {
                    if (bigCover) {
                        AnimatedContent(
                            showTranscript,
                            transitionSpec = { (fadeIn(tween(350)) + scaleIn(tween(350), initialScale = 0.96f)) togetherWith fadeOut(tween(200)) },
                            contentAlignment = Alignment.Center, label = "coverOrTranscriptV",
                        ) { on ->
                            if (on && transcript != null) TranscriptPane(transcript, state.positionMs, accent, a.seekTo, Modifier.fillMaxWidth().height(coverSize))
                            else cover()
                        }
                    }
                    PlayerControls(
                        state, sleepMinutesLeft, accent, a, Modifier.fillMaxWidth(), inlineCover = if (bigCover) null else cover,
                        transcriptOn = if (canTranscript) showTranscript else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerControls(
    state: PlayerUi, sleepMinutesLeft: Int?, accent: Color, a: PlayerActions, modifier: Modifier,
    inlineCover: (@Composable () -> Unit)? = null,
    /** null = 这个布局不提供文字稿 */
    transcriptOn: Boolean? = null,
) {
    val ep = state.episode
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val titleBlock = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AnimatedContent(ep?.title, transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(200)) }, label = "bigTitle") { t ->
                    Text(
                        t ?: "还没有播放的单集", color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = if (inlineCover != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    )
                }
                Text(ep?.podcastTitle.orEmpty(), color = accent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (inlineCover != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                inlineCover()
                Box(Modifier.weight(1f)) { titleBlock() }
            }
        } else titleBlock()
        Column {
            SeekBar(state, accent, Color.White.copy(alpha = 0.18f), a.seekTo)
            Row(Modifier.fillMaxWidth()) {
                val num = MaterialTheme.typography.bodyLarge.merge(NumberStyle)
                Text(Fmt.clock(state.positionMs), style = num, color = Color.White.copy(alpha = 0.85f))
                Spacer(Modifier.weight(1f))
                Text(if (state.durationMs > 0) "-" + Fmt.clock(state.durationMs - state.positionMs) else "", style = num, color = Color.White.copy(alpha = 0.85f))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val roomy = maxWidth >= 440.dp
            val k = (maxWidth / 640.dp).coerceIn(0.6f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (roomy) 28.dp * k else 40.dp * k, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    if (roomy) SpeedButton(state.speed, accent, a.cycleSpeed)
                    SkipButton(false, Color.White, 68.dp * k, ep != null, a.back)
                    PlayFab(state.isPlaying, state.buffering, ep != null, 120.dp * k, accent, Color(0xFF0D0F11), a.toggle)
                    SkipButton(true, Color.White, 68.dp * k, ep != null, a.forward)
                    if (roomy) SleepButton(sleepMinutesLeft, accent, a.cycleSleep)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Start) {
                        if (!roomy) { SpeedButton(state.speed, accent, a.cycleSpeed); SleepButton(sleepMinutesLeft, accent, a.cycleSleep) }
                        // 窄布局里点封面也能进简介，这里省掉
                        else if (ep != null) QuietButton("简介", accent, onClick = a.openEpisode) { c -> Icon(rememberVectorPainter(Icons.Filled.Info), null, tint = c, modifier = Modifier.size(30.dp)) }
                    }
                    PillAction(McIcons.queue, "播放列表", accent, stacked = false, onClick = a.openQueue)
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                        if (ep != null && transcriptOn != null) QuietButton(if (transcriptOn) "收起文字稿" else "文字稿", accent, active = transcriptOn, onClick = a.toggleTranscript) { c ->
                            Icon(rememberVectorPainter(Icons.AutoMirrored.Filled.Subject), null, tint = c, modifier = Modifier.size(30.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuietButton(desc: String, accent: Color, active: Boolean = false, onClick: () -> Unit, content: @Composable (Color) -> Unit) {
    val fg by animateColorAsState(if (active) accent else Color.White.copy(alpha = 0.85f), tween(250), label = "quietFg")
    val bg by animateColorAsState(if (active) accent.copy(alpha = 0.16f) else Color.Transparent, tween(250), label = "quietBg")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(Dims.touch).clip(CircleShape).background(bg)
            .semantics { contentDescription = desc }.pressable(pressedScale = 0.88f) { onClick() },
    ) { content(fg) }
}

@Composable
private fun SpeedButton(speed: Float, accent: Color, onClick: () -> Unit) =
    QuietButton("倍速 ${speedText(speed)}", accent, active = speed != 1f, onClick = onClick) { c ->
        AnimatedContent(speed, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "speed") { s ->
            Text(speedText(s), color = c, style = MaterialTheme.typography.titleSmall.merge(NumberStyle), fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }

@Composable
private fun SleepButton(minutesLeft: Int?, accent: Color, onClick: () -> Unit) =
    QuietButton(if (minutesLeft != null) "定时关闭，剩 $minutesLeft 分钟" else "定时关闭", accent, active = minutesLeft != null, onClick = onClick) { c ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(rememberVectorPainter(Icons.Filled.Bedtime), null, tint = c, modifier = Modifier.size(if (minutesLeft != null) 24.dp else 30.dp))
            androidx.compose.animation.AnimatedVisibility(minutesLeft != null) {
                Text("${minutesLeft ?: 0}分", color = c, fontSize = 13.sp, fontWeight = FontWeight.Bold, style = NumberStyle)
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
private fun TranscriptPane(t: TranscriptUi, positionMs: Long, accent: Color, onSeek: (Long) -> Unit, modifier: Modifier) {
    androidx.compose.animation.Crossfade(t, modifier, animationSpec = tween(300), label = "transcriptState") { s ->
        when (s) {
            TranscriptUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(40.dp), color = accent, strokeWidth = 3.dp)
            }
            is TranscriptUi.None -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(s.message, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.titleMedium)
            }
            is TranscriptUi.Ready -> TranscriptLines(s.lines, positionMs, accent, onSeek)
        }
    }
}

@Composable
private fun TranscriptLines(lines: List<TranscriptLine>, positionMs: Long, accent: Color, onSeek: (Long) -> Unit) {
    val pos by androidx.compose.runtime.rememberUpdatedState(positionMs)
    // 进度每 0.5 秒变一次而句子几秒才换，只在换句时重组
    val current by remember(lines) { androidx.compose.runtime.derivedStateOf { currentLine(lines, pos) } }
    val list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (currentLine(lines, positionMs) - 2).coerceAtLeast(0))
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var touchedAt by remember { mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(dragged) { if (dragged) touchedAt = android.os.SystemClock.elapsedRealtime() }
    androidx.compose.runtime.LaunchedEffect(current, dragged) {
        if (dragged || current < 0) return@LaunchedEffect
        val idle = android.os.SystemClock.elapsedRealtime() - touchedAt
        if (idle < 5_000) kotlinx.coroutines.delay(5_000 - idle)
        val lead = (list.layoutInfo.viewportSize.height / 3).coerceAtLeast(0)
        list.animateScrollToItem(current, -lead)
    }
    // 用句子时间轴当 key（撞了就 +1 去重）：换集/回滚时状态跟着句子走，不按 index 复用
    val rowKeys = remember(lines) {
        val out = LongArray(lines.size)
        var last = Long.MIN_VALUE
        for (i in lines.indices) {
            val k = if (lines[i].startMs > last) lines[i].startMs else last + 1L
            out[i] = k
            last = k
        }
        out
    }
    androidx.compose.foundation.lazy.LazyColumn(
        state = list,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 48.dp),
        modifier = Modifier.fillMaxSize()
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fade = 56.dp.toPx().coerceAtMost(size.height / 4)
                drawRect(Brush.verticalGradient(0f to Color.Transparent, fade / size.height to Color.Black, 1f - fade / size.height to Color.Black, 1f to Color.Transparent), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            },
    ) {
        items(lines.size, key = { rowKeys[it] }) { i ->
            val on = i == current
            // 已读行才用专辑色，未读行是中性灰（盖在模糊封面上，灰=透明白），当前行最实。
            // 换句时颜色 350ms 渐变过去，不是跳一下；颜色不是排版输入，只重绘不重排。
            val lineColor = animateColorAsState(
                when {
                    on -> Color.White
                    i < current -> accent.copy(alpha = 0.80f)
                    else -> Color.White.copy(alpha = 0.34f)
                },
                tween(350),
                label = "lineColor",
            )
            val scale = animateFloatAsState(if (on) 1f else 0.94f, tween(350), label = "lineScale")
            Text(
                lines[i].text,
                color = lineColor.value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.fillMaxWidth()
                    .graphicsLayer { scaleX = scale.value; scaleY = scale.value; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) }
                    .clip(RoundedCornerShape(Dims.radiusTiny))
                    .pressable(pressedScale = 0.98f) { onSeek(lines[i].startMs) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            )
        }
        item {
            Text("*文稿由小宇宙自动生成，点任意一句跳到那里", color = Color.White.copy(alpha = 0.45f), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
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
