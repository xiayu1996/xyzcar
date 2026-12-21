package com.ryan.xyzcar.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.ryan.xyzcar.ui.theme.Dims

/**
 * 车机外部链接手机扫码接力弹窗：
 * - 复用现有 [qrMatrix] 与 [QrMatrixCanvas]，不依赖第三方库；
 * - 布局与 [LanShareDialog] 一致：横屏左侧（驾驶位一侧）为说明与大触控关闭按钮（≥64dp），右侧为白底黑码二维码；
 * - 不拉起外部浏览器 Intent，确保无浏览器车机不静默失败且不丢失应用焦点。
 */
@Composable
internal fun PhoneQrLinkDialog(
    url: String,
    onClose: () -> Unit,
    title: String = "手机扫码打开链接",
    subtitle: String = "车机端不直接打开外部网页，请使用手机扫描二维码查看。",
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val matrix = remember(url) {
            runCatching { qrMatrix(url, ErrorCorrectionLevel.M, margin = 2) }.getOrNull()
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            val sideBySide = maxWidth >= 740.dp
            val qrSize = if (sideBySide) {
                minOf(320.dp, (maxWidth - 140.dp) * 0.44f, (maxHeight - 80.dp).coerceAtLeast(180.dp))
            } else {
                minOf(260.dp, (maxWidth - 72.dp).coerceAtLeast(160.dp), (maxHeight * 0.42f).coerceAtLeast(160.dp))
            }
            val infoCol: @Composable (Modifier) -> Unit = { m ->
                Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = m) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, color = Color(0xFF161517))
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF5C5B61))
                    Text(
                        url,
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                        color = Color(0xFF161517),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier.fillMaxWidth().heightIn(min = Dims.touch),
                    ) {
                        Text("关闭", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            val qrCanvas: @Composable () -> Unit = {
                if (matrix != null) {
                    QrMatrixCanvas(matrix, Modifier.size(qrSize))
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(qrSize)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFFF2F3F5))
                            .padding(16.dp),
                    ) {
                        Text(
                            "链接过长，暂无法生成二维码",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFF5C5B61),
                        )
                    }
                }
            }
            if (sideBySide) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                    modifier = Modifier.clip(RoundedCornerShape(24.dp)).background(Color.White).padding(28.dp),
                ) {
                    infoCol(Modifier.widthIn(min = 260.dp, max = 380.dp))
                    qrCanvas()
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.White)
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                ) {
                    qrCanvas()
                    infoCol(Modifier.fillMaxWidth())
                }
            }
        }
    }
}
