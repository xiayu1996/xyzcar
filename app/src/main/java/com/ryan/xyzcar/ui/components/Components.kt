package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.theme.Chroma
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.parseHex
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter

/** 仅截图测试用，离线按 URL 提供封面；App 里始终为 null */
val LocalCoverOverride = androidx.compose.runtime.staticCompositionLocalOf<((String) -> androidx.compose.ui.graphics.ImageBitmap?)?> { null }

/**
 * 组件层已按 A07「应用商店」蓝本重写（WT 皮肤体系）：
 * 无强投影、圆角矩形 + 胶囊二选一、层级靠底色与透明度表达。
 * 对外 API 保持不变，页面代码不需要改就能拿到整套新视觉。
 */
@Composable
fun Modifier.pressable(
    enabled: Boolean = true,
    role: Role = Role.Button,
    pressedScale: Float = 0.96f,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) pressedScale else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "press",
    )
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        // 全局关掉水波纹：媒体中心没有 ripple 反馈，靠轻微缩放（pressedScale）表达按下
        .clickable(source, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/**
 * 卡片 = 半透明白「玻璃」+ 大圆角 + 极轻的外投影 + 1px 高光描边。
 * 媒体中心的内容卡不是纯白实心：是浅色半透明玻璃，靠下面的暖白底透上来，
 * 边缘再压一道更亮的白描边（玻璃的高光边），所以在同一色系里也能分出层次。
 */
fun Modifier.card(shape: Shape, bg: Color, shadow: Color, border: Color?, elevation: Dp = 3.dp): Modifier =
    this
        .shadow(elevation, shape, clip = false, ambientColor = Color(0x08000000), spotColor = Color(0x0D000000))
        .clip(shape)
        .background(bg)
        .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)

@Composable
fun Cover(url: String, size: Dp, modifier: Modifier = Modifier, title: String = "", color: ThemeColor? = null, radius: Dp? = null) {
    // 商店封面圆角很小（约 8px / 96px 图），不用大圆角
    val shape = RoundedCornerShape(radius ?: (size.value * 0.06f).coerceAtLeast(4f).dp)
    val x = Xyz
    val tint = color?.original?.let(::parseHex) ?: x.fill
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(tint),
    ) {
        if (url.isEmpty() && title.isNotEmpty()) {
            Text(
                title.take(1),
                color = if (tint.luminance() > 0.5f) Color(0xCC171834) else Color.White.copy(alpha = 0.92f),
                fontSize = (size.value * 0.42f).sp,
                fontWeight = FontWeight.Black,
            )
        }
        if (url.isNotEmpty()) {
            val override = LocalCoverOverride.current?.invoke(url)
            if (override != null) {
                androidx.compose.foundation.Image(override, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/** 圆形图标按钮：直径 96px（车机触控最小），无阴影 */
@Composable
fun RoundIconButton(
    icon: Painter,
    description: String,
    size: Dp = Dims.touch,
    primary: Boolean = false,
    enabled: Boolean = true,
    plain: Boolean = false,
    tinted: Boolean = false,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val x = Xyz
    val cs = MaterialTheme.colorScheme
    val bg = when {
        primary -> cs.primary
        plain -> Color.Transparent
        tinted -> x.accentFill
        else -> x.fill
    }
    val fg = tint ?: when {
        primary -> cs.onPrimary
        tinted -> cs.primary
        else -> x.text
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(Dims.touch))
            .clip(CircleShape)
            .background(bg)
            .pressable(enabled, pressedScale = 0.9f, onClick = onClick),
    ) {
        Icon(icon, contentDescription = description, tint = if (enabled) fg else fg.copy(alpha = 0.3f), modifier = Modifier.size(size * if (plain) 0.6f else 0.46f))
    }
}

@Composable
fun PlayButton(
    playing: Boolean,
    progress: Float?,
    onClick: () -> Unit,
    size: Dp = Dims.touch,
    enabled: Boolean = true,
    description: String = if (playing) "暂停" else "播放",
) {
    val x = Xyz
    val accent = MaterialTheme.colorScheme.primary
    val p by animateFloatAsState(progress ?: 0f, tween(600), label = "ring")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(Dims.touch))
            .alpha(if (enabled) 1f else 0.4f)
            .pressable(enabled, pressedScale = 0.88f, onClick = onClick),
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(x.card).border(1.dp, x.line, CircleShape))
        if (progress != null && progress > 0f) {
            Canvas(Modifier.size(size - 6.dp).rotate(-90f)) {
                val w = 3.5.dp.toPx()
                drawArc(accent.copy(alpha = 0.18f), 0f, 360f, false, style = Stroke(w))
                drawArc(accent, 0f, 360f * p.coerceIn(0f, 1f), false, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        androidx.compose.animation.Crossfade(playing, animationSpec = tween(200), label = "playIcon") { isPlaying ->
            Icon(
                if (isPlaying) McIcons.pause else McIcons.play,
                contentDescription = description, tint = accent, modifier = Modifier.size(size * 0.46f),
            )
        }
    }
}

/**
 * 主按钮 = WT 标准按钮（不是"换个颜色的圆角矩形"）：
 *  - 高 100px（wt_btn_big_btn_height），圆角 40px（wt_btn_default_radius）
 *  - 填充是**品牌蓝→青渐变色 9-patch**（wt_primary_btn_bg_color_normal_start #2A75FE → _end #12C5FC），白字
 *  - 次态 = 描边按钮（透明/卡面底 + 1px 边 + 主色字，wt_outlined_btn）
 *  - 强调 = 淡蓝底 + 品牌蓝字（text button / contained 轻量档）
 */
@Composable
fun BigButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
    tinted: Boolean = false,
    icon: Painter? = null,
    onClick: () -> Unit,
) {
    val x = Xyz
    val shape = RoundedCornerShape(Dims.radius)
    // 可点的按钮一律走品牌色（logo 星球蓝→青）；暖灰（棕）只留给真正不可点的状态
    val fg = when {
        tinted -> x.brandInk
        secondary -> x.text
        else -> Color.White
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .heightIn(min = Dims.btn)
            .clip(shape)
            .then(
                when {
                    tinted -> Modifier.background(x.brandFill, shape)
                    secondary -> Modifier.background(x.card, shape)
                    // 主按钮：可点 = 品牌渐变；不可点才退回暖灰渐变
                    enabled -> Modifier.background(Brush.horizontalGradient(listOf(x.brand, x.brand2)), shape)
                    else -> Modifier.background(Brush.horizontalGradient(listOf(x.accent, x.accent2)), shape)
                },
            )
            .then(
                when {
                    secondary -> Modifier.border(1.dp, x.border, shape)
                    tinted -> Modifier.border(1.dp, x.brand.copy(alpha = 0.22f), shape)
                    else -> Modifier
                },
            )
            .pressable(enabled) { onClick() }
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = Dims.gapLarge),
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(Dims.gapSmall))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
    }
}

