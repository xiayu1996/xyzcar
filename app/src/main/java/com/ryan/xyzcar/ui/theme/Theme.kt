package com.ryan.xyzcar.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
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

/** 车机触控规范：触控区 ≥ 72dp，间距 16dp */
object Dims {
    val touch = 72.dp
    val gap = 16.dp
    val progressHit = 72.dp
    val cover = 96.dp
    val radius = 16.dp
    val railWidth = 112.dp
    val miniPlayer = 84.dp
    /** 窄于这个宽度用底部导航（分屏 1/3 等） */
    val narrow = 600.dp
    /** 宽于这个宽度用两栏 / 横向分页 */
    val wide = 960.dp
}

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
    val accentText: Color,
    val accentFill: Color,
    val accentBorder: Color,
    val accentSurface: Color,
    val overlayCard: Color,
    val overlayBorder: Color,
    val tabInactive: Color,
    val shadow: Color,
)

val LightColors = XyzColors(
    dark = false,
    bg = Color(0xFFFFFFFF), card = Color(0xFFFFFFFF), text = Color(0xFF1A1A1C), sub = Color(0xFF75757B),
    fill = Color(0xFFF2F3F5), line = Color(0xFFEFEFF2), border = Color(0xFFE6E6EA),
    accent = Color(0xFF2E9BCF), accentText = Color(0xFF17719F), accentFill = Color(0xFFE8F5FC), accentBorder = Color(0xFFCDE8F6),
    accentSurface = Color(0xFFE4F4FC), overlayCard = Color(0xFFFFFFFF), overlayBorder = Color(0xFFC4E4F5), tabInactive = Color(0xFF66666D),
    shadow = Color(0x12182738),
)

val DarkColors = XyzColors(
    dark = true,
    bg = Color(0xFF121214), card = Color(0xFF1B1C1F), text = Color(0xFFF2F2F4), sub = Color(0xFFA0A0A7),
    fill = Color(0xFF1F2024), line = Color(0xFF2A2B2F), border = Color(0xFF2E2F34),
    accent = Color(0xFF56BBE8), accentText = Color(0xFF6CC6EE), accentFill = Color(0x2956BBE8), accentBorder = Color(0x6156BBE8),
    accentSurface = Color(0xFF1B3444), overlayCard = Color(0xFF1C2026), overlayBorder = Color(0xFF334959), tabInactive = Color(0xFF94949C),
    shadow = Color(0x00000000),
)

/** 主题切换动画每帧改色：用 compositionLocalOf 只重组读取处 */
val LocalXyz = compositionLocalOf { LightColors }

/** 全屏播放页等常暗氛围底上的叠加层可据此自动切到不透明深色语义 token */
val LocalOnDarkBackdrop = compositionLocalOf { false }

val Xyz: XyzColors @Composable get() = LocalXyz.current

internal fun scheme(c: XyzColors): ColorScheme {
    val base = if (c.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c.accent,
        onPrimary = if (c.dark) Color(0xFF06212E) else Color.White,
        primaryContainer = c.accentSurface,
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

private val CarTypography = Typography(
    displaySmall = TextStyle(fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.ExtraBold),
    headlineLarge = TextStyle(fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.ExtraBold),
    headlineMedium = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.ExtraBold),
    headlineSmall = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 22.sp, lineHeight = 32.sp),
    bodyMedium = TextStyle(fontSize = 20.sp, lineHeight = 28.sp),
    bodySmall = TextStyle(fontSize = 18.sp, lineHeight = 24.sp),
    labelLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
)

/** 时间、计数用的等宽数字 */
val NumberStyle = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold)

enum class ThemeMode(val key: String, val label: String) {
    Light("light", "浅色"), Dark("dark", "深色"), System("system", "跟随系统");
    companion object { fun of(key: String) = entries.firstOrNull { it.key == key } ?: System }
}

@Composable
fun isDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
    ThemeMode.System -> isSystemInDarkTheme()
}

private val colorAnim = tween<Color>(durationMillis = 450)

