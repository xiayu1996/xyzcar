package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.LocalRichMotion
import com.ryan.xyzcar.ui.activeIndex
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.NumberStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val TRANSCRIPT_SIZE_LABELS = listOf("小", "中", "大")
private val TRANSCRIPT_FONT_SP = listOf(20.sp, 24.sp, 28.sp)
private val TRANSCRIPT_LINE_SP = listOf(30.sp, 35.sp, 40.sp)
private const val TICK_MS = 500L
private const val SLOWEST_MS_PER_CHAR = 400L

/** 一行太长眼睛来回扫得累，再宽的窗口也不超过它 */
internal val READING_MAX_WIDTH = 920.dp

/** 正在说的那一句：最后一个开始时间不晚于 [positionMs] 的句子；还没开始时是 -1 */
fun currentLine(lines: List<TranscriptLine>, positionMs: Long): Int =
    lines.activeIndex(positionMs) { it.startMs }

/** 第 [i] 段已读的比例。段尾常有停顿，按最慢语速封顶，免得读完了还在慢慢填 */
internal fun transcriptFill(lines: List<TranscriptLine>, i: Int, positionMs: Long): Float {
    val line = lines.getOrNull(i) ?: return 0f
    val slowest = line.text.length.coerceAtLeast(1) * SLOWEST_MS_PER_CHAR
    val untilNext = lines.getOrNull(i + 1)?.let { it.startMs - line.startMs }?.takeIf { it > 0 } ?: slowest
    return ((positionMs - line.startMs).toFloat() / minOf(untilNext, slowest)).coerceIn(0f, 1f)
}

@Composable
internal fun TranscriptCard(
    t: TranscriptUi,
    positionMs: State<Long>,
    accent: Color,
    sizeLevel: Int,
    onSeek: (Long) -> Unit,
    onCycleSize: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    Box(modifier) {
        Crossfade(t, Modifier.fillMaxSize(), animationSpec = tween(280), label = "transcriptState") { s ->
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
        if (vh == 0) return@LaunchedEffect
        val targetOffset = (vh * 0.28f).toInt().coerceAtLeast(0)
        val itemInfo = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == current }
        if (itemInfo != null) {
            val delta = (itemInfo.offset - targetOffset).toFloat()
            if (kotlin.math.abs(delta) > 2f) {
                list.animateScrollBy(delta, tween(durationMillis = 680, easing = FastOutSlowInEasing))
            }
        } else {
            list.animateScrollToItem(current, -targetOffset)
        }
    }

    // 打开、换排版或换字号后，正在读的那段直接回到原来的高度，不再滚一遍
    val viewport by remember(list) { derivedStateOf { list.layoutInfo.viewportSize } }
    LaunchedEffect(viewport, sizeLevel) {
        if (viewport.height > 0 && current >= 0 && !manualBrowse) list.scrollToItem(current, -(viewport.height * 0.28f).toInt())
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

    // 正在读的那句按已读比例逐行变亮；进度半秒一跳，中间用线性补齐
    val rich = LocalRichMotion.current
    val clocks = remember(lines) { lines.map { Fmt.clock(it.startMs) } }
    val fill = remember(lines, current, rich) {
        Animatable(if (rich) transcriptFill(lines, current, positionMs.value) else 1f)
    }
    LaunchedEffect(fill) {
        if (!rich) return@LaunchedEffect
        snapshotFlow { positionMs.value }.collectLatest { pos ->
            fill.animateTo(transcriptFill(lines, current, pos + TICK_MS), tween(TICK_MS.toInt(), easing = LinearEasing))
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // 仅保留实际交互控件（回到当前 + 字号），外观维持精致胶囊，隐形热区扩到 64dp 防颠簸误触
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 0.dp),
            ) {
                AnimatedVisibility(
                    visible = (manualBrowse || currentOffScreen) && current >= 0,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(150)),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 64.dp)
                            .clip(RoundedCornerShape(50))
                            .pressable(pressedScale = 0.94f) {
                                manualBrowse = false
                                touchedAt = 0L
                                scope.launch {
                                    val lead = (list.layoutInfo.viewportSize.height / 4).coerceAtLeast(0)
                                    list.animateScrollToItem(current.coerceAtLeast(0), -lead)
                                }
                            }
                            .padding(vertical = 10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(50))
                                .background(accent.copy(alpha = 0.24f))
                                .padding(horizontal = 14.dp),
                        ) {
                            Icon(Icons.Filled.MyLocation, null, tint = accent, modifier = Modifier.size(18.dp))
                            Text("回到当前", color = accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 64.dp)
                        .clip(RoundedCornerShape(50))
                        .pressable(pressedScale = 0.94f) { onCycleSize() }
                        .padding(vertical = 10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.10f))
                            .padding(horizontal = 14.dp),
                    ) {
                        Icon(Icons.Filled.FormatSize, "字号", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(18.dp))
                        Text(TRANSCRIPT_SIZE_LABELS[lvl], color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            LazyColumn(
                state = list,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .verticalEdgeFade(42.dp, 1f / 5f),
            ) {
                items(lines.size, key = { i -> "${lines[i].startMs}_$i" }) { i ->
                    TranscriptRow(
                        text = lines[i].text,
                        clock = clocks[i],
                        dist = if (current >= 0) i - current else Int.MAX_VALUE,
                        fill = { fill.value },
                        accent = accent,
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                    ) {
                        manualBrowse = false
                        touchedAt = 0L
                        onSeek(lines[i].startMs)
                    }
                }
            }
        }
    }
}