/** 主题色 chip：商店 chips_big 圆角 40px、小按钮高 84px */
@Composable
fun ColorChip(text: String, chroma: Chroma, icon: Painter? = null, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = Dims.btnSmall)
            .clip(RoundedCornerShape(Dims.radius))
            .background(chroma.bg)
            .border(1.dp, chroma.border, RoundedCornerShape(Dims.radius))
            .pressable { onClick() }
            .padding(horizontal = 22.dp),
    ) {
        if (icon != null) {
            Icon(icon, null, tint = chroma.fg, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = chroma.fg, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** 筛选 chip：圆角 40px、高 84px。跟顶部 tab 同一套弱化规则：选中淡玻璃，未选无底 */
@Composable
fun Chip(text: String, selected: Boolean = false, icon: Painter? = null, onClick: () -> Unit) {
    val x = Xyz
    val bg by animateColorAsState(if (selected) Color(0x66FFFFFF) else Color(0x00FFFFFF), tween(250), label = "chipBg")
    val fg by animateColorAsState(if (selected) x.text else x.sub, tween(250), label = "chipFg")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = Dims.btnSmall)
            .clip(RoundedCornerShape(Dims.radius))
            .background(bg)
            .then(if (selected) Modifier.border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(Dims.radius)) else Modifier)
            .pressable(role = Role.RadioButton) { onClick() }
            .padding(horizontal = 26.dp),
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

/**
 * 页面顶栏 = 商店式：固定高 160px、左右留 48px、标题 44px(headline2)、右侧 96px 图标位，
 * 底色与页面同色、不加分割线（商店顶栏靠留白分界，不画线）。见 activity_main + layout_app_title_bar。
 */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dims.padShop),
        modifier = Modifier.fillMaxWidth().height(Dims.topbar),
    ) {
        if (onBack != null) RoundIconButton(McIcons.back, "返回", plain = true, onClick = onBack)
        Text(
            title,
            style = MaterialTheme.typography.headlineMedium,
            color = Xyz.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

/**
 * 区块标题行 = 商店式：左侧 44px 主色标题，右侧「更多 + 48px 箭头」，
 * 对应 fragment_app 里 TextView + ImageView 48×48 的组合。
 */
@Composable
fun SectionTitle(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = Dims.gapLarge, bottom = Dims.gapSmall),
    ) {
        Text(text, style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.heightIn(min = Dims.touch).clip(RoundedCornerShape(Dims.radiusSmall))
                    .pressable { onAction() }.padding(start = Dims.gapSmall),
            ) {
                Text(action, style = MaterialTheme.typography.labelMedium, color = Xyz.sub)
                Spacer(Modifier.width(4.dp))
                Icon(McIcons.forward, null, tint = Xyz.sub, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/** [phase] 只用来区分状态，内容照常读最新数据 */
@Composable
fun Swap(phase: Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    androidx.compose.animation.AnimatedContent(
        phase, modifier,
        transitionSpec = {
            androidx.compose.animation.fadeIn(tween(280)) togetherWith androidx.compose.animation.fadeOut(tween(160))
        },
        label = "swap",
    ) { content(it) }
}

fun loadPhase(loading: Boolean, error: Boolean, empty: Boolean): Int = when {
    loading -> 0
    error -> 1
    empty -> 2
    else -> 3
}

fun highlight(text: String, words: List<String>, color: Color): AnnotatedString = buildAnnotatedString {
    if (words.isEmpty()) { append(text); return@buildAnnotatedString }
    val re = Regex(words.filter { it.isNotBlank() }.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
    var last = 0
    re.findAll(text).forEach { m ->
        append(text.substring(last, m.range.first))
        withStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold)) { append(m.value) }
        last = m.range.last + 1
    }
    append(text.substring(last))
}

/** second 为 true 时用强调色（在听） */
fun episodeMeta(ep: Episode, showPodcast: Boolean, showDate: Boolean = true): Pair<String, Boolean> {
    if (ep.paid) return "付费单集 · 暂不支持播放" to false
    val listening = ep.progressSec > 0 && ep.durationSec > 0 && ep.progressSec < ep.durationSec - 30 && !ep.finished
    if (listening) return "在听 · 剩 ${Fmt.minutes(ep.durationSec - ep.progressSec)}" to true
    val done = ep.finished || (ep.durationSec > 0 && ep.progressSec >= ep.durationSec - 30)
    return listOfNotNull(
        ep.podcastTitle.takeIf { showPodcast && it.isNotEmpty() },
        Fmt.minutes(ep.durationSec).takeIf { it.isNotEmpty() },
        Fmt.date(ep.pubDate).takeIf { showDate && it.isNotEmpty() },
        "已听完".takeIf { done },
    ).joinToString(" · ") to false
}

/**
 * 单集行 = 商店列表项骨架（item_app_list）：白底整行、无圆角、行底 1px 分割，
 * 图标 120px(iv_app_w_h)、内边距 24px(iv_app_margin)、标题右移 16px(tv_app_title_margin_start)、
 * 行高 160px；连续多行自然拼成一整块白卡，与商店应用列表一致。
 *
 * 交互：**整行没有播放键了**——点一下直接播（付费集除外）；点正在播的那一行才进单集详情。
 * `index` 给节目详情页的选集列表用位次（1、2、3…）顶掉原来播放键的位置。
 */
@Composable
fun EpisodeRow(
    ep: Episode,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onEnqueue: (() -> Unit)? = null,
    showPodcast: Boolean = true,
    playing: Boolean = false,
    index: Int? = null,
    highlightWords: List<String> = emptyList(),
    coverSize: Dp = Dims.iconShop,
    modifier: Modifier = Modifier,
) {
    val x = Xyz
    com.ryan.xyzcar.ui.theme.Accented(ep.color) {
        // 对齐媒体中心：白卡 + 48px 大圆角 + 一点点外投影，行与行之间留 12px 让卡片浮起来。
        // 封面**贴着卡片左沿、与卡片同高**（左侧完全由封面占领，不再有内边距）——用户明确要求。
        val rowH = 112.dp
        Box(modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(rowH)
                    .shadow(4.dp, RoundedCornerShape(16.dp), clip = false, ambientColor = Color(0x0A000000), spotColor = Color(0x10000000))
                    .clip(RoundedCornerShape(16.dp))
                    .background(x.card).border(1.dp, x.border, RoundedCornerShape(16.dp))
                    .pressable(pressedScale = 0.98f) { if (playing) onOpen() else onPlay() }
                    .alpha(if (ep.paid) 0.55f else 1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .height(rowH)
                        .width(rowH)
                        .clip(RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)),
                ) {
                    Cover(ep.coverUrl, rowH, title = ep.podcastTitle.ifEmpty { ep.title }, color = ep.color, radius = 0.dp)
                    // 选集序号压在封面上，不再在封面左边占一列（否则又出现内边距）
                    if (index != null) {
                        Box(
                            Modifier
                                .padding(6.dp)
                                .size(26.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0x66000000)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "$index",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }
                    }
                }
                Column(
                    Modifier.weight(1f).padding(start = Dims.gapLarge, end = Dims.gap, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        highlight(ep.title, highlightWords, x.accentText),
                        style = MaterialTheme.typography.titleMedium, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AnimatedVisibility(playing, enter = fadeIn(), exit = fadeOut()) {
                            Row {
                                Icon(McIcons.wave, "正在播放", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(6.dp))
                            }
                        }
                        val (meta, strong) = episodeMeta(ep, showPodcast)
                        Text(
                            meta, style = MaterialTheme.typography.bodyMedium,
                            color = if (strong) x.accentText else x.sub, fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onEnqueue != null && !ep.paid) {
                    RoundIconButton(McIcons.playlistAdd, "加入播放列表", plain = true, tint = x.sub, onClick = onEnqueue)
                    Spacer(Modifier.width(6.dp))
                }
            }
        }
    }
}

/** 播客行：同一套卡片语言（白卡 + 24dp 圆角 + 轻投影） */
@Composable
fun PodcastRow(p: Podcast, highlightWords: List<String> = emptyList(), trailing: (@Composable () -> Unit)? = null, onOpen: () -> Unit) {
    val x = Xyz
    // 同一套「封面贴左沿、与卡同高」的规则，播客卡不再有左侧内边距
    val rowH = 112.dp
    Box(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(rowH)
                .shadow(4.dp, RoundedCornerShape(16.dp), clip = false, ambientColor = Color(0x0A000000), spotColor = Color(0x10000000))
                .clip(RoundedCornerShape(16.dp))
                .background(x.card).border(1.dp, x.border, RoundedCornerShape(16.dp))
                .pressable(pressedScale = 0.98f) { onOpen() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .height(rowH)
                    .width(rowH)
                    .clip(RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)),
            ) {
                Cover(p.coverUrl, rowH, title = p.title, color = p.color, radius = 0.dp)
            }
            Column(
                Modifier.weight(1f).padding(start = Dims.gapLarge, end = Dims.gap, top = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(highlight(p.title, highlightWords, x.accentText), style = MaterialTheme.typography.titleMedium, color = x.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(
                    p.author.takeIf { it.isNotEmpty() && it != p.title },
                    p.subscriptionCount.takeIf { it > 0 }?.let { "${Fmt.count(it)} 人订阅" },
                    Fmt.date(p.latestEpisodePubDate).takeIf { it.isNotEmpty() }?.let { "$it 更新" },
                ).joinToString(" · ")
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p.description.isNotEmpty()) Text(p.description, style = MaterialTheme.typography.bodySmall, color = x.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            trailing?.invoke()
        }
    }
}

@Composable
fun ErrorBox(message: String, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(Dims.gapLarge)) {
        Text(message, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(Dims.gap))
        BigButton("重试", tinted = true, onClick = onRetry)
    }
}

@Composable
fun EmptyBox(text: String) {
    Box(Modifier.fillMaxWidth().padding(Dims.gapLarge), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = Xyz.sub)
    }
}

@Composable
fun SkeletonRows(count: Int = 5) {
    val t = rememberInfiniteTransition(label = "skeleton")
    val a by t.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    val c = Xyz.fill
    Column(verticalArrangement = Arrangement.spacedBy(Dims.gapSmall), modifier = Modifier.alpha(a)) {
        repeat(count) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(Dims.radiusSmall)).background(Xyz.card).padding(horizontal = Dims.gapLarge, vertical = Dims.gapSmall),
            ) {
                Box(Modifier.size(Dims.cover).clip(RoundedCornerShape(Dims.radiusMicro)).background(c))
                Spacer(Modifier.width(Dims.gap))
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth(0.4f).height(20.dp).clip(RoundedCornerShape(Dims.radiusMicro)).background(c))
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth(0.8f).height(26.dp).clip(RoundedCornerShape(Dims.radiusMicro)).background(c))
                }
                Box(Modifier.size(68.dp).clip(CircleShape).background(c))
            }
        }
    }
}

@Composable
fun AutoLoadList(
    state: LazyListState,
    loading: Boolean,
    end: Boolean,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(bottom = Dims.gapLarge),
    content: LazyListScope.() -> Unit,
) {
    val nearEnd by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, loading, end) { if (nearEnd && !loading && !end) onLoadMore() }
    LazyColumn(state = state, contentPadding = contentPadding, modifier = modifier.fillMaxSize()) {
        content()
        if (loading) {
            item("__loading") {
                Box(Modifier.fillMaxWidth().padding(Dims.gap), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Xyz.accent) }
            }
        }
    }
}

@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(Xyz.line))

/** 角标 / tag：圆角 8px、字 20-32px */
@Composable
fun Tag(text: String, bg: Color, fg: Color) {
    Surface(color = bg, contentColor = fg, shape = RoundedCornerShape(Dims.radiusMicro)) {
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}



