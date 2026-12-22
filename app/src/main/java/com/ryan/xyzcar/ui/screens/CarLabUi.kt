package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.ryan.xyzcar.App
import com.ryan.xyzcar.BuildConfigInfo
import com.ryan.xyzcar.data.BydBridge
import com.ryan.xyzcar.data.CarLab
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.LanShare
import com.ryan.xyzcar.data.PublicFiles
import com.ryan.xyzcar.ui.ErrorMapper
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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

internal data class CarLabMusicRoleState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val currentPkg: String? = null,
    val currentLabel: String? = null,
    val isSelf: Boolean = false,
    val feedback: String = "",
    val isError: Boolean = false,
)

internal fun applyMusicRoleResult(
    prev: CarLabMusicRoleState,
    result: BydBridge.MusicRoleResult,
): CarLabMusicRoleState {
    if (result.confirmed) {
        return prev.copy(
            busy = false,
            currentPkg = result.currentPkg,
            currentLabel = result.currentLabel,
            isSelf = result.isSelf,
            feedback = result.message,
            isError = false,
        )
    }
    return prev.copy(
        busy = false,
        feedback = result.message,
        isError = true,
    )
}

/**
 * 将 BYD 系统写入与确认后的 [persistRole] 绑定在进程级 [ioScope] 事务中执行，
 * 即使调用方 Compose 作用域因折叠或离开页面被取消，也不会出现系统开关与本地偏好分叉。
 */
internal suspend fun executeMusicRoleChange(
    prevState: CarLabMusicRoleState,
    ioScope: CoroutineScope,
    execute: () -> BydBridge.MusicRoleResult,
    persistRole: (Boolean) -> Unit,
    onErrorLog: (Throwable) -> Unit = {},
    onResultLog: (BydBridge.MusicRoleResult) -> Unit = {},
): BydBridge.MusicRoleResult = ioScope.async {
    runCatching { execute() }.getOrElse {
        onErrorLog(it)
        BydBridge.MusicRoleResult(
            confirmed = false,
            isSelf = prevState.isSelf,
            currentPkg = prevState.currentPkg,
            currentLabel = prevState.currentLabel,
            message = ErrorMapper.map(it).message,
            logReason = "exception:${it.javaClass.simpleName}",
        )
    }.also { res ->
        if (res.confirmed) persistRole(res.isSelf)
        onResultLog(res)
    }
}.await()

/** 临时测试用，默认关闭 */
@Composable
internal fun CarLabSection(store: com.ryan.xyzcar.data.LocalStore = App.instance.local) {
    val ctx = LocalContext.current
    val appCtx = remember(ctx) { ctx.applicationContext }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(CarLabMusicRoleState()) }

    LaunchedEffect(Unit) {
        val pkg = withContext(Dispatchers.IO) { BydBridge.readSwitch(appCtx, BydBridge.MUSIC_SWITCH) }
        val label = pkg?.let { withContext(Dispatchers.IO) { BydBridge.resolveAppLabel(appCtx, it) } }
        state = state.copy(
            loading = false,
            currentPkg = pkg,
            currentLabel = label,
            isSelf = pkg == appCtx.packageName,
        )
    }

    CarLabMusicRoleCard(
        state = state,
        onAction = {
            if (state.loading || state.busy) return@CarLabMusicRoleCard
            val restoring = state.isSelf
            val prevState = state
            state = state.copy(busy = true)
            scope.launch {
                val res = executeMusicRoleChange(
                    prevState = prevState,
                    ioScope = App.instance.ioScope,
                    execute = {
                        if (restoring) BydBridge.restoreMusicRole(appCtx, store)
                        else BydBridge.takeMusicRole(appCtx, store)
                    },
                    persistRole = { store.labMusicRole = it },
                    onErrorLog = {
                        DebugLog.kv("lab", "music_role_error", "action" to if (restoring) "restore" else "take", "error" to it.javaClass.simpleName)
                    },
                    onResultLog = {
                        DebugLog.kv(
                            "lab", "music_role",
                            "action" to if (restoring) "restore" else "take",
                            "confirmed" to it.confirmed,
                            "pkg" to it.currentPkg,
                            "reason" to it.logReason,
                        )
                    },
                )
                state = applyMusicRoleResult(state, res)
            }
        },
    )
}

@Composable
internal fun CarLabMusicRoleCard(
    state: CarLabMusicRoleState,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val x = Xyz
    val shape = RoundedCornerShape(18.dp)
    val border by animateColorAsState(if (state.isSelf) x.accent else x.border, tween(250), label = "carLabBorder")
    val bg by animateColorAsState(
        if (state.isSelf) { if (x.dark) x.accentFill else x.accentFill.copy(alpha = 0.55f) } else x.card,
        tween(250),
        label = "carLabBg",
    )
    val stroke by animateDpAsState(if (state.isSelf) 2.dp else 1.dp, tween(250), label = "carLabStroke")
    val statusText = when {
        state.loading -> "正在读取当前默认音乐应用…"
        state.currentLabel != null -> "当前默认音乐：${state.currentLabel}"
        else -> "未检测到小迪默认音乐设置"
    }
    val actionEnabled = !state.loading && !state.busy
    val actionLabel = when {
        state.busy && state.isSelf -> "正在恢复…"
        state.busy -> "正在设置…"
        state.isSelf -> "恢复原默认音乐"
        else -> "设为小迪默认音乐"
    }
    val btnBg = if (state.isSelf) x.fill else MaterialTheme.colorScheme.primary
    val btnFg = if (state.isSelf) x.text else MaterialTheme.colorScheme.onPrimary

    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .border(stroke, border, shape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(if (state.isSelf) x.accent else x.border),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "小迪默认音乐",
                        style = MaterialTheme.typography.titleMedium,
                        color = x.text,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.isSelf) x.accentText else x.sub,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Dims.touch)
                    .clip(RoundedCornerShape(16.dp))
                    .background(btnBg)
                    .pressable(enabled = actionEnabled, pressedScale = 0.985f) { onAction() }
                    .alpha(if (actionEnabled) 1f else 0.55f)
                    .padding(horizontal = 20.dp),
            ) {
                if (state.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                        color = btnFg,
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = btnFg,
                    maxLines = 1,
                )
            }
        }
        ResultBox(state.feedback, isError = state.isError)
    }
}

/** 扫码下载由车机临时开只读网页，不经第三方服务器；媒体中心安装包供离线分析音乐源名单 */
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
        runCatching { CarLab.report(ctx, BuildConfigInfo.VERSION) }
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
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val x = Xyz
        val matrix = remember(s) { qrMatrix(s.urls.first(), ErrorCorrectionLevel.M, margin = 2) }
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
                    Text("手机和车机需在同一局域网或热点下，用手机扫码打开即可保存诊断文件。", style = MaterialTheme.typography.bodyMedium, color = x.sub)
                    s.urls.forEach { Text(it, style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace), color = x.text) }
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
                    QrMatrixCanvas(matrix, Modifier.size(qrSize - 20.dp))
                }
            }
            if (sideBySide) {
                Row(
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp),
                    modifier = Modifier.clip(cardShape).background(x.card).border(1.dp, x.border, cardShape).padding(28.dp),
                ) {
                    infoCol(Modifier.widthIn(min = 260.dp, max = 380.dp))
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
}

