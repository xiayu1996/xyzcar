package com.ryan.xyzcar.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.player.AutoNext
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.theme.DarkColors
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.LocalOnDarkBackdrop
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.XyzColors
import kotlinx.coroutines.delay

data class AutoNextNotice(
    val label: String,
    val title: String,
    val action: String,
    val swap: Boolean,
    val coverUrl: String = "",
    val podcastTitle: String = "",
    val color: ThemeColor? = null,
)

@Composable
fun AutoNextBanner(
    state: PlayerUi,
    queueSize: Int,
    onCancel: (String) -> Unit,
    onSwap: () -> Unit,
    modifier: Modifier = Modifier,
    positionMsProvider: () -> Long = { state.positionMs },
) {
    val plan by AutoNext.plan.collectAsState()
    val cancelled by AutoNext.cancelledAfter.collectAsState()
    val started by AutoNext.started.collectAsState()
    val now by produceState(SystemClock.elapsedRealtime(), started) {
        while (started != null) { value = SystemClock.elapsedRealtime(); delay(500) }
    }
    val ep = state.episode
    val upcoming by remember(plan, ep?.eid, queueSize, cancelled, state.durationMs, positionMsProvider) {
        derivedStateOf {
            plan?.takeIf {
                ep != null && it.afterEid == ep.eid && queueSize == 0 && cancelled != ep.eid &&
                    state.durationMs > 0 && state.durationMs - positionMsProvider() <= AutoNext.ANNOUNCE_MS
            }
        }
    }
    val justStarted = started?.takeIf { ep?.eid == it.eid && now - it.atElapsed <= AutoNext.SWAP_WINDOW_MS }
    val curUpcoming = upcoming
    val notice = when {
        curUpcoming != null -> AutoNextNotice(
            label = "即将连播 · ${curUpcoming.reason.label}",
            title = curUpcoming.next.title,
            action = "取消",
            swap = false,
            coverUrl = curUpcoming.next.coverUrl,
            podcastTitle = curUpcoming.next.podcastTitle,
            color = curUpcoming.next.color,
        )
        justStarted != null && ep != null -> AutoNextNotice(
            label = "已连播 · ${justStarted.reason.label}",
            title = ep.title,
            action = "换一集",
            swap = true,
            coverUrl = ep.coverUrl,
            podcastTitle = ep.podcastTitle,
            color = ep.color,
        )
        else -> null
    }
    // 退场动画期间保留最后的内容
    val last = remember { arrayOfNulls<AutoNextNotice>(1) }
    if (notice != null) last[0] = notice
    AnimatedVisibility(notice != null, enter = expandVertically(tween(300)) + fadeIn(tween(300)), exit = shrinkVertically(tween(250)) + fadeOut(tween(200)), modifier = modifier) {
        last[0]?.let { n -> AutoNextBar(n) { if (n.swap) onSwap() else ep?.let { onCancel(it.eid) } } }
    }
}

@Composable
private fun floatingPalette(): XyzColors = if (LocalOnDarkBackdrop.current) DarkColors else Xyz

private fun floatingSurfaceColor(palette: XyzColors): Color =
    if (palette.dark) Color(0xFF20252E) else palette.overlayCard

private fun floatingBorderColor(palette: XyzColors): Color =
    if (palette.dark) Color.White.copy(alpha = 0.14f) else palette.border

private fun floatingShadowColor(palette: XyzColors): Color =
    if (palette.dark) Color(0x44000000) else Color(0x20182738)

