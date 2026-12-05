package com.ryan.xyzcar.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ryan.xyzcar.data.ThemeColor

/**
 * 设计蓝本：启源 A07「应用商店」= 梧桐车联（WT）皮肤体系。全部数值取自商店 APK 资源表，
 * 见 `I:\A07\应用商店逆向_侧栏与主题规范.md`。
 *
 * 尺寸口径：**1280×800 设计稿 @2x**。运行时时 LocalDensity 再 ×2（见 MainActivity），
 * 所以这里写的 dp/sp 落地都是 2 倍物理像素，与 A07（2560×1600 / densityDpi 160 / 1dp≡1px）一一对应。
 * 注释括号里是落地物理像素，也就是商店 APK 里的原始 px 值。
 */
object Dims {
    /** 触控最小 96px */
    val touch = 48.dp                 // 96px
    /** 主间距 32px（wt_padding_400） */
    val gap = 16.dp                   // 32px
    /** 次级间距 24px（wt_padding_300） */
    val gapSmall = 12.dp              // 24px
    /** 大间距 48px（wt_padding_500） */
    val gapLarge = 24.dp              // 48px
    val playButton = 48.dp            // 96px
    val sideButton = 48.dp            // 96px
    val progressHit = 48.dp           // 96px
    /** 列表封面 = 内容图标 56px 的两倍档，取 96px */
    val cover = 48.dp                 // 96px
    /** 列表行高 150px（wt_side_bar_item_height），带副标 174px */
    val row = 75.dp                   // 150px
    val rowDouble = 87.dp             // 174px
    /** 商店列表项行高 292px（item_app_list_height），图标 120px（iv_app_w_h） */
    val rowShop = 80.dp               // 160px（不含底部按钮行的文体列表档）
    val rowShopFull = 146.dp          // 292px（带右侧操作按钮的完整档）
    val iconShop = 60.dp              // 120px
    /** 商店内边距 24px（iv_app_margin） */
    val padShop = 12.dp               // 24px
    /** 顶栏高 160px、右侧图标位 96px（wt_title_bar_icon_button_size） */
    val topbar = 80.dp                // 160px
    val topAction = 48.dp             // 96px

    /** 主按钮高 100px（wt_btn_big_btn_height） */
    val btn = 50.dp                   // 100px
    /** 小按钮高 84px（wt_btn_small_btn_height） */
    val btnSmall = 42.dp              // 84px
    /** 主按钮圆角 40px（wt_btn_default_radius） */
    val radius = 20.dp                // 40px
    /** 中圆角 32px（wt_btn_small_radius / wt_dialog_activity_bg_radius） */
    val radiusSmall = 16.dp           // 32px
    /** 小圆角 16px（wt_fillet_2） */
    val radiusTiny = 8.dp             // 16px
    /** 微圆角 8px（wt_fillet_3） */
    val radiusMicro = 4.dp            // 8px
    /** 胶囊（wt_search_view_radius 100） */
    val radiusPill = 50.dp            // 100px
    /** 搜索框高 88px */
    val search = 44.dp                // 88px

    /**
     * 侧栏总宽 748px（374dp）—— 与 A07 系统抽屉的展开宽度对齐
     * （探针实测 launcher 抽屉窗口 = 748×1600，收起态是 40×1600 的侧边条）。
     * 商店蓝本原值 546px 已弃用：我们的左列要和系统抽屉同宽，两态切换时内容不跳位。
     */
    val railWidth = 374.dp            // 748px
    /** 侧栏左内边距 64px（wt_padding_700） */
    val railPadStart = 32.dp          // 64px
    /** 侧栏右内边距 48px（wt_padding_600） */
    val railPadEnd = 24.dp            // 48px
    /** item 高 150px；带副标 174px */
    val railItem = 75.dp              // 150px
    val railItemDouble = 87.dp        // 174px
    /** 侧栏图标 56px（wt_combined_sidebar_icon_size） */
    val railIcon = 28.dp              // 56px
    /** 选中高亮块：商店是 9-patch 蓝色渐变，这里用同高圆角块 */
    val railPill = 43.dp              // 86px

    /** 迷你条 124px（mini_bar_height） */
    val miniPlayer = 62.dp            // 124px
    /** 窄于这个宽度用底部导航（分屏 1/3 等） */
    val narrow = 600.dp
    /**
     * 系统底部栏占位 128px（64dp）。
     * 探针实测：realMetrics 1600 / appMetrics 1544（差 56px），launcher dock 图标下沿 y=1514（距底 86px）；
     * 图二里 QQ 音乐底部条下沿距屏底约 118px。取 143px（128 + 15 实机微调）让底部通栏坐在系统栏上方，不遮它。
     */
    val systemBarBottom = 71.5.dp
    /** 宽于这个宽度用两栏 / 横向分页 */
    val wide = 960.dp
}

