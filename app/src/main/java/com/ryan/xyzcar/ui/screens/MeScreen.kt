package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.LinearProgressIndicator
import com.ryan.xyzcar.ui.UpdateState
import com.ryan.xyzcar.ui.skippableRelease
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.animation.animateContentSize
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ryan.xyzcar.BuildConfigInfo
import com.ryan.xyzcar.data.SIZE_LABELS
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.findActivity
import com.ryan.xyzcar.ui.components.CarToggleCard
import com.ryan.xyzcar.ui.components.Hairline
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.card
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.DarkColors
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.data.DebugLog
import androidx.compose.material3.TextButton
import com.ryan.xyzcar.ui.theme.LightColors
import com.ryan.xyzcar.ui.theme.ThemeMode
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.XyzColors
import kotlinx.coroutines.delay

const val REPO_URL = "https://github.com/xiayu1996/xyzcar"
const val LICENSE_NAME = "PolyForm 非商用 1.0.0"
const val DISCLAIMER = "非官方第三方客户端，仅供个人学习交流，与小宇宙官方无关，禁止商业用途。节目内容版权归原作者及平台所有。"

@Composable
fun MeScreen(vm: AppViewModel) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (maxWidth >= Dims.wide) {
            val gap = if (maxWidth < 1120.dp) 28.dp else 48.dp
            Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.widthIn(max = 1520.dp).fillMaxSize()) {
                Column(Modifier.weight(0.42f).fillMaxHeight().verticalScroll(rememberScrollState())) { AccountColumn(vm) }
                Column(Modifier.weight(0.58f).fillMaxHeight().verticalScroll(rememberScrollState())) { SettingsColumn(vm) }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                AccountColumn(vm)
                Spacer(Modifier.height(24.dp))
                SettingsColumn(vm)
            }
        }
    }
}

@Composable
private fun AccountColumn(vm: AppViewModel) {
    val x = Xyz
    val profile = vm.loadHolder("tab:Me:profile") { _ -> vm.repo.profile() }
    LaunchedEffect(Unit) { profile.ensureLoaded() }
    val user = profile.data
    LaunchedEffect(user) { if (user != null) vm.refreshAccounts() }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 20.dp)) {
        Column(Modifier.weight(1f)) {
            AnimatedContent(user?.nickname, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(150)) }, label = "nick") { n ->
                Text(n?.ifEmpty { null } ?: "小宇宙账号", style = MaterialTheme.typography.headlineLarge, color = x.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(16.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(108.dp).card(CircleShape, x.fill, x.shadow, null, 10.dp),
        ) {
            if (user?.avatarUrl?.isNotEmpty() == true) {
                AsyncImage(user.avatarUrl, "头像", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Filled.Person, null, tint = x.sub, modifier = Modifier.size(56.dp))
            }
        }
    }
    val profileError = profile.uiError
    AnimatedVisibility(
        visible = profileError != null,
        enter = expandVertically(tween(240)) + fadeIn(tween(220)),
        exit = shrinkVertically(tween(200)) + fadeOut(tween(160)),
    ) {
        if (profileError != null) {
            val errColor = MaterialTheme.colorScheme.error
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(errColor.copy(alpha = if (x.dark) 0.16f else 0.08f))
                    .border(1.dp, errColor.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(profileError.title, style = MaterialTheme.typography.titleSmall, color = errColor, fontWeight = FontWeight.SemiBold)
                    if (profileError.hint.isNotBlank()) {
                        Text(profileError.hint, style = MaterialTheme.typography.bodySmall, color = x.sub)
                    }
                }
                com.ryan.xyzcar.ui.components.BigButton("重试", tinted = true) { profile.load(force = true) }
            }
        }
    }
    AccountSwitcher(vm)
    MeGroupTitle("我的收听")
    MenuRow(Icons.Filled.History, "收听历史") { vm.push(Route.History) }
    MenuRow(Icons.AutoMirrored.Filled.QueueMusic, "播放列表") { vm.push(Route.Queue) }
    MeGroupTitle("应用与设备")
    UpdateRow(vm)
    MenuRow(Icons.Filled.DirectionsCar, "车机信息") { vm.push(Route.Diagnostics) }
    // 退出登录要点两次，避免在车上误触
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3_000); armed = false } }
    val others = vm.accounts.any { it.id != vm.accountId && it.loggedIn }
    MenuRow(Icons.AutoMirrored.Filled.Logout, if (armed) "再点一次确认退出" else if (others) "退出当前账号" else "退出登录", danger = armed) {
        if (armed) vm.logout() else armed = true
    }
    Spacer(Modifier.height(16.dp))
    Hairline()
    Spacer(Modifier.height(8.dp))
    var qrLinkUrl by remember { mutableStateOf<String?>(null) }
    InfoRow("版本", BuildConfigInfo.VERSION)
    InfoRow("源码地址", REPO_URL.removePrefix("https://"), link = true) { qrLinkUrl = REPO_URL }
    InfoRow("许可协议", LICENSE_NAME)
    Text(DISCLAIMER, style = MaterialTheme.typography.bodySmall, color = x.sub, modifier = Modifier.padding(top = 12.dp, bottom = 24.dp))
    qrLinkUrl?.let { url ->
        PhoneQrLinkDialog(
            url = url,
            title = "手机扫码查看源码",
            subtitle = "车机端不直接打开外部网页，请使用手机扫描二维码访问项目仓库。",
            onClose = { qrLinkUrl = null },
        )
    }
}

