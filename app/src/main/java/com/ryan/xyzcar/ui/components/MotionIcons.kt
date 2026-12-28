package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import com.ryan.xyzcar.ui.LocalRichMotion
import com.ryan.xyzcar.ui.Motion
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.delay

/** 正在找音频或缓冲的那一集，列表里对应的播放键外圈转动 */
val LocalLoadingEid = staticCompositionLocalOf<State<String?>> { mutableStateOf(null) }

@Composable
internal fun rememberLoading(eid: String): State<Boolean> {
    val source = LocalLoadingEid.current
    return remember(source, eid) { derivedStateOf { source.value == eid } }
}

/**
 * 加入播放列表的图标：加号竖线收起，横线滑进清单成为第三行，右侧画出对勾；移出时原路退回。
 * 坐标按 24×24 画布写。
 */
@Composable
internal fun QueueToggleIcon(queued: Boolean, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    val rich = LocalRichMotion.current
    val t = updateTransition(queued, label = "queueIcon")
    val upright by t.animateFloat({ if (!rich) snap() else tween(120, if (targetState) 0 else 120) }, label = "upright") { if (it) 0f else 1f }
    val slide by t.animateFloat({ if (!rich) snap() else spring(0.8f, 380f) }, label = "slide") { if (it) 1f else 0f }
    val check by t.animateFloat({ if (!rich) snap() else if (targetState) tween(220, 170, FastOutSlowInEasing) else tween(120) }, label = "check") { if (it) 1f else 0f }
    val path = remember { Path().apply { moveTo(14f, 17f); lineTo(16.8f, 19.8f); lineTo(21.8f, 14.2f) } }
    val measure = remember { PathMeasure().apply { setPath(path, false) } }
    val part = remember { Path() }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(tint, Offset(x1, y1), Offset(x2, y2), 2.2f, StrokeCap.Round)
            line(3f, 6f - slide, 17f, 6f - slide)
            line(3f, 11.5f - slide, 14f, 11.5f - slide)
            val dx = -11.5f * slide
            line(14.5f + dx, 16.5f, 21.5f + dx, 16.5f)
            if (upright > 0.02f) line(18f, 16.5f - 3.5f * upright, 18f, 16.5f + 3.5f * upright)
            if (check > 0.01f) {
                part.rewind()
                measure.getSegment(0f, measure.length * check, part, true)
                drawPath(part, tint, style = Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** 列表行尾的加入 / 移出按钮，底色由圆形展开成圆角块 */
@Composable
internal fun QueueToggleButton(queued: Boolean, size: Dp, minTouch: Dp, onClick: () -> Unit) {
    val x = Xyz
    val on by animateFloatAsState(if (queued) 1f else 0f, Motion.move(), label = "queueBg")
    val tint by animateColorAsState(if (queued) x.accentText else x.sub, tween(180), label = "queueTint")
    val fill = x.accentFill
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(minTouch))
            .clip(CircleShape)
            .semantics { contentDescription = if (queued) "移出播放列表" else "加入播放列表" }
            .pressable(pressedScale = 0.9f, onClick = onClick),
    ) {
        Canvas(Modifier.size(size * 0.86f)) {
            val k = on.coerceIn(0f, 1f)
            if (k <= 0.01f) return@Canvas
            val side = this.size.width * (0.6f + 0.4f * on)
            val at = Offset((this.size.width - side) / 2, (this.size.height - side) / 2)
            drawRoundRect(fill, at, Size(side, side), CornerRadius(side * (0.5f - 0.16f * k)), alpha = k)
        }
        QueueToggleIcon(queued, tint, size * 0.52f)
    }
}

/** 详情页的加入 / 移出按钮，文字原地换成新状态 */
@Composable
internal fun QueueToggleBigButton(queued: Boolean, onClick: () -> Unit) {
    val x = Xyz
    val fg by animateColorAsState(if (queued) x.accentText else x.text, tween(180), label = "queueFg")
    val bg by animateColorAsState(if (queued) x.accentFill else x.fill, tween(180), label = "queueFill")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = Dims.touch)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .pressable(onClick = onClick)
            .padding(horizontal = 24.dp),
    ) {
        QueueToggleIcon(queued, fg, 32.dp)
        Spacer(Modifier.width(10.dp))
        AnimatedContent(queued, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) }, label = "queueLabel") {
            Text(if (it) "已在播放列表" else "加入播放列表", style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
        }
    }
}

/** 数字按增减方向滚动一格 */
@Composable
internal fun RollingNumber(value: Int, style: TextStyle, color: Color) {
    val rich = LocalRichMotion.current
    AnimatedContent(
        value,
        transitionSpec = {
            val up = if (targetState > initialState) 1 else -1
            val spec = spring<IntOffset>(0.8f, 380f)
            if (rich) {
                (slideInVertically(spec) { it * up } + fadeIn(tween(120))) togetherWith
                    (slideOutVertically(spec) { -it * up } + fadeOut(tween(120))) using SizeTransform(clip = true)
            } else {
                fadeIn(tween(180)) togetherWith fadeOut(tween(140))
            }
        },
        label = "rolling",
    ) { Text("$it", style = style, color = color, maxLines = 1) }
}