/** 即将连播 / 已连播悬浮媒体卡片：柔和白卡/深炭玻璃 + 单集封面预览 + 驾驶位轻胶囊按钮 */
@Composable
fun AutoNextBar(n: AutoNextNotice, onAction: () -> Unit) {
    val palette = floatingPalette()
    val shape = RoundedCornerShape(24.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .card(shape, floatingSurfaceColor(palette), floatingShadowColor(palette), floatingBorderColor(palette), elevation = 14.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        AnimatedContent(n.action, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "autoNextAction") { a ->
            val btnBg = if (palette.dark) Color.White.copy(alpha = 0.12f) else palette.accentFill
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 96.dp, minHeight = Dims.touch)
                    .clip(RoundedCornerShape(50))
                    .background(btnBg)
                    .pressable(pressedScale = 0.94f, onClick = onAction)
                    .padding(horizontal = 24.dp),
            ) {
                Text(
                    a,
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.accentText,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        if (n.coverUrl.isNotEmpty() || n.podcastTitle.isNotEmpty()) {
            Cover(
                url = n.coverUrl,
                size = 54.dp,
                title = n.podcastTitle.ifEmpty { n.title },
                color = n.color,
                radius = 13.dp,
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(palette.accentFill),
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.PlaylistPlay,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(palette.accent))
                Text(
                    n.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accentText,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AnimatedContent(n.title, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) }, label = "autoNextTitle") { t ->
                Text(
                    t,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.text,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private enum class ToastKind { QueueNext, QueueAdd, Success, Warning, Info }

private fun classifyToast(message: String): ToastKind {
    // 仅依据主状态前缀分类，避免节目/单集标题恰好包含「失败」等词导致图标误判
    val head = splitToastMessage(message).first
    return when {
        "下一集播放" in head -> ToastKind.QueueNext
        "播放列表" in head || "待播" in head || "已加入" in head -> ToastKind.QueueAdd
        "不支持" in head || "失败" in head || "打不开" in head || "过期" in head || "错误" in head ||
            "无法" in head || "网络" in head || "超时" in head || "断开" in head -> ToastKind.Warning
        "已听完" in head || "已切换" in head || "已下载" in head || "已就绪" in head ||
            "已恢复" in head || "已跳过" in head -> ToastKind.Success
        else -> ToastKind.Info
    }
}

internal fun splitToastMessage(message: String): Pair<String, String?> {
    val sep = message.indexOf('：').takeIf { it > 0 } ?: return message to null
    val head = message.substring(0, sep).trim()
    val tail = message.substring(sep + 1).trim()
    return if (head.length in 2..14 && tail.isNotEmpty()) head to tail else message to null
}

/**
 * 轻提示悬浮岛：替代生硬的默认黑色 Snackbar，采用柔白/深炭圆角浮卡 + 语义柔彩圆章 + 主副两层信息排版。
 */
@Composable
fun AppToast(message: String, modifier: Modifier = Modifier) {
    val palette = floatingPalette()
    val kind = remember(message) { classifyToast(message) }
    val (headline, detail) = remember(message) { splitToastMessage(message) }
    val (icon, badgeBg, iconTint) = when (kind) {
        ToastKind.QueueNext -> Triple(Icons.Filled.QueuePlayNext, palette.accentFill, palette.accent)
        ToastKind.QueueAdd -> Triple(Icons.AutoMirrored.Filled.PlaylistAddCheck, palette.accentFill, palette.accent)
        ToastKind.Success -> Triple(
            Icons.Filled.CheckCircle,
            if (palette.dark) Color(0x2834D399) else Color(0xFFE7F7F0),
            if (palette.dark) Color(0xFF4ADE80) else Color(0xFF15805A),
        )
        ToastKind.Warning -> Triple(
            Icons.Outlined.ErrorOutline,
            if (palette.dark) Color(0x28F87171) else Color(0xFFFDECEC),
            if (palette.dark) Color(0xFFFF8A80) else Color(0xFFD14343),
        )
        ToastKind.Info -> Triple(Icons.Outlined.Info, palette.fill, palette.sub)
    }
    val shape = RoundedCornerShape(28.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .widthIn(min = 240.dp, max = 560.dp)
            .card(shape, floatingSurfaceColor(palette), floatingShadowColor(palette), floatingBorderColor(palette), elevation = 16.dp)
            .padding(start = 14.dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(badgeBg),
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                headline,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 20.sp, lineHeight = 26.sp),
                color = palette.text,
                fontWeight = FontWeight.SemiBold,
                maxLines = if (detail != null) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 17.sp, lineHeight = 22.sp),
                    color = palette.sub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 带操作的悬浮提示浮卡（用于撤销清空、多端进度同步、播放重试）：
 * 与 AppToast / AutoNextBar 共用柔白/深炭玻璃材质，左侧为驾驶位圆角胶囊动作按钮，右侧带轻关闭图标。
 */
@Composable
fun FloatingActionNotice(
    message: String,
    actionLabel: String?,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    icon: ImageVector = Icons.Outlined.Info,
    isUndo: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val palette = floatingPalette()
    val shape = RoundedCornerShape(28.dp)
    val badgeBg = if (isUndo) palette.accentFill else palette.fill
    val badgeTint = if (isUndo) palette.accent else palette.accentText
    val onAccent = if (palette.dark) Color(0xFF06212E) else Color.White
    // 颠簸行车防误触：撤销条点卡身同样执行撤销，仅右侧 × 关闭；同步提示条卡身不响应关闭
    val cardModifier = modifier
        .widthIn(max = 680.dp)
        .card(shape, floatingSurfaceColor(palette), floatingShadowColor(palette), floatingBorderColor(palette), elevation = 14.dp)
        .then(if (isUndo) Modifier.pressable(pressedScale = 0.99f, onClick = onAction) else Modifier)
        .padding(start = if (actionLabel != null) 10.dp else 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = cardModifier,
    ) {
        if (actionLabel != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 96.dp, minHeight = Dims.touch)
                    .clip(RoundedCornerShape(50))
                    .background(palette.accent)
                    .pressable(pressedScale = 0.94f, onClick = onAction)
                    .padding(horizontal = 24.dp),
            ) {
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = onAccent,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(badgeBg),
        ) {
            Icon(
                if (isUndo) Icons.Filled.History else icon,
                contentDescription = null,
                tint = badgeTint,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp, lineHeight = 26.sp),
            color = palette.text,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 8.dp),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .pressable(pressedScale = 0.9f, onClick = onDismiss),
        ) {
            Icon(Icons.Filled.Close, contentDescription = "关闭提示", tint = palette.sub, modifier = Modifier.size(20.dp))
        }
    }
}
