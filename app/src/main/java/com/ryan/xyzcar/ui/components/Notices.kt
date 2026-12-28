package com.ryan.xyzcar.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.ui.UiError
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

/**
 * 全应用提示的统一尺寸，只分两级：
 * - 整页（错误、空态）：圆章 72 / 图标 36，标题 titleMedium；
 * - 条状（页内横条、悬浮卡、轻提示）：圆章 48 / 图标 28，标题 titleSmall。
 * 说明文字统一 bodyMedium；按钮热区统一 [Dims.touch]，条状提示里的按钮外观收到 56，不压过文字。
 */
object NoticeDims {
    val pageBadge = 72.dp
    val pageIcon = 36.dp
    val badge = 48.dp
    val icon = 28.dp
    val action = 56.dp
}

@Composable
internal fun NoticeBadge(icon: ImageVector, tint: Color, background: Color, size: Dp = NoticeDims.badge, iconSize: Dp = NoticeDims.icon) {
    Box(Modifier.size(size).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/** 条状提示里的动作：热区 72dp，可见胶囊 56dp */
@Composable
internal fun NoticeAction(text: String, content: Color, container: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = Dims.touch)
            .pressable(enabled, pressedScale = 0.94f, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = NoticeDims.action)
                .clip(RoundedCornerShape(50))
                .background(container)
                .padding(horizontal = 24.dp),
        ) {
            Text(text, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
        }
    }
}

/** 整页状态：错误与空态共用 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StateBox(
    title: String,
    modifier: Modifier = Modifier,
    hint: String = "",
    icon: ImageVector = Icons.Outlined.Inbox,
    isError: Boolean = false,
    actions: (@Composable () -> Unit)? = null,
) {
    val x = Xyz
    val err = MaterialTheme.colorScheme.error
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dims.gap),
        modifier = modifier.fillMaxWidth().padding(32.dp),
    ) {
        NoticeBadge(
            icon,
            tint = if (isError) err else x.sub,
            background = if (isError) err.copy(alpha = if (x.dark) 0.18f else 0.10f) else x.fill,
            size = NoticeDims.pageBadge,
            iconSize = NoticeDims.pageIcon,
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = x.text, textAlign = TextAlign.Center)
            if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = x.sub, textAlign = TextAlign.Center)
        }
        if (actions != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Dims.gap, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { actions() }
        }
    }
}

@Composable
fun ErrorBox(message: String, onRetry: () -> Unit) {
    StateBox(message, icon = Icons.Outlined.ErrorOutline, isError = true) { BigButton("重试", tinted = true, onClick = onRetry) }
}

@Composable
fun ErrorBox(error: UiError, onRetry: () -> Unit) {
    StateBox(error.title, hint = error.hint, icon = Icons.Outlined.ErrorOutline, isError = true) {
        BigButton("重试", tinted = true, onClick = onRetry)
    }
}

@Composable
fun EmptyBox(text: String) = StateBox(text)

/** 页内错误横条：已有内容保留在下方时使用 */
@Composable
fun ErrorBanner(title: String, onRetry: () -> Unit, modifier: Modifier = Modifier, hint: String = "", retrying: Boolean = false) {
    val x = Xyz
    val err = MaterialTheme.colorScheme.error
    val shape = RoundedCornerShape(18.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(err.copy(alpha = if (x.dark) 0.16f else 0.08f))
            .border(1.dp, err.copy(alpha = if (x.dark) 0.42f else 0.28f), shape)
            .padding(start = 14.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
    ) {
        NoticeBadge(Icons.Outlined.ErrorOutline, tint = err, background = err.copy(alpha = if (x.dark) 0.20f else 0.12f))
        Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        NoticeAction("重试", content = err, container = err.copy(alpha = if (x.dark) 0.24f else 0.14f), enabled = !retrying, onClick = onRetry)
    }
}
