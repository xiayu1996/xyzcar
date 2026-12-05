package com.ryan.xyzcar.ui.components

import android.os.SystemClock

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.parseHex
import com.ryan.xyzcar.ui.theme.pickAccent

/**
 * 左列播放卡 = 照着小宇宙播放页的「骨架」重排，皮相仍是我们自己的暖白玻璃 + 星球蓝：
 *
 *  抬头（× + logo + 问候语，保持原样）
 *  大封面卡（圆角 + 一圈同封面色细描边，替代原来的黑胶）
 *  单集标题（居中两行）
 *  节目名（品牌蓝）
 *  滚动文稿（一行当前句 + 一行下一句，字号小、无底、点句跳转）
 *  时间（已播 / 剩余）+ 上下渐变的进度条（可拖）
 *  控制排：上一个 · 回退15 · 播放 · 前进30 · 下一个
 *  底排：i（进详情页）· 播放列表胶囊 · 倍速
 *
 * 骨架取自小宇宙播放页：封面在上、信息居中、一行文稿、进度、控制排、底排三键；
 * 原图的统计柱状、设置键、点赞键、评论键都不照搬，按下面前面的映射换成我们的功能。
 * 宽度吃满左列 748px（见 Dims.railWidth）。
 */
@Composable
fun AlbumCard(
    state: PlayerUi,
    a: PlayerActions,
    modifier: Modifier = Modifier,
    queueSize: Int = 0,
    /** 非空时在 logo 左侧显示关闭按钮；抽屉展开时左列会被系统抽屉整块盖住，调用方应传 null。 */
    onClose: (() -> Unit)? = null,
    /** 整卡（含文字下方的空白）点击后的动作：进入当前单集详情页。 */
    onOpenDetail: (() -> Unit)? = null,
    /** 当前这一集的文字稿；Ready 时在节目名下面滚一行字。 */
    transcript: TranscriptUi? = null,
    /** true = 系统抽屉收起时的全屏详情态：封面标题左出、文字稿放大、控制排/底排展开。 */
    expanded: Boolean = false,
    /** 展开态左上角的返回按钮（替换 ×）。 */
    onBack: (() -> Unit)? = null,
    /** 展开态点「播放列表」→ 底部弹窗；为空时仍旧走 a.openQueue() 的路由页。 */
    onQueue: (() -> Unit)? = null,
    /** 底排 i：打开当前单集的详情页。详情态里由调用方先退出全屏、再进单集详情。 */
    onInfo: (() -> Unit)? = null,
    /**
     * 抽屉展开系数：0 = 系统抽屉收起（详情吃整屏），1 = 抽屉展开（详情退到抽屉右侧、封面缩成小图）。
     * 只喂给形变用——控件不重建，只按它插值位置/尺寸，所以「展开抽屉」看到的是同一页在变形。
     */
    drawerFactor: Float = 0f,
    /**
     * 从底部播放栏进来时，整页是从屏幕下沿平推上来的：内部这套「封面缩小 + 文稿展开」的形变
     * 必须一次性就位，否则一边推一边变形，看到的就是翻页而不是平推（而且两套动画同时跑会卡）。
     */
    expandInstantly: Boolean = false,
    /**
     * 退场「揭页」期间用：卡片是留在原地不动的那一层，p 直接钳在 0，
     * 页面本身已经录成纹理由外面往下平移，这里不许再演形变。
     */
    collapseInstantly: Boolean = false,
    /**
     * 「接管页」用：页面从叠加层原样交给这一实例时，p 必须当帧就是 1（两帧画面完全一致才叫接管，
     * 否则会看到页面先缩成卡片再弹回去）。它只是让 p 立刻落到 1，不是常驻的显示态，
     * 之后照常按 expanded 收放 —— 所以从这一层关页面，走的还是正常的形变退场。
     */
    snapExpanded: Boolean = false,
) {
    val x = Xyz
    val ep = state.episode
    val dur = state.durationMs.coerceAtLeast(1)
    val progress = (state.positionMs.toFloat() / dur).coerceIn(0f, 1f)
    // 卡片强调色 = 这一集的专辑色（详情页用的就是同一套 pickAccent，拿不到才退回品牌蓝）
    val scheme = MaterialTheme.colorScheme
    val albumTarget = remember(ep?.color, scheme) { pickAccent(ep?.color, scheme) } ?: scheme.primary
    val album by animateColorAsState(albumTarget, tween(500), label = "albumColor")
    // 0 = 左列小卡，1 = 全屏详情。所有几何都按它插值，保证「已有内容都是移动」而不是重建
    // p 是「卡片↔详情」的唯一插值源。注意这里不是靠切换 animationSpec 让它跳变
    // （spec 切换要等下一帧生效，期间动画已经跑起来了，就是那半帧"翻页"），
    // 而是直接在当前帧把有效值钳到终态：从底栏进来时整页是平推，内部不许再演一遍形变。
    val pAnim by animateFloatAsState(
        if (expanded) 1f else 0f,
        if (expandInstantly || snapExpanded) snap() else tween(420, easing = FastOutSlowInEasing),
        label = "cardExpand",
    )
    val p = when {
        collapseInstantly -> 0f
        expandInstantly -> 1f
        snapExpanded -> 1f
        else -> pAnim
    }
    val dw = drawerFactor.coerceIn(0f, 1f)
    // 形变的两段内容（卡片组 / 详情组）在整个动画期间都留在组合里，只用 alpha 控制显隐。
    // 之前按 p 的阈值做 if：详情组要到 p>0.45 才插进来，插进来的那一帧要现测整棵子树
    // （里面是整列大字稿 + 文字测量），尖峰正好落在动画中段；退场时同理会被瞬间摘掉。
    // 改成「进场立刻挂上、退场等 480ms 跑完再摘」：动画期间零结构变化，视觉完全一致。
    var cardAlive by remember { mutableStateOf(!expanded) }
    var detailAlive by remember { mutableStateOf(expanded) }
    LaunchedEffect(expanded) {
        if (expanded) {
            detailAlive = true
            // 等推入动画彻底结束再从组合里摘掉卡片组：480ms 正好卡在动画尾巴上，
            // 摘掉那一帧会再重排一次，看起来就是"落地时顿一下"。放到空闲之后再摘。
            delay(680)
            cardAlive = false
        } else {
            cardAlive = true
            delay(480)
            detailAlive = false
        }
    }

    BoxWithConstraints(
        // 左侧多留 5dp：系统抽屉自带 40px 侧边条，会压住我们自己的侧边按钮。
        modifier
            .fillMaxSize()
            // 展开态左右各留 100dp（= 车机 200px），内容居中
            .padding(
                // 抽屉展开时左边整体内缩一个抽屉宽度（748px/374dp）+ 一点缝，避让系统抽屉
                start = (Dims.gap + 5.dp) + (100.dp - (Dims.gap + 5.dp)) * p +
                    (Dims.railWidth + 28.dp - 100.dp) * (p * dw),
                end = Dims.gap + (100.dp - Dims.gap) * p,
                top = 32.dp + 8.dp * p,
                bottom = Dims.gap,
            ),
    ) {
        // 整卡点击热区（含标题下方空白）。左缘 40px（= 车机 40px）留空：系统抽屉就是从屏幕
        // 最左往里划打开的，这段若吃点击，划完抬手指会被判成点了卡片、误进专辑详情。
        // 这里是「把热区挖个洞」而不是盖一条透明消费条——按钮（×/返回）在它上层，照样能点。
        // 洞只在收起态才挖：详情页整屏都是自己的内容，不需要避让。
        Box(
            Modifier
                .matchParentSize()
                .padding(start = if (expanded) 0.dp else 40.dp)
                .pressable(
                    enabled = ep != null && onOpenDetail != null && !expanded,
                    pressedScale = 1f,
                ) { onOpenDetail?.invoke() },
        )
        // 封面边长：宽度优先；上方与抬头行留 100px（50dp），封面缩小后底部位置不动
        val headGap = lerp(50.dp, 16.dp, p * dw)
        val coverSize = min(maxWidth, maxHeight * 0.42f - (headGap - Dims.gapSmall))
        // 封面 + 标题整组：展开时向左滑出屏幕并淡出（原图里的「翻走」）
        val slideOut = -(maxWidth.value + 260f) * p
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            // —— 抬头：返回/× + 小宇宙 logo + 问候语；展开态换成返回箭头，位置随左右留白一起往里移
            Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                if (expanded && onBack != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(40.dp).clip(CircleShape).pressable(pressedScale = 0.9f) { onBack() },
                    ) {
                        // 抽屉收起时是「返回」，抽屉展开时是一个「朝下的细 V」（自绘，深色靠 tint 自适应）
                        if (dw > 0.5f) {
                            ChevronDown(tint = x.text, size = 24.dp)
                        } else {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = x.text, modifier = Modifier.size(24.dp))
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                } else if (onClose != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(40.dp).clip(CircleShape).pressable(pressedScale = 0.9f) { onClose() },
                    ) {
                        Icon(McIcons.close, "关闭应用", tint = x.text, modifier = Modifier.size(24.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                }
                // logo + 问候语只在卡片态出现；进详情后淡出，位置让给封面和标题，退出详情时再渐显回来
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.graphicsLayer { alpha = (1f - dw * 1.15f).coerceIn(0f, 1f) },
                ) {
                    androidx.compose.foundation.Image(
                        androidx.compose.ui.res.painterResource(com.ryan.xyzcar.R.drawable.xiao_logo),
                        contentDescription = "小宇宙",
                        modifier = Modifier.height(44.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(greeting(), style = MaterialTheme.typography.titleSmall, color = x.sub, maxLines = 1)
                }
            }

            Spacer(Modifier.height(headGap))

            // —— 中段：卡片态 = 封面浮在上、小字稿贴底；详情态 = 左边大字稿 + 右边「封面+标题」；
            //         展开系统抽屉后（dw=1）封面缩到左上角当小图、标题并到它右侧一行，文字稿吃剩下的全宽。
            //         整段只按 dw 插值位置和大小，没有换一套控件，所以看到的是同一页在变形。
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val midW = maxWidth
                val midH = maxHeight

                // 卡片态封面：其下还有「标题+节目名」（约 93dp）和底部小字稿，都得留位置
                val cardCover = minOf(midW, (midH - 48.dp - 96.dp).coerceAtLeast(110.dp))
                // 详情：抽屉收起时是右列大封面；展开后缩成小图（约为大封面的 1/3）
                val bigCover = minOf(midW * 0.32f, midH * 0.62f)
                val miniCover = 76.dp
                val colW = bigCover + 6.dp

                val out = (p / 0.44f).coerceIn(0f, 1f)
                val back = ((p - 0.46f) / 0.54f).coerceIn(0f, 1f)

                // 卡片态：整组封面+标题向左滑出（形变期间常驻，靠 alpha 收掉，避免中途插拔）
                if (cardAlive) {
                    Column(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .graphicsLayer {
                                translationX = -(midW.value + 260f) * out * density
                                alpha = (1f - out * 1.15f).coerceIn(0f, 1f)
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CoverArt(ep, cardCover, album) { (if (onOpenDetail != null) onOpenDetail else a.openEpisode)() }
                        Spacer(Modifier.height(Dims.gapSmall))
                        EpisodeTitle(ep)
                        PodcastName(ep, album)
                    }
                }

                // 详情态：封面中心点从「右列正中」插到「左上角」，尺寸同步缩小（纯形变，不重排）
                if (detailAlive) {
                    val cxBig = midW - colW / 2
                    val cyBig = midH / 2 - 44.dp
                    // 抽屉展开时：先量标题/节目名的实际文字宽度，让「小封面 + 标题 + 节目名」整组
                    // 在剩余区域里水平居中（文字特别长时退化为占满，左沿对齐）
                    val dense = LocalDensity.current
                    val tm = rememberTextMeasurer()
                    val titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    val podStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                    val maxTextW = (midW - miniCover - 20.dp).coerceAtLeast(60.dp)
                    val titleTextW = remember(ep?.title, dense, maxTextW) {
                        val t = ep?.title
                        if (t.isNullOrEmpty()) 0.dp else with(dense) {
                            tm.measure(AnnotatedString(t), style = titleStyle, maxLines = 1, softWrap = false)
                                .size.width.toDp()
                        }
                    }
                    val podTextW = remember(ep?.podcastTitle, dense) {
                        val t = ep?.podcastTitle
                        if (t.isNullOrEmpty()) 0.dp else with(dense) {
                            tm.measure(AnnotatedString(t), style = podStyle, maxLines = 1, softWrap = false)
                                .size.width.toDp()
                        }
                    }
                    val textW1 = minOf(maxOf(titleTextW, podTextW), maxTextW)
                    val groupW = miniCover + 20.dp + textW1
                    val gx1 = ((midW - groupW) / 2).coerceAtLeast(0.dp)
                    val cxMini = gx1 + miniCover / 2
                    val cyMini = 12.dp + miniCover / 2
                    val cx = lerp(cxBig, cxMini, dw)
                    val cy = lerp(cyBig, cyMini, dw)
                    val sc = 1f + (miniCover / bigCover - 1f) * dw
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .offset(x = cx - bigCover / 2, y = cy - bigCover / 2)
                            .graphicsLayer { scaleX = sc; scaleY = sc; alpha = back },
                    ) {
                        CoverArt(ep, bigCover, album) { (if (onOpenDetail != null) onOpenDetail else a.openEpisode)() }
                    }

                    // 标题：从「封面正下方、与封面同宽」插到「封面右侧一行、剩余全宽」
                    val titleW = lerp(colW, textW1, dw)
                    val titleX = lerp(cxBig - colW / 2, gx1 + miniCover + 20.dp, dw)
                    // 小图模式（抽屉展开）时「标题+节目名」两行整体贴着封面竖向居中
                    val titleY = lerp(cyBig + bigCover / 2 + 12.dp, 20.dp, dw)
                    // 标题实测高度：卡片态标题可能折两行，节目名按它往下排，别叠在一起
                    var titleH by remember { mutableStateOf(34.dp) }
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .offset(x = titleX, y = titleY)
                            .width(titleW)
                            .graphicsLayer { alpha = back }
                            .onGloballyPositioned {
                                val h = with(dense) { it.size.height.toDp() }
                                if (kotlin.math.abs(h.value - titleH.value) > 0.5f) titleH = h
                            },
                    ) {
                        EpisodeTitle(ep, single = dw > 0.6f, marquee = dw > 0.6f)
                    }
                    // 节目名：紧贴标题下方（标题实测高度 + 6dp），抽屉展开时左对齐、且不再淡出
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .offset(x = titleX, y = titleY + titleH + 6.dp)
                            .width(titleW)
                            .graphicsLayer { alpha = back },
                    ) {
                        PodcastName(ep, album, center = dw < 0.5f)
                    }
                }

                // —— 小字稿：贴底两行，裁在自己框里，绝不溢出压到节目名
                TranscriptPeek(
                    transcript = transcript,
                    positionMs = if (ep != null) state.positionMs else 0L,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(48.dp)
                        .clipToBounds()
                        .graphicsLayer { alpha = ((1f - p * 2.2f) * (1f - dw)).coerceIn(0f, 1f) },
                )

                // —— 大字稿：抽屉收起时给右侧封面列让位；抽屉展开后独占全宽、把顶部小图那一行让出来
                if (detailAlive) {
                    val stripH = (miniCover + 20.dp) * dw
                    val trW = lerp(midW - (colW + 40.dp), midW, dw)
                    BigTranscript(
                        transcript = transcript,
                        positionMs = if (ep != null) state.positionMs else 0L,
                        accent = album,
                        playing = state.isPlaying,
                        speed = state.speed,
                        onSeek = a.seekTo,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .width(trW)
                            .fillMaxHeight()
                            .padding(top = stripH)
                            .graphicsLayer { alpha = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f) },
                    )
                }
            }

            Spacer(Modifier.height(Dims.gapSmall))

            // —— 时间 + 进度条（上下渐变，可拖）：宽度随容器一起变长
            Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                val num = MaterialTheme.typography.labelSmall.merge(NumberStyle)
                Text(Fmt.clock(state.positionMs), style = num, color = x.sub)
                Spacer(Modifier.weight(1f))
                Text(if (state.durationMs > 0) "-" + Fmt.clock(state.durationMs - state.positionMs) else "", style = num, color = x.sub)
            }
            GradientSeekBar(
                progress = progress,
                enabled = ep != null && state.durationMs > 0,
                accent = album,
                onSeekFraction = { f -> if (state.durationMs > 0) a.seekTo((f * state.durationMs).toLong()) },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(Dims.gapSmall))

            // —— 控制排：上一个 · 回退15 · 播放 · 前进30 · 下一个；展开态键间距从 4dp 拉到 56dp
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp + 52.dp * p, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostIcon(McIcons.prev, "上一个单集", 44.dp, ep != null, x.warm) { a.prevEpisode() }
                SkipIcon(forward = false, seconds = 15, size = 52.dp, enabled = ep != null, tint = x.warm) { a.back() }
                MainPlayButton(state.isPlaying, state.buffering, ep != null, a.toggle)
                SkipIcon(forward = true, seconds = 30, size = 52.dp, enabled = ep != null, tint = x.warm) { a.forward() }
                GhostIcon(McIcons.next, "下一个单集", 44.dp, ep != null, x.warm) { a.nextEpisode() }
            }

            Spacer(Modifier.height(Dims.gapSmall))

            // —— 底排：i · 播放列表 · 倍速。小卡里是「贴边 / 居中 / 贴边」，展开后整组往左收拢、间距不变
            BottomRowMorph(
                p = p,
                dw = dw,
                queueSize = queueSize,
                speed = state.speed,
                enabled = ep != null,
                onInfo = { (onInfo ?: (if (onOpenDetail != null) onOpenDetail else a.openEpisode))() },
                onQueue = { if (expanded) (onQueue ?: { a.openQueue() })() else a.openQueue() },
                onCycle = { a.cycleSpeed() },
                onPick = { v -> a.setSpeed(v) },
            )
        }
    }
}