/**
 * 一段文字稿。时间写在段前的空隙里：只有正在读的这段（[dist] 为 0）醒目，上下各一段淡淡地显示，其余只留位置，换段时不跳动。
 */
@Composable
private fun TranscriptRow(
    text: String,
    clock: String,
    dist: Int,
    fill: () -> Float,
    accent: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    onClick: () -> Unit,
) {
    val on = dist == 0
    val lit = animateFloatAsState(if (on) 1f else 0f, tween(360), label = "lineLit")
    val clockAlpha = animateFloatAsState(if (on) 1f else if (dist == 1 || dist == -1) 0.36f else 0f, tween(300), label = "clockAlpha")
    val clockColor by animateColorAsState(if (on) accent else Color.White, tween(300), label = "clockColor")
    val layout = remember { mutableStateOf<TextLayoutResult?>(null) }
    Column(
        Modifier
            .widthIn(max = READING_MAX_WIDTH)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .pressable(pressedScale = 0.985f, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            clock,
            color = clockColor,
            style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
            maxLines = 1,
            modifier = Modifier.graphicsLayer { alpha = clockAlpha.value },
        )
        BasicText(
            text,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = fontSize, lineHeight = lineHeight, fontWeight = FontWeight.Medium),
            color = { Color.White.copy(alpha = 0.46f + 0.14f * lit.value) },
            onTextLayout = { layout.value = it },
            modifier = Modifier.drawWithContent {
                drawContent()
                val done = if (dist == 0) fill() else if (dist < 0) 1f else 0f
                if (lit.value > 0.01f) layout.value?.let { drawReadPart(it, done, lit.value) }
            },
        )
    }
}

/** 在原文字上按行盖一层亮字，只画到 [done] 的位置，边缘留一小段渐变 */
private fun DrawScope.drawReadPart(l: TextLayoutResult, done: Float, alpha: Float) {
    if (done <= 0f) return
    var left = done.coerceAtMost(1f) * (0 until l.lineCount).sumOf { (l.getLineRight(it) - l.getLineLeft(it)).toDouble() }.toFloat()
    val soft = 10.dp.toPx()
    for (i in 0 until l.lineCount) {
        val start = l.getLineLeft(i)
        val width = l.getLineRight(i) - start
        val head = if (left >= width) size.width else start + left
        val brush = if (left >= width) SolidColor(Color.White) else
            Brush.horizontalGradient(listOf(Color.White, Color.Transparent), startX = head - soft, endX = head + soft)
        clipRect(0f, l.getLineTop(i), (head + soft).coerceAtMost(size.width), l.getLineBottom(i)) {
            drawText(l, brush, alpha = alpha)
        }
        left -= width
        if (left <= 0f) return
    }
}
