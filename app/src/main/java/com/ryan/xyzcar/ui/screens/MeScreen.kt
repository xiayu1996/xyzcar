package com.ryan.xyzcar.ui.screens

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.LinearProgressIndicator
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ryan.xyzcar.data.Updater
import com.ryan.xyzcar.ui.UpdateState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.SwapHoriz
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ryan.xyzcar.BuildConfigInfo
import com.ryan.xyzcar.data.SIZE_LABELS
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.components.Hairline
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.card
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.data.DebugLog
import androidx.compose.material3.TextButton
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.collectAsState
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.McIcons

const val REPO_URL = "https://github.com/xiayu1996/xyzcar"
const val LICENSE_NAME = "PolyForm 非商用 1.0.0"
const val DISCLAIMER = "非官方第三方客户端，仅供个人学习交流，与小宇宙官方无关，禁止商业用途。节目内容版权归原作者及平台所有。"

@Composable
fun MeScreen(vm: AppViewModel) {
    val x = Xyz
    // 播放历史：和「收听历史」页共用同一个分页 holder，避免重复请求；这里只取最近 3 集
    val h = vm.pagedHolder<Episode>("history:list", { it.eid }) { key -> vm.repo.history(key) }
    LaunchedEffect(Unit) { h.ensureLoaded() }
    val subs = vm.loadHolder("tab:Me:subs") { force -> vm.repo.subscriptionsFirstPage(force).items }
    LaunchedEffect(Unit) { subs.ensureLoaded() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        AccountHeader(vm)
        Spacer(Modifier.height(Dims.gapLarge))

        // 播放历史：点封面 = 播这一集；点卡片空白处 = 进「收听历史」页
        // 用户要求「我的 tab 里的卡片要能显示 4 张」→ 取 4 张，封面同步收到 176dp 才排得下
        SectionBox(title = "播放历史", onBlank = { vm.push(Route.History) }) {
            val list = h.items.take(4)
            if (list.isEmpty()) {
                Text(
                    if (h.loadedOnce) "还没有收听记录" else "正在读取…",
                    style = MaterialTheme.typography.bodyMedium, color = x.sub,
                    modifier = Modifier.padding(vertical = 40.dp),
                )
            } else {
                list.forEach { ep -> EpisodeTile(vm, ep) }
            }
        }

        Spacer(Modifier.height(Dims.gapLarge))

        // 我的订阅：点封面进节目页；点空白进「我的订阅」列表页
        SectionBox(title = "我的订阅", onBlank = { vm.push(Route.SubsShows) }) {
            val list = subs.data.orEmpty().take(4)
            if (list.isEmpty()) {
                Text(
                    if (subs.data != null) "还没有订阅节目" else "正在读取…",
                    style = MaterialTheme.typography.bodyMedium, color = x.sub,
                    modifier = Modifier.padding(vertical = 40.dp),
                )
            } else {
                list.forEach { p -> PodcastTile(p) { vm.push(Route.PodcastDetail(p.pid)) } }
            }
        }

        Spacer(Modifier.height(Dims.gapLarge))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dims.gapLarge)) {
            UpdateTile(vm, Modifier.weight(1f))
            SquareTile(
                icon = rememberVectorPainter(Icons.Filled.Settings),
                title = "设置",
                hint = "显示大小、播放、账号与关于",
                modifier = Modifier.weight(1f),
            ) { vm.push(Route.Settings) }
        }
        Spacer(Modifier.height(Dims.gapLarge))
    }
}