/**
 * 只要那张封面卡（圆角 + 同封面色细描边），尺寸由调用方给。
 * 卡片态、抽屉收起详情、抽屉展开详情用的都是它——三处尺寸不同，但必须长得一模一样，
 * 展开抽屉时才能看出是「同一张封面在缩小」而不是换了张图。
 */
@Composable
private fun CoverArt(ep: Episode?, size: Dp, album: Color, onClick: () -> Unit) {
    val frame = album.copy(alpha = 0.5f)
    val r = if (size < 120.dp) 12.dp else Dims.radius
    val shapeSmall = RoundedCornerShape(r)
    AnimatedContent(
        ep, contentKey = { it?.eid },
        transitionSpec = {
            (fadeIn(tween(320)) + scaleIn(initialScale = 0.94f)) togetherWith fadeOut(tween(200))
        },
        label = "coverArt",
    ) { e ->
        Box(
            Modifier
                .size(size)
                .shadow(8.dp, shapeSmall, clip = false, ambientColor = Color(0x0A000000), spotColor = Color(0x14000000))
                .clip(shapeSmall)
                .border(1.5.dp, frame, shapeSmall)
                .pressable(enabled = e != null, pressedScale = 0.985f) { if (e != null) onClick() },
        ) {
            Cover(
                e?.coverUrl.orEmpty(), size,
                modifier = Modifier.fillMaxSize(), title = e?.podcastTitle.orEmpty(),
                color = e?.color, radius = r,
            )
        }
    }
}