@Composable
internal fun MeGroupTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = Xyz.sub,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp, start = 4.dp),
    )
}

@Composable
private fun AccountSwitcher(vm: AppViewModel) {
    val x = Xyz
    val others = vm.accounts.filter { it.id != vm.accountId }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        others.forEach { a ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).clip(RoundedCornerShape(Dims.radius))
                    .pressable(pressedScale = 0.98f) { vm.switchAccount(a.id) }.padding(horizontal = 4.dp),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(32.dp).clip(CircleShape).background(x.fill)) {
                    if (a.avatarUrl.isNotEmpty()) AsyncImage(a.avatarUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Icon(Icons.Filled.Person, null, tint = x.sub, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.nickname.ifEmpty { "小宇宙账号" }, style = MaterialTheme.typography.titleMedium, color = x.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (a.loggedIn) "切换到这个账号" else "登录已过期，重新扫码登录", style = MaterialTheme.typography.bodySmall, color = x.sub)
                }
                Icon(Icons.Filled.SwapHoriz, null, tint = x.sub, modifier = Modifier.size(30.dp))
            }
        }
    }
    MenuRow(Icons.Filled.PersonAdd, "添加账号") { vm.addAccount() }
}

internal fun formatDownloadProgress(progress: Float?, downloadedBytes: Long): String = when {
    progress != null -> "${(progress.coerceIn(0f, 1f) * 100).toInt()}%"
    downloadedBytes > 0L -> {
        val mb = (downloadedBytes / (1024.0 * 1024.0)).coerceAtLeast(0.1)
        "已下载 %.1f MB".format(java.util.Locale.US, mb)
    }
    else -> "正在连接…"
}

/** 优先直接调起系统更新弹窗（海豹 08 实测一步完成覆盖更新）；仅系统拒绝时才降级到文件管理 */
@Composable
private fun UpdateRow(vm: AppViewModel) {
    val x = Xyz
    val ctx = LocalContext.current
    val s = vm.update
    val title = when (s) {
        UpdateState.Idle -> "检查更新"
        UpdateState.Checking -> "正在检查更新…"
        UpdateState.Latest -> "已是最新版本"
        is UpdateState.Available -> "更新到 ${s.release.tag}"
        is UpdateState.Downloading -> "正在下载 ${s.release.tag}"
        is UpdateState.Ready -> if (s.directFailed) "用文件管理安装 ${s.release.tag}" else "立即更新 ${s.release.tag}"
        is UpdateState.Failed -> if (s.release != null) "下载失败，点击重试" else "检查失败，点击重试"
    }
    val hint = when (s) {
        is UpdateState.Available -> "点击下载并更新"
        is UpdateState.Downloading -> formatDownloadProgress(s.progress, s.downloadedBytes)
        is UpdateState.Ready -> when {
            !s.directFailed -> "已就绪，点击更新"
            s.copies.isEmpty() -> "请通过 U 盘安装"
            else -> "已存至 ${s.copies.first()}，点击打开文件管理"
        }
        is UpdateState.Failed -> s.message
        else -> BuildConfigInfo.VERSION
    }
    MenuRow(Icons.Filled.SystemUpdate, title, hint, danger = s is UpdateState.Failed) {
        when (s) {
            UpdateState.Idle, UpdateState.Latest -> vm.checkUpdate(silent = false)
            is UpdateState.Failed -> if (s.release != null) vm.downloadUpdate(autoLaunch = true) else vm.checkUpdate(silent = false)
            is UpdateState.Available -> vm.downloadUpdate(autoLaunch = true)
            is UpdateState.Ready -> {
                if (s.directFailed) vm.launchFileManagerInstall(ctx, s.file)
                else vm.launchDirectInstall(ctx, s.file)
            }
            else -> Unit
        }
    }
    val progress by animateFloatAsState((s as? UpdateState.Downloading)?.progress ?: 0f, tween(300), label = "updateProgress")
    val rel = when (s) {
        is UpdateState.Available -> s.release
        is UpdateState.Downloading -> s.release
        is UpdateState.Ready -> s.release
        is UpdateState.Failed -> s.release
        else -> null
    }
    var shownRelease by remember { mutableStateOf(rel) }
    var shownState by remember { mutableStateOf(s) }
    if (rel != null) {
        shownRelease = rel
        shownState = s
    }
    AnimatedVisibility(rel != null, enter = expandVertically(tween(300)) + fadeIn(tween(260)), exit = shrinkVertically(tween(240)) + fadeOut(tween(180))) {
        val cardRelease = shownRelease
        if (cardRelease != null) {
            val cardState = if (rel != null) s else shownState
            UpdateNotesCard(
                currentVersion = BuildConfigInfo.VERSION,
                release = cardRelease,
                state = cardState,
                progress = progress,
                onUpdate = {
                    when (s) {
                        is UpdateState.Available -> vm.downloadUpdate(autoLaunch = true)
                        is UpdateState.Failed -> if (s.release != null) vm.downloadUpdate(autoLaunch = true)
                        is UpdateState.Ready -> if (s.directFailed) vm.launchFileManagerInstall(ctx, s.file) else vm.launchDirectInstall(ctx, s.file)
                        else -> Unit
                    }
                },
                onSkip = if (cardState.skippableRelease() != null) vm::skipUpdate else null,
            )
        }
    }
}

