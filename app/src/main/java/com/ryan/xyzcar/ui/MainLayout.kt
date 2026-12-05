package com.ryan.xyzcar.ui

import com.ryan.xyzcar.ui.components.TranscriptUi
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.ryan.xyzcar.ui.theme.DrawerEase
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.painter.Painter
import com.ryan.xyzcar.ui.components.AlbumCard
import com.ryan.xyzcar.ui.components.McIcons
import com.ryan.xyzcar.ui.components.BottomPlayerBar
import com.ryan.xyzcar.ui.components.FullPlayer
import com.ryan.xyzcar.ui.components.MiniPlayer
import com.ryan.xyzcar.ui.components.AutoNextBanner
import androidx.compose.foundation.layout.widthIn
import com.ryan.xyzcar.ui.components.PlayerActions
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.screens.ContentArea
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz

/** 顶部 tab 图标：改用媒体中心剥离来的线性矢量；选中/未选只靠 tint 与字重区分，不再有 filled/outlined 两套。 */
@Composable
fun Tab.icon(): Painter = when (this) {
    Tab.Discover -> McIcons.find
    Tab.Subscriptions -> McIcons.list
    Tab.Search -> McIcons.search
    Tab.Me -> McIcons.user
}

@Composable
fun MainLayout(vm: AppViewModel) {
    val ps by vm.player.state.collectAsState()
    val sleepEnd by vm.player.sleepEndsAt.collectAsState()
    val queueSize = remember(ps.episode?.eid, vm.queueVersion) { vm.repo.queue.size }
    val snackbar = remember { SnackbarHostState() }
    val msg by vm.player.messages.collectAsState()
    LaunchedEffect(msg) {
        msg?.let { snackbar.showSnackbar(it); vm.player.messages.value = null }
    }

    BackHandler(enabled = vm.playerExpanded || vm.stack.size > 1) { vm.back() }

    // 回到前台的检查在 MainActivity.onStart，两处共用同一个节流
    LaunchedEffect(Unit) { vm.checkUpdate(silent = true) }

    val actions = remember {
        PlayerActions(
            toggle = vm.player::togglePlay,
            back = vm.player::seekBack,
            forward = vm.player::seekForward,
            seekTo = vm.player::seekTo,
            cycleSpeed = vm.player::cycleSpeed,
            setSpeed = vm.player::setSpeed,
            openEpisode = { vm.player.state.value.episode?.let { vm.playerExpanded = false; vm.push(Route.EpisodeDetail(it)) } },
            openQueue = { vm.playerExpanded = false; vm.push(Route.Queue) },
            prevEpisode = vm.player::prevEpisode,
            nextEpisode = vm.player::nextEpisode,
            expand = { vm.playerExpanded = true },
            collapse = { vm.playerExpanded = false },
            cycleSleep = vm.player::cycleSleep,
            toggleTranscript = vm::toggleTranscript,
        )
    }
    // 旋转、分屏改宽度时内容区整体搬家，不丢状态、不重放转场
    // 「显示大小」只缩放内容区；导航和播放条保持车机触控尺寸
    val content = remember { movableContentOf { ContentScale(vm.uiScale) { ContentArea(vm) } } }

    val contentWithSnackbar = @Composable { m: Modifier ->
        Box(m) {
            content()
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)) { data ->
                Snackbar(data, shape = RoundedCornerShape(Dims.radiusPill), containerColor = Xyz.text, contentColor = Xyz.bg)
            }
        }
    }

    // 只让出「状态栏 + 挖孔」和左右系统栏，**绝不吃 ime**。
    // 原来用 safeDrawingPadding()：safeDrawing 里包含 ime，车机键盘一弹 inset 就把整个根布局压缩，
    // 即使 windowSoftInputMode=adjustNothing 也照样被 Compose 的 inset 消费挤扁（用户图一就是这个）。
    val barOnly = WindowInsets.statusBars.union(WindowInsets.displayCutout)
        .union(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
    BoxWithConstraints(Modifier.fillMaxSize().background(Xyz.bg).windowInsetsPadding(barOnly)) {
        val narrow = maxWidth < Dims.narrow
        val fullWidthDp = maxWidth
        if (narrow) {
            Column(Modifier.fillMaxSize()) {
                contentWithSnackbar(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp))
                AutoNextBanner(ps, queueSize, vm.player::cancelAutoNext, vm.player::swapAutoNext, Modifier.padding(horizontal = 12.dp))
                MiniPlayer(ps, queueSize, actions, Modifier.padding(horizontal = 12.dp))
                BottomNav(vm.currentTab, vm::selectTab)
            }
        } else {
            // 宽屏：顶部横向 tab 常驻；卡片区收起 = 左列黑胶专辑卡，展开 = 左列让位 + 底部播放通栏
            Box(Modifier.fillMaxSize()) {
            // 弹窗开关放在 Box 层：Column 收掉之后叠加层还要能看到它
            var queueSheet by remember { mutableStateOf(false) }
            // 左侧卡片区是否展开：直接用 launcher 写进 Settings.Global 的 key_screen_show
            // （AppViewModel.compact，-1 = 左侧卡片区展开）。这是唯一可靠的判据，
            // 抽屉盖住我们左列时它一定会变；不要再靠窗口焦点猜。
            val drawerOpen = vm.compact
            // 左列卡片下面那一行「滚动文稿」：跟随当前单集自动取一次文字稿（和全屏播放页共用同一套接口）
            val cardEid = ps.episode?.eid
            val cardTranscript by androidx.compose.runtime.produceState<TranscriptUi?>(null, cardEid) {
                if (cardEid == null) { value = null; return@produceState }
                value = vm.loadTranscript(cardEid)
            }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val closeApp: () -> Unit = { (ctx as? android.app.Activity)?.finish() }
            // 全屏详情页：两个入口——点左侧卡片（抽屉收起态，走形变）、点底部播放栏（抽屉展开态，走垂直平推）。
            // 出场改成「两层解耦」：底下那一层（左卡片 + 右栏）几何从头到尾不动，
            // 从底栏进来的详情页是**叠在它上面的一整页**，退场只把这一页往下平移出屏幕。
            // 这样"页面滑下去"和"露出原位的卡片"是两件互不干扰的事：
            // 不翻页、不空白、不瞬跳 —— 一页一实例的写法做不到，因为推出结束时位移必须归零、
            // 内容还要在同一帧变回卡片，中间必然翻一下或者空一段。
            var detail by remember { mutableStateOf(false) }
            var fromBar by remember { mutableStateOf(false) }
            // 退场先让 detailP 归 0（页面滑下去），滑完再真正关掉 detail、把这一层从组合里摘掉。
            // 摘掉的那一帧它已经整屏在窗口下沿之外，所以看不到任何跳变。
            var barClosing by remember { mutableStateOf(false) }
            // 页面归属只在一种情况下「换宿主」：详情页开着的时候把系统抽屉收起。
            // 抽屉一收起，左列那张卡片就摆在屏幕上了（不再是"被抽屉盖住"），
            // 这时整页必须从叠加层交回左列卡片层 —— 交回去以后它就是普通形变页，
            // 关闭时自然形变收回；留在叠加层就只能平推走，也就是你看到的"抽屉都收起了还在平推"。
            // holdOverlay = 交接那两帧先让叠加层继续盖在上面：卡片层的详情组是 LaunchedEffect
            // 之后才挂上的，这两帧它还在画卡片内容，靠叠加层挡住，交接就完全没有缝。
            var holdOverlay by remember { mutableStateOf(false) }
            val detailP by androidx.compose.animation.core.animateFloatAsState(
                if (detail && !barClosing) 1f else 0f,
                tween(420, easing = FastOutSlowInEasing),
                label = "detailP",
            )
            val dw by androidx.compose.animation.core.animateFloatAsState(
                if (detail && drawerOpen) 1f else 0f,
                tween(420, easing = FastOutSlowInEasing),
                label = "drawerFactor",
            )
            // 收尾用动画的真实终点判断，而不是写死一个 430ms：
            // 系统「动画时长倍率」（开发者选项 / animator_duration_scale）会缩放动画时长，
            // 写死时间就会在动画还没跑完时把这一层摘掉——那一下就是"跳一下 / 翻页"。
            LaunchedEffect(barClosing) {
                if (barClosing) {
                    androidx.compose.runtime.snapshotFlow { detailP }.first { it <= 0.001f }
                    detail = false
                    barClosing = false
                }
            }
            // 抽屉收起 → 把页面交给卡片层（只在"确实是从展开态变过来的"时候触发，
            // 一进详情抽屉就是收起的那种（底栏直接进）不动它，那条路仍然是平推进平推出）。
            LaunchedEffect(drawerOpen, detail, fromBar, barClosing) {
                // 只有在「整页已经推到位」之后才交接，否则会从半路接管 → 画面跳一下。
                if (!drawerOpen && detail && fromBar && !barClosing) {
                    androidx.compose.runtime.snapshotFlow { detailP }.first { it >= 0.999f }
                    holdOverlay = true
                    fromBar = false
                }
            }
            LaunchedEffect(holdOverlay) {
                if (holdOverlay) {
                    androidx.compose.runtime.withFrameNanos { }
                    androidx.compose.runtime.withFrameNanos { }
                    holdOverlay = false
                }
            }
            // 关闭详情页。判据 = 「页面现在挂在谁身上」，不看当初从哪个入口进来的：
            //   · 抽屉展开 → 卡片被抽屉盖着，没有可以形变回去的东西 → 整页平推（B/C 两条都收口到这里）
            //   · 页面在叠加层、抽屉没开过（底栏进来）→ 与进入对称，平推
            //   · 页面在卡片层 → 形变收回（卡片原地不动）
            val closeDetail: () -> Unit = {
                if (!barClosing) {
                    when {
                        drawerOpen -> {
                            fromBar = true
                            barClosing = true
                        }
                        fromBar -> barClosing = true
                        else -> detail = false
                    }
                }
            }
            BackHandler(enabled = detail) {
                if (queueSheet) queueSheet = false else closeDetail()
            }
            Column(Modifier.fillMaxSize()) {
                // 形变只在左列发生，右栏不参与：原来用 Row + weight 时，railW 每帧变宽都会让
                // 右栏（整个发现/推荐页、Lazy 列表、封面图）跟着重新测量一次，420ms 里重排 25 遍。
                // 改成 Box 叠放：右栏几何固定（= 卡片态位置），左列浮在上面按 railW 变宽，
                // 右栏只在绘制相位淡出。视觉等价，但每帧不再触发右栏 measure。
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    // 右侧：顶部 tab 上移淡出、内容页渐隐（详情页全屏接管时两者都让位）
                    // 从底栏进来的详情是**整页盖在上面**，不是形变接管：底下这层要一直保持全亮，
                    // 页面一滑开就是完整的原样内容，不能一边滑一边淡入（那样看着像糊了一层）。
                    val sideAlpha = if (fromBar) 1f else (1f - detailP * 1.6f).coerceIn(0f, 1f)
                    Column(Modifier.fillMaxSize().padding(start = Dims.railWidth).padding(end = Dims.gapLarge)) {
                        // 抽屉展开时左列的 × 会被盖住 → × 搬到顶栏最左；收起时 × 回到 logo 左侧。
                        // 展开时整排 tab 右移 68dp 给 × 让位，× 自己渐显；关闭时反向。
                        Box(
                            Modifier.graphicsLayer {
                                alpha = sideAlpha
                                translationY = if (fromBar) 0f else -60.dp.toPx() * detailP
                            },
                        ) {
                            TopTabs(vm.currentTab, vm::selectTab, onClose = if (drawerOpen) closeApp else null)
                        }
                        Box(Modifier.weight(1f).graphicsLayer { alpha = sideAlpha }) {
                            contentWithSnackbar(Modifier.fillMaxSize().padding(horizontal = Dims.gapLarge))
                        }
                        Box(Modifier.graphicsLayer { alpha = sideAlpha }) {
                            AutoNextBanner(ps, queueSize, vm.player::cancelAutoNext, vm.player::swapAutoNext)
                        }
                        Spacer(Modifier.height(Dims.gapSmall))
                    }

                    // 抽屉打开时左侧卡片以「翻页 + 渐隐」方式退出：绕左缘做 rotationY + 淡出，
                    // 关闭时反向翻回。时长 300ms、余弦 ease-in-out（见 Theme.kt 的 DrawerEase）。
                    // 卡片是否该「藏起来」（抽屉自己盖住了它）。
                    // 关键：从底栏进详情这一路（fromBar），卡片必须一直停在**抽屉态的原样**——
                    // 抽屉展开时它就是隐藏态，不能因为 detail 变成 true 就翻回来，
                    // 否则那一下 72°→0° + 淡入就会在页面推上来之前露在左上角，看着像"卡片自己在动"。
                    val cardHidden = drawerOpen && (!detail || fromBar)
                    // 详情页在位（含正在退场）的整段时间里，卡片都不许演任何过渡：
                    // 它不是"要出场的东西"，是背景。之前它在成片里还有动作，是因为关闭时
                    // fromBar 一变它就 300ms 内 72°→0° 翻回去 + 淡出 —— 这一段正好叠在
                    // 页面往下滑、卡片区逐渐露出来的过程中，看着就是"左侧卡片在动"。
                    // 所以：详情在位/退场中 → 直接 snap 到目标值（当帧到位，被页面盖着看不见）；
                    // 只有完全没有详情时（正常浏览时开合抽屉），才保留 300ms 翻页动画。
                    val cardInstant = detail || barClosing
                    val cardAlpha by animateFloatAsState(
                        if (cardHidden) 0f else 1f,
                        if (cardInstant) snap() else tween(300, easing = DrawerEase),
                        label = "cardAlpha",
                    )
                    // 侧边卡片的显隐本来就是「翻页」：绕左缘 -72° + 淡出，这是设计，不许动。
                    // 从底栏进来的详情页是叠在上面的一整页，底下这张卡片不参与任何形变，
                    // 所以退场时露出来的就是它原本的位置和角度。
                    val cardRot by animateFloatAsState(
                        if (cardHidden) -72f else 0f,
                        if (cardInstant) snap() else tween(300, easing = DrawerEase),
                        label = "cardRot",
                    )
                    // 左列宽度：只有「点卡片形变进详情」这条路才把左列拉成整屏；
                    // 从底栏进（或在关闭时被叠加层接管）这条路上，底下的左列必须**一直是卡片宽度 374**，
                    // 一帧都不许动——它要原样露出来。这里用直取而不是动画：
                    // 接管那一帧叠加层正盖满整屏，宽度的突变它替我们挡住，看不到。
                    val railWAnim by animateDpAsState(
                        if (detail) fullWidthDp else Dims.railWidth,
                        tween(420, easing = FastOutSlowInEasing),
                        label = "railW",
                    )
                    val railW = if (fromBar) Dims.railWidth else railWAnim
                    // 绘制阶段不能调 @Composable，先把底色取出来（下面叠的那一整页也要用）
                    val railBg = Xyz.bg
                    Box(
                        Modifier
                            .width(railW)
                            .fillMaxHeight()
                            // 裁到自己的框：形变/接管时不留溢出的边
                            .clipToBounds()
                            // 底色恒为页面底色（外层 Box 已是同一个 Xyz.bg）：形变途中这层要盖住右栏，
                            // 所以不能再按 detail 切成透明，否则开合瞬间会透出底下的内容。
                            .background(railBg),
                    ) {
                        run {
                            // 左列吃满高度，宽度 = 系统抽屉展开宽度（748px / 374dp），两态切换不跳位
                            AlbumCard(
                                ps, actions,
                                modifier = Modifier.fillMaxSize().graphicsLayer {
                                    alpha = cardAlpha
                                    rotationY = cardRot
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                    cameraDistance = 12f * density
                                },
                                queueSize = queueSize,
                                onClose = if (drawerOpen || detail) null else closeApp,
                                onOpenDetail = {
                                    if (drawerOpen) ps.episode?.let { vm.push(Route.EpisodeDetail(it)) }
                                    else { fromBar = false; detail = true }
                                },
                                transcript = cardTranscript,
                                // 从底栏进来的详情在另一层，这一实例永远保持「卡片」形态（p=0）
                                expanded = detail && !fromBar,
                                // 卡片态不吃抽屉形变因子，保证退场露出时位置就是原位的
                                drawerFactor = if (fromBar) 0f else dw,
                                // 被叠加层接管时卡片必须当帧就是卡片态（p=0），
                                // 否则它会从详情态慢慢收回去，露出来的一路上都在演形变。
                                collapseInstantly = fromBar,
                                // 抽屉收起时把整页从叠加层接管过来：这一帧 p 必须就是 1，
                                // 否则页面会先缩成 374 的卡片再弹回整屏。
                                snapExpanded = holdOverlay,
                                onBack = closeDetail,
                                onQueue = { queueSheet = true },
                                // 底排 i：详情态先退出全屏，再打开这一集的单集详情（右栏路由页）
                                onInfo = {
                                    ps.episode?.let { e ->
                                        detail = false
                                        vm.push(Route.EpisodeDetail(e))
                                    }
                                },
                            )
                        }
                    }
                }
                // 系统 dock 确认无解（前台应用时 HOME 层不绘制，见注意事项 8 节），不再预留 143px。
                // 展开态底部条从屏幕底部上移出现（300ms 同曲线），收起时回落。
                AnimatedVisibility(
                    // 从底栏进/出详情时底部条都只用 slide+fade，不用 expand/shrink：
                    // 那两个是布局动画，每帧改 Column 高度，详情页整棵树会跟着重排（卡顿来源）。
                    // 从底栏进详情时底部条只淡出；退回时（barClosing）它就同步滑上来，
                    // 因为那一整页还在往下滑，底部条的动画正好被它挡着跑完，页面一走开就已经就位。
                    visible = vm.compact && (!detail || barClosing),
                    enter = if (fromBar) slideInVertically(tween(300, easing = DrawerEase)) { it } +
                        fadeIn(tween(200))
                    else expandVertically(tween(300, easing = DrawerEase)) +
                        slideInVertically(tween(300, easing = DrawerEase)) { it } +
                        fadeIn(tween(220)),
                    // 从底栏进详情时，底部条只做淡出，绝不能做 shrink/slide：
                    // 那两个是布局动画，每帧都会改 Column 高度 → 详情页整棵树（含大字稿）跟着重排一遍。
                    // 这正是"页面已经在平推了却还是卡"的真正来源，跟推入动画本身无关。
                    exit = if (fromBar) fadeOut(tween(160))
                    else shrinkVertically(tween(300, easing = DrawerEase)) +
                        slideOutVertically(tween(300, easing = DrawerEase)) { it } +
                        fadeOut(tween(160)),
                ) {
                    // 展开态底部条直接贴底，只留 8dp；leadingInset 保证分割线不侵入左侧抽屉。
                    BottomPlayerBar(
                        ps, queueSize, actions,
                        leadingInset = Dims.railWidth,
                        bottomGap = 8.dp,
                        onExpand = { fromBar = true; detail = true },
                    )
                }
            }
            // 从底部播放栏进来的整页详情：独立的一层，叠在常态内容之上、播放列表弹窗之下。
            // 进场/退场都只有它自己的 translationY（从窗口下沿推上来 / 推下去）；
            // 底下那层（左卡片 + 右栏）几何从头到尾不动，所以退场露出来的一定是原位的卡片：
            // 不翻页、不空白、不瞬跳。这也是「页面」和「卡片」真正的解耦点。
            if ((fromBar || holdOverlay) && detail) {
                val overlayBg = Xyz.bg
                // 这一层自己的「抽屉因子」：首次组合时 animateFloatAsState 直接以目标值为初值，
                // 所以进场那一帧就是终态，整页进来时内部不会一边推一边重新排版
                // （文稿的宽度/顶距都吃这个值 → 之前会看到文字稿从左下角慢慢"长"出来）。
                // 之后在详情页里开合系统抽屉，它才按 420ms 做形变。
                val overlayDw by animateFloatAsState(
                    if (drawerOpen) 1f else 0f,
                    tween(420, easing = FastOutSlowInEasing),
                    label = "overlayDw",
                )
                // 这层要「吃掉」所有没被页面内部控件接住的点击：否则空白处的触摸会穿透到
                // 底下那张卡片上（卡片和详情是同一个可播控件，穿透就等于隔空按到播放/切集）。
                val scrim = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Box(
                    Modifier
                        .fillMaxSize()
                        // clip 在前、位移在后：先按自己的框裁掉，再整块上下平移，
                        // 于是滑到窗口外的那部分不会压到播放条上，也不会在边缘露一条。
                        .clipToBounds()
                        .graphicsLayer { translationY = (1f - detailP) * size.height }
                        .background(overlayBg)
                        .clickable(scrim, indication = null, onClick = {}),
                ) {
                    AlbumCard(
                        ps, actions,
                        modifier = Modifier.fillMaxSize(),
                        queueSize = queueSize,
                        onClose = null,
                        onOpenDetail = {},
                        transcript = cardTranscript,
                        expanded = true,
                        drawerFactor = overlayDw,
                        // 这一层一出现就是详情终态，内部不再演一遍「卡片→详情」的形变
                        expandInstantly = true,
                        onBack = closeDetail,
                        onQueue = { queueSheet = true },
                        onInfo = {
                            ps.episode?.let { e ->
                                detail = false
                                vm.push(Route.EpisodeDetail(e))
                            }
                        },
                    )
                }
            }
            // 播放列表底部弹窗：必须是整屏叠加层。放进 Column 里它 fillMaxSize 会把上面的 Row 挤成 0 高。
            if (queueSheet) {
                com.ryan.xyzcar.ui.components.QueueSheet(vm) { queueSheet = false }
            }
            }
        }
        AnimatedVisibility(
            vm.playerExpanded,
            enter = slideInVertically(tween(420, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(300)),
            exit = slideOutVertically(tween(360, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(300)),
        ) {
            // 暂停时播放状态不刷新，剩余分钟自己每 10 秒算一次
            val left by androidx.compose.runtime.produceState<Int?>(null, sleepEnd) {
                while (true) {
                    value = sleepEnd?.let { ((it - android.os.SystemClock.elapsedRealtime()) / 60_000L + 1).toInt().coerceAtLeast(1) }
                    if (sleepEnd == null) break
                    kotlinx.coroutines.delay(10_000)
                }
            }
            Box(Modifier.fillMaxSize()) {
                val trEid = ps.episode?.eid
                val transcript by androidx.compose.runtime.produceState<TranscriptUi?>(null, vm.transcriptOn, trEid) {
                    if (!vm.transcriptOn || trEid == null) { value = null; return@produceState }
                    value = TranscriptUi.Loading
                    value = vm.loadTranscript(trEid)
                }
                FullPlayer(ps, left, actions, transcript = transcript)
                AutoNextBanner(
                    ps, queueSize, vm.player::cancelAutoNext, vm.player::swapAutoNext,
                    // 让开左上角的「收起」按钮（播放页左右边距 32 + 按钮 72）
                    Modifier.align(Alignment.TopCenter).padding(start = 120.dp, end = 32.dp, top = 16.dp).widthIn(max = 720.dp),
                )
            }
        }
    }
}

