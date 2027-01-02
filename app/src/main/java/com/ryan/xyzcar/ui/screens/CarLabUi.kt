package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.ryan.xyzcar.data.CarLab
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.LanShare
import com.ryan.xyzcar.data.PublicFiles
import com.ryan.xyzcar.ui.ErrorMapper
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun ResultBox(text: String, isError: Boolean = false) {
    val x = Xyz
    val errColor = MaterialTheme.colorScheme.error
    val bg = if (isError) errColor.copy(alpha = if (x.dark) 0.18f else 0.10f) else x.accentFill
    val fg = if (isError) errColor else x.accentText
    AnimatedVisibility(text.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        AnimatedContent(text, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "labResult") { r ->
            Text(
                r,
                style = MaterialTheme.typography.bodyMedium,
                color = fg,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(bg)
                    .padding(14.dp),
            )
        }
    }
}

/** 扫码下载由车机临时开只读网页，不经第三方服务器 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExportBar() {
    val ctx = LocalContext.current
    var share by remember { mutableStateOf<LanShare.Session?>(null) }
    var status by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { LanShare.stop() } }
    fun task(working: String, block: suspend () -> String) = scope.launch {
        if (busy) return@launch
        busy = true
        statusIsError = false
        status = working
        status = runCatching { block() }.getOrElse {
            ErrorMapper.logDiagnostic("lab", "export_failed", it)
            statusIsError = true
            ErrorMapper.map(it).message
        }
        busy = false
    }
    suspend fun report(): String = withContext(Dispatchers.IO) {
        runCatching { CarLab.report(ctx) }
            .getOrElse { "report_error=${it.javaClass.simpleName}\n" + DebugLog.compact(DebugLog.read()) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        OutlinedButton(onClick = {
            task("正在保存…") {
                val text = report()
                val paths = withContext(Dispatchers.IO) { PublicFiles.save(ctx, CarLab.reportFileName(), "text/plain") { it.write(text.toByteArray()) } }
                if (paths.isEmpty()) "保存失败，可尝试「手机扫码下载」" else "已保存：\n" + paths.joinToString("\n")
            }
        }, modifier = Modifier.heightIn(min = Dims.touch)) { Text("保存报告", style = MaterialTheme.typography.titleSmall) }
        OutlinedButton(onClick = {
            task("正在准备…") {
                val text = report()
                val s = withContext(Dispatchers.IO) { LanShare.start(text) }
                if (s == null) "请先连接 Wi-Fi 或开启热点再试" else { share = s; "" }
            }
        }, modifier = Modifier.heightIn(min = Dims.touch)) { Text("手机扫码下载", style = MaterialTheme.typography.titleSmall) }
    }
    ResultBox(status, isError = statusIsError)
    share?.let { s -> LanShareDialog(s) { LanShare.stop(); share = null } }
}

/** 关闭按钮在左（驾驶位一侧）；到时间自动关闭 */
@Composable
private fun LanShareDialog(s: LanShare.Session, onClose: () -> Unit) {
    LaunchedEffect(s) {
        delay((s.until - System.currentTimeMillis()).coerceAtLeast(0))
        onClose()
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) { LanShareCard(s, onClose) }
}

@Composable
internal fun LanShareCard(s: LanShare.Session, onClose: () -> Unit) {
    val x = Xyz
    var url by remember(s) { mutableStateOf(s.urls.first()) }
    val matrix = remember(url) { qrMatrix(url, ErrorCorrectionLevel.M, margin = 2) }
    val cardShape = RoundedCornerShape(24.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        val sideBySide = maxWidth >= 740.dp
        val qrSize = if (sideBySide) {
            minOf(320.dp, (maxWidth - 140.dp) * 0.44f, (maxHeight - 80.dp).coerceAtLeast(180.dp))
        } else {
            minOf(260.dp, (maxWidth - 72.dp).coerceAtLeast(160.dp), (maxHeight * 0.42f).coerceAtLeast(160.dp))
        }
        val infoCol: @Composable (Modifier) -> Unit = { m ->
            Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = m) {
                Text("手机扫码下载报告", style = MaterialTheme.typography.headlineSmall, color = x.text)
                Text(if (s.urls.size > 1) "手机连上车机热点或同一 Wi-Fi 后扫码；打不开就点另一个地址再扫。" else "手机连上车机热点或同一 Wi-Fi 后扫码，打开即可保存。", style = MaterialTheme.typography.bodyMedium, color = x.sub)
                s.urls.forEach { u ->
                    val color by animateColorAsState(if (u == url) x.accent else x.text, label = "lanUrl")
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = if (s.urls.size > 1) Modifier.fillMaxWidth().heightIn(min = Dims.touch).clip(RoundedCornerShape(12.dp)).pressable { url = u } else Modifier,
                    ) { Text(u.removePrefix("http://"), style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace), color = color) }
                }
                Text("${LanShare.MINUTES} 分钟后或离开本页自动关闭", style = MaterialTheme.typography.bodySmall, color = x.sub)
                com.ryan.xyzcar.ui.components.BigButton("关闭", secondary = true, modifier = Modifier.fillMaxWidth(), onClick = onClose)
            }
        }
        val qrCanvas: @Composable () -> Unit = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(qrSize)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(10.dp),
            ) {
                Crossfade(matrix, label = "lanQr") { QrMatrixCanvas(it, Modifier.size(qrSize - 20.dp)) }
            }
        }
        if (sideBySide) {
            Row(
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp),
                modifier = Modifier.clip(cardShape).background(x.card).border(1.dp, x.border, cardShape).padding(28.dp),
            ) {
                infoCol(Modifier.widthIn(min = 260.dp, max = 380.dp).verticalScroll(rememberScrollState()))
                qrCanvas()
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().clip(cardShape).background(x.card).border(1.dp, x.border, cardShape)
                    .verticalScroll(rememberScrollState()).padding(24.dp),
            ) {
                qrCanvas()
                infoCol(Modifier.fillMaxWidth())
            }
        }
    }
}