/**
 * 色板 = 应用商店 c857 系列 + WT 语义 token，见规范 4.1 / 4.2。
 *
 * 浅色：底 #E4EAF0（冷灰蓝，不是纯白）/ 卡 #FFFFFF / 主字 #171834 / 次字 60% / 主色 #343F52 / 强调 #4B4BC8
 * 深色：底 #1B1E20 / 卡 #23262A / 字 #FFFFFF、#B3FFFFFF / 强调 #8C99E8
 */
@Immutable
data class XyzColors(
    val dark: Boolean,
    val bg: Color,
    val card: Color,
    val text: Color,
    val sub: Color,
    val fill: Color,
    val line: Color,
    val border: Color,
    val accent: Color,
    val accent2: Color,
    val accentText: Color,
    val accentFill: Color,
    val accentBorder: Color,
    /** 小宇宙品牌色：logo 星球蓝 → 星球青，仅用于「可点的主按钮」渐变 */
    val brand: Color,
    val brand2: Color,
    /** 浅底上的品牌文字/图标色 */
    val brandInk: Color,
    /** 浅品牌底（tinted 按钮） */
    val brandFill: Color,
    /** 主题暖棕：卡片底排这类轻操作统一用它，不跟专辑色走 */
    val warm: Color,
    val warmFill: Color,
    val warmBorder: Color,
    /** 卡片里的“实心控件”底色：播放键圆底 + 倍速弹层，浅深色各一套 */
    val controlFill: Color,
    val controlBorder: Color,
    val menuBg: Color,
    val menuBorder: Color,
    val peach: Chroma,
    val lime: Chroma,
    val lavender: Chroma,
    val shadow: Color,
)

@Immutable
data class Chroma(val bg: Color, val border: Color, val fg: Color)

val LightColors = XyzColors(
    dark = false,
    // 定调：媒体中心是「暖白底 + 玻璃卡片」，全程没有正蓝。
    //   · 背景 = 暖白（截图采样 #F7F3F0，右侧还有壁纸粉渐变，我们无壁纸统一取暖白）
    //   · 卡片/胶囊 = 半透明白玻璃（不是纯白实心），叠在暖白上后 ≈ #FBFAF8，靠描边+阴影分层
    //   · 文字 = 淡灰（标题 #5A5552，正文更灰 #97918D），不再用近黑的 #2B2B2E
    //   · 强调色 = 暖灰（媒体中心的"强调"其实就是深一号的灰，蓝色只出现在兜底图标里）
    bg = Color(0xFFF1EEEB),
    card = Color(0x66FFFFFF),                // 40% 白玻璃：卡片/选中胶囊都弱化到这一层
    text = Color(0xFF5A5552),
    sub = Color(0xFF97918D),
    fill = Color(0x0F5A5450),
    line = Color(0x1F5A5450),
    border = Color(0x0F5A5450),              // 极淡玻璃边
    accent = Color(0xFFA39C97),              // 暖灰强调
    accent2 = Color(0xFFC8C1BB),
    accentText = Color(0xFF5A5552),
    accentFill = Color(0x1FFFFFFF),
    accentBorder = Color(0x1F5A5450),
    // 品牌色取 logo 星球（#30BAE9）与更深的蓝做渐变端点，暖白底上依然柔和
    brand = Color(0xFF2A6BEF),
    brand2 = Color(0xFF30BAE9),
    brandInk = Color(0xFF1E6FE4),
    brandFill = Color(0x1A2A6BEF),
    // 与顶部「夜深了」等问候语同色（sub），比原来的暖棕更轻
    warm = Color(0xFF97918D),
    warmFill = Color(0x0F97918D),
    warmBorder = Color(0xFF97918D),
    controlFill = Color(0xD9FFFFFF),
    controlBorder = Color(0x55FFFFFF),
    menuBg = Color(0xFFFDFBF8),
    menuBorder = Color(0x218A7566),
    peach = Chroma(Color(0x14FFDECE), Color(0x33FFDECE), Color(0xFF8A5A3C)),
    lime = Chroma(Color(0x146C6E94), Color(0x336C6E94), Color(0xFF4A5170)),
    lavender = Chroma(Color(0x148C99E8), Color(0x338C99E8), Color(0xFF4A47B0)),
    shadow = Color(0x12000000),
)