/** 朝下的细 V（自绘）：两头圆角，深浅色全靠 tint。 */
@Composable
private fun ChevronDown(tint: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val wpx = this.size.width
        val hpx = this.size.height
        val stroke = 2.4.dp.toPx()
        val pad = wpx * 0.18f
        val a = Offset(pad, hpx * 0.34f)
        val b = Offset(wpx / 2f, hpx * 0.66f)
        val c = Offset(wpx - pad, hpx * 0.34f)
        drawLine(tint, a, b, stroke, cap = StrokeCap.Round)
        drawLine(tint, b, c, stroke, cap = StrokeCap.Round)
    }
}

/** 单集标题：卡片里居中两行；抽屉展开的详情里单行左对齐 + 跑马灯（超长左右自动滚）。 */
@Composable
private fun EpisodeTitle(ep: Episode?, single: Boolean = false, marquee: Boolean = false) {
    val x = Xyz
    Text(
        ep?.title ?: "还没有播放的单集",
        style = MaterialTheme.typography.titleMedium,
        color = if (ep != null) x.text else x.sub,
        fontWeight = FontWeight.Bold,
        textAlign = if (single) TextAlign.Start else TextAlign.Center,
        maxLines = if (single) 1 else 2,
        softWrap = !marquee,
        overflow = if (marquee) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier = if (marquee) Modifier.fillMaxWidth().basicMarquee() else Modifier.padding(horizontal = 4.dp),
    )
}

