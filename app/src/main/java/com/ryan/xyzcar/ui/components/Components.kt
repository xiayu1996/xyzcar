package com.ryan.xyzcar.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.PagedHolder
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.parseHex

/** 仅截图测试用，离线按 URL 提供封面；App 里始终为 null */
val LocalCoverOverride = androidx.compose.runtime.staticCompositionLocalOf<((String) -> androidx.compose.ui.graphics.ImageBitmap?)?> { null }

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
        .clickable(source, indication = androidx.compose.material3.ripple(bounded = true), enabled = enabled, role = role, onClick = onClick)
}

fun Modifier.card(shape: Shape, bg: Color, shadow: Color, border: Color?, elevation: Dp = 12.dp): Modifier =
    this
        .then(if (shadow.alpha > 0f) Modifier.shadow(elevation, shape, ambientColor = shadow, spotColor = shadow) else Modifier)
        .clip(shape)
        .background(bg)
        .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)

@Composable
fun Cover(url: String, size: Dp, modifier: Modifier = Modifier, title: String = "", color: ThemeColor? = null, radius: Dp? = null) {
    val shape = RoundedCornerShape(radius ?: (size.value * 0.1f).coerceAtLeast(6f).dp)
    val x = Xyz
    val tint = color?.original?.let(::parseHex) ?: x.fill
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .shadow(if (x.dark) 0.dp else (size.value / 14f).coerceIn(2f, 16f).dp, shape, ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.16f))
            .clip(shape)
            .background(tint),
    ) {
        if (url.isEmpty() && title.isNotEmpty()) {
            val initialSize = with(LocalDensity.current) { (size * 0.42f).toSp() }
            Text(
                title.take(1),
                color = if (tint.luminance() > 0.5f) Color(0xCC000000) else Color.White.copy(alpha = 0.92f),
                fontSize = initialSize,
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

@Composable
fun RoundIconButton(
    icon: ImageVector,
    description: String,
    size: Dp = Dims.touch,
    minTouch: Dp = Dims.touch,
    enabled: Boolean = true,
    plain: Boolean = false,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val x = Xyz
    val bg = if (plain) Color.Transparent else x.fill
    val fg = tint ?: x.text
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(minTouch))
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
    size: Dp = 68.dp,
    minTouch: Dp = Dims.touch,
    enabled: Boolean = true,
    description: String = if (playing) "暂停" else "播放",
) {
    val cs = MaterialTheme.colorScheme
    val accent = cs.primary
    val container = cs.primaryContainer
    val p by animateFloatAsState(progress ?: 0f, tween(600), label = "ring")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.coerceAtLeast(minTouch))
            .clip(CircleShape)
            .alpha(if (enabled) 1f else 0.4f)
            .pressable(enabled, pressedScale = 0.88f, onClick = onClick),
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(container))
        if (progress != null && progress > 0f) {
            Canvas(Modifier.size(size - 6.dp).rotate(-90f)) {
                val w = 3.5.dp.toPx()
                drawArc(accent.copy(alpha = 0.18f), 0f, 360f, false, style = Stroke(w))
                drawArc(accent, 0f, 360f * p.coerceIn(0f, 1f), false, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        androidx.compose.animation.Crossfade(playing, animationSpec = tween(200), label = "playIcon") { isPlaying ->
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = description, tint = accent, modifier = Modifier.size(size * 0.48f),
            )
        }
    }
}

@Composable
fun BigButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
    tinted: Boolean = false,
    icon: ImageVector? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
    borderColor: Color? = null,
    onClick: () -> Unit,
) {
    val x = Xyz
    val cs = MaterialTheme.colorScheme
    val bg = containerColor ?: when { tinted -> x.accentFill; secondary -> x.fill; else -> cs.primary }
    val fg = contentColor ?: when { tinted -> x.accentText; secondary -> x.text; else -> cs.onPrimary }
    val shape = RoundedCornerShape(18.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .heightIn(min = Dims.touch)
            .clip(shape)
            .background(bg)
            .then(if (borderColor != null) Modifier.border(1.dp, borderColor, shape) else Modifier)
            .pressable(enabled) { onClick() }
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 28.dp),
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
    }
}

