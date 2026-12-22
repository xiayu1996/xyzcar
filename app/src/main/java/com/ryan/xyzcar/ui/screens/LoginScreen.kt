package com.ryan.xyzcar.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.ryan.xyzcar.data.AuthExpiryNotice
import com.ryan.xyzcar.data.api.XyzApi.LoginQr
import com.ryan.xyzcar.data.api.XyzApi.QrState
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.QrLifecycleState
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.theme.Dims
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val EXPIRY_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

internal fun formatExpiryTime(expiredAtMs: Long): String =
    runCatching {
        Instant.ofEpochMilli(expiredAtMs).atZone(ZoneId.systemDefault()).format(EXPIRY_TIME_FMT)
    }.getOrDefault("")

/** 纯 Java，界面和登录验证工具共用 */
fun qrMatrix(text: String, ecc: ErrorCorrectionLevel = ErrorCorrectionLevel.M, margin: Int = 2): BitMatrix = QRCodeWriter().encode(
    text, BarcodeFormat.QR_CODE, 0, 0,
    mapOf(EncodeHintType.MARGIN to margin, EncodeHintType.ERROR_CORRECTION to ecc),
)

/** 只做扫码登录：短信验证码接口要求人机验证 */
@Composable
fun LoginScreen(vm: AppViewModel) {
    val lifecycle by vm.authController.state.collectAsState()
    LifecycleStartEffect(vm.authController) {
        vm.authController.start()
        onStopOrDispose { vm.authController.stop() }
    }

    val ready = lifecycle as? QrLifecycleState.Ready
    val error = when (val s = lifecycle) {
        is QrLifecycleState.Ready -> s.pollError
        is QrLifecycleState.Failed -> s.message
        else -> null
    }

    LoginContent(
        qr = ready?.qr,
        state = ready?.state ?: QrState.WAITING,
        error = error,
        onRefresh = vm.authController::refresh,
        onDemo = if (com.ryan.xyzcar.BuildConfig.DEBUG && vm.addingFrom == null) ({ vm.enableDemo() }) else null,
        onCancel = if (vm.addingFrom != null) ({ vm.cancelAddAccount() }) else null,
        lifecycle = lifecycle,
        expiryNotice = if (vm.addingFrom == null) vm.authExpiryNotice else null,
    )
}

