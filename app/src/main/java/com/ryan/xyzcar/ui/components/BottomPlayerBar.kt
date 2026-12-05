package com.ryan.xyzcar.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

/**
 * 系统抽屉 / 左侧卡片区**展开**时的底部播放通栏（128px）。
 *
 * 形态照 QQ 音乐车机版（图二）：左「封面 72 + 歌名/来源」→ 中「收藏 / 上一 / 播放 / 下一 / 列表」→ 右「时间」。
 * 它横跨整个 App 宽度；[leadingInset] 用来让开系统卡片区（展开时 748px，即 374dp），
 * 让可见部分正好从卡片区右缘起算——与商店「内容整体右移 748」同一套逻辑。
 */
@Composable
fun BottomPlayerBar(
    state: PlayerUi,
    queueSize: Int,
    a: PlayerActions,
    modifier: Modifier = Modifier,
    leadingInset: Dp = 0.dp,
    bottomGap: Dp = 0.dp,
    /** 点整条播放栏 → 展开成全屏详情（抽屉展开态的入口）。 */
    onExpand: (() -> Unit)? = null,
) {
    val x = Xyz
    val ep = state.episode
    val enabled = ep != null
    Column(
        modifier
            .fillMaxWidth()
            .padding(start = leadingInset)
            .padding(bottom = bottomGap)
            // 整条可点：进全屏详情。里面的播放键/进度条自己消费手势，不会被这层抢走
            .pressable(enabled = onExpand != null, pressedScale = 1f) { onExpand?.invoke() },
    ) {
        // 与内容区之间一条 1px 分割（系统 wt 分割线习惯）
        Box(Modifier.fillMaxWidth().height(1.dp).background(x.border))
        Row(
            Modifier
                .fillMaxWidth()
                .height(63.dp)
                .padding(start = Dims.gapLarge, end = Dims.gapLarge),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(
                ep?.coverUrl.orEmpty(), 36.dp,
                title = ep?.podcastTitle.orEmpty(), color = ep?.color, radius = 4.dp,
            )
            Spacer(Modifier.width(Dims.gapSmall))
            Column(Modifier.weight(1f)) {
                Text(
                    ep?.title ?: "还没有播放的单集",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) x.text else x.sub,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    ep?.podcastTitle?.takeIf { it.isNotEmpty() } ?: "—",
                    style = MaterialTheme.typography.labelSmall,
                    color = x.sub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(Dims.gapSmall))
            BarButton(McIcons.unlike, "收藏", enabled) {}
            BarButton(McIcons.prev, "上一首", enabled) { a.back() }
            BarPlay(state.isPlaying, state.buffering, enabled, a.toggle)
            BarButton(McIcons.next, "下一首", enabled) { a.forward() }
            BarButton(McIcons.queue, "播放列表", queueSize > 0) { a.openQueue() }
            Spacer(Modifier.width(Dims.gap))
            Text(
                "${Fmt.clock(state.positionMs)} / ${Fmt.clock(state.durationMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = x.sub,
            )
        }
    }
}

@Composable
private fun BarButton(
    icon: Painter,
    description: String,
    enabled: Boolean,
    size: Dp = 44.dp,
    tint: Color = Xyz.text,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .pressable(enabled, pressedScale = 0.9f) { onClick() },
    ) {
        Icon(
            icon, contentDescription = description,
            tint = if (enabled) tint else tint.copy(alpha = 0.3f),
            modifier = Modifier.size(size * 0.5f),
        )
    }
}

/** 主播放键：底部条里用纯图标（图二没有底衬），只比两侧大一号 */
@Composable
private fun BarPlay(playing: Boolean, buffering: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .pressable(enabled, pressedScale = 0.9f) { onClick() },
    ) {
        androidx.compose.animation.Crossfade(
            if (buffering && enabled) null else playing,
            animationSpec = androidx.compose.animation.core.tween(200),
            label = "barPlay",
        ) { s ->
            when {
                s == null -> CircularProgressIndicator(Modifier.size(24.dp), color = Xyz.accent, strokeWidth = 3.dp)
                s -> Icon(McIcons.pause, "暂停", tint = Xyz.text, modifier = Modifier.size(30.dp))
                else -> Icon(McIcons.play, "播放", tint = Xyz.text, modifier = Modifier.size(32.dp))
            }
        }
    }
}
