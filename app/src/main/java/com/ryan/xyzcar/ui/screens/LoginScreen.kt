package com.ryan.xyzcar.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.ryan.xyzcar.data.api.XyzApi.LoginQr
import com.ryan.xyzcar.data.api.XyzApi.QrState
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.errorText
import com.ryan.xyzcar.ui.theme.Dims
import kotlinx.coroutines.delay

private const val QR_WAIT_MS = 180_000L
private const val POLL_MS = 1_000L

/** 纯 Java，界面和登录验证工具共用 */
fun qrMatrix(text: String, ecc: ErrorCorrectionLevel = ErrorCorrectionLevel.M, margin: Int = 2): BitMatrix = QRCodeWriter().encode(
    text, BarcodeFormat.QR_CODE, 0, 0,
    mapOf(EncodeHintType.MARGIN to margin, EncodeHintType.ERROR_CORRECTION to ecc),
)

/** 只做扫码登录：短信验证码接口要求人机验证 */
@Composable
fun LoginScreen(vm: AppViewModel) {
    var qr by remember { mutableStateOf<LoginQr?>(null) }
    var state by remember { mutableStateOf(QrState.WAITING) }
    var error by remember { mutableStateOf<String?>(null) }
    var round by remember { mutableIntStateOf(0) }

    LaunchedEffect(round) {
        qr = null; error = null; state = QrState.WAITING
        val q = runCatching { vm.repo.api.createLoginQr() }.getOrElse { error = errorText(it); return@LaunchedEffect }
        qr = q
        val deadline = System.currentTimeMillis() + QR_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(POLL_MS)
            val s = runCatching { vm.repo.api.pollLoginQr(q.id) }
                .onFailure { error = errorText(it) }
                .getOrNull() ?: continue // 网络抖动：下一轮再查
            error = null
            state = s
            if (s == QrState.CONFIRMED) { vm.onLoggedIn(); return@LaunchedEffect }
            if (s == QrState.EXPIRED) return@LaunchedEffect
        }
        state = QrState.EXPIRED
    }

    LoginContent(
        qr = qr, state = state, error = error,
        onRefresh = { round++ },
        // 演示模式入口已下线（见 MainActivity ui48 注释），登录页只留扫码
        onDemo = null,
        onCancel = if (vm.addingFrom != null) ({ vm.cancelAddAccount() }) else null,
        // 抽屉展开时左侧 748px 会被系统抽屉盖住，登录页整体右移让开（简单适配，不做别的）
        leftInset = if (vm.compact) Dims.railWidth else 0.dp,
    )
}

/** 无状态，供截图测试直接用 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoginContent(qr: LoginQr?, state: QrState, error: String?, onRefresh: () -> Unit, onDemo: (() -> Unit)?, onCancel: (() -> Unit)? = null, leftInset: Dp = 0.dp) {
    // 抽屉展开时可用宽度只剩右侧，登录块整体缩到 0.82，二维码和文字一起变小一点
    val compact = leftInset > 0.dp
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if (compact) 0.82f else 1f,
        androidx.compose.animation.core.tween(300, easing = com.ryan.xyzcar.ui.theme.DrawerEase),
        label = "loginScale",
    )
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(start = leftInset), contentAlignment = Alignment.Center) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.widthIn(max = 1000.dp).fillMaxWidth()
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .verticalScroll(rememberScrollState()).padding(32.dp),
        ) {
            QrBox(qr, state, 300.dp, onRefresh)
            Column(
                verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.widthIn(min = 280.dp, max = 460.dp).align(Alignment.CenterVertically),
            ) {
                Text(if (onCancel != null) "添加账号" else androidx.compose.ui.res.stringResource(com.ryan.xyzcar.R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                Text(
                    when (state) {
                        QrState.WAITING -> "打开手机上的小宇宙 App，扫描左侧二维码登录"
                        QrState.SCANNED -> "已扫码，请在手机上点「确认登录」"
                        QrState.CONFIRMED -> "登录成功，正在进入…"
                        QrState.EXPIRED -> "二维码已失效，点二维码或下方按钮重新获取"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = if (state == QrState.SCANNED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    "和手机端是同一个账号。登录后会自动续期，一般不需要再扫。",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error) }
                BigButton("刷新二维码", secondary = true, onClick = onRefresh)
                if (onCancel != null) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = Dims.touch)) {
                        Text("取消，回到原账号", style = MaterialTheme.typography.titleMedium)
                    }
                }
                // 演示模式入口已按用户要求移除：界面直接用真账号二维码看
            }
        }
    }
}

@Composable
private fun QrBox(qr: LoginQr?, state: QrState, size: Dp, onRefresh: () -> Unit) {
    // 二维码固定白底黑码，深色模式下也能扫
    Box(
        Modifier.size(size).clip(RoundedCornerShape(Dims.radiusTiny)).background(Color.White)
            .clickable(enabled = state == QrState.EXPIRED, indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, onClick = onRefresh),
        contentAlignment = Alignment.Center,
    ) {
        if (qr == null) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        } else {
            val matrix = remember(qr.url) { qrMatrix(qr.url) }
            Canvas(Modifier.fillMaxSize().padding(8.dp)) {
                val cell = minOf(this.size.width, this.size.height) / matrix.width
                for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                    if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
                }
            }
        }
        if (state == QrState.EXPIRED || state == QrState.SCANNED) {
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.92f)), contentAlignment = Alignment.Center) {
                Text(
                    if (state == QrState.EXPIRED) "已失效\n点击刷新" else "已扫码\n请在手机上确认",
                    color = Color(0xFF161517), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}
