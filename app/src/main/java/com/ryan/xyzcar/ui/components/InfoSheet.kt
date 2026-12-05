package com.ryan.xyzcar.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.screens.EpisodeScreen
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 单集详情底部弹窗（全屏详情态专用）：
 * 和播放列表弹窗同一套形态（拖拉条 / 点蒙层关 / 无返回按钮），但它要吃掉绝大部分屏幕——
 * 里面直接复用右边内容区那个单集详情页，所以看起来就是「详情页从底下升起来盖住整屏」。
 */
@Composable
fun InfoSheet(vm: AppViewModel, ep: Episode, onClose: () -> Unit) {
    val x = Xyz
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var visible by remember { mutableStateOf(false) }
    val appear by animateFloatAsState(if (visible) 1f else 0f, tween(300), label = "infoAppear")
    val drag = remember { Animatable(0f) }

    LaunchedEffect(Unit) { visible = true }

    fun dismiss() {
        scope.launch {
            visible = false
            kotlinx.coroutines.delay(260)
            onClose()
        }
    }

    val dragState = rememberDraggableState { delta ->
        scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sheetPx = with(density) { (maxHeight * 0.86f).toPx() }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x00000000).copy(alpha = 0.14f * appear))
                .pressable { dismiss() },
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(maxHeight * 0.86f)
                .offset { IntOffset(0, ((1f - appear) * sheetPx).roundToInt() + drag.value.roundToInt()) }
                .clip(RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp))
                .background(x.menuBg)
                .border(1.dp, x.menuBorder, RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)),
        ) {
            // 拖拉条：往下拖过 120px 就关
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(30.dp)
                    .draggable(
                        state = dragState, orientation = Orientation.Vertical,
                        onDragStopped = { if (drag.value > 120f) dismiss() },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.width(72.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(x.sub.copy(alpha = 0.55f)))
            }
            // 里面就是内容区那个单集详情页，只是不给返回箭头（弹窗没收起按钮，拖/点外面就关）
            Box(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                EpisodeScreen(vm, ep, onBack = null)
            }
        }
    }
}