val DarkColors = XyzColors(
    dark = true,
    // 深色沿用同一套「暖灰玻璃」语言：底 = 暖黑（与 values-night/colors.xml 的 window_bg 同族），
    // 强调色保持暖灰，不引入蓝色（媒体中心的蓝只出现在兜底图标里）。
    bg = Color(0xFF15171A),
    card = Color(0x1FFFFFFF),
    text = Color(0xFFEDE7E2),
    sub = Color(0xFF9A938D),
    fill = Color(0x1FFFFFFF),
    line = Color(0x26FFFFFF),
    border = Color(0x1FFFFFFF),
    accent = Color(0xFFB8B1AB),
    accent2 = Color(0xFF8E8681),
    accentText = Color(0xFFE2DBD5),
    accentFill = Color(0x2EB8B1AB),
    accentBorder = Color(0x3DB8B1AB),
    brand = Color(0xFF4C8DFF),
    brand2 = Color(0xFF45C6EE),
    brandInk = Color(0xFF8FB8FF),
    brandFill = Color(0x332A6BEF),
    warm = Color(0xFF9A938D),
    warmFill = Color(0x1A9A938D),
    warmBorder = Color(0xFF9A938D),
    // 深色下不能再用“白玻璃”：换成半透明的亮灰玻璃 + 更亮一点的描边，弹层用暖黑实底
    controlFill = Color(0x26FFFFFF),
    controlBorder = Color(0x33FFFFFF),
    menuBg = Color(0xFF231F1D),
    menuBorder = Color(0x3D9A938D),
    peach = Chroma(Color(0x26FFDECE), Color(0x4DFFDECE), Color(0xFFFFDECE)),
    lime = Chroma(Color(0x268C99E8), Color(0x4D8C99E8), Color(0xFF9EA9EC)),
    lavender = Chroma(Color(0x268C99E8), Color(0x4D8C99E8), Color(0xFFB7B3F7)),
    shadow = Color(0x00000000),
)

/** 主题切换动画每帧改色：用 compositionLocalOf 只重组读取处 */
val LocalXyz = compositionLocalOf { LightColors }

val Xyz: XyzColors @Composable get() = LocalXyz.current

private fun scheme(c: XyzColors): ColorScheme {
    val base = if (c.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c.accent,
        onPrimary = Color.White,
        primaryContainer = c.accentFill.compositeOver(c.bg),
        onPrimaryContainer = c.accentText,
        secondary = c.text,
        onSecondary = c.bg,
        background = c.bg,
        onBackground = c.text,
        surface = c.bg,
        onSurface = c.text,
        surfaceVariant = c.fill,
        onSurfaceVariant = c.sub,
        surfaceContainer = c.card,
        surfaceContainerHigh = c.card,
        outline = c.border,
        outlineVariant = c.line,
        error = if (c.dark) Color(0xFFFF8A80) else Color(0xFFD32F2F),
        inverseSurface = c.text,
        inverseOnSurface = c.bg,
    )
}

/**
 * 字阶：商店 11 档 20 / 28 / 32 / 36 / 40 / 44 / 56 px（规范 5.1）。
 * 这里写 1280 口径，落地 ×2 即为 px。
 */
private val CarTypography = Typography(
    displaySmall = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold),   // 56px（headline1）
    headlineLarge = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),        // 56px
    headlineMedium = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),       // 44px（headline2/3）
    headlineSmall = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),    // 40px（subtitle1）
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),           // 44px（区块标题）
    titleMedium = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),      // 36px（body1 / 列表主文）
    titleSmall = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),         // 32px（body2）
    bodyLarge = TextStyle(fontSize = 18.sp, lineHeight = 26.sp),                                          // 36px（body1）
    bodyMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),                                         // 32px（body2）
    bodySmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),                                          // 28px（caption1）
    labelLarge = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),       // 36px（button1）
    labelMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),        // 32px（button2）
    labelSmall = TextStyle(fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),         // 20px（caption2）
)

/** 形状阶：40 / 32 / 16 / 8（WT fillet token） */
private val CarShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),     // 8px
    small = RoundedCornerShape(8.dp),          // 16px
    medium = RoundedCornerShape(16.dp),        // 32px
    large = RoundedCornerShape(20.dp),         // 40px
    extraLarge = RoundedCornerShape(20.dp),    // 40px
)

/** 时间、计数用的等宽数字 */
val NumberStyle = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold)

// 深浅色：只跟随系统，不保留人工切换（用户明确「不保留人工选择，只保留系统跟随」）。
// 车机常驻 uiMode=NIGHT 时 App 就是深色，状态栏/浮条图标由 MainActivity.applyBars() 同步成浅色。
// 若以后想再要人工覆盖，只在这里加一层 userPref 兜底即可，不影响下面各屏。

