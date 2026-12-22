package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

internal data class PhoneQrLayoutMetrics(
    val sideBySide: Boolean,
    val outerPadding: Dp,
    val cardMaxHeight: Dp,
    val cardPadding: Dp,
    val columnGap: Dp,
    val infoMinWidth: Dp,
    val infoMaxWidth: Dp,
    val infoSpacing: Dp,
    val stackedSpacing: Dp,
    val qrSize: Dp,
    val qrViewportHeight: Dp,
)

internal fun computePhoneQrLayout(
    viewportWidth: Dp,
    viewportHeight: Dp,
): PhoneQrLayoutMetrics {
    val compactHeight = viewportHeight < 460.dp
    val outerPadding = if (compactHeight) 16.dp else 24.dp
    val availWidth = (viewportWidth - outerPadding * 2).coerceAtLeast(200.dp)
    val availHeight = (viewportHeight - outerPadding * 2).coerceAtLeast(160.dp)
    val sideBySide = viewportWidth >= 740.dp || (viewportWidth >= 520.dp && compactHeight)
    val cardMaxHeight = availHeight

    return if (sideBySide) {
        val compactSideBySide = compactHeight || availWidth < 680.dp
        val cardPadding = if (compactSideBySide) 20.dp else 28.dp
        val columnGap = if (compactSideBySide) 20.dp else 32.dp
        val infoSpacing = if (compactHeight) 12.dp else 14.dp
        val innerWidth = (availWidth - cardPadding * 2).coerceAtLeast(160.dp)
        val innerHeight = (cardMaxHeight - cardPadding * 2).coerceAtLeast(120.dp)
        val desiredMinInfo = if (compactSideBySide) 200.dp else 260.dp
        val maxQrByWidth = minOf(
            320.dp,
            (innerWidth - columnGap - desiredMinInfo).coerceAtLeast(120.dp),
            innerWidth * 0.44f,
        )
        val qrSize = minOf(maxQrByWidth, innerHeight)
        val infoMaxWidth = minOf(380.dp, (innerWidth - columnGap - qrSize).coerceAtLeast(160.dp))
        val infoMinWidth = minOf(desiredMinInfo, infoMaxWidth)
        PhoneQrLayoutMetrics(
            sideBySide = true,
            outerPadding = outerPadding,
            cardMaxHeight = cardMaxHeight,
            cardPadding = cardPadding,
            columnGap = columnGap,
            infoMinWidth = infoMinWidth,
            infoMaxWidth = infoMaxWidth,
            infoSpacing = infoSpacing,
            stackedSpacing = 16.dp,
            qrSize = qrSize,
            qrViewportHeight = innerHeight,
        )
    } else {
        val cardPadding = if (compactHeight) 20.dp else 24.dp
        val stackedSpacing = if (compactHeight) 12.dp else 16.dp
        val cardWidth = minOf(520.dp, availWidth)
        val innerWidth = (cardWidth - cardPadding * 2).coerceAtLeast(120.dp)
        val innerHeight = (cardMaxHeight - cardPadding * 2).coerceAtLeast(120.dp)
        val scrollViewportHeight = (innerHeight - Dims.touch - stackedSpacing).coerceAtLeast(80.dp)
        val preferredQr = (cardMaxHeight * 0.40f).coerceAtLeast(148.dp)
        val qrSize = minOf(260.dp, innerWidth, preferredQr, scrollViewportHeight)
        PhoneQrLayoutMetrics(
            sideBySide = false,
            outerPadding = outerPadding,
            cardMaxHeight = cardMaxHeight,
            cardPadding = cardPadding,
            columnGap = 0.dp,
            infoMinWidth = 0.dp,
            infoMaxWidth = innerWidth,
            infoSpacing = 12.dp,
            stackedSpacing = stackedSpacing,
            qrSize = qrSize,
            qrViewportHeight = scrollViewportHeight,
        )
    }
}