/** 账号抬头：头像 + 昵称，右侧「添加账号 / 退出登录」，与车机版喜马拉雅「我的」页同一骨架 */
@Composable
private fun AccountHeader(vm: AppViewModel) {
    val x = Xyz
    val profile = vm.loadHolder("tab:Me:profile") { _ -> vm.repo.profile() }
    LaunchedEffect(Unit) { profile.ensureLoaded() }
    val user = profile.data
    LaunchedEffect(user) { if (user != null) vm.refreshAccounts() }
    // 退出登录要点两次，避免在车上误触
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3_000); armed = false } }

    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(96.dp).card(CircleShape, x.fill, x.shadow, null, 10.dp),
        ) {
            if (user?.avatarUrl?.isNotEmpty() == true) {
                AsyncImage(user.avatarUrl, "头像", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(McIcons.user, null, tint = x.sub, modifier = Modifier.size(48.dp))
            }
        }
        Spacer(Modifier.width(Dims.gapLarge))
        Column(Modifier.weight(1f)) {
            Text(
                user?.nickname?.ifEmpty { null } ?: "小宇宙账号",
                style = MaterialTheme.typography.headlineMedium, color = x.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text("小宇宙账号 · 已登录", style = MaterialTheme.typography.bodyMedium, color = x.sub)
        }
        BigButton("添加账号", secondary = true) { vm.addAccount() }
        Spacer(Modifier.width(Dims.gapSmall))
        BigButton(
            if (armed) "再点一次确认退出" else "退出登录",
            secondary = true,
            tinted = armed,
        ) { if (armed) vm.logout() else armed = true }
    }
}

/** 区块卡片：标题 + 右侧「查看全部」，整卡可点（点空白处进对应页面），内部条目的点击自己吃掉事件 */
@Composable
private fun SectionBox(
    title: String,
    onBlank: () -> Unit,
    content: @Composable () -> Unit,
) {
    val x = Xyz
    val shape = RoundedCornerShape(Dims.radius)
    Column(
        Modifier.fillMaxWidth()
            .card(shape, x.card, x.shadow, x.border, 2.dp)
            .clip(shape)
            .pressable(pressedScale = 0.997f) { onBlank() }
            .padding(horizontal = Dims.gapLarge, vertical = Dims.gap),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = x.text, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            // 车机版喜马拉雅只在右侧放一个「>」，不写「查看全部」四个字
            Icon(McIcons.forward, "进入", tint = x.sub, modifier = Modifier.size(26.dp))
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = Dims.gap),
            horizontalArrangement = Arrangement.spacedBy(Dims.gapLarge),
            verticalAlignment = Alignment.Top,
        ) { content() }
    }
}

@Composable
private fun EpisodeTile(vm: AppViewModel, ep: Episode) {
    val playingEid by vm.player.playingEid.collectAsState()
    val playing = playingEid == ep.eid
    MediaTile(
        coverUrl = ep.coverUrl,
        title = ep.title,
        subtitle = ep.podcastTitle,
        color = ep.color,
        playing = playing,
    ) {
        if (playing) vm.player.togglePlay() else vm.player.play(ep)
    }
}

@Composable
private fun PodcastTile(p: com.ryan.xyzcar.data.Podcast, onClick: () -> Unit) {
    MediaTile(
        coverUrl = p.coverUrl,
        title = p.title,
        subtitle = p.author,
        color = p.color,
    ) { onClick() }
}