/** 为可滚动容器绘制清晰可见的右侧圆角滚动条（内容超出视口时自动显示，方便车机用户一眼知道可滚动） */
private fun Modifier.verticalScrollbar(
    state: androidx.compose.foundation.ScrollState,
    trackColor: Color,
    thumbColor: Color,
    width: androidx.compose.ui.unit.Dp = 5.dp,
): Modifier = drawWithContent {
    drawContent()
    val max = state.maxValue
    if (max <= 0 || size.height <= 0f) return@drawWithContent
    val w = width.toPx()
    val padV = 4.dp.toPx()
    val trackH = (size.height - padV * 2).coerceAtLeast(1f)
    val totalContent = size.height + max
    val thumbH = ((size.height / totalContent) * trackH).coerceIn(28.dp.toPx().coerceAtMost(trackH), trackH)
    val thumbY = padV + (state.value.toFloat() / max) * (trackH - thumbH)
    val x = size.width - w
    val r = CornerRadius(w / 2f)
    drawRoundRect(trackColor, Offset(x, padV), Size(w, trackH), r)
    drawRoundRect(thumbColor, Offset(x, thumbY), Size(w, thumbH), r)
}

/** 参考 Magpie 更新卡片：展示「当前版本 → 最新版本」跨版本中文升级清单；内容较多时带可见滚动条并支持弹窗全览 */
@Composable
internal fun UpdateNotesCard(
    currentVersion: String,
    release: com.ryan.xyzcar.data.Updater.Release,
    state: UpdateState,
    progress: Float,
    onUpdate: () -> Unit,
    onSkip: (() -> Unit)?,
) {
    val x = Xyz
    val curTag = if (currentVersion.startsWith("v")) currentVersion else "v$currentVersion"
    val sections = release.changelog.ifEmpty {
        release.notes.takeIf { it.isNotBlank() }?.let { listOf(com.ryan.xyzcar.data.Updater.VersionNotes(release.tag, it)) }.orEmpty()
    }
    val totalLines = remember(sections) { sections.sumOf { it.notes.lines().count { l -> l.isNotBlank() } } }
    val scroll = rememberScrollState()
    var showFullDialog by remember { mutableStateOf(false) }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(x.card)
            .border(1.dp, x.border, RoundedCornerShape(20.dp))
            .padding(18.dp),
    ) {
        VersionHeaderRow(
            title = "发现新版本",
            curTag = curTag,
            newTag = release.tag,
            titleStyle = MaterialTheme.typography.titleMedium,
            tagStyle = MaterialTheme.typography.labelMedium,
            spacing = 8.dp,
            badgeHorizontalPadding = 10.dp,
        )
        if (sections.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScrollbar(scroll, x.fill, x.sub.copy(alpha = 0.45f))
                    .verticalScroll(scroll)
                    .padding(end = 12.dp),
            ) {
                ChangelogContent(sections)
            }
            if (sections.size > 1 || totalLines > 6) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .pressable(pressedScale = 0.96f) { showFullDialog = true }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                ) {
                    Text(
                        if (sections.size > 1) "展开全部 ${sections.size} 个版本的更新内容" else "查看完整更新内容",
                        style = MaterialTheme.typography.labelLarge,
                        color = x.accentText,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = x.accentText, modifier = Modifier.size(20.dp))
                }
            }
        }
        UpdateActionBar(state, progress, onUpdate, onSkip)
    }

    if (showFullDialog) {
        UpdateChangelogDialog(
            curTag = curTag,
            release = release,
            sections = sections,
            state = state,
            progress = progress,
            onUpdate = { showFullDialog = false; onUpdate() },
            onSkip = onSkip?.let { skip -> { showFullDialog = false; skip() } },
            onClose = { showFullDialog = false },
        )
    }
}

