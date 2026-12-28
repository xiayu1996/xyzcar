package com.ryan.xyzcar.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.MutatorMutex
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.toSize

/** 播放页三种排布：大按钮 / 左右并排 / 专注阅读。小窗口放不下并排，直接从大按钮到专注 */
internal const val STOP_CONTROLS = 0
internal const val STOP_SPLIT = 1
internal const val STOP_FOCUS = 2

/** 会在排布之间移动的按钮和封面 */
internal enum class Spot { Close, Cover, Thumb, Back, Play, Forward }

/**
 * 播放页各块的位置，单位 dp。只由窗口尺寸决定，不认车型和分屏比例。
 * 大按钮和并排两种排布里的按钮由真实控件决定，动画时再量，这里只算文字区和收起后的控制栏。
 */
internal class PlayerBounds(val width: Float, val height: Float, padH: Float) {
    private val inner = minOf(width, MAX_CONTENT) - padH * 2
    private val x0 = (width - minOf(width, MAX_CONTENT)) / 2 + padH
    val gap = if (width < 900f) 28f else 44f

    /** 控制在左、封面在右 */
    val landscape = width > height * 1.15f && width >= 720f
    val leftWidth = (inner - gap) * 0.475f
    private val rightWidth = inner - gap - leftWidth

    /** 右侧读得舒服才并排 */
    val split = landscape && rightWidth >= PANE_MIN_WIDTH && height >= PANE_MIN_HEIGHT
    val stops: List<Int> = if (split) listOf(STOP_CONTROLS, STOP_SPLIT, STOP_FOCUS) else listOf(STOP_CONTROLS, STOP_FOCUS)

    /** 窗口竖长时控制栏在底部，横长时在左侧 */
    val tall = width < height

    val dock: Rect
    val focusPane: Rect
    val clock: Rect?
    val title: Rect?
    private val docked: Map<Spot, Rect>

    init {
        if (tall) {
            val barH = TOUCH + 20f
            val top = height - barH - 12f
            dock = box(12f, top, width - 24f, barH)
            val slot = dock.width / 4
            val cy = dock.center.y
            fun at(i: Float, size: Float) = square(dock.left + slot * i, cy, size)
            docked = mapOf(
                Spot.Close to box(8f, 6f, TOUCH, TOUCH),
                Spot.Cover to at(0.5f, 64f),
                Spot.Back to at(1.5f, minOf(TOUCH, slot)),
                Spot.Play to at(2.5f, minOf(TOUCH + 8f, slot)),
                Spot.Forward to at(3.5f, minOf(TOUCH, slot)),
            )
            clock = null
            title = box(TOUCH + 16f, 6f, width - TOUCH - 32f, TOUCH)
            focusPane = box(12f, TOUCH + 14f, width - 24f, top - TOUCH - 24f)
        } else {
            val h = height - 32f
            dock = box(16f, 16f, 112f, h)
            // 高度不够先收掉时间，再整体缩小
            val fixed = TOUCH * 3 + COVER + PLAY
            val k = ((h - 24f) / fixed).coerceIn(0.5f, 1f)
            val room = h - fixed * k - 12f
            val showClock = room >= 40f
            val gapY = ((if (showClock) room - 32f else room) / 3).coerceIn(0f, 20f)
            val cx = dock.center.x
            var y = dock.top + 6f
            val close = square(cx, y + TOUCH * k / 2, TOUCH * k)
            y = close.bottom
            val cover = square(cx, y + COVER * k / 2, COVER * k)
            clock = if (showClock) box(dock.left, cover.bottom + 6f, dock.width, 26f) else null
            val top = clock?.bottom ?: cover.bottom
            val group = (TOUCH * 2 + PLAY) * k + gapY * 2
            y = top + (dock.bottom - top - group) / 2
            val back = square(cx, y + TOUCH * k / 2, TOUCH * k)
            val play = square(cx, back.bottom + gapY + PLAY * k / 2, PLAY * k)
            val forward = square(cx, play.bottom + gapY + TOUCH * k / 2, TOUCH * k)
            docked = mapOf(Spot.Close to close, Spot.Cover to cover, Spot.Back to back, Spot.Play to play, Spot.Forward to forward)
            title = null
            focusPane = box(dock.right + 22f, 16f, width - dock.right - 38f, h)
        }
    }

    private val splitPane = box(x0 + leftWidth + gap, 18f, rightWidth, height - 36f)
    private val openPane = if (split) splitPane else focusPane

    fun dockSpot(s: Spot): Rect = docked.getValue(s)

    fun pane(stop: Int): Rect = when (stop) {
        STOP_CONTROLS -> openPane.translate(width + 20f - openPane.left, 0f)
        STOP_SPLIT -> openPane
        else -> focusPane
    }

    /** [v] 落在哪两种排布之间，以及走了多少 */
    fun between(v: Float): Triple<Int, Int, Float> {
        val b = stops.drop(1).first { v <= it || it == stops.last() }
        val a = stops[stops.indexOf(b) - 1]
        return Triple(a, b, ((v - a) / (b - a)).coerceIn(0f, 1f))
    }

    fun paneAt(v: Float): Rect = between(v).let { (a, b, k) -> lerp(pane(a), pane(b), k) }

    fun nearest(v: Float): Int = stops.minBy { kotlin.math.abs(it - v) }

    companion object {
        const val MAX_CONTENT = 1520f
        const val PANE_MIN_WIDTH = 460f
        const val PANE_MIN_HEIGHT = 460f
        const val TOUCH = 72f
        const val COVER = 80f
        const val PLAY = 92f

        private fun box(x: Float, y: Float, w: Float, h: Float) = Rect(Offset(x, y), Size(w, h))
        private fun square(cx: Float, cy: Float, size: Float) = box(cx - size / 2, cy - size / 2, size, size)
    }
}

/** 整页唯一的动画量，手指和弹簧都只改它；半路换目标时接着当前的速度走 */
internal class PlayerMotion(initial: Float) {
    var v by mutableFloatStateOf(initial)
        private set
    private var velocity = 0f
    private val mutex = MutatorMutex()

    fun drag(to: Float) { v = to.coerceIn(0f, STOP_FOCUS.toFloat()) }

    fun release(speed: Float) { velocity = speed.coerceIn(-12f, 12f) }

    suspend fun settle(to: Int, rich: Boolean) = mutex.mutate {
        val damping = if (velocity == 0f) 1f else 0.82f
        if (rich && v != to.toFloat()) {
            animate(v, to.toFloat(), velocity, spring(damping, 300f, 0.0015f)) { value, speed ->
                v = value.coerceIn(0f, STOP_FOCUS.toFloat())
                velocity = speed
            }
        }
        v = to.toFloat()
        velocity = 0f
    }
}

/** 量出按钮在大按钮、并排排布里的位置（px，相对播放页），收成控制栏时从那里出发 */
internal class PlayerSpots(private val buttonsGone: () -> Boolean) {
    var root: LayoutCoordinates? = null
    private val rects = mutableStateMapOf<Spot, Rect>()

    operator fun get(s: Spot): Rect? = rects[s]

    /** [gone] 为真时控件已交给移动层，原位只占地方 */
    fun mark(s: Spot, gone: () -> Boolean = buttonsGone): Modifier = Modifier
        .onGloballyPositioned { c ->
            val r = root?.takeIf { it.isAttached } ?: return@onGloballyPositioned
            rects[s] = Rect(r.localPositionOf(c, Offset.Zero), c.size.toSize())
        }
        .graphicsLayer { alpha = if (gone()) 0f else 1f }
}