/** 封面 + 两行标题；封面尺寸 220dp（440px），和车机版喜马拉雅「播放历史」格同档 */
@Composable
private fun MediaTile(
    coverUrl: String,
    title: String,
    subtitle: String,
    color: com.ryan.xyzcar.data.ThemeColor?,
    playing: Boolean = false,
    // 4 张一排：内容区可用宽 ≈ 810dp，4×176 + 3×24 = 776dp 正好放下
    size: androidx.compose.ui.unit.Dp = 176.dp,
    onClick: () -> Unit,
) {
    val x = Xyz
    Column(Modifier.width(size).pressable(pressedScale = 0.97f) { onClick() }) {
        Box(Modifier.size(size)) {
            Cover(coverUrl, size, title = title, color = color, radius = Dims.radiusSmall)
            if (playing) {
                Box(
                    Modifier.align(Alignment.BottomStart).padding(10.dp)
                        .size(44.dp).clip(CircleShape).background(Color(0x99000000)),
                    contentAlignment = Alignment.Center,
                ) { Icon(McIcons.wave, "正在播放", tint = Color.White, modifier = Modifier.size(24.dp)) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = x.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 方形入口（「已购」原位置改成检查更新，另一个是设置） */
@Composable
private fun SquareTile(icon: Painter, title: String, hint: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val x = Xyz
    val shape = RoundedCornerShape(Dims.radius)
    Row(
        modifier.fillMaxWidth().height(148.dp)
            .card(shape, x.card, x.shadow, x.border, 2.dp)
            .clip(shape)
            .pressable(pressedScale = 0.98f) { onClick() }
            .padding(horizontal = Dims.gapLarge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(x.fill), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = x.accentText, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.width(Dims.gapSmall))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = x.text, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = x.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(McIcons.forward, null, tint = x.sub, modifier = Modifier.size(26.dp))
    }
}

/** 检查更新（原「已购」位置）：文案跟着 UpdateState 走，点击行为沿用原来的状态机 */
@Composable
private fun UpdateTile(vm: AppViewModel, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var canInstall by remember { mutableStateOf(Updater.canInstall(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = Updater.canInstall(ctx) }
    val s = vm.update
    val title = when (s) {
        UpdateState.Idle, UpdateState.Latest -> "检查更新"
        UpdateState.Checking -> "正在检查…"
        is UpdateState.Available -> "发现新版本 ${s.release.tag}"
        is UpdateState.Downloading -> "正在下载 ${(s.progress * 100).toInt()}%"
        is UpdateState.Ready -> if (canInstall) "安装 ${s.release.tag}" else "用文件管理安装"
        is UpdateState.Failed -> "检查失败，点击重试"
    }
    val hint = when (s) {
        UpdateState.Latest -> "已是最新版本 ${BuildConfigInfo.VERSION}"
        is UpdateState.Available -> "点击下载"
        is UpdateState.Ready -> "已下载完成，点这里安装"
        is UpdateState.Failed -> s.message
        else -> "当前版本 ${BuildConfigInfo.VERSION}"
    }
    SquareTile(icon = rememberVectorPainter(Icons.Filled.SystemUpdate), title = title, hint = hint, modifier = modifier) {
        when (s) {
            UpdateState.Idle, UpdateState.Latest -> vm.checkUpdate(silent = false)
            is UpdateState.Failed -> if (s.release != null) vm.downloadUpdate() else vm.checkUpdate(silent = false)
            is UpdateState.Available -> vm.downloadUpdate()
            is UpdateState.Ready -> {
                val fm = if (canInstall) null else Updater.fileManagerIntent(ctx)
                val r = runCatching { ctx.startActivity(fm ?: Updater.installIntent(ctx, s.file)) }
                DebugLog.kv("update", "install_click", "via" to (fm?.component?.packageName ?: fm?.`package` ?: "installer"), "ok" to r.isSuccess, "error" to r.exceptionOrNull()?.javaClass?.simpleName)
            }
            else -> Unit
        }
    }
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
                    else Icon(McIcons.user, null, tint = x.sub, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.nickname.ifEmpty { "小宇宙账号" }, style = MaterialTheme.typography.titleMedium, color = x.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (a.loggedIn) "切换到这个账号" else "登录已过期，重新扫码登录", style = MaterialTheme.typography.bodySmall, color = x.sub)
                }
                Icon(rememberVectorPainter(Icons.Filled.SwapHoriz), null, tint = x.sub, modifier = Modifier.size(30.dp))
            }
        }
    }
    MenuRow(rememberVectorPainter(Icons.Filled.PersonAdd), "添加账号", "扫码登录另一个小宇宙账号") { vm.addAccount() }
}

/** 比亚迪车机不给第三方应用安装权限：安装包另存到「下载/xyzcar/」和 U 盘，用文件管理安装 */
@Composable
private fun UpdateRow(vm: AppViewModel) {
    val x = Xyz
    val ctx = LocalContext.current
    var canInstall by remember { mutableStateOf(Updater.canInstall(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = Updater.canInstall(ctx) }
    val s = vm.update
    val title = when (s) {
        UpdateState.Idle -> "检查更新"
        UpdateState.Checking -> "正在检查更新…"
        UpdateState.Latest -> "已是最新版本"
        is UpdateState.Available -> "发现新版本 ${s.release.tag}，点击下载"
        is UpdateState.Downloading -> "正在下载 ${s.release.tag}"
        is UpdateState.Ready -> if (canInstall) "安装 ${s.release.tag}" else "用文件管理安装 ${s.release.tag}"
        is UpdateState.Failed -> if (s.release != null) "下载失败，点击重试" else "检查失败，点击重试"
    }
    val hint = when (s) {
        is UpdateState.Downloading -> "${(s.progress * 100).toInt()}%"
        is UpdateState.Ready -> when {
            canInstall -> "下载完成，已校验"
            s.copies.isEmpty() -> "车机不允许本应用直接安装，安装包也没能另存，请用 U 盘安装"
            else -> "车机不允许本应用直接安装。安装包已存到 ${s.copies.first()}，点这里打开文件管理，找到它点击安装"
        }
        is UpdateState.Failed -> s.message
        else -> "当前 ${BuildConfigInfo.VERSION}"
    }
    MenuRow(rememberVectorPainter(Icons.Filled.SystemUpdate), title, hint, danger = s is UpdateState.Failed) {
        when (s) {
            UpdateState.Idle, UpdateState.Latest -> vm.checkUpdate(silent = false)
            is UpdateState.Failed -> if (s.release != null) vm.downloadUpdate() else vm.checkUpdate(silent = false)
            is UpdateState.Available -> vm.downloadUpdate()
            is UpdateState.Ready -> {
                val fm = if (canInstall) null else Updater.fileManagerIntent(ctx)
                val r = runCatching { ctx.startActivity(fm ?: Updater.installIntent(ctx, s.file)) }
                DebugLog.kv("update", "install_click", "via" to (fm?.component?.packageName ?: fm?.`package` ?: "installer"), "ok" to r.isSuccess, "error" to r.exceptionOrNull()?.javaClass?.simpleName)
            }
            else -> Unit
        }
    }
    val progress by animateFloatAsState((s as? UpdateState.Downloading)?.progress ?: 1f, tween(300), label = "updateProgress")
    AnimatedVisibility(s is UpdateState.Downloading, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        LinearProgressIndicator(
            progress = { progress },
            color = x.accent,
            trackColor = x.accentFill,
            modifier = Modifier.fillMaxWidth().padding(start = 54.dp, end = 8.dp, bottom = 8.dp).height(6.dp).clip(RoundedCornerShape(3.dp)),
        )
    }
    AnimatedVisibility(s is UpdateState.Ready && !canInstall, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        if (s is UpdateState.Ready) TextButton(
            onClick = {
                val r = runCatching { ctx.startActivity(Updater.installIntent(ctx, s.file)) }
                DebugLog.kv("update", "install_click", "via" to "installer_direct", "ok" to r.isSuccess, "error" to r.exceptionOrNull()?.javaClass?.simpleName)
            },
            modifier = Modifier.padding(start = 46.dp).heightIn(min = Dims.touch),
        ) { Text("也可以试试直接安装", style = MaterialTheme.typography.titleSmall, color = x.accent) }
    }
    AnimatedVisibility(s is UpdateState.Available, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        TextButton(onClick = vm::skipUpdate, modifier = Modifier.padding(start = 46.dp).heightIn(min = Dims.touch)) {
            Text("跳过这个版本", style = MaterialTheme.typography.titleSmall, color = x.sub)
        }
    }
    val notes = when (s) {
        is UpdateState.Available -> s.release.notes
        is UpdateState.Ready -> s.release.notes
        else -> ""
    }
    AnimatedVisibility(notes.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Text(notes, style = MaterialTheme.typography.bodySmall, color = x.sub, maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 54.dp, end = 8.dp, bottom = 12.dp))
    }
}

@Composable
internal fun MenuRow(icon: Painter, title: String, hint: String? = null, danger: Boolean = false, onClick: () -> Unit) {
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
        Icon(McIcons.forward, null, tint = x.sub, modifier = Modifier.size(30.dp))
    }
}

@Composable
internal fun InfoRow(label: String, value: String, link: Boolean = false, onClick: (() -> Unit)? = null) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .then(if (onClick != null) Modifier.clip(RoundedCornerShape(Dims.radiusTiny)).pressable(pressedScale = 0.98f) { onClick() } else Modifier)
            .padding(horizontal = 4.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = x.sub, modifier = Modifier.width(120.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = if (link) x.accentText else x.text, fontWeight = if (link) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 设置页（从「我的」右下角那块方形入口进来）：只放功能性设置，不再有车机信息/车机测试这类调试入口。
 * 顺序：显示大小 → 播放 → 账号 → 关于。
 */
@Composable
fun SettingsScreen(vm: AppViewModel, onBack: (() -> Unit)?) {
    val x = Xyz
    ScreenHeader("设置", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("显示大小", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 8.dp, bottom = 14.dp))
        Text("调整内容区的文字和封面大小，左侧导航和播放条保持不变", style = MaterialTheme.typography.bodyMedium, color = x.sub)
        TickSlider(vm.sizeLevel, SIZE_LABELS, vm::updateSize)
        Text(
            "示例：vol.275 桃酥辣条干脆面",
            style = MaterialTheme.typography.titleMedium, color = x.text,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(Dims.radiusSmall)).background(x.fill).padding(20.dp),
        )

        PlaybackSettings(vm)

        Text("账号", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 36.dp, bottom = 8.dp))
        AccountSwitcher(vm)
        MenuRow(McIcons.queue, "播放列表", "查看当前队列、清空") { vm.push(Route.Queue) }

        Text("关于", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 36.dp, bottom = 8.dp))
        val uri = LocalUriHandler.current
        InfoRow("版本", BuildConfigInfo.VERSION)
        InfoRow("源码地址", REPO_URL.removePrefix("https://"), link = true) { runCatching { uri.openUri(REPO_URL) } }
        InfoRow("许可协议", LICENSE_NAME)
        Text(DISCLAIMER, style = MaterialTheme.typography.bodySmall, color = x.sub, modifier = Modifier.padding(top = 12.dp, bottom = 40.dp))
    }
}

/** 设置页的开关行：左标题+说明，右开关（整行可点） */
@Composable
private fun LabSwitch(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val x = Xyz
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dims.radiusSmall))
            .clickable { onChange(!checked) }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = x.text)
            Text(
                desc,
                style = MaterialTheme.typography.bodySmall,
                color = x.sub,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.width(Dims.gap))
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = x.accent,
                checkedBorderColor = x.accent,
                uncheckedThumbColor = x.sub,
                uncheckedTrackColor = x.fill,
                uncheckedBorderColor = x.border,
            ),
        )
    }
}