/** 缓冲时绕着按钮转的一小段弧 */
@Composable
internal fun LoadingArc(color: Color, stroke: Dp, modifier: Modifier) {
    val turn = rememberInfiniteTransition(label = "loadingArc")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "turn")
    Canvas(modifier) {
        val w = stroke.toPx()
        rotate(turn.value) {
            drawArc(color, -90f, 94f, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}

/** 列表里每一行从原位置滑到新位置，离开的淡出 */
@Composable
fun LazyItemScope.rowMotion(): Modifier = with(this) {
    val rich = LocalRichMotion.current
    Modifier.animateItem(tween(180), if (rich) spring(0.8f, 380f, IntOffset.VisibilityThreshold) else null, tween(140))
}

@Composable
fun LazyGridItemScope.cellMotion(): Modifier = with(this) {
    val rich = LocalRichMotion.current
    Modifier.animateItem(tween(180), if (rich) spring(0.8f, 380f, IntOffset.VisibilityThreshold) else null, tween(140))
}

/** 被移到最前的那一行，途中浮在其他行上面 */
internal class LiftedRow {
    var eid by mutableStateOf<String?>(null)

    /** 列表默认盯着原来的第一行，不锁住的话移上来的这行会跑到屏幕外 */
    fun lift(target: String, list: LazyListState) {
        eid = target
        if (list.firstVisibleItemIndex == 0) list.requestScrollToItem(0, list.firstVisibleItemScrollOffset)
    }
}

@Composable
internal fun rememberLiftedRow(): LiftedRow {
    val row = remember { LiftedRow() }
    LaunchedEffect(row.eid) {
        if (row.eid != null) { delay(420); row.eid = null }
    }
    return row
}

@Composable
internal fun Modifier.lifted(up: Boolean, background: Color, radius: Dp): Modifier {
    val rise by animateFloatAsState(if (up) 1f else 0f, tween(180), label = "rise")
    val shape = RoundedCornerShape(radius)
    return zIndex(if (up || rise > 0f) 1f else 0f)
        .then(if (up || rise > 0f) Modifier.shadow(12.dp * rise, shape).background(background, shape) else Modifier)
}

/** 一组只能选一个的筛选项：选中底色在选项之间滑过去 */
internal class ChipGroupState {
    var row: LayoutCoordinates? = null
    val places = HashMap<String, Rect>()
    val slide = Animatable(Rect.Zero, Rect.VectorConverter)

    /** 停稳时底色由选中项自己画，移动中为 null，由整组来画 */
    var resting by mutableStateOf<String?>(null)
    var ready = false

    suspend fun moveTo(key: String) {
        if (resting == key) return
        val to = places[key]
        val from = resting?.let { places[it] }
        if (to != null && (from != null || (ready && resting == null))) {
            if (from != null) slide.snapTo(from)
            resting = null
            slide.animateTo(to, spring(0.8f, 380f))
        }
        resting = key
    }
}

internal val LocalChipGroup = compositionLocalOf<ChipGroupState?> { null }

@Composable
fun ChipGroup(modifier: Modifier = Modifier, spacing: Dp = 10.dp, content: @Composable RowScope.() -> Unit) {
    val state = remember { ChipGroupState() }
    val fill = Xyz.accentFill
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        modifier = modifier
            .onPlaced { state.row = it }
            .drawBehind {
                if (state.resting == null && state.ready) {
                    val r = state.slide.value
                    drawRoundRect(fill, r.topLeft, r.size, CornerRadius(r.height / 2))
                }
            },
    ) {
        CompositionLocalProvider(LocalChipGroup provides state) { content() }
    }
}

/** 选中底色，单独的筛选项直接变色，成组的交给 [ChipGroup] 滑动 */
@Composable
internal fun Modifier.chipFill(key: String, selected: Boolean): Modifier {
    val x = Xyz
    val group = LocalChipGroup.current
    val rich = LocalRichMotion.current
    if (group == null || !rich) {
        val bg by animateColorAsState(if (selected) x.accentFill else if (group == null) x.fill else Color.Transparent, tween(250), label = "chipBg")
        return background(bg)
    }
    if (selected && !group.ready) {
        group.resting = key
        group.ready = true
    }
    LaunchedEffect(selected) { if (selected) group.moveTo(key) }
    return onGloballyPositioned { c ->
        group.row?.takeIf { it.isAttached }?.let { group.places[key] = Rect(it.localPositionOf(c, Offset.Zero), c.size.toSize()) }
    }.background(if (group.resting == key) x.accentFill else Color.Transparent)
}