@Composable
private fun VersionHeaderRow(
    title: String,
    curTag: String,
    newTag: String,
    titleStyle: TextStyle,
    tagStyle: TextStyle,
    spacing: Dp,
    badgeHorizontalPadding: Dp,
) {
    val x = Xyz
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing)) {
        Text(title, style = titleStyle, color = x.text, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(curTag, style = tagStyle, color = x.sub)
        Text("→", style = tagStyle, color = x.sub)
        Text(
            newTag,
            style = tagStyle,
            color = x.accentText,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(x.accentFill).padding(horizontal = badgeHorizontalPadding, vertical = 4.dp),
        )
    }
}

@Composable
private fun ChangelogContent(sections: List<com.ryan.xyzcar.data.Updater.VersionNotes>) {
    val x = Xyz
    sections.forEachIndexed { idx, sec ->
        if (sections.size > 1) {
            if (idx > 0) Spacer(Modifier.height(6.dp))
            Text(
                sec.tag,
                style = MaterialTheme.typography.labelLarge,
                color = x.accentText,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(x.accentFill.copy(alpha = 0.7f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        sec.notes.lines().filter { it.isNotBlank() }.forEach { line ->
            val isHeading = line.startsWith("【") && line.endsWith("】")
            Text(
                line,
                style = if (isHeading) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium,
                color = if (isHeading) x.text else x.sub,
                fontWeight = if (isHeading) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

@Composable
private fun UpdateActionBar(
    state: UpdateState,
    progress: Float,
    onUpdate: () -> Unit,
    onSkip: (() -> Unit)?,
) {
    val x = Xyz
    if (state is UpdateState.Downloading) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    color = x.accent,
                    trackColor = x.accentFill,
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                )
            } else {
                LinearProgressIndicator(
                    color = x.accent,
                    trackColor = x.accentFill,
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                )
            }
            Text(
                if (state.progress != null) "正在下载 ${formatDownloadProgress(progress, state.downloadedBytes)}"
                else "正在下载 · ${formatDownloadProgress(null, state.downloadedBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = x.sub,
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state is UpdateState.Failed) {
                Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                com.ryan.xyzcar.ui.components.BigButton(
                    text = when {
                        state is UpdateState.Ready && state.directFailed -> "打开文件管理"
                        state is UpdateState.Failed -> "重试下载"
                        else -> "立即更新"
                    },
                    onClick = onUpdate,
                )
                if (onSkip != null) {
                    TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = Dims.touch)) {
                        Text("跳过此版本", style = MaterialTheme.typography.titleSmall, color = x.sub)
                    }
                }
            }
        }
    }
}

/** 独立可滚动更新说明弹窗：固定顶栏与底栏，中间带清晰滚动条，跨再多版本也不裁切 */
@Composable
private fun UpdateChangelogDialog(
    curTag: String,
    release: com.ryan.xyzcar.data.Updater.Release,
    sections: List<com.ryan.xyzcar.data.Updater.VersionNotes>,
    state: UpdateState,
    progress: Float,
    onUpdate: () -> Unit,
    onSkip: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val x = Xyz
    val scroll = rememberScrollState()
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .heightIn(max = (maxHeight * 0.86f).coerceAtLeast(320.dp))
                    .clip(RoundedCornerShape(24.dp))
                    .background(x.card)
                    .border(1.dp, x.border, RoundedCornerShape(24.dp))
                    .padding(24.dp),
            ) {
                VersionHeaderRow(
                    title = "更新内容",
                    curTag = curTag,
                    newTag = release.tag,
                    titleStyle = MaterialTheme.typography.headlineSmall,
                    tagStyle = MaterialTheme.typography.labelLarge,
                    spacing = 10.dp,
                    badgeHorizontalPadding = 12.dp,
                )
                Hairline()
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScrollbar(scroll, x.fill, x.sub.copy(alpha = 0.50f), width = 6.dp)
                        .verticalScroll(scroll)
                        .padding(end = 16.dp),
                ) {
                    ChangelogContent(sections)
                }
                Hairline()
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(1f)) { UpdateActionBar(state, progress, onUpdate, onSkip) }
                    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = Dims.touch)) {
                        Text("关闭", style = MaterialTheme.typography.titleSmall, color = x.sub)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MenuRow(icon: ImageVector, title: String, hint: String? = null, danger: Boolean = false, onClick: () -> Unit) {
    val x = Xyz
    val fg by animateColorAsState(if (danger) MaterialTheme.colorScheme.error else x.text, tween(200), label = "menuFg")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).clip(RoundedCornerShape(Dims.radius)).pressable(pressedScale = 0.98f) { onClick() }.padding(horizontal = 4.dp),
    ) {
        Icon(icon, null, tint = if (danger) fg else x.accent, modifier = Modifier.size(32.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            AnimatedContent(title, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "menuTitle") { t ->
                Text(t, style = MaterialTheme.typography.titleMedium, color = fg)
            }
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = x.sub)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = x.sub, modifier = Modifier.size(30.dp))
    }
}