/** 节目名（专辑色）。 */
@Composable
private fun PodcastName(ep: Episode?, album: Color, center: Boolean = true) {
    if (ep?.podcastTitle.isNullOrEmpty()) return
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Spacer(Modifier.height(6.dp))
        Text(
            ep.podcastTitle,
            style = MaterialTheme.typography.bodyMedium,
            color = album,
            fontWeight = FontWeight.Bold,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ---------------- cover / transcript / seek / buttons ---------------- */

/**
 * 卡拉 OK 式「文字遮罩进度」——网易云 / QQ 音乐 / ZEGO 歌词组件都是这个做法：
 * 同一段文字画两遍，底层是未读色，上层是已读色，上层再用 Canvas 裁剪，只露出
 * 「进度条」已经扫过的那一块。所以看到的是连续的色块在字上推过去，而不是一个字
 * 一个字地跳色（那正是上一版的毛病）。
 *
 * 裁剪区不是一条矩形，而是按 TextLayoutResult 的每个显示行矩形拼出来的：
 * 前面几行整行填满、正在读的那一行按比例填一半——段落自动换行时，
 * 进度会顺着行往下走，不会只把第一行涂满。
 */
/** 大字稿的排版样式：测量与绘制共用，避免两处不一致 */
private val TranscriptTextStyle = TextStyle(
    fontSize = 29.sp,
    lineHeight = 39.sp,
    fontWeight = FontWeight.Medium,
)

private fun karaokeClip(layout: TextLayoutResult, progress: Float): Path {
    val path = Path()
    val p = progress.coerceIn(0f, 1f)
    if (p <= 0f) return path
    var total = 0f
    val widths = FloatArray(layout.lineCount)
    for (i in 0 until layout.lineCount) {
        widths[i] = (layout.getLineRight(i) - layout.getLineLeft(i)).coerceAtLeast(0f)
        total += widths[i]
    }
    if (total <= 0f) return path
    var budget = total * p
    for (i in 0 until layout.lineCount) {
        if (budget <= 0f) break
        val left = layout.getLineLeft(i)
        val take = minOf(widths[i], budget)
        path.addRect(Rect(left, layout.getLineTop(i), left + take, layout.getLineBottom(i)))
        budget -= take
    }
    return path
}

/**
 * 大字稿的一行。
 *
 * 关键点：**文字只测量一次，颜色和进度都在 draw 阶段读**。
 *   · 用 [rememberTextMeasurer] 按 (文本, 可用宽度) 测一次，之后不再排版；
 *   · 底色用 `animateColorAsState` 建状态，但只在 `drawBehind` 里读 `.value` —— 淡入淡出
 *     只触发重绘，不触发重组，更不会让 Text 重新测量（颜色本来就不是排版输入）；
 *   · 上层「已读色」用 [karaokeClip] 裁剪后二次 `drawText`，形成文字做遮罩的进度条。
 * 之前用两个 `Text` 叠画，颜色一帧一变就整行重组 + 重排，属于用重组做纯绘制的事。
 */
/** 扫色速度补偿系数：1.07 = 比实时快 7%（实测色条落后人声约 0.5s / 每句 ~7s）。 */
private const val SWEEP_LEAD = 1.07f

@Composable
private fun TranscriptRow(
    text: String,
    /** 0 = 还没读到、1 = 已读完、2 = 正在读 */
    state: Int,
    /** 未读行：三档里最浅的一档 */
    unreadColor: Color,
    /** 已读行：中间一档 */
    pastColor: Color,
    /** 当前行：三档里最深的一档 */
    curColor: Color,
    /** 当前行里已经扫过的那一截：同色系再深一档 */
    sweepColor: Color,
    /** 当前句进度，只有当前句会读它；由 [BigTranscript] 里唯一那根计时器写 */
    sweep: State<Float>,
    onClick: () -> Unit,
) {
    val baseState = animateColorAsState(
        when (state) {
            2 -> curColor
            1 -> pastColor
            else -> unreadColor
        },
        tween(320),
        label = "trBase",
    )
    val fillState = animateFloatAsState(if (state == 2) 1f else 0f, tween(320), label = "trFill")
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    ) {
        val widthPx = constraints.maxWidth
        val layout = remember(text, widthPx, measurer) {
            measurer.measure(
                text = AnnotatedString(text),
                style = TranscriptTextStyle,
                constraints = Constraints(maxWidth = widthPx.coerceAtLeast(1)),
            )
        }
        val h = with(density) { layout.size.height.toDp() }
        Box(
            Modifier
                .fillMaxWidth()
                .height(h)
                .drawBehind {
                    drawText(layout, color = baseState.value)
                    val fa = fillState.value
                    if (fa > 0.004f) {
                        // 已读行：整行填满（填充层同时淡出到 0，淡完就只留底色一层）
                        val p = if (state == 2) sweep.value else 1f
                        if (p > 0.002f) {
                            clipPath(karaokeClip(layout, p)) {
                                drawText(layout, color = sweepColor.copy(alpha = sweepColor.alpha * fa))
                            }
                        }
                    }
                },
        )
    }
}

/**
 * 全屏详情用的「大字稿」：29sp（原小字稿的 2.6 倍），整列滚动，当前句实色、其余淡化。
 * 当前句变化时把这一句滚到屏幕偏上 30% 的位置，读起来是持续往上走，而不是整屏跳。
 */
@Composable
private fun BigTranscript(
    transcript: TranscriptUi?,
    positionMs: Long,
    accent: Color,
    playing: Boolean,
    speed: Float,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val x = Xyz
    val lines = (transcript as? TranscriptUi.Ready)?.lines
    if (lines.isNullOrEmpty()) return
    // 配色口径（按用户定的）：只有「已读」用专辑色，未读行和当前行的未读部分都是中性灰，只差深浅。
    //   · readColor   —— 已读：专辑色（深色底纯专辑色只有 1.6:1，先往白里提一档）
    //   · pastColor   —— 已读完的行：专辑色 70%
    //   · unreadColor —— 还没读到的行：浅灰
    //   · curColor    —— 当前行的未读部分：深一点的灰（换句时 320ms 渐变过来）
    //   · sweepColor  —— 当前行已经扫过的那一截：专辑色实色
    val readColor = remember(accent, x.bg) {
        if (x.bg.luminance() < 0.5f) lerp(accent, Color.White, 0.45f) else accent
    }
    val pastColor = remember(readColor) { readColor.copy(alpha = 0.7f) }
    val unreadColor = remember(x.sub) { x.sub.copy(alpha = 0.42f) }
    val curColor = remember(x.text) { x.text.copy(alpha = 0.70f) }
    val sweepColor = readColor
    // 位置每 500ms 才跳一次，但只有「换句」才影响画面。
    // rememberUpdatedState + derivedStateOf：位置 tick 不再穿透到列表，cur 值不变就没人重组。
    val pos = androidx.compose.runtime.rememberUpdatedState(positionMs)
    val playingS = androidx.compose.runtime.rememberUpdatedState(playing)
    val speedS = androidx.compose.runtime.rememberUpdatedState(speed)
    val curState = remember(lines) { androidx.compose.runtime.derivedStateOf { currentLine(lines, pos.value) } }
    val cur by curState

    // 全表唯一的色条计时器：33ms 推进「当前句进度」（ZEGO 歌词组件同为 30ms）。
    // 只有当前行在 draw 里读 sweep，所以每次推进只重绘一行，不重组任何一行。
    val sweep = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val anchorPos = remember { androidx.compose.runtime.mutableLongStateOf(positionMs) }
    val anchorAt = remember { androidx.compose.runtime.mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(positionMs) {
        anchorPos.longValue = positionMs
        anchorAt.longValue = SystemClock.elapsedRealtime()
    }
    LaunchedEffect(lines) {
        while (true) {
            val c = curState.value
            val start = lines.getOrNull(c)?.startMs ?: 0L
            val end = lines.getOrNull(c + 1)?.startMs ?: (start + 4000L)
            val span = (end - start).coerceAtLeast(600L)
            val advance = if (playingS.value) {
                ((SystemClock.elapsedRealtime() - anchorAt.longValue) * speedS.value.coerceIn(0.25f, 3f)).toLong()
            } else 0L
            // 扫色跟读的进度补偿：实测色条普遍比人声慢约 0.5s（一句约 7s → 约慢 7%）。
            // 把「已过时间 / 本句时长」乘 1.07，等于让扫色速度整体快 7%：句子结束前 ~0.5s 就追平，
            // 之后被 clamp 停在 1，不会溢到下一句；换句时进度从 0 重新起，误差不累积。
            val p = (((anchorPos.longValue + advance - start).toFloat() / span) * SWEEP_LEAD).coerceIn(0f, 1f)
            if (p != sweep.floatValue) sweep.floatValue = p
            kotlinx.coroutines.delay(33)
        }
    }
    // 句子时间轴当 key：换集/回滚时状态跟着句子走，不会按 index 错位复用
    val rowKeys = remember(lines) {
        val out = ArrayList<Long>(lines.size)
        var last = Long.MIN_VALUE
        for (l in lines) {
            val k = if (l.startMs > last) l.startMs else last + 1L
            out.add(k)
            last = k
        }
        out
    }
    // 打开就在当前播放位置，不演「从第 0 句滚下来」。
    // 成熟口径（微信、Telegram、Apple Music 歌词都是这一套）：
    //   ① initialFirstVisibleItemIndex 让首帧 layout 就落在当前句；
    //   ② 视口高度要等一次真实 layout 才知道，所以再用一次「无动画 scrollToItem」
    //      把「当前句置于视口 30% 处」这个偏置补上（scrollToItem 是跳变，不是动画）；
    //   ③ 两者都发生在第一帧可见之前，用户看不到任何滚动。
    // 之后换句才走 animateScrollToItem（有动画的跟随）。
    val firstCur = remember(lines) {
        currentLine(lines, pos.value).coerceIn(0, lines.lastIndex)
    }
    val state = androidx.compose.foundation.lazy.rememberLazyListState(
        initialFirstVisibleItemIndex = firstCur,
    )
    var positioned by remember(lines) { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(lines) {
        // 首次组合时 layoutInfo.viewportSize 还是 0，等一帧
        var tries = 0
        var vp = state.layoutInfo.viewportSize.height
        while (vp <= 0 && tries < 12) {
            kotlinx.coroutines.delay(8)
            vp = state.layoutInfo.viewportSize.height
            tries++
        }
        if (vp > 0) state.scrollToItem(firstCur, -(vp * 0.30f).toInt())
        positioned = true
    }
    LaunchedEffect(cur) {
        if (positioned && cur >= 0 && cur != firstCur) {
            val vp = state.layoutInfo.viewportSize.height
            state.animateScrollToItem(
                index = cur.coerceIn(0, lines.lastIndex),
                scrollOffset = -(vp * 0.30f).toInt(),
            )
        }
    }
    Box(modifier) {
    androidx.compose.foundation.lazy.LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 28.dp),
    ) {
        itemsIndexed(lines, key = { i, _ -> rowKeys[i] }) { i, line ->
            // 三档：还没读到的浅灰 → 读过的中灰 → 正在读的深灰（扫过的那一截再深一档）
            TranscriptRow(
                text = line.text,
                state = when {
                    i == cur -> 2
                    i < cur -> 1
                    else -> 0
                },
                unreadColor = unreadColor,
                pastColor = pastColor,
                curColor = curColor,
                sweepColor = sweepColor,
                sweep = sweep,
                onClick = { onSeek(line.startMs) },
            )
        }
    }
    // 上下各一层「背景色 → 透明」的渐隐，句子进出可视区时融进背景，而不是被硬切开
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(40.dp)
            .background(Brush.verticalGradient(listOf(Xyz.bg, Xyz.bg.copy(alpha = 0f)))),
    )
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(44.dp)
            .background(Brush.verticalGradient(listOf(Xyz.bg.copy(alpha = 0f), Xyz.bg))),
    )
    }
}