/**
 * 系统侧边抽屉的缓动（launcher 侧实测）：`AnimationUtils.startShowAnimation/startHideAnimation`
 * 都是 ValueAnimator 300ms，且**没有** setInterpolator → 默认 AccelerateDecelerateInterpolator（余弦 ease-in-out）。
 * 这里用同一条曲线，让 App 内联动动画（左侧卡片翻页渐隐、tab 右移、关闭键渐显、底部条上移）和抽屉同步。
 */
val DrawerEase = androidx.compose.animation.core.Easing { t ->
    0.5f - 0.5f * kotlin.math.cos(Math.PI * t).toFloat()
}

private val colorAnim = tween<Color>(durationMillis = 450)

@Composable
private fun animated(c: Color, label: String): Color = animateColorAsState(c, colorAnim, label = label).value

@Composable
private fun animated(c: Chroma): Chroma = Chroma(animated(c.bg, "cb"), animated(c.border, "cbd"), animated(c.fg, "cf"))

@Composable
private fun animate(t: XyzColors): XyzColors = XyzColors(
    dark = t.dark,
    bg = animated(t.bg, "bg"), card = animated(t.card, "card"), text = animated(t.text, "text"), sub = animated(t.sub, "sub"),
    fill = animated(t.fill, "fill"), line = animated(t.line, "line"), border = animated(t.border, "border"),
    accent = animated(t.accent, "accent"), accent2 = animated(t.accent2, "accent2"), accentText = animated(t.accentText, "accentText"),
    accentFill = animated(t.accentFill, "accentFill"), accentBorder = animated(t.accentBorder, "accentBorder"),
    brand = animated(t.brand, "brand"), brand2 = animated(t.brand2, "brand2"),
    brandInk = animated(t.brandInk, "brandInk"), brandFill = animated(t.brandFill, "brandFill"),
    warm = animated(t.warm, "warm"), warmFill = animated(t.warmFill, "warmFill"), warmBorder = animated(t.warmBorder, "warmBorder"),
    controlFill = animated(t.controlFill, "controlFill"), controlBorder = animated(t.controlBorder, "controlBorder"),
    menuBg = animated(t.menuBg, "menuBg"), menuBorder = animated(t.menuBorder, "menuBorder"),
    peach = animated(t.peach), lime = animated(t.lime), lavender = animated(t.lavender),
    shadow = animated(t.shadow, "shadow"),
)

@Composable
fun XyzCarTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val c = animate(if (dark) DarkColors else LightColors)
    CompositionLocalProvider(LocalXyz provides c) {
        MaterialTheme(colorScheme = scheme(c), typography = CarTypography, shapes = CarShapes, content = content)
    }
}

fun parseHex(hex: String): Color? = runCatching {
    val h = hex.trim().removePrefix("#")
    when (h.length) {
        6 -> Color(("FF$h").toLong(16))
        8 -> Color(h.toLong(16))
        else -> null
    }
}.getOrNull()

private fun contrast(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return if (la > lb) la / lb else lb / la
}

/** 对比度都不足 3:1 时返回 null，沿用品牌色 */
fun pickAccent(c: ThemeColor?, scheme: ColorScheme): Color? {
    if (c == null) return null
    val darkBg = scheme.background.luminance() < 0.5f
    val order = if (darkBg) listOf(c.original, c.light) else listOf(c.original, c.dark)
    return order.mapNotNull { parseHex(it) }.firstOrNull {
        contrast(it, scheme.surface) >= 3f && contrast(it, scheme.background) >= 3f
    }
}

fun tintOf(c: ThemeColor?, x: XyzColors): Color {
    val base = parseHex(c?.light?.ifEmpty { c.original } ?: "") ?: parseHex(c?.original ?: "") ?: x.accent
    return base.copy(alpha = if (x.dark) 0.20f else 0.22f).compositeOver(x.card)
}

@Composable
fun Accented(color: ThemeColor?, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val x = LocalXyz.current
    val accent = remember(color, base) { pickAccent(color, base) }
    if (accent == null) { content(); return }
    val scheme = remember(accent, base) {
        base.copy(
            primary = accent,
            onPrimary = if (accent.luminance() > 0.45f) Color(0xFF111111) else Color.White,
            primaryContainer = accent.copy(alpha = if (x.dark) 0.22f else 0.12f).compositeOver(base.surface),
            onPrimaryContainer = base.onSurface,
        )
    }
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, content = content)
}