/** 无状态，供截图测试直接用 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoginContent(
    qr: LoginQr?,
    state: QrState,
    error: String?,
    onRefresh: () -> Unit,
    onDemo: (() -> Unit)?,
    onCancel: (() -> Unit)? = null,
    lifecycle: QrLifecycleState? = null,
    expiryNotice: AuthExpiryNotice? = null,
) {
    val effective = lifecycle ?: when {
        qr != null -> QrLifecycleState.Ready(qr, state, pollError = error)
        error != null -> QrLifecycleState.Failed(error)
        else -> QrLifecycleState.Loading
    }
    val displayError = when (effective) {
        is QrLifecycleState.Ready -> effective.pollError ?: error
        is QrLifecycleState.Failed -> effective.message
        else -> error
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        val stacked = maxWidth < 860.dp
        val qrSize = minOf(300.dp, (maxWidth - 64.dp).coerceAtLeast(160.dp), (maxHeight - 80.dp).coerceAtLeast(160.dp))
        val textAlign = if (stacked) TextAlign.Center else TextAlign.Start
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(if (stacked) 24.dp else 48.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.widthIn(max = 1000.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(if (maxWidth < 500.dp) 20.dp else 32.dp),
        ) {
            QrBox(effective, qrSize, onRefresh)
            Column(
                horizontalAlignment = if (stacked) Alignment.CenterHorizontally else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.widthIn(min = 280.dp, max = 460.dp).align(Alignment.CenterVertically),
            ) {
                Text(
                    if (onCancel != null) "添加账号" else androidx.compose.ui.res.stringResource(com.ryan.xyzcar.R.string.app_name),
                    style = MaterialTheme.typography.headlineLarge,
                    textAlign = textAlign,
                )
                expiryNotice?.let { AuthExpiryBanner(it) }
                Text(
                    when (effective) {
                        QrLifecycleState.Loading -> "正在获取登录二维码…"
                        is QrLifecycleState.Retrying -> "网络已恢复，正在自动重试获取二维码（${effective.attempt}/${effective.maxAttempts}）…"
                        is QrLifecycleState.Failed ->
                            if (effective.waitingForNetwork) "当前无网络，恢复联网后将自动重试，也可点二维码区域或下方按钮重试"
                            else "二维码获取失败，点二维码区域或下方按钮重试"
                        is QrLifecycleState.Ready -> when (effective.state) {
                            QrState.WAITING -> "打开手机上的小宇宙 App，扫描二维码登录"
                            QrState.SCANNED -> "已扫码，请在手机上点「确认登录」"
                            QrState.CONFIRMED -> "登录成功，正在进入…"
                            QrState.EXPIRED -> "二维码已失效，点二维码区域或下方按钮重新获取"
                        }
                    },
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = textAlign,
                    color = when {
                        effective is QrLifecycleState.Ready && effective.state == QrState.SCANNED -> MaterialTheme.colorScheme.primary
                        effective is QrLifecycleState.Failed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onBackground
                    },
                )
                Text(
                    "和手机端是同一个账号。登录后会自动续期，一般不需要再扫。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = textAlign,
                )
                displayError?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error, textAlign = textAlign) }
                BigButton(
                    if (effective is QrLifecycleState.Failed) "重新获取二维码" else "刷新二维码",
                    secondary = true,
                    onClick = onRefresh,
                )
                if (onCancel != null) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = Dims.touch)) {
                        Text("取消，回到原账号", style = MaterialTheme.typography.titleMedium)
                    }
                }
                // 仅 debug 包：免登录、不发请求，用样例数据看界面（云测试 / 截图）
                if (onDemo != null) {
                    OutlinedButton(onClick = onDemo, modifier = Modifier.heightIn(min = Dims.touch)) {
                        Text("演示模式（调试包）", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthExpiryBanner(notice: AuthExpiryNotice) {
    val err = MaterialTheme.colorScheme.error
    val timeText = remember(notice.expiredAtMs) { formatExpiryTime(notice.expiredAtMs) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(err.copy(alpha = 0.12f))
            .border(1.dp, err.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Icon(
            Icons.Rounded.Info,
            contentDescription = null,
            tint = err,
            modifier = Modifier.size(28.dp).padding(top = 2.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "「${notice.accountNickname.ifEmpty { "原账号" }}」登录已过期，请重新扫码登录",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (timeText.isNotEmpty()) {
                Text(
                    "过期时间：$timeText",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun QrBox(lifecycle: QrLifecycleState, size: Dp, onRefresh: () -> Unit) {
    val canTapRetry = lifecycle is QrLifecycleState.Failed ||
        (lifecycle is QrLifecycleState.Ready && lifecycle.state == QrState.EXPIRED)
    // 二维码固定白底黑码，深色模式下也能扫；非就绪态加淡边框，浅色模式下点击区域边界更清晰
    val boxBorder = if (lifecycle is QrLifecycleState.Ready) Modifier else Modifier.border(1.dp, Color(0xFFE6E6EA), RoundedCornerShape(12.dp))
    Box(
        Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Color.White)
            .then(boxBorder)
            .clickable(enabled = canTapRetry, onClick = onRefresh),
        contentAlignment = Alignment.Center,
    ) {
        when (lifecycle) {
            QrLifecycleState.Loading -> {
                CircularProgressIndicator(color = Color(0xFF25B4E1))
            }
            is QrLifecycleState.Retrying -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    CircularProgressIndicator(color = Color(0xFF25B4E1))
                    Text(
                        "正在自动重试 (${lifecycle.attempt}/${lifecycle.maxAttempts})",
                        color = Color(0xFF161517),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            is QrLifecycleState.Failed -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(20.dp),
                ) {
                    Icon(
                        if (lifecycle.waitingForNetwork) Icons.Rounded.WifiOff else Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color(0xFFD32F2F),
                        modifier = Modifier.size(48.dp),
                    )
                    Text(
                        if (lifecycle.waitingForNetwork) "网络已断开\n点击重试" else "加载失败\n点击重试",
                        color = Color(0xFF161517),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            is QrLifecycleState.Ready -> {
                val matrix = remember(lifecycle.qr.url) { qrMatrix(lifecycle.qr.url) }
                QrMatrixCanvas(matrix, Modifier.fillMaxSize().padding(8.dp))
                if (lifecycle.state == QrState.EXPIRED || lifecycle.state == QrState.SCANNED) {
                    Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.92f)), contentAlignment = Alignment.Center) {
                        Text(
                            if (lifecycle.state == QrState.EXPIRED) "已失效\n点击刷新" else "请在手机上确认",
                            color = Color(0xFF161517), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun QrMatrixCanvas(matrix: BitMatrix, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val cell = minOf(size.width, size.height) / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