/** 驾驶位优先的开关卡片：全卡 80dp+ 可切换，左侧状态指示与 RadioOptionCard 对齐 */
@Composable
fun CarToggleCard(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val x = Xyz
    val shape = RoundedCornerShape(18.dp)
    val border by animateColorAsState(if (checked) x.accent else x.border, tween(250), label = "toggleBorder")
    val bg by animateColorAsState(
        if (checked) { if (x.dark) x.accentFill else x.accentFill.copy(alpha = 0.55f) } else x.card,
        tween(250),
        label = "toggleBg",
    )
    val stroke by animateDpAsState(if (checked) 2.dp else 1.dp, tween(250), label = "toggleStroke")
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.985f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "togglePress",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 80.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(bg)
            .border(stroke, border, shape)
            .semantics { contentDescription = "$title，${if (checked) "已开启" else "已关闭"}" }
            .toggleable(
                value = checked,
                interactionSource = source,
                indication = androidx.compose.material3.ripple(bounded = true),
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        ToggleBadge(checked)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = x.text,
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(hint, style = MaterialTheme.typography.bodySmall, color = x.sub)
        }
    }
}

@Composable
private fun ToggleBadge(checked: Boolean, size: Dp = 28.dp) {
    val x = Xyz
    val shape = RoundedCornerShape(8.dp)
    val fill by animateColorAsState(if (checked) x.accent else Color.Transparent, tween(220), label = "toggleBadgeFill")
    val border by animateColorAsState(if (checked) x.accent else x.border, tween(220), label = "toggleBadgeBorder")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(fill)
            .border(2.dp, border, shape),
    ) {
        AnimatedVisibility(checked, enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                tint = if (x.dark) Color(0xFF06212E) else Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
fun Chip(text: String, selected: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) {
    val x = Xyz
    val bg by animateColorAsState(if (selected) x.accentFill else x.fill, tween(250), label = "chipBg")
    val fg by animateColorAsState(if (selected) x.accentText else x.sub, tween(250), label = "chipFg")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = Dims.touch)
            .clip(RoundedCornerShape(50))
            .background(bg)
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

@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(bottom = 8.dp),
    ) {
        if (onBack != null) RoundIconButton(Icons.AutoMirrored.Filled.ArrowBack, "返回", plain = true, onClick = onBack)
        Text(
            title,
            style = if (onBack == null) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
            color = Xyz.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

@Composable
fun SectionTitle(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp),
    ) {
        Text(text, style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.heightIn(min = Dims.touch).clip(RoundedCornerShape(50)).pressable { onAction() }.padding(horizontal = 20.dp),
            ) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = Xyz.sub)
            }
        }
    }
}