/**
 * 底排三键的「形变」：小卡里是「i 贴左 · 播放列表居中 · 倍速贴右」，
 * 展开后整组收拢到左边、彼此间距不变（12dp）。用实测宽度算两个端点位置再按 p 插值，
 * 这样看到的是三个控件真的在移动，而不是换了一套 Row。
 */
@Composable
private fun BottomRowMorph(
    p: Float,
    /** 抽屉展开系数：详情页里（dw→1）整组底排按剩余宽度居中，卡片态仍贴边 */
    dw: Float,
    queueSize: Int,
    speed: Float,
    enabled: Boolean,
    onInfo: () -> Unit,
    onQueue: () -> Unit,
    onCycle: () -> Unit,
    onPick: (Float) -> Unit,
) {
    val x = Xyz
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().height(52.dp)) {
        val w = maxWidth
        var pillW by remember { mutableStateOf(150.dp) }
        var speedW by remember { mutableStateOf(80.dp) }
        val iW = 48.dp
        val gap = 12.dp
        // 小卡端点：居中 / 贴右；展开端点：紧跟 i 之后、间距 12dp
        val pillStart = (w - pillW) / 2f
        val pillEnd = iW + gap
        val speedStart = w - speedW
        val speedEnd = iW + gap + pillW + gap
        val pillX = androidx.compose.ui.unit.lerp(pillStart, pillEnd, p)
        val speedX = androidx.compose.ui.unit.lerp(speedStart, speedEnd, p)
        // 详情页：整组（i + 播放列表 + 倍速）按剩下这段宽度的中点居中
        val groupW = iW + gap + pillW + gap + speedW
        val shift = (w - groupW) / 2 * (p * dw)

        Box(Modifier.align(Alignment.CenterStart).offset(x = shift)) {
            GhostIcon(
                androidx.compose.ui.res.painterResource(com.ryan.xyzcar.R.drawable.ic_info_line),
                "单集详情", 42.dp, enabled, x.warm,
            ) { onInfo() }
        }
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = pillX + shift)
                .onGloballyPositioned {
                    val now = with(density) { it.size.width.toDp() }
                    if (kotlin.math.abs((now - pillW).value) > 1f) pillW = now
                },
        ) {
            QueuePill(queueSize, enabled, x.warm, x.warmFill, x.warmBorder) { onQueue() }
        }
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = speedX + shift)
                .onGloballyPositioned {
                    val now = with(density) { it.size.width.toDp() }
                    if (kotlin.math.abs((now - speedW).value) > 1f) speedW = now
                },
        ) {
            SpeedPill(
                speed = speed,
                fg = x.warm,
                bg = x.warmFill,
                border = x.warmBorder,
                speeds = com.ryan.xyzcar.player.PlayerConnection.SPEEDS,
                onCycle = onCycle,
                onPick = onPick,
            )
        }
    }
}