@Composable
internal fun InfoRow(label: String, value: String, link: Boolean = false, onClick: (() -> Unit)? = null) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .then(if (onClick != null) Modifier.clip(RoundedCornerShape(12.dp)).pressable(pressedScale = 0.98f) { onClick() } else Modifier)
            .padding(horizontal = 4.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = x.sub, modifier = Modifier.width(120.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = if (link) x.accentText else x.text, fontWeight = if (link) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SettingsColumn(vm: AppViewModel) {
    val x = Xyz
    Text("外观", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 16.dp, bottom = 14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.fillMaxWidth()) {
        ThemeMode.entries.forEach { m ->
            ThemeCard(m, vm.themeMode == m, Modifier.weight(1f)) { vm.updateTheme(m) }
        }
    }
    Text("显示大小", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 36.dp, bottom = 6.dp))
    TickSlider(vm.sizeLevel, SIZE_LABELS, vm::updateSize)
    Text(
        "示例：vol.275 桃酥辣条干脆面",
        style = MaterialTheme.typography.titleMedium, color = x.text,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(x.fill).padding(20.dp),
    )
    PlaybackSettings(vm)
    AutoUpdateSettings(vm.autoUpdate, vm::updateAutoUpdate)
    AdvancedCarSection()
    Spacer(Modifier.height(24.dp))
}

@Composable
internal fun AutoUpdateSettings(autoUpdate: Boolean, onChange: (Boolean) -> Unit) {
    val x = Xyz
    Text("应用更新", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 36.dp, bottom = 12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        RadioOptionCard(
            title = "自动升级",
            hint = "后台自动下载新版本，就绪后提醒更新",
            selected = autoUpdate,
            onClick = { onChange(true) },
        )
        RadioOptionCard(
            title = "手动检查",
            hint = "仅在点击检查更新时获取新版本",
            selected = !autoUpdate,
            onClick = { onChange(false) },
        )
    }
}

@Composable
private fun RadioOptionCard(title: String, hint: String, selected: Boolean, onClick: () -> Unit) {
    val x = Xyz
    val border by animateColorAsState(if (selected) x.accent else x.border, tween(250), label = "radioBorder")
    val bg by animateColorAsState(if (selected) x.accentFill.copy(alpha = 0.55f) else x.card, tween(250), label = "radioBg")
    val stroke by animateDpAsState(if (selected) 2.5.dp else 1.dp, tween(250), label = "radioStroke")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 80.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .border(stroke, border, RoundedCornerShape(18.dp))
            .semantics { contentDescription = "$title${if (selected) "，已选中" else ""}" }
            .pressable(pressedScale = 0.985f) { onClick() }
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        RadioDot(selected, 28.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = x.text, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = x.sub)
        }
    }
}

@Composable
private fun RadioDot(selected: Boolean, size: Dp = 28.dp) {
    val x = Xyz
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size).clip(CircleShape).border(2.dp, if (selected) x.accent else x.border, CircleShape),
    ) {
        val dot by animateDpAsState(if (selected) 14.dp else 0.dp, spring(Spring.DampingRatioMediumBouncy), label = "radioDot")
        Box(Modifier.size(dot).clip(CircleShape).background(x.accent))
    }
}