@Composable
private fun animated(c: Color, label: String): Color = animateColorAsState(c, colorAnim, label = label).value

@Composable
private fun animate(t: XyzColors): XyzColors = XyzColors(
    dark = t.dark,
    bg = animated(t.bg, "bg"), card = animated(t.card, "card"), text = animated(t.text, "text"), sub = animated(t.sub, "sub"),
    fill = animated(t.fill, "fill"), line = animated(t.line, "line"), border = animated(t.border, "border"),
    accent = animated(t.accent, "accent"), accentText = animated(t.accentText, "accentText"),
    accentFill = animated(t.accentFill, "accentFill"), accentBorder = animated(t.accentBorder, "accentBorder"),
    accentSurface = animated(t.accentSurface, "accentSurface"),
    overlayCard = animated(t.overlayCard, "overlayCard"),
    overlayBorder = animated(t.overlayBorder, "overlayBorder"),
    tabInactive = animated(t.tabInactive, "tabInactive"),
    shadow = animated(t.shadow, "shadow"),
)

@Composable
fun XyzCarTheme(mode: ThemeMode = ThemeMode.System, content: @Composable () -> Unit) {
    val c = animate(if (isDark(mode)) DarkColors else LightColors)
    CompositionLocalProvider(LocalXyz provides c) {
        MaterialTheme(colorScheme = scheme(c), typography = CarTypography, content = content)
    }
}

fun parseHex(hex: String): Color? {
    val h = hex.trim().removePrefix("#")
    if (h.any { it.digitToIntOrNull(16) == null }) return null
    return when (h.length) {
        6 -> Color(("FF$h").toLong(16))
        8 -> Color(h.toLong(16)).takeIf { it.alpha == 1f }
        else -> null
    }
}

internal fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return if (la > lb) la / lb else lb / la
}

internal fun accentContainer(accent: Color, surface: Color, dark: Boolean): Color =
    accent.copy(alpha = if (dark) 0.22f else 0.12f).compositeOver(surface)

/** 对比度不足 3:1（含前景与容器之间）时返回 null，沿用品牌色 */
fun pickAccent(c: ThemeColor?, scheme: ColorScheme): Color? {
    if (c == null) return null
    val darkBg = scheme.background.luminance() < 0.5f
    val order = if (darkBg) listOf(c.original, c.light) else listOf(c.original, c.dark)
    return order.mapNotNull { parseHex(it) }.firstOrNull { candidate ->
        if (candidate.alpha < 1f) return@firstOrNull false
        val container = accentContainer(candidate, scheme.surface, darkBg)
        contrastRatio(candidate, scheme.surface) >= 3f &&
            contrastRatio(candidate, scheme.background) >= 3f &&
            contrastRatio(candidate, container) >= 3f
    }
}

fun tintOf(c: ThemeColor?, x: XyzColors): Color {
    val base = parseHex(c?.light?.ifEmpty { c.original } ?: "") ?: parseHex(c?.original ?: "") ?: x.accent
    return base.copy(alpha = if (x.dark) 0.20f else 0.22f).compositeOver(x.card)
}

internal fun accentedScheme(color: ThemeColor?, base: ColorScheme, x: XyzColors): ColorScheme {
    val accent = pickAccent(color, base)
    if (accent != null) {
        val container = accentContainer(accent, base.surface, x.dark)
        return base.copy(
            primary = accent,
            onPrimary = if (accent.luminance() > 0.45f) Color(0xFF111111) else Color.White,
            primaryContainer = container,
            onPrimaryContainer = base.onSurface,
        )
    }
    return if (contrastRatio(base.primary, base.primaryContainer) >= 3f) {
        base
    } else {
        base.copy(primary = x.accentText, primaryContainer = x.accentSurface)
    }
}

@Composable
fun Accented(color: ThemeColor?, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val x = LocalXyz.current
    val scheme = remember(color, base, x.dark, x.accentText, x.accentSurface) { accentedScheme(color, base, x) }
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, content = content)
}