/**
 * 说明：左侧卡片区展开状态一律取 vm.compact（Settings.Global["key_screen_show"] == -1），
 * 不再使用窗口焦点之类的推测信号。
 */
@Composable
fun ContentScale(scale: Float, content: @Composable () -> Unit) {
    val s by androidx.compose.animation.core.animateFloatAsState(scale, tween(300), label = "contentScale")
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density * s, base.fontScale), content = content)
}

/**
 * 侧栏 item：照 A07 系统侧栏（wt_combined_sidebar）形态——
 * 宽 542、左右内边距 64/48、item 高 150、左缩进 40、图标 56、文字常态 40 / 选中 44。
 * 选中态用**向左淡出的强调色底 + 左侧实心指示条**还原系统 9-patch（wt_sidebar_item_bg_selected，蓝向左渐隐），
 * 文字与图标同步由 60% 主色提升到全值主色并放大 4px。
 * @param horizontal true = 侧栏横排（图标左、文字右）；false = 窄屏底部导航竖排
 */
@Composable
private fun NavItem(tab: Tab, selected: Boolean, modifier: Modifier, height: Dp, horizontal: Boolean, onClick: () -> Unit) {
    val x = Xyz
    val fg by animateColorAsState(if (selected) x.text else x.sub, tween(200), label = "navFg")
    val iconTint by animateColorAsState(if (selected) x.text else x.sub, tween(200), label = "navIcon")
    val tintAlpha by androidx.compose.animation.core.animateFloatAsState(
        if (selected) 0.18f else 0f, tween(200), label = "navPill",
    )

    val label: @Composable (Modifier) -> Unit = { m ->
        Text(
            tab.label,
            // 常态 subtitle1 = 40px，选中 headline3 = 44px（系统侧栏选中放 4px）
            style = if (selected) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            color = fg,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            modifier = m,
        )
    }

    if (horizontal) {
        Box(
            modifier
                .height(height)
                .semantics { this.selected = selected },
        ) {
            // 选中底：强调色自左向右淡出（对应系统 9-patch #E60088FF → #000088FF）
            val brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                listOf(x.accent.copy(alpha = tintAlpha), x.accent.copy(alpha = 0f)),
            )
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(Dims.radiusSmall)).background(brush))
            if (tintAlpha > 0.01f) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(4.dp)
                        .fillMaxHeight(0.58f)
                        .clip(RoundedCornerShape(2.dp))
                        .background(x.accent.copy(alpha = (tintAlpha / 0.18f).coerceIn(0f, 1f))),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxSize()
                    .pressable(pressedScale = 0.96f) { onClick() }
                    // 系统 item 左缩进 40px → 20dp
                    .padding(start = 20.dp, end = 16.dp),
            ) {
                Icon(tab.icon(), contentDescription = tab.label, tint = iconTint, modifier = Modifier.size(Dims.railIcon))
                Spacer(Modifier.width(Dims.gapLarge))
                label(Modifier)
            }
        }
    } else {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = modifier
                .height(height)
                .clip(RoundedCornerShape(Dims.radiusSmall))
                .semantics { this.selected = selected }
                .pressable(pressedScale = 0.92f) { onClick() },
        ) {
            Icon(tab.icon(), contentDescription = tab.label, tint = iconTint, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(4.dp))
            label(Modifier)
        }
    }
}