@Composable
private fun CollapsibleSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    contentTopPadding: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dims.touch)
            .clip(RoundedCornerShape(16.dp))
            .pressable(pressedScale = 0.985f) { onToggle() }
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = x.sub, modifier = Modifier.weight(1f))
        Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (expanded) "收起" else "展开", tint = x.sub, modifier = Modifier.size(30.dp))
    }
    AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(if (contentTopPadding > 0.dp) Modifier.padding(top = contentTopPadding) else Modifier) { content() }
    }
}

@Composable
private fun AdvancedCarSection() {
    var expanded by remember { mutableStateOf(false) }
    Spacer(Modifier.height(28.dp))
    CollapsibleSection("实验功能", expanded, { expanded = !expanded }, contentTopPadding = 4.dp) {
        CarLabSection()
    }
}

@Composable
private fun PlaybackSettings(vm: AppViewModel) {
    val x = Xyz
    val local = vm.app.local
    var auto by remember { mutableStateOf(local.autoContinue) }
    var fresh by remember { mutableStateOf(local.autoFresh) }
    var voiceBoost by remember { mutableStateOf(local.voiceBoost) }
    var skipSilence by remember { mutableStateOf(local.skipSilence) }
    Text("播放", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 36.dp, bottom = 12.dp))
    CarToggleCard(
        title = "播完自动连播",
        hint = "听完后自动接着播下一集或未听完的单集",
        checked = auto,
        onCheckedChange = {
            auto = it; local.autoContinue = it
            if (!it) com.ryan.xyzcar.player.AutoNext.plan.value = null
        },
    )
    AnimatedVisibility(auto, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(Modifier.padding(top = 12.dp)) {
            CarToggleCard(
                title = "连播近期新更新",
                hint = "没有未听完单集时，自动播最近 3 天订阅的新单集",
                checked = fresh,
                onCheckedChange = { fresh = it; local.autoFresh = it },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    CarToggleCard(
        title = "人声增强",
        hint = "提升人声响度，行车嘈杂环境下更清晰",
        checked = voiceBoost,
        onCheckedChange = {
            voiceBoost = it
            local.voiceBoost = it
            com.ryan.xyzcar.player.PlaybackService.current?.setVoiceBoost(it)
        },
    )
    Spacer(Modifier.height(12.dp))
    CarToggleCard(
        title = "跳过静音",
        hint = "自动缩短停顿与空白片段，收听更紧凑",
        checked = skipSilence,
        onCheckedChange = {
            skipSilence = it
            local.skipSilence = it
            com.ryan.xyzcar.player.PlaybackService.current?.setSkipSilence(it)
        },
    )
}

@Composable
internal fun ThemeCard(mode: ThemeMode, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val x = Xyz
    val border by animateColorAsState(if (selected) x.accent else x.border, tween(250), label = "themeBorder")
    val w by animateDpAsState(if (selected) 3.dp else 1.dp, tween(250), label = "themeW")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .border(w, border, RoundedCornerShape(20.dp))
            .semantics { contentDescription = mode.label + if (selected) "，已选中" else "" }
            .pressable(pressedScale = 0.96f) { onClick() }
            .padding(14.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(12.dp))) {
            when (mode) {
                ThemeMode.Light -> Preview(LightColors, Modifier.weight(1f))
                ThemeMode.Dark -> Preview(DarkColors, Modifier.weight(1f))
                ThemeMode.System -> { Preview(LightColors, Modifier.weight(1f)); Preview(DarkColors, Modifier.weight(1f)) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioDot(selected, 26.dp)
            Spacer(Modifier.width(10.dp))
            Text(mode.label, style = MaterialTheme.typography.labelLarge, color = x.text)
        }
    }
}

@Composable
private fun Preview(c: XyzColors, modifier: Modifier) {
    Column(modifier.fillMaxHeight().background(c.bg).border(1.dp, c.line).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth(0.5f).height(12.dp).clip(RoundedCornerShape(4.dp)).background(c.text))
        repeat(2) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp).clip(RoundedCornerShape(5.dp)).background(c.accent.copy(alpha = 0.7f)))
                Spacer(Modifier.width(6.dp))
                Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(3.dp)).background(c.sub.copy(alpha = 0.5f)))
                Spacer(Modifier.width(6.dp))
                Box(Modifier.size(16.dp).clip(CircleShape).background(c.accentFill))
            }
        }
    }
}

