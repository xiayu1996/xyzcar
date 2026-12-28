package com.ryan.xyzcar.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.ryan.xyzcar.data.Episode

internal val LocalCoverFlight = staticCompositionLocalOf<CoverFlight?> { null }

/** 打开单集时，封面从列表移到详情页；返回时从当前位置直接往回走 */
internal class CoverFlight {
    var root: LayoutCoordinates? = null
    var rich = true

    /** 当前页面，由 ContentArea 写入 */
    var here: String = ""

    var episode by mutableStateOf<Episode?>(null)
        private set
    var flying by mutableStateOf(false)
        private set
    var departures by mutableIntStateOf(0)
        private set
    var from by mutableStateOf(Rect.Zero)
        private set

    /** 详情页封面的位置，滚出屏幕时为 null */
    var to by mutableStateOf<Rect?>(null)
        private set
    private var origin = ""
    private var window = IntSize.Zero
    private var pending = false
    private val t = Animatable(0f)
    val progress: Float get() = t.value

    fun depart(ep: Episode, cover: LayoutCoordinates?) {
        val r = root
        if (!rich || flying || r == null || !r.isAttached || cover == null || !cover.isAttached) return
        episode = ep
        origin = here
        from = Rect(r.localPositionOf(cover, Offset.Zero), cover.size.toSize())
        window = r.size
        to = null
        pending = true
        flying = true
        departures++
    }

    fun land(eid: String, cover: LayoutCoordinates) {
        val r = root?.takeIf { it.isAttached } ?: return
        if (episode?.eid == eid) to = Rect(r.localPositionOf(cover, Offset.Zero), cover.size.toSize())
    }

    fun lost(eid: String) { if (episode?.eid == eid) to = null }

    /** 途中原位的封面藏起来。刚起步时先不藏，等移动的那张把图放好 */
    fun hides(eid: String): Boolean = flying && episode?.eid == eid && progress > 0.02f

    /** 这次换页由封面带着走，页面只需淡入淡出 */
    fun carries(before: String, after: String): Boolean {
        val detail = "ep:${episode?.eid ?: return false}"
        return (pending && after == detail) || (before == detail && canReturn(after))
    }

    private fun canReturn(key: String) = key == origin && to != null && root?.size == window

    suspend fun arrive(key: String) {
        val detail = "ep:${episode?.eid ?: return}"
        when {
            key == detail && pending -> {
                t.snapTo(0f)
                pending = false
                t.animateTo(1f, spring(1f, 380f))
                flying = false
            }
            key == detail -> flying = false
            canReturn(key) && progress > 0f -> {
                flying = true
                t.animateTo(0f, spring(1f, 380f))
                clear()
            }
            // 从详情页又往里走了一层，先记着，回来还能原路返回
            key != origin -> { pending = false; flying = false; t.snapTo(1f) }
            else -> clear()
        }
    }

    private fun clear() {
        flying = false
        pending = false
        episode = null
        to = null
    }
}

/** 列表里的封面，点开时从这里出发 */
internal class CoverSpot { var at: LayoutCoordinates? = null }

@Composable
internal fun rememberCoverSpot(): CoverSpot = remember { CoverSpot() }

internal fun Modifier.flightStart(flight: CoverFlight?, eid: String, spot: CoverSpot): Modifier =
    if (flight == null) this else onPlaced { spot.at = it }.graphicsLayer { alpha = if (flight.hides(eid)) 0f else 1f }

/** 详情页的封面，移到这里停下 */
@Composable
internal fun Modifier.flightEnd(eid: String): Modifier {
    val flight = LocalCoverFlight.current ?: return this
    DisposableEffect(flight, eid) { onDispose { flight.lost(eid) } }
    return onGloballyPositioned { flight.land(eid, it) }
        .graphicsLayer { alpha = if (flight.flying && flight.episode?.eid == eid) 0f else 1f }
}

@Composable
internal fun FlyingCover(flight: CoverFlight) {
    val ep = flight.episode ?: return
    if (!flight.flying) return
    val density = LocalDensity.current
    val full = with(density) { (flight.to ?: flight.from).width.toDp() }
    val small = with(density) { flight.from.width.toDp() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .graphicsLayer {
                val r = lerp(flight.from, flight.to ?: flight.from, flight.progress)
                val s = r.width / size.width
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = r.left
                translationY = r.top
                scaleX = s
                scaleY = s
                alpha = if (flight.progress > 0.02f) 1f else 0f
                shape = RoundedCornerShape((r.width * 0.1f).coerceAtLeast(6.dp.toPx()) / s)
                clip = true
                shadowElevation = 8.dp.toPx()
                ambientShadowColor = Color.Black.copy(alpha = 0.10f)
                spotShadowColor = Color.Black.copy(alpha = 0.16f)
            }
            .size(full)
            .clearAndSetSemantics { },
    ) {
        // 先垫列表里已经加载好的小图，大图到了再盖上，途中不闪
        Cover("", full, title = ep.podcastTitle.ifEmpty { ep.title }, color = ep.color, radius = 0.dp)
        CoverImage(ep.coverUrl, Modifier.requiredSize(small).graphicsLayer { scaleX = full / small; scaleY = full / small })
        CoverImage(ep.coverUrl, Modifier.fillMaxSize())
    }
}