/** 响应式分段标题栏：未选态用语义 token tabInactive 保证 ≥4.5:1 对比度；窄分屏下操作按钮自动换行且标签横向可滚不裁切 */
@Composable
fun SectionTabHeader(
    tabs: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val x = Xyz
    val hasAction = action != null && onAction != null
    val tabRow: @Composable (Modifier) -> Unit = { rowModifier ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = rowModifier.horizontalScroll(rememberScrollState()),
        ) {
            tabs.forEachIndexed { i, label ->
                val on = i == selected
                val color by animateColorAsState(if (on) x.text else x.tabInactive, tween(250), label = "sectionTabColor")
                val scale by animateFloatAsState(if (on) 1f else 0.86f, tween(250), label = "sectionTabScale")
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .heightIn(min = Dims.touch)
                        .clip(RoundedCornerShape(14.dp))
                        .pressable(!on, pressedScale = 0.94f) { onSelect(i) }
                        .padding(start = if (i == 0) 0.dp else 10.dp, end = 10.dp),
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.titleLarge,
                        color = color,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale },
                    )
                }
            }
        }
    }
    val actionButton: @Composable () -> Unit = {
        if (action != null && onAction != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = Dims.touch)
                    .clip(RoundedCornerShape(50))
                    .pressable { onAction() }
                    .padding(horizontal = 20.dp),
            ) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = x.sub, maxLines = 1, softWrap = false)
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp)) {
        val narrow = maxWidth < 520.dp
        if (narrow && hasAction) {
            Column(Modifier.fillMaxWidth()) {
                tabRow(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    actionButton()
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                tabRow(Modifier.weight(1f))
                if (hasAction) actionButton()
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

private const val HIGHLIGHT_REGEX_CACHE_MAX_SIZE = 16
private val highlightRegexCacheLock = Any()
private val highlightRegexCache =
    object : LinkedHashMap<List<String>, Regex>(HIGHLIGHT_REGEX_CACHE_MAX_SIZE + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<String>, Regex>?): Boolean =
            size > HIGHLIGHT_REGEX_CACHE_MAX_SIZE
    }

internal var highlightRegexCompileCountForTest: Int = 0
    private set

internal fun cachedHighlightRegex(words: List<String>): Regex? {
    if (words.isEmpty()) return null
    val nonBlank = words.filter { it.isNotBlank() }
    if (nonBlank.isEmpty()) return null
    synchronized(highlightRegexCacheLock) {
        return highlightRegexCache.getOrPut(nonBlank) {
            highlightRegexCompileCountForTest++
            Regex(nonBlank.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
        }
    }
}

internal fun clearHighlightRegexCacheForTest() {
    synchronized(highlightRegexCacheLock) {
        highlightRegexCache.clear()
        highlightRegexCompileCountForTest = 0
    }
}

fun highlight(text: String, words: List<String>, color: Color): AnnotatedString {
    val re = cachedHighlightRegex(words) ?: return AnnotatedString(text)
    return buildAnnotatedString {
        var last = 0
        re.findAll(text).forEach { m ->
            append(text.substring(last, m.range.first))
            withStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold)) { append(m.value) }
            last = m.range.last + 1
        }
        append(text.substring(last))
    }
}

/** second 为 true 时用强调色（在听）；含节目名时仅对「剩 XX」上色，保留节目归属 */
fun episodeMeta(ep: Episode, showPodcast: Boolean): Pair<String, Boolean> {
    if (ep.paid) return "付费单集 · 暂不支持播放" to false
    val listening = ep.progressSec > 0 && ep.durationSec > 0 && ep.progressSec < ep.durationSec - 30 && !ep.finished
    if (listening) {
        val rem = "剩 ${Fmt.minutes(ep.durationSec - ep.progressSec)}"
        val prefix = ep.podcastTitle.takeIf { showPodcast && it.isNotEmpty() }
        return (if (prefix != null) "$prefix · $rem" else "在听 · $rem") to true
    }
    val done = ep.finished || (ep.durationSec > 0 && ep.progressSec >= ep.durationSec - 30)
    return listOfNotNull(
        ep.podcastTitle.takeIf { showPodcast && it.isNotEmpty() },
        Fmt.minutes(ep.durationSec).takeIf { it.isNotEmpty() },
        Fmt.date(ep.pubDate).takeIf { it.isNotEmpty() },
        "已听完".takeIf { done },
    ).joinToString(" · ") to false
}

@Composable
fun EpisodeRow(
    ep: Episode,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onEnqueue: (() -> Unit)? = null,
    onTogglePlayed: (() -> Unit)? = null,
    showPodcast: Boolean = true,
    playing: Boolean = false,
    currentEid: String? = null,
    highlightWords: List<String> = emptyList(),
    queued: Boolean = false,
    onPlayNext: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val x = Xyz
    com.ryan.xyzcar.ui.theme.Accented(ep.color) {
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val compact = maxWidth < 500.dp
            val effectiveCover = if (compact) Dims.cover.coerceAtMost(64.dp) else Dims.cover
            val playSize = if (compact) 62.dp else 68.dp
            val touch = if (compact) 68.dp else 78.dp
            val iconBtnSize = if (compact) 56.dp else Dims.touch
            val gapAfterPlay = if (compact) 4.dp else 8.dp
            val gapAfterCover = if (compact) 8.dp else Dims.gap
            val enqueueTint by animateColorAsState(if (queued) x.accent else x.sub, tween(220), label = "enqueueTint")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Dims.radius))
                    .pressable(pressedScale = 0.98f) { onOpen() }
                    .alpha(if (ep.paid) 0.55f else 1f)
                    .padding(vertical = if (compact) 8.dp else 10.dp, horizontal = 4.dp),
            ) {
                // 播放键放行首，靠驾驶位一侧；热区适当扩大以抵消默认 0.80 缩放
                val ring = if (ep.durationSec > 0 && ep.progressSec > 0) ep.progressSec.toFloat() / ep.durationSec else null
                PlayButton(playing = playing, progress = ring, onClick = onPlay, size = playSize, minTouch = touch, enabled = !ep.paid)
                Spacer(Modifier.width(gapAfterPlay))
                Cover(ep.coverUrl, effectiveCover, title = ep.podcastTitle.ifEmpty { ep.title }, color = ep.color)
                Spacer(Modifier.width(gapAfterCover))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val titleText = remember(ep.title, highlightWords, x.accentText) {
                        highlight(ep.title, highlightWords, x.accentText)
                    }
                    Text(
                        titleText,
                        style = MaterialTheme.typography.titleMedium, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AnimatedVisibility(playing, enter = fadeIn(), exit = fadeOut()) {
                            Row {
                                Icon(Icons.Filled.GraphicEq, "正在播放", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(6.dp))
                            }
                        }
                        val (meta, strong) = episodeMeta(ep, showPodcast)
                        if (strong && showPodcast && ep.podcastTitle.isNotEmpty() && " · 剩 " in meta) {
                            val idx = meta.lastIndexOf(" · 剩 ")
                            val styled = remember(meta, x.sub, x.accentText) {
                                buildAnnotatedString {
                                    withStyle(SpanStyle(color = x.sub)) { append(meta.substring(0, idx + 3)) }
                                    withStyle(SpanStyle(color = x.accentText, fontWeight = FontWeight.SemiBold)) { append(meta.substring(idx + 3)) }
                                }
                            }
                            Text(styled, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            Text(
                                meta, style = MaterialTheme.typography.bodyMedium,
                                color = if (strong) x.accentText else x.sub, fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (onTogglePlayed != null && !ep.paid) {
                    val completed = !ep.isTodo()
                    val toggleTint by animateColorAsState(if (completed) x.accent else x.sub, tween(200), label = "playedTint")
                    val toggleTouch = touch.coerceAtLeast(64.dp)
                    Spacer(Modifier.width(4.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(toggleTouch)
                            .clip(CircleShape)
                            .pressable(pressedScale = 0.9f, onClick = onTogglePlayed),
                    ) {
                        AnimatedContent(
                            targetState = completed,
                            transitionSpec = {
                                (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.85f)) togetherWith
                                    (fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.85f))
                            },
                            label = "playedIcon",
                        ) { isDone ->
                            Icon(
                                if (isDone) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                                contentDescription = if (isDone) "标记为未听" else "标记为已听完",
                                tint = toggleTint,
                                modifier = Modifier.size(touch * 0.6f),
                            )
                        }
                    }
                }
                val isCurrentEpisode = playing || currentEid == ep.eid
                if (onPlayNext != null && !ep.paid && !isCurrentEpisode) {
                    Spacer(Modifier.width(if (compact) 2.dp else 4.dp))
                    RoundIconButton(Icons.Filled.QueuePlayNext, "下一集播放", size = iconBtnSize, minTouch = touch, plain = true, tint = x.sub, onClick = onPlayNext)
                }
                if (onEnqueue != null && !ep.paid) {
                    Spacer(Modifier.width(if (compact) 2.dp else 4.dp))
                    RoundIconButton(
                        if (queued) Icons.AutoMirrored.Filled.PlaylistAddCheck else Icons.AutoMirrored.Filled.PlaylistAdd,
                        if (queued) "已在播放列表" else "加入播放列表",
                        size = iconBtnSize,
                        minTouch = touch,
                        plain = true,
                        tint = enqueueTint,
                        onClick = onEnqueue,
                    )
                }
            }
        }
    }
}

@Composable
fun PodcastRow(p: Podcast, highlightWords: List<String> = emptyList(), onOpen: () -> Unit) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dims.radius))
            .pressable(pressedScale = 0.98f) { onOpen() }
            .padding(vertical = 10.dp, horizontal = 4.dp),
    ) {
        Cover(p.coverUrl, Dims.cover, title = p.title, color = p.color)
        Spacer(Modifier.width(Dims.gap))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val titleText = remember(p.title, highlightWords, x.accentText) {
                highlight(p.title, highlightWords, x.accentText)
            }
            Text(titleText, style = MaterialTheme.typography.titleMedium, color = x.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(
                p.author.takeIf { it.isNotEmpty() && it != p.title },
                p.subscriptionCount.takeIf { it > 0 }?.let { "${Fmt.count(it)} 人订阅" },
                Fmt.date(p.latestEpisodePubDate).takeIf { it.isNotEmpty() }?.let { "$it 更新" },
            ).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.description.isNotEmpty()) Text(p.description, style = MaterialTheme.typography.bodySmall, color = x.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ErrorBox(message: String, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(32.dp)) {
        Text(message, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(Dims.gap))
        BigButton("重试", tinted = true, onClick = onRetry)
    }
}

/** 缓存页手动刷新失败时的内联提示条：保留已有内容，提供 ≥64dp 大触控「重试」按钮，下次刷新成功自动消失 */
@Composable
fun RefreshErrorBanner(
    message: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retrying: Boolean = false,
) {
    val x = Xyz
    val errColor = MaterialTheme.colorScheme.error
    var lastMessage by remember { mutableStateOf("") }
    if (!message.isNullOrBlank()) lastMessage = message
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(tween(220)) + expandVertically(tween(220)),
        exit = fadeOut(tween(160)) + shrinkVertically(tween(160)),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(18.dp)
        val bg = errColor.copy(alpha = if (x.dark) 0.16f else 0.08f)
        val border = errColor.copy(alpha = if (x.dark) 0.42f else 0.28f)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
                .clip(shape)
                .background(bg)
                .border(1.dp, border, shape)
                .padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Icon(
                Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = errColor,
                modifier = Modifier.size(26.dp),
            )
            Text(
                lastMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = x.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .heightIn(min = 64.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(errColor.copy(alpha = if (x.dark) 0.24f else 0.14f))
                    .pressable(enabled = !retrying) { onRetry() }
                    .alpha(if (retrying) 0.45f else 1f)
                    .padding(horizontal = 20.dp),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = errColor, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(6.dp))
                Text("重试", style = MaterialTheme.typography.labelLarge, color = errColor, maxLines = 1)
            }
        }
    }
}