@Composable
internal fun TickSlider(value: Int, labels: List<String>, onChange: (Int) -> Unit) {
    val x = Xyz
    val n = labels.size
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val totalW = maxWidth
        val pad = 28.dp
        val track = totalW - pad * 2
        val labelW = (totalW / n).coerceIn(36.dp, 64.dp)
        fun indexAt(px: Float, widthPx: Float, padPx: Float) = (((px - padPx) / (widthPx - padPx * 2)) * (n - 1)).let { Math.round(it) }.coerceIn(0, n - 1)
        val thumbX by animateDpAsState(pad + track * (value.toFloat() / (n - 1)), spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow), label = "thumb")
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(Dims.touch)
                    .semantics { contentDescription = "显示大小：${labels[value]}" }
                    .pointerInput(n) {
                        val padPx = pad.toPx()
                        detectTapGestures { o -> onChange(indexAt(o.x, size.width.toFloat(), padPx)) }
                    }
                    .pointerInput(n) {
                        val padPx = pad.toPx()
                        detectHorizontalDragGestures { change, _ -> onChange(indexAt(change.position.x, size.width.toFloat(), padPx)) }
                    },
            ) {
                Box(Modifier.align(Alignment.CenterStart).padding(start = pad).width(track).height(6.dp).clip(RoundedCornerShape(3.dp)).background(x.fill))
                Box(Modifier.align(Alignment.CenterStart).padding(start = pad).width((thumbX - pad).coerceAtLeast(0.dp)).height(6.dp).clip(RoundedCornerShape(3.dp)).background(x.accent))
                repeat(n) { i ->
                    Box(
                        Modifier.align(Alignment.CenterStart).offset(x = pad + track * (i.toFloat() / (n - 1)) - 2.dp)
                            .size(4.dp, 18.dp).clip(RoundedCornerShape(2.dp)).background(if (i <= value) x.accent else x.border),
                    )
                }
                Box(
                    Modifier.align(Alignment.CenterStart).offset(x = thumbX - 18.dp).size(36.dp)
                        .card(CircleShape, Color.White, Color(0x33000000), x.border, 6.dp),
                )
            }
            Box(Modifier.fillMaxWidth().height(32.dp)) {
                labels.forEachIndexed { i, l ->
                    Text(
                        l, fontSize = (15 + i * 2).sp,
                        color = if (i == value) x.accentText else x.sub, fontWeight = if (i == value) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.align(Alignment.CenterStart).offset(x = pad + track * (i.toFloat() / (n - 1)) - labelW / 2).width(labelW),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1,
                    )
                }
            }
        }
    }
}

private data class DiagItem(val label: String, val value: String, val blurDefault: Boolean = false)

/**
 * 车机信息页：只展示对排查播客 App 有意义的信息；
 * 涉及设备与固件标识的行默认柔和模糊，提供顶部一键显示/隐藏全部敏感信息按钮，单行 72dp 全行点击也可单独切换。
 */