@Composable
fun NavRail(selected: Tab?, onTab: (Tab) -> Unit) {
    // 宽 542px（= 系统侧栏）；左缘留 40px 让开系统侧边抽屉的手势热区
    BoxWithConstraints(
        Modifier
            .width(Dims.railWidth)
            .fillMaxHeight()
            .padding(start = Dims.railPadStart, end = Dims.railPadEnd, top = 24.dp, bottom = 24.dp),
    ) {
        val count = TabOrder.size
        val gap = 8.dp
        val itemH = ((maxHeight - gap * (count - 1)) / count).coerceIn(Dims.touch, Dims.railItem)
        val fits = itemH * count + gap * (count - 1) <= maxHeight
        Column(
            Modifier.fillMaxSize().then(if (fits) Modifier else Modifier.verticalScroll(rememberScrollState())),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
        ) {
            TabOrder.forEach { t -> NavItem(t, selected == t, Modifier.fillMaxWidth(), itemH, true) { onTab(t) } }
        }
    }
}

@Composable
fun BottomNav(selected: Tab?, onTab: (Tab) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        TabOrder.forEach { t -> NavItem(t, selected == t, Modifier.weight(1f), 76.dp, false) { onTab(t) } }
    }
}

/** 顶部导航顺序（照图一：推荐 / 发现 / 订阅 / 搜索 / 我的） */
val TabOrder: List<Tab> = listOf(Tab.Discover, Tab.Subscriptions, Tab.Search, Tab.Me)