@Composable
fun ErrorBox(error: com.ryan.xyzcar.ui.UiError, onRetry: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().padding(32.dp),
    ) {
        Text(error.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        if (error.hint.isNotBlank()) {
            Text(error.hint, style = MaterialTheme.typography.bodyMedium, color = Xyz.sub)
        }
        Spacer(Modifier.height(Dims.gap - 6.dp))
        BigButton("重试", tinted = true, onClick = onRetry)
    }
}

@Composable
fun EmptyBox(text: String) {
    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = Xyz.sub)
    }
}

@Composable
fun SkeletonRows(count: Int = 5) {
    val t = rememberInfiniteTransition(label = "skeleton")
    val a by t.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    val c = Xyz.fill
    Column(verticalArrangement = Arrangement.spacedBy(Dims.gap), modifier = Modifier.alpha(a)) {
        repeat(count) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 4.dp)) {
                Box(Modifier.size(Dims.cover).clip(RoundedCornerShape(10.dp)).background(c))
                Spacer(Modifier.width(Dims.gap))
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth(0.4f).height(20.dp).clip(RoundedCornerShape(6.dp)).background(c))
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth(0.8f).height(26.dp).clip(RoundedCornerShape(6.dp)).background(c))
                }
                Box(Modifier.size(68.dp).clip(CircleShape).background(c))
            }
        }
    }
}