/**
 * 一行滚动文稿：当前句 + 下一句，字号小、无背景、纯灰。
 * 长句自动换行（当前句最多两行），点当前句跳到这句开头。
 */
@Composable
private fun TranscriptPeek(transcript: TranscriptUi?, positionMs: Long, modifier: Modifier = Modifier) {
    val x = Xyz
    val lines = (transcript as? TranscriptUi.Ready)?.lines
    val current = remember(lines, positionMs) { lines?.let { currentLine(it, positionMs) } ?: -1 }
    val idx = remember(current) { if (current < 0) 0 else current }
    val body = MaterialTheme.typography.bodySmall
    val peek = body.copy(fontSize = 11.sp, lineHeight = 15.sp)
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        when {
            lines == null || lines.isEmpty() -> Unit
            idx >= lines.size -> Unit
            else -> {
                // 逐句滚动：新的一句从下方滑入、旧句向上滑出（像稿件在往上走），配一点淡入淡出
                AnimatedContent(
                    targetState = idx,
                    contentKey = { it },
                    transitionSpec = {
                        (slideInVertically(tween(420)) { h -> h } + fadeIn(tween(320)))
                            .togetherWith(slideOutVertically(tween(320)) { h -> -h } + fadeOut(tween(220)))
                    },
                    label = "peekLine",
                ) { i ->
                    val at = i.coerceIn(0, lines.size - 1)
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            lines[at].text,
                            style = peek,
                            color = x.text.copy(alpha = 0.72f),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (at + 1 < lines.size) {
                            Text(
                                lines[at + 1].text,
                                style = peek,
                                color = x.sub.copy(alpha = 0.72f),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 进度条：照原图那根「整条圆角长条」。
 * 条内本身不带颜色，只是一层很淡的浅色蒙版；已播段再叠一层专辑色，
 * 从起点几乎透明渐变到指针处最实（最高约 20%），越靠指针越暗一点。
 */
@Composable
internal fun GradientSeekBar(
    progress: Float,
    enabled: Boolean,
    accent: Color,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val darkMode = Xyz.dark
    val shown by animateFloatAsState(dragging ?: progress.coerceIn(0f, 1f), tween(if (dragging != null) 0 else 420), label = "cardSeek")
    Box(
        modifier
            .height(Dims.progressHit)
            .semantics { contentDescription = "播放进度" }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { o -> onSeekFraction((o.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let { onSeekFraction(it) }; dragging = null },
                    onDragCancel = { dragging = null },
                ) { change, _ -> dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val h = 24.dp.toPx()
            val y = (size.height - h) / 2
            val r = CornerRadius(h / 2)
            // 蒙版：浅色模式下是比卡面亮一点的浅蒙版；深色模式下要反过来，用很淡的亮色蒙版
            drawRoundRect(
                if (darkMode) Color(0x1FFFFFFF) else Color(0xA8FFFFFF),
                Offset(0f, y), Size(size.width, h), r,
            )
            // 已播：专辑色叠加，透明度从 0 → 20%（指针处最实，也就是用户说的“最高约 20%”）
            val w = size.width * shown
            if (w > 0.5f) {
                drawRoundRect(
                    Brush.horizontalGradient(
                        listOf(accent.copy(alpha = 0.02f), accent.copy(alpha = 0.20f)),
                        startX = 0f, endX = w,
                    ),
                    Offset(0f, y), Size(w, h), r,
                )
            }
            // 指针：一道专辑色细竖条，比条身高一点，拖动时加粗
            if (enabled) {
                val px = (size.width * shown).coerceIn(h / 2, size.width - h / 2)
                val pw = if (dragging != null) 5.dp.toPx() else 4.dp.toPx()
                drawRoundRect(
                    accent.copy(alpha = 0.9f),
                    Offset(px - pw / 2, y - 5.dp.toPx()), Size(pw, h + 10.dp.toPx()),
                    CornerRadius(pw / 2),
                )
            }
        }
    }
}

/**
 * 回退 15 / 前进 30：现成图标集 Solar 的圆环+箭头（ic_seek_ring_*），数字用细字重的文字压在上面，
 * 这样数字可以调细，而圆环能在触发时整圈转一下（数字不跟着转）。
 */
@Composable
internal fun SkipIcon(forward: Boolean, seconds: Int, size: Dp, enabled: Boolean, tint: Color, onClick: () -> Unit) {
    val spin = remember { Animatable(0f) }
    var taps by remember { mutableStateOf(0) }
    LaunchedEffect(taps) {
        if (taps > 0) {
            spin.snapTo(0f)
            // 圆环+箭头整圈转完（顺时针=前进，逆时针=回退），转完正好回到原位
            spin.animateTo(
                targetValue = if (forward) 360f else -360f,
                animationSpec = tween(durationMillis = 560, easing = FastOutSlowInEasing),
            )
        }
    }
    val fg = if (enabled) tint else tint.copy(alpha = 0.3f)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(Dims.touch)).clip(CircleShape)
            .semantics { contentDescription = if (forward) "前进 $seconds 秒" else "回退 $seconds 秒" }
            .pressable(enabled, pressedScale = 0.88f) { taps++; onClick() },
    ) {
        Icon(
            androidx.compose.ui.res.painterResource(
                if (forward) com.ryan.xyzcar.R.drawable.ic_seek_ring_fwd else com.ryan.xyzcar.R.drawable.ic_seek_ring_back
            ),
            null,
            tint = fg,
            modifier = Modifier
                .size(size)
                .graphicsLayer { rotationZ = spin.value },
        )
        Text(
            "$seconds",
            color = fg,
            fontSize = (size.value * 0.35f).sp,
            lineHeight = (size.value * 0.35f).sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.sp,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
            style = NumberStyle,
        )
    }
}

/** 播放/暂停：奶白玻璃圆，和原来左列的播放键同一质感 */
@Composable
internal fun MainPlayButton(playing: Boolean, buffering: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val x = Xyz
    val ink = x.warm
    val shape = CircleShape
    // 粘滞：拖动进度、回退/前进、点文稿引发的短暂缓冲不弹转圈，持续 700ms 还没起来才显示；
    // 暂停态即便在预加载也不弹（那是后台预取，不是用户点的加载）
    var showLoading by remember { mutableStateOf(false) }
    LaunchedEffect(buffering, playing) {
        if (buffering && playing) {
            kotlinx.coroutines.delay(700)
            showLoading = true
        } else {
            showLoading = false
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(60.dp)
            .shadow(5.dp, shape, clip = false, ambientColor = Color(0x0A000000), spotColor = Color(0x14000000))
            .clip(shape)
            .background(if (enabled) x.controlFill else x.controlFill.copy(alpha = 0.35f))
            .border(1.dp, x.controlBorder, shape)
            .pressable(enabled, pressedScale = 0.9f) { onClick() },
    ) {
        Crossfade(if (showLoading && enabled) null else playing, animationSpec = tween(200), label = "albumPlay") { s ->
            when {
                s == null -> CircularProgressIndicator(Modifier.size(26.dp), color = ink, strokeWidth = 3.dp)
                // 原图标不动，只把两者尺寸统一（原来 30/34 来回变，切换时看着像位移）
                s -> Icon(McIcons.pause, "暂停", tint = ink, modifier = Modifier.size(32.dp))
                else -> Icon(McIcons.play, "播放", tint = ink, modifier = Modifier.size(32.dp))
            }
        }
    }
}

@Composable
internal fun GhostIcon(icon: Painter, description: String, size: Dp, enabled: Boolean, tint: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(Dims.touch)).clip(CircleShape)
            .semantics { contentDescription = description }
            .pressable(enabled, pressedScale = 0.9f) { onClick() },
    ) {
        Icon(icon, null, tint = if (enabled) tint else tint.copy(alpha = 0.3f), modifier = Modifier.size(size * 0.62f))
    }
}

/** 播放列表：照原图那样「图标 + 文字 + 胶囊底」，图标仍用我们自己的那一枚 */
@Composable
internal fun QueuePill(queueSize: Int, enabled: Boolean, fg: Color, bg: Color, border: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(Dims.radiusPill))
            .background(bg)
            .border(1.dp, border.copy(alpha = 0.22f), RoundedCornerShape(Dims.radiusPill))
            .pressable(enabled, pressedScale = 0.94f) { onClick() }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(McIcons.queue, null, tint = fg, modifier = Modifier.size(22.dp))
        Text("播放列表", color = fg, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, maxLines = 1)
        if (queueSize > 0) {
            Text(
                "$queueSize", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(CircleShape).background(border).padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

/** 倍速：点一下按顺序轮换；长按弹出一条并排的倍速选择（贴在这颗按钮上方） */
@Composable
internal fun SpeedPill(
    speed: Float,
    fg: Color,
    bg: Color,
    border: Color,
    speeds: List<Float>,
    onCycle: () -> Unit,
    onPick: (Float) -> Unit,
) {
    val x = Xyz
    var menuOpen by remember { mutableStateOf(false) }    // 弹窗窗口是否挂着
    var closing by remember { mutableStateOf(false) }
    val menuAnim = remember { Animatable(0f) }
    var pillRect by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    // 挂上窗口后从 0 淡入放大到 1
    LaunchedEffect(menuOpen) {
        if (menuOpen) {
            menuAnim.snapTo(0f)
            menuAnim.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
        }
    }
    fun label(s: Float) = (if (s % 1f == 0f) "%.1f".format(s) else "%.2f".format(s).trimEnd('0')) + "x"

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // 竖排、整行可点的大按钮。注意：Popup 是独立窗口，不继承全局 ×2 density（下面已补），
    // 所以这里的 dp 就是真实观感尺寸，不用再翻倍。
    val menuW = 110.dp
    val menuRowH = 29.dp

    Box(
        contentAlignment = Alignment.CenterEnd,
        modifier = Modifier.onGloballyPositioned { pillRect = it.boundsInWindow() },
    ) {
        Row(
            Modifier
                .height(44.dp)
                .clip(RoundedCornerShape(Dims.radiusPill))
                .background(if (speed != 1f) bg else Color.Transparent)
                .border(1.dp, if (speed != 1f) border.copy(alpha = 0.28f) else Color.Transparent, RoundedCornerShape(Dims.radiusPill))
                .semantics { contentDescription = "倍速，长按可选" }
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onCycle() }, onLongPress = { menuOpen = true })
                }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedContent(speed, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) }, label = "speedPill") { s ->
                Text(
                    label(s),
                    color = fg, style = MaterialTheme.typography.labelLarge.merge(NumberStyle), fontWeight = FontWeight.Medium,
                    maxLines = 1, softWrap = false,
                )
            }
        }

        if (menuOpen) {
            val gapPx = with(density) { 8.dp.toPx() }.toInt()
            // 关闭 = 先播退场动画，动画播完再撤窗口
            fun closeMenu() {
                if (closing) return
                closing = true
                scope.launch {
                    menuAnim.animateTo(0f, tween(150))
                    menuOpen = false
                    closing = false
                }
            }
            Popup(
                popupPositionProvider = remember { AboveAnchorPopup(gapPx) },
                onDismissRequest = { closeMenu() },
                properties = PopupProperties(focusable = true),
            ) {
                // Popup 是独立窗口，不会继承 App 全局 ×2 的 density，这里手动补上，否则内部永远小一号
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
                Column(
                    Modifier
                        .width(menuW)
                        // 用 graphicsLayer 做缩放/淡入淡出：内容尺寸始终等于最终尺寸，弹窗不会先以 0 尺寸出现后被误判“点在外面”
                        .graphicsLayer {
                            val p = menuAnim.value
                            alpha = p
                            scaleX = 0.86f + 0.14f * p
                            scaleY = 0.86f + 0.14f * p
                            transformOrigin = TransformOrigin(1f, 1f)
                        }
                        .shadow(3.dp, RoundedCornerShape(14.dp), ambientColor = Color(0x06000000), spotColor = Color(0x0A000000))
                        .clip(RoundedCornerShape(14.dp))
                        .background(x.menuBg)
                        .border(1.dp, x.menuBorder, RoundedCornerShape(14.dp))
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    speeds.forEach { s ->
                        val on = kotlin.math.abs(s - speed) < 0.01f
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(menuRowH)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (on) bg else Color.Transparent)
                                .clickable { onPick(s); closeMenu() },
                        ) {
                            Text(
                                label(s),
                                style = MaterialTheme.typography.labelLarge.merge(NumberStyle),
                                color = if (on) fg else Xyz.text.copy(alpha = 0.75f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1, softWrap = false,
                            )
                        }
                    }
                }
                }
            }
        }
    }
}