/**
 * 车机外部链接手机扫码接力弹窗：
 * - 复用现有 [qrMatrix] 与 [QrMatrixCanvas]，不依赖第三方库；
 * - 布局与 [LanShareDialog] 一致：横屏及矮分屏优先采用左右双栏，左侧（驾驶位一侧）为可滚动说明区与固定底部大触控关闭按钮（≥72dp），右侧为完整同屏可扫的白底黑码二维码；
 * - 窄屏上下布局按实际可用滚动视口高度自适应缩放二维码尺寸，确保完整同屏展示且不裁切关闭按钮；
 * - 显式淡入/缩放进退场动画并在退场期间保留上一帧内容；
 * - 不拉起外部浏览器 Intent，确保无浏览器车机不静默失败且不丢失应用焦点。
 */
@Composable
internal fun PhoneQrLinkDialog(
    url: String?,
    onClose: () -> Unit,
    title: String = "手机扫码打开链接",
    subtitle: String = "用手机扫码打开",
) {
    var renderedUrl by remember { mutableStateOf(url) }
    if (url != null) renderedUrl = url

    val visibleState = remember { MutableTransitionState(false) }
    LaunchedEffect(url) {
        visibleState.targetState = url != null
    }
    LaunchedEffect(url, visibleState.isIdle, visibleState.currentState) {
        if (url == null && visibleState.isIdle && !visibleState.currentState) {
            renderedUrl = null
        }
    }

    val activeUrl = renderedUrl ?: return
    val showDialog = url != null || visibleState.currentState || !visibleState.isIdle
    if (!showDialog) return

    Dialog(
        onDismissRequest = { if (url != null) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val matrix = remember(activeUrl) {
            runCatching { qrMatrix(activeUrl, ErrorCorrectionLevel.M, margin = 2) }.getOrNull()
        }
        AnimatedVisibility(
            visibleState = visibleState,
            enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.94f, animationSpec = tween(220)),
            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.94f, animationSpec = tween(180)),
        ) {
            val x = Xyz
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val layout = computePhoneQrLayout(maxWidth, maxHeight)
                val infoText: @Composable () -> Unit = {
                    Text(title, style = MaterialTheme.typography.headlineSmall, color = x.text)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = x.sub)
                    Text(
                        activeUrl,
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                        color = x.text,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val closeButton: @Composable () -> Unit = {
                    BigButton("关闭", secondary = true, modifier = Modifier.fillMaxWidth(), onClick = onClose)
                }
                val qrCanvas: @Composable () -> Unit = {
                    if (matrix != null) {
                        // 仅二维码本身固定白底黑码，确保夜间深色主题下清晰可扫且不刺眼
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(layout.qrSize)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.White)
                                .padding(10.dp),
                        ) {
                            QrMatrixCanvas(matrix, Modifier.size(layout.qrSize - 20.dp))
                        }
                    } else {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(layout.qrSize)
                                .clip(RoundedCornerShape(16.dp))
                                .background(x.fill)
                                .padding(16.dp),
                        ) {
                            Text(
                                "链接过长，暂无法生成二维码",
                                style = MaterialTheme.typography.bodyMedium,
                                color = x.sub,
                            )
                        }
                    }
                }
                val cardShape = RoundedCornerShape(24.dp)
                if (layout.sideBySide) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(layout.columnGap),
                        modifier = Modifier
                            .padding(layout.outerPadding)
                            .heightIn(max = layout.cardMaxHeight)
                            .clip(cardShape)
                            .background(x.card)
                            .border(1.dp, x.border, cardShape)
                            .padding(layout.cardPadding),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(layout.infoSpacing),
                            modifier = Modifier.widthIn(min = layout.infoMinWidth, max = layout.infoMaxWidth),
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                infoText()
                            }
                            closeButton()
                        }
                        qrCanvas()
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(layout.stackedSpacing),
                        modifier = Modifier
                            .padding(layout.outerPadding)
                            .widthIn(max = 520.dp)
                            .fillMaxWidth()
                            .heightIn(max = layout.cardMaxHeight)
                            .clip(cardShape)
                            .background(x.card)
                            .border(1.dp, x.border, cardShape)
                            .padding(layout.cardPadding),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(layout.stackedSpacing),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                        ) {
                            qrCanvas()
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                infoText()
                            }
                        }
                        closeButton()
                    }
                }
            }
        }
    }
}
