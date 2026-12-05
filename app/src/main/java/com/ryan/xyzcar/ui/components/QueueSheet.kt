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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.screens.QueueRow
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 播放列表底部弹窗（详情页专用）：
 * 只有一根拖动条，靠下拉/点蒙层关闭，**没有返回按钮**，也不跳路由。
 */
@Composable
fun QueueSheet(vm: AppViewModel, onClose: () -> Unit) {
    val x = Xyz
    val q = remember(vm.queueVersion) { vm.repo.queue }
    fun changed() = vm.bumpQueue()

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val sheetH = if (q.isEmpty()) 320.dp else 520.dp
    val sheetPx = with(density) { sheetH.toPx() }
    var visible by remember { mutableStateOf(false) }
    val appear by animateFloatAsState(if (visible) 1f else 0f, tween(280), label = "sheetAppear")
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

    Box(Modifier.fillMaxSize()) {
        // 蒙层：点一下就关
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x00000000).copy(alpha = 0.14f * appear))
                // 点蒙层也关（没有返回按钮，两个出口：点外面 / 往下拖）
                .pressable { dismiss() }
                .draggable(
                    state = dragState, orientation = Orientation.Vertical,
                    onDragStopped = { if (drag.value > 90f) dismiss() },
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(sheetH)
                .offset { IntOffset(0, ((1f - appear) * sheetPx).roundToInt() + drag.value.roundToInt()) }
                .clip(RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp))
                .background(x.menuBg)
                // 深色模式下暖黑面板和暖黑底几乎同色，需要一道极淡描边把面板边界勾出来
                .border(1.dp, x.menuBorder, RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)),
        ) {
            // 拖动条
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .draggable(
                        state = dragState, orientation = Orientation.Vertical,
                        onDragStopped = { if (drag.value > 90f) dismiss() },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.width(72.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(x.sub.copy(alpha = 0.55f)))
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 32.dp, end = 24.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "播放列表",
                    style = MaterialTheme.typography.titleMedium,
                    color = x.text,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(12.dp))
                Text("共 ${q.size} 集", style = MaterialTheme.typography.bodySmall, color = x.sub)
                Spacer(Modifier.weight(1f))
                if (q.isNotEmpty()) {
                    Text(
                        "清空",
                        style = MaterialTheme.typography.labelLarge,
                        color = x.sub,
                        modifier = Modifier
                            .clip(RoundedCornerShape(Dims.radiusPill))
                            .pressable { vm.repo.clearQueue(); changed() }
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                }
            }
            if (q.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("播放列表是空的", style = MaterialTheme.typography.bodyLarge, color = x.sub)
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 28.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(q, key = { _, ep -> ep.eid }) { i, ep ->
                        Box(Modifier.animateItem()) {
                            QueueRow(
                                ep, first = i == 0,
                                onOpen = { vm.player.play(ep) },
                                onPlay = { vm.repo.removeFromQueue(ep.eid); changed(); vm.player.play(ep) },
                                onTop = { vm.repo.moveInQueue(ep.eid, -i); changed() },
                                onRemove = { vm.repo.removeFromQueue(ep.eid); changed() },
                            )
                        }
                    }
                }
            }
        }
    }
}