@Composable
private fun PlaybackSettings(vm: AppViewModel) {
    val x = Xyz
    val local = vm.app.local
    var auto by remember { mutableStateOf(local.autoContinue) }
    var fresh by remember { mutableStateOf(local.autoFresh) }
    Text("播放", style = MaterialTheme.typography.titleLarge, color = x.text, modifier = Modifier.padding(top = 36.dp))
    LabSwitch("播完自动续播", "播放列表为空时，接着播补旧集的下一集或没听完的单集", auto) {
        auto = it; local.autoContinue = it
        if (!it) com.ryan.xyzcar.player.AutoNext.plan.value = null
    }
    AnimatedVisibility(auto, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column { LabSwitch("也播订阅新更新", "都没有时，播 3 天内更新、还没听过的单集", fresh) { fresh = it; local.autoFresh = it } }
    }
}


@Composable
internal fun TickSlider(value: Int, labels: List<String>, onChange: (Int) -> Unit) {
    val x = Xyz
    val n = labels.size
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val pad = 28.dp
        val track = maxWidth - pad * 2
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
                        modifier = Modifier.align(Alignment.CenterStart).offset(x = pad + track * (i.toFloat() / (n - 1)) - 24.dp).width(48.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1,
                    )
                }
            }
        }
    }
}

private tailrec fun android.content.Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