/** 弹层贴在这颗按钮的正上方、右端对齐（菜单比按钮宽，往左展开） */
private class AboveAnchorPopup(private val gapPx: Int) : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect,
        windowSize: androidx.compose.ui.unit.IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        popupContentSize: androidx.compose.ui.unit.IntSize,
    ): androidx.compose.ui.unit.IntOffset {
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(0)
        return androidx.compose.ui.unit.IntOffset(x, y)
    }
}

/* ---------------- 原样保留的部分 ---------------- */

/** 侧栏问候语：按本机小时数取，一分钟刷新一次（跨点自动换，比如 11:59 → 12:00 变「中午好」）。 */
@Composable
internal fun greeting(): String {
    var hour by remember { mutableStateOf(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        }
    }
    return when (hour) {
        in 5..8 -> "早上好"
        in 9..11 -> "上午好"
        in 12..13 -> "中午好"
        in 14..17 -> "下午好"
        in 18..23 -> "晚上好"
        else -> "夜深了"
    }
}

/** 黑胶唱片：播放时匀速旋转，暂停停在当前角度。详情页头图共用 */
@Composable
internal fun Vinyl(url: String, title: String, colorHex: String?, playing: Boolean, discSize: Dp) {
    val rot = remember { Animatable(0f) }
    // 20 秒一圈，接近真实唱片的慢转
    LaunchedEffect(playing) {
        if (playing) {
            while (true) {
                rot.animateTo(rot.value + 360f, tween(20000, easing = LinearEasing))
            }
        }
    }
    val label = discSize * 0.36f

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(discSize).graphicsLayer { rotationZ = rot.value },
    ) {
        // 盘面
        Box(Modifier.fillMaxSize().clip(CircleShape).background(Color(0xFF121316)))
        // 纹路 + 边缘高光
        Canvas(Modifier.size(discSize)) {
            val r = size.minDimension / 2f
            repeat(12) { i ->
                drawCircle(
                    color = Color(0x1FFFFFFF),
                    radius = r * (0.66f + i * 0.028f),
                    style = Stroke(width = 1f),
                )
            }
            drawArc(
                brush = Brush.sweepGradient(listOf(Color(0x33FFFFFF), Color(0x00FFFFFF), Color(0x33FFFFFF))),
                startAngle = 0f, sweepAngle = 360f, useCenter = false,
                topLeft = Offset(size.width * 0.03f, size.height * 0.03f),
                size = Size(size.width * 0.94f, size.height * 0.94f),
                style = Stroke(width = size.minDimension * 0.06f),
            )
        }
        // 封面圆裁（唱片中心标签）
        Cover(url, label, title = title, radius = label / 2)
        // 中心孔
        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF0A0B0D)))
    }
}