/**
 * 顶部横向导航 = 一排白色胶囊按钮。
 *
 * 对齐媒体中心（QQ 音乐源）那版前端：顶栏右侧「最近播放 / 我的收藏 / 我的账号 / 搜索」
 * 是四颗同高的白色圆角胶囊（文字 + 右箭头/放大镜），不是纯文字 tab。
 * 这里保留原有 tab 语义，只把外观换成同样的胶囊语言：常态半透明白、选中纯白 + 蓝字 + 轻阴影。
 */
@Composable
fun TopTabs(selected: Tab?, onTab: (Tab) -> Unit, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null) {
    val x = Xyz
    val drawerOpen = onClose != null
    // 抽屉打开：整排 tab 右移 68dp 给关闭键让位；关闭键自己渐显。关闭抽屉时反向收回。
    val shift by animateDpAsState(
        if (drawerOpen) 68.dp else 0.dp,
        tween(300, easing = DrawerEase),
        label = "tabsShift",
    )
    Box(modifier.fillMaxWidth().height(72.dp)) {
        Row(
            Modifier.fillMaxHeight().offset(x = shift),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TabOrder.forEach { t ->
                val on = selected == t
                val shape = RoundedCornerShape(Dims.radiusPill)
                // 弱化版：选中的胶囊 = 之前"未选中"那一层淡玻璃；未选中的不要底，只剩文字/图标。
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(60.dp)
                        .shadow(
                            elevation = if (on) 4.dp else 0.dp,
                            shape = shape,
                            clip = false,
                            ambientColor = Color(0x0A000000),
                            spotColor = Color(0x10000000),
                        )
                        .clip(shape)
                        .background(if (on) x.card else Color.Transparent)
                        .then(if (on) Modifier.border(1.dp, x.border, shape) else Modifier)
                        .semantics { this.selected = on }
                        .pressable(pressedScale = 0.94f) { onTab(t) }
                        .padding(horizontal = 28.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            t.icon(),
                            contentDescription = null,
                            tint = if (on) x.text else x.sub,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            t.label,
                            style = if (on) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                            color = if (on) x.text else x.sub,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = drawerOpen,
            enter = fadeIn(tween(200, delayMillis = 80)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .pressable(pressedScale = 0.9f) { onClose?.invoke() },
            ) {
                Icon(McIcons.close, "关闭应用", tint = x.text, modifier = Modifier.size(30.dp))
            }
        }
    }
}