@Composable
fun DiagnosticsScreen(onBack: (() -> Unit)?, sizeLevel: Int = com.ryan.xyzcar.data.SIZE_DEFAULT) {
    val x = Xyz
    val ctx = LocalContext.current
    val conf = LocalConfiguration.current
    val disp = remember(conf) { com.ryan.xyzcar.ui.readDisplayInfo(ctx) }
    val music by androidx.compose.runtime.produceState<String?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.ryan.xyzcar.data.BydBridge.readSwitch(ctx, com.ryan.xyzcar.data.BydBridge.MUSIC_SWITCH)?.let { pkg ->
                com.ryan.xyzcar.data.BydBridge.resolveAppLabel(ctx, pkg)
            }
        }
    }
    val idx = sizeLevel.coerceIn(0, SIZE_LABELS.lastIndex)
    val rows = buildList {
        add(DiagItem("应用版本", BuildConfigInfo.VERSION))
        add(DiagItem("Android 版本", "Android ${android.os.Build.VERSION.RELEASE}（API ${android.os.Build.VERSION.SDK_INT}）"))
        add(DiagItem("屏幕分辨率", "${disp.displayWidthPx} × ${disp.displayHeightPx} px"))
        add(DiagItem("界面缩放", "系统 ${"%.2f".format(disp.systemDensity)}× → 适配 ${"%.2f".format(disp.autoDensity)}× · ${SIZE_LABELS[idx]}"))
        add(DiagItem("当前窗口", "${conf.screenWidthDp} × ${conf.screenHeightDp} dp" + if (ctx.findActivity()?.isInMultiWindowMode == true) " · 分屏" else ""))
        add(DiagItem("设备型号", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim().ifEmpty { "未知" }, blurDefault = true))
        add(DiagItem("系统版本", android.os.Build.DISPLAY.ifEmpty { "未知" }, blurDefault = true))
        music?.let { add(DiagItem("小迪默认音乐", it, blurDefault = true)) }
    }
    val sensitiveLabels = rows.filter { it.blurDefault }.map { it.label }.toSet()
    var revealed by remember { mutableStateOf(emptySet<String>()) }
    val allRevealed = sensitiveLabels.isNotEmpty() && sensitiveLabels.all { it in revealed }
    var toolsExpanded by remember { mutableStateOf(false) }

    ScreenHeader("车机信息", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (sensitiveLabels.isNotEmpty()) {
            DiagnosticsPrivacyToggle(
                allRevealed = allRevealed,
                onToggleAll = { revealed = if (allRevealed) emptySet() else sensitiveLabels },
            )
            Spacer(Modifier.height(12.dp))
        }
        rows.forEach { item ->
            val shown = !item.blurDefault || item.label in revealed
            if (item.blurDefault) {
                SensitiveDiagRow(
                    label = item.label,
                    value = item.value,
                    revealed = shown,
                    onToggle = {
                        revealed = if (item.label in revealed) revealed - item.label else revealed + item.label
                    },
                )
            } else {
                DiagRow(item.label) {
                    Text(item.value, style = MaterialTheme.typography.bodyLarge, color = x.text)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        CollapsibleSection("诊断报告", toolsExpanded, { toolsExpanded = !toolsExpanded }) {
            ExportBar()
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DiagnosticsPrivacyToggle(allRevealed: Boolean, onToggleAll: () -> Unit) {
    val x = Xyz
    val shape = RoundedCornerShape(18.dp)
    val bg by animateColorAsState(if (allRevealed) x.accentFill.copy(alpha = 0.65f) else x.fill, tween(220), label = "privacyBg")
    val border by animateColorAsState(if (allRevealed) x.accent else x.border, tween(220), label = "privacyBorder")
    val fg by animateColorAsState(if (allRevealed) x.accentText else x.text, tween(220), label = "privacyFg")
    val label = if (allRevealed) "隐藏全部敏感信息" else "显示全部敏感信息"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dims.touch)
            .clip(shape)
            .background(bg)
            .border(if (allRevealed) 2.dp else 1.dp, border, shape)
            .semantics { contentDescription = label }
            .pressable(pressedScale = 0.985f) { onToggleAll() }
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Icon(
            imageVector = if (allRevealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
            contentDescription = null,
            tint = x.accentText,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = fg,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DiagRow(label: String, valueContent: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Xyz.sub, modifier = Modifier.weight(0.32f))
        Box(Modifier.weight(0.68f)) { valueContent() }
    }
    Hairline()
}

private const val MASKED_DIAG_VALUE = "••••••••"

@Composable
private fun SensitiveDiagRow(label: String, value: String, revealed: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dims.touch)
            .clip(shape)
            .pressable(pressedScale = 0.99f) { onToggle() }
            .clearAndSetSemantics {
                contentDescription = if (revealed) "$label：$value，点击隐藏" else "$label：已隐藏，点击显示"
            }
            .padding(vertical = 10.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Xyz.sub, modifier = Modifier.weight(0.32f))
        Box(Modifier.weight(0.68f)) {
            MaskedTextValue(value = value, revealed = revealed)
        }
    }
    Hairline()
}

/**
 * 敏感诊断值遮盖：未展开时仅渲染固定占位符（••••••••）并附带锁图标提示，绝不将真实敏感字符串传入 Text/Canvas 或无障碍语义树；
 * 整行 72dp 点击平滑切换明文，再点恢复遮盖。
 */
@Composable
private fun MaskedTextValue(value: String, revealed: Boolean) {
    val x = Xyz
    val style = MaterialTheme.typography.bodyLarge
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier.weight(1f),
        ) {
            AnimatedContent(
                targetState = revealed,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                label = "sensitiveValue",
            ) { isRevealed ->
                Text(
                    text = if (isRevealed) value else MASKED_DIAG_VALUE,
                    style = style,
                    color = if (isRevealed) x.text else x.sub,
                    maxLines = if (isRevealed) Int.MAX_VALUE else 1,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (revealed) x.accentFill else x.fill)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = if (revealed) Icons.Filled.Visibility else Icons.Filled.Lock,
                contentDescription = null,
                tint = if (revealed) x.accentText else x.sub,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (revealed) "已显示" else "点按查看",
                style = MaterialTheme.typography.bodySmall,
                color = if (revealed) x.accentText else x.sub,
                maxLines = 1,
            )
        }
    }
}