/**
 * 唱针：金属悬臂从右上伸入压在盘面右上角。
 * 画在唱片之上、不参与旋转。比例按唱片直径算，跟着 discSize 缩放。
 */
@Composable
private fun Tonearm(discSize: Dp) {
    Canvas(Modifier.size(discSize)) {
        val d = size.minDimension
        val pivot = Offset(d * 0.94f, d * 0.06f)
        val head = Offset(d * 0.62f, d * 0.38f)

        // 悬臂投影
        drawLine(Color(0x55000000), pivot, head, strokeWidth = d * 0.030f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        // 悬臂本体（浅金属色）
        drawLine(Color(0xFFD7DCE4), pivot, head, strokeWidth = d * 0.022f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        // 高光
        drawLine(Color(0xFFFFFFFF), pivot.copy(x = pivot.x - d * 0.004f), head.copy(x = head.x - d * 0.004f), strokeWidth = d * 0.007f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        // 支点
        drawCircle(Color(0xFF9AA1AC), radius = d * 0.045f, center = pivot)
        drawCircle(Color(0xFFE9EDF3), radius = d * 0.026f, center = pivot)
        // 唱头
        drawRoundRect(
            color = Color(0xFFDFE4EA),
            topLeft = Offset(head.x - d * 0.030f, head.y - d * 0.018f),
            size = Size(d * 0.075f, d * 0.055f),
            cornerRadius = CornerRadius(d * 0.02f),
        )
        drawRoundRect(
            color = Color(0xFF8E96A3),
            topLeft = Offset(head.x - d * 0.026f, head.y + d * 0.022f),
            size = Size(d * 0.067f, d * 0.018f),
            cornerRadius = CornerRadius(d * 0.008f),
        )
    }
}