@Composable
private fun AutoLoadTrigger(
    key: Any,
    loading: Boolean,
    end: Boolean,
    blocked: Boolean = false,
    prefetchThreshold: Int,
    lastVisibleIndex: () -> Int,
    totalItemsCount: () -> Int,
    onLoadMore: () -> Unit,
) {
    val nearEnd by remember(key, prefetchThreshold) {
        derivedStateOf {
            val total = totalItemsCount()
            total > 0 && lastVisibleIndex() >= total - prefetchThreshold
        }
    }
    LaunchedEffect(nearEnd, loading, end, blocked) {
        if (nearEnd && !loading && !end && !blocked) onLoadMore()
    }
}

@Composable
private fun LoadingFooter() {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Xyz.accent)
    }
}

@Composable
fun AutoLoadList(
    state: LazyListState,
    loading: Boolean,
    end: Boolean,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    blocked: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(bottom = 24.dp),
    content: LazyListScope.() -> Unit,
) {
    AutoLoadTrigger(
        key = state,
        loading = loading,
        end = end,
        blocked = blocked,
        prefetchThreshold = 3,
        lastVisibleIndex = { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
        totalItemsCount = { state.layoutInfo.totalItemsCount },
        onLoadMore = onLoadMore,
    )
    LazyColumn(state = state, contentPadding = contentPadding, modifier = modifier.fillMaxSize()) {
        content()
        if (loading) {
            item("__loading") { LoadingFooter() }
        }
    }
}

internal fun <T> retryPagedFooter(h: PagedHolder<T>, onRefreshRetry: (() -> Unit)? = null) {
    if (h.lastErrorWasRefresh && onRefreshRetry != null) onRefreshRetry() else h.retry()
}

@Composable
fun <T> AutoLoadGrid(
    h: PagedHolder<T>,
    state: LazyGridState,
    minCell: Dp,
    horizontalGap: Dp = 28.dp,
    verticalGap: Dp = 0.dp,
    onRetry: (() -> Unit)? = null,
    content: LazyGridScope.() -> Unit,
) {
    AutoLoadTrigger(
        key = state,
        loading = h.loading,
        end = h.end,
        blocked = h.error != null,
        prefetchThreshold = 4,
        lastVisibleIndex = { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
        totalItemsCount = { state.layoutInfo.totalItemsCount },
        onLoadMore = h::loadMore,
    )
    LazyVerticalGrid(
        state = state,
        columns = GridCells.Adaptive(minCell),
        horizontalArrangement = Arrangement.spacedBy(horizontalGap),
        verticalArrangement = Arrangement.spacedBy(verticalGap),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        content()
        if (h.loading && h.loadedOnce) item(span = { GridItemSpan(maxLineSpan) }) { LoadingFooter() }
        if (h.error != null && h.items.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { ErrorBox(h.error!!) { retryPagedFooter(h, onRetry) } }
        }
    }
}

@Composable
private fun <T> PagedPhaseSwap(
    h: PagedHolder<T>,
    empty: String,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = { h.refresh() },
    content: @Composable () -> Unit,
) {
    Swap(
        loadPhase(!h.loadedOnce && h.loading, h.error != null && h.items.isEmpty(), h.loadedOnce && h.items.isEmpty()),
        modifier,
    ) { phase ->
        when (phase) {
            0 -> SkeletonRows()
            1 -> ErrorBox(h.error.orEmpty(), onRetry)
            2 -> EmptyBox(empty)
            else -> content()
        }
    }
}

@Composable
fun <T> PagedBody(
    h: PagedHolder<T>,
    empty: String,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = { h.refresh() },
    content: LazyListScope.() -> Unit,
) {
    PagedPhaseSwap(h, empty, modifier, onRetry) {
        AutoLoadList(h.listState, h.loading, h.end, h::loadMore) {
            content()
            if (h.error != null) item { ErrorBox(h.error!!) { retryPagedFooter(h, onRetry) } }
        }
    }
}

@Composable
fun <T> PagedGridBody(
    h: PagedHolder<T>,
    empty: String,
    minCell: Dp,
    modifier: Modifier = Modifier,
    horizontalGap: Dp = 28.dp,
    verticalGap: Dp = 0.dp,
    onRetry: () -> Unit = { h.refresh() },
    content: LazyGridScope.() -> Unit,
) {
    PagedPhaseSwap(h, empty, modifier, onRetry) {
        AutoLoadGrid(
            h, h.gridState, minCell,
            horizontalGap = horizontalGap,
            verticalGap = verticalGap,
            onRetry = onRetry,
            content = content,
        )
    }
}

@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(Xyz.line))
