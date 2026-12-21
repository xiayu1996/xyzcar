package com.ryan.xyzcar.ui.screens

import android.content.ActivityNotFoundException
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.size.Scale
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.components.LocalCoverOverride
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.theme.Xyz
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal val SHOWNOTES_IMAGE_HEIGHT = 240.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShownotesView(
    ep: Episode,
    chapters: List<ShownotesParser.Chapter>,
    positionMs: State<Long>,
    durationMs: Long,
    playing: Boolean,
    accent: Color,
    darkGlass: Boolean,
    onSeek: (Long) -> Unit,
    onOpenPodcast: (String) -> Unit,
    onOpenEpisode: (String) -> Unit,
) {
    val blocks = remember(ep.shownotes, ep.description, chapters.isNotEmpty()) {
        val raw = ep.shownotes.ifEmpty { ep.description.replace("\n", "<br>") }
        ShownotesParser.parseBlocks(raw, omitChapters = chapters.isNotEmpty())
    }
    val heading = if (darkGlass) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge
    val titleColor = if (darkGlass) Color.White.copy(alpha = 0.90f) else Color.Unspecified
    val weight = if (darkGlass) FontWeight.Bold else null
    var qrLinkUrl by remember { mutableStateOf<String?>(null) }
    val chaptersRequester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val seekEnabled = !ep.paid

    if (blocks.isNotEmpty() || chapters.isEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(if (darkGlass) 12.dp else 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("节目简介", color = titleColor, style = heading, fontWeight = weight, modifier = Modifier.weight(1f))
                if (chapters.isNotEmpty()) {
                    val chipBg = if (darkGlass) Color.White.copy(alpha = 0.10f) else Xyz.accentFill
                    val chipFg = if (darkGlass) Color.White.copy(alpha = 0.90f) else Xyz.accentText
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .heightIn(min = Dims.touch)
                            .clip(RoundedCornerShape(50))
                            .background(chipBg)
                            .pressable(pressedScale = 0.95f) {
                                scope.launch { chaptersRequester.bringIntoView() }
                            }
                            .padding(horizontal = 18.dp),
                    ) {
                        Text(
                            "跳转章节 (${chapters.size})",
                            color = chipFg,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = chipFg, modifier = Modifier.size(22.dp))
                    }
                }
            }
            RichShownotesContent(
                eid = ep.eid,
                blocks = blocks,
                darkGlass = darkGlass,
                linkColor = accent,
                seekEnabled = seekEnabled,
                onSeek = onSeek,
                onOpenPodcast = onOpenPodcast,
                onOpenEpisode = onOpenEpisode,
                onOpenExternalLink = { qrLinkUrl = it },
            )
        }
    }
    if (chapters.isNotEmpty()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.bringIntoViewRequester(chaptersRequester),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("章节", color = titleColor, style = heading, fontWeight = weight, modifier = Modifier.weight(1f))
                Text(
                    "${chapters.size}", color = if (darkGlass) Color.White.copy(alpha = 0.48f) else Xyz.sub,
                    style = (if (darkGlass) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge).merge(NumberStyle),
                )
            }
            ChapterList(chapters, positionMs, durationMs, playing, accent, darkGlass, seekEnabled, onSeek)
        }
    }
    PhoneQrLinkDialog(
        url = qrLinkUrl,
        onClose = { qrLinkUrl = null },
    )
}

@Composable
private fun RichShownotesContent(
    eid: String,
    blocks: List<ShownotesParser.ContentBlock>,
    darkGlass: Boolean,
    linkColor: Color,
    seekEnabled: Boolean,
    onSeek: (Long) -> Unit,
    onOpenPodcast: (String) -> Unit,
    onOpenEpisode: (String) -> Unit,
    onOpenExternalLink: (String) -> Unit,
) {
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnOpenPodcast by rememberUpdatedState(onOpenPodcast)
    val latestOnOpenEpisode by rememberUpdatedState(onOpenEpisode)
    val latestOnOpenExternalLink by rememberUpdatedState(onOpenExternalLink)
    val textColor = if (darkGlass) Color.White.copy(alpha = 0.84f) else MaterialTheme.colorScheme.onSurface
    val imagePlaceholder = if (darkGlass) Color.White.copy(alpha = 0.08f) else Xyz.fill
    val imageBorder = if (darkGlass) Color.White.copy(alpha = 0.10f) else Xyz.border
    val fontSize = if (darkGlass) 19.sp else 23.sp
    val fgArgb = textColor.toArgb()
    val linkArgb = linkColor.toArgb()
    // AndroidView 不读取 Compose 的 LocalDensity，手动换算成像素以跟随自动适配与显示大小
    val textSizePx = with(LocalDensity.current) { fontSize.toPx() }

    if (blocks.isEmpty()) {
        Text("暂无节目简介", style = MaterialTheme.typography.bodyLarge, color = textColor.copy(alpha = 0.55f))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
        blocks.forEachIndexed { idx, block ->
            when (block) {
                is ShownotesParser.ContentBlock.RichText -> {
                    val spanned = remember(eid, idx, block.html, seekEnabled) {
                        buildSpannedBlock(
                            html = block.html,
                            seekEnabled = seekEnabled,
                            onSeek = { latestOnSeek(it) },
                            onOpenPodcast = { latestOnOpenPodcast(it) },
                            onOpenEpisode = { latestOnOpenEpisode(it) },
                            onOpenExternalLink = { latestOnOpenExternalLink(it) },
                        )
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxWidth(),
                        factory = { ctx ->
                            TextView(ctx).apply {
                                setLineSpacing(0f, 1.48f)
                                movementMethod = LinkMovementMethod.getInstance()
                            }
                        },
                        update = { tv ->
                            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
                            tv.setTextColor(fgArgb)
                            tv.setLinkTextColor(linkArgb)
                            if (tv.tag !== spanned) {
                                tv.text = spanned
                                tv.tag = spanned
                            }
                        },
                    )
                }
                is ShownotesParser.ContentBlock.Image -> {
                    ShownotesImage(block.url, imagePlaceholder, imageBorder)
                }
            }
        }
    }
}

@Composable
private fun ShownotesImage(url: String, placeholderBg: Color, borderColor: Color) {
    val shape = RoundedCornerShape(14.dp)
    val override = LocalCoverOverride.current?.invoke(url)
    if (override != null) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(SHOWNOTES_IMAGE_HEIGHT)
                .clip(shape)
                .background(placeholderBg)
                .border(1.dp, borderColor, shape),
        ) {
            Image(
                override,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }
    val ctx = LocalContext.current
    val request = remember(url) {
        ImageRequest.Builder(ctx)
            .data(url)
            .size(1200, 1200)
            .scale(Scale.FIT)
            .build()
    }
    val painter = rememberAsyncImagePainter(model = request)
    val state = painter.state
    val failed = state is AsyncImagePainter.State.Error
    val loaded = state is AsyncImagePainter.State.Success
    val imgAlpha by animateFloatAsState(if (loaded) 1f else 0f, tween(220), label = "shownotesImgAlpha")
    // 加载中预留固定高度容器，解码完成仅淡入不改变高度，避免把下方章节列表顶走；仅解码失败时收起
    AnimatedVisibility(
        visible = !failed,
        exit = fadeOut(tween(180)) + shrinkVertically(tween(200)),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(SHOWNOTES_IMAGE_HEIGHT)
                .clip(shape)
                .background(placeholderBg)
                .border(1.dp, borderColor, shape),
        ) {
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().alpha(imgAlpha),
            )
        }
    }
}

internal val XYZ_LINK = Regex(
    """^(?i:(?:https?:)?(?://)?(?:[a-z0-9-]+\.)*xiaoyuzhoufm\.com)/(podcast|episode)/([0-9a-zA-Z]+)(?=[/?#]|$)""",
)

internal fun normalizeSafeExternalUrl(url: String?): String? {
    val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val authorityStart = when {
        trimmed.startsWith("http://", ignoreCase = true) -> 7
        trimmed.startsWith("https://", ignoreCase = true) -> 8
        else -> return null
    }
    if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
    // 拦截 OkHttp 静默折叠多余斜杠/反斜杠导致把路径首段解析成 host 的畸形 URL
    val firstAuthorityChar = trimmed.getOrNull(authorityStart) ?: return null
    if (firstAuthorityChar in "/\\?#@:") return null
    val parsed = trimmed.toHttpUrlOrNull() ?: return null
    if ((parsed.scheme != "http" && parsed.scheme != "https") || parsed.host.isEmpty()) return null
    return parsed.toString()
}

internal fun launchExternalActivitySafely(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (_: ActivityNotFoundException) {
    // 车机多半没有浏览器，静默忽略避免崩溃
    false
} catch (_: SecurityException) {
    // 车机系统限制外部 Activity 启动时静默忽略避免崩溃
    false
}

internal sealed interface ShownotesLinkTarget {
    data class Podcast(val pid: String) : ShownotesLinkTarget
    data class Episode(val eid: String) : ShownotesLinkTarget
    data class ExternalQr(val url: String) : ShownotesLinkTarget
}

internal fun classifyShownotesLink(rawUrl: String?): ShownotesLinkTarget? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val m = XYZ_LINK.find(trimmed)
    if (m != null) {
        val (kind, id) = m.destructured
        return if (kind == "podcast") ShownotesLinkTarget.Podcast(id) else ShownotesLinkTarget.Episode(id)
    }
    return normalizeSafeExternalUrl(trimmed)?.let(ShownotesLinkTarget::ExternalQr)
}

private fun buildSpannedBlock(
    html: String,
    seekEnabled: Boolean,
    onSeek: (Long) -> Unit,
    onOpenPodcast: (String) -> Unit,
    onOpenEpisode: (String) -> Unit,
    onOpenExternalLink: (String) -> Unit,
): CharSequence {
    val spanned = SpannableStringBuilder(HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT))
    while (spanned.isNotEmpty() && spanned.first().isWhitespace()) spanned.delete(0, 1)
    while (spanned.isNotEmpty() && spanned.last().isWhitespace()) spanned.delete(spanned.length - 1, spanned.length)
    // 小宇宙节目 / 单集链接在应用内打开；外部 http(s) 链接改为车机内手机扫码接力弹窗，绝不拉起外部浏览器
    spanned.getSpans(0, spanned.length, URLSpan::class.java).forEach { span ->
        val start = spanned.getSpanStart(span)
        val end = spanned.getSpanEnd(span)
        spanned.removeSpan(span)
        if (start < 0 || end < start) return@forEach
        when (val target = classifyShownotesLink(span.url)) {
            is ShownotesLinkTarget.Podcast -> {
                spanned.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) = onOpenPodcast(target.pid)
                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.isUnderlineText = false
                        ds.isFakeBoldText = true
                    }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            is ShownotesLinkTarget.Episode -> {
                spanned.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) = onOpenEpisode(target.eid)
                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.isUnderlineText = false
                        ds.isFakeBoldText = true
                    }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            is ShownotesLinkTarget.ExternalQr -> {
                spanned.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) = onOpenExternalLink(target.url)
                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.isUnderlineText = true
                    }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            null -> Unit
        }
    }
    if (seekEnabled) {
        ShownotesParser.timestamps(spanned.toString()).forEach { st ->
            spanned.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = onSeek(st.seconds * 1000L)
                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.isUnderlineText = false
                    ds.isFakeBoldText = true
                }
            }, st.start, st.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return spanned
}

/**
 * Spotify 风格章节列表：与文字稿、播放列表共享同一套设计语言（圆角磨砂卡片 + 当前项左侧弹性 4dp 主题色竖条 + 微音律条 + 章内细进度条）。
 */
@Composable
private fun ChapterList(
    chapters: List<ShownotesParser.Chapter>,
    positionMs: State<Long>,
    durationMs: Long,
    playing: Boolean,
    accent: Color,
    darkGlass: Boolean,
    seekEnabled: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 半秒一次的播放进度只更新当前行，跨章节时再更新列表。
    val activeIdx by remember(chapters, positionMs) { derivedStateOf { ShownotesParser.currentChapter(chapters, positionMs.value) } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        chapters.forEachIndexed { i, ch ->
            SpotifyChapterRow(
                index = i,
                chapter = ch,
                positionMs = positionMs.takeIf { i == activeIdx },
                endMs = chapters.getOrNull(i + 1)?.seconds?.times(1000L) ?: durationMs,
                playing = playing && i == activeIdx,
                accent = accent,
                darkGlass = darkGlass,
                enabled = seekEnabled,
                onClick = { if (seekEnabled) onSeek(ch.seconds * 1000L) },
            )
        }
    }
}

@Composable
private fun SpotifyChapterRow(
    index: Int,
    chapter: ShownotesParser.Chapter,
    positionMs: State<Long>?,
    endMs: Long,
    playing: Boolean,
    accent: Color,
    darkGlass: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val x = Xyz
    val isActive = positionMs != null
    val textMain = if (darkGlass) Color.White else x.text
    val bg by animateColorAsState(
        targetValue = when {
            isActive && darkGlass -> accent.copy(alpha = 0.18f)
            isActive -> x.accentFill.copy(alpha = 0.72f)
            darkGlass -> Color.White.copy(alpha = 0.04f)
            else -> x.card
        },
        animationSpec = tween(300),
        label = "chRowBg",
    )
    val border by animateColorAsState(
        targetValue = when {
            isActive -> accent.copy(alpha = if (darkGlass) 0.30f else 0.45f)
            darkGlass -> Color.Transparent
            else -> x.border.copy(alpha = 0.7f)
        },
        animationSpec = tween(300),
        label = "chRowBorder",
    )
    val barHeight by animateDpAsState(
        targetValue = if (isActive) 28.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = 300f),
        label = "chBarH",
    )
    val focusShift by animateDpAsState(
        targetValue = if (isActive) 2.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 300f),
        label = "chShift",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = focusShift.toPx() }
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(16.dp))
            .pressable(enabled = enabled, pressedScale = 0.985f) { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 与文字稿完全一致的左侧弹性指示条
            Box(
                Modifier
                    .padding(end = if (isActive) 10.dp else 0.dp)
                    .width(if (isActive) 4.dp else 0.dp)
                    .height(barHeight)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (isActive) accent else Color.Transparent),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        Fmt.clock(chapter.seconds * 1000L),
                        color = if (isActive) accent else textMain.copy(alpha = if (darkGlass) 0.56f else 0.54f),
                        style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                    )
                    if (isActive) {
                        MiniWaveBars(playing = playing, color = accent, height = 13.dp)
                    } else {
                        Text(
                            "%02d".format(index + 1),
                            color = textMain.copy(alpha = if (darkGlass) 0.28f else 0.30f),
                            style = MaterialTheme.typography.labelSmall.merge(NumberStyle),
                        )
                    }
                }
                Text(
                    chapter.label,
                    color = textMain.copy(alpha = if (isActive) 1f else if (darkGlass) 0.86f else 0.90f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (positionMs != null) {
            val startMs = chapter.seconds * 1000L
            val span = (endMs - startMs).coerceAtLeast(1000L)
            val fraction = ((positionMs.value - startMs).toFloat() / span).coerceIn(0f, 1f)
            val animProg by animateFloatAsState(fraction, tween(420), label = "chProg")
            if (fraction > 0.01f) Canvas(Modifier.fillMaxWidth().height(2.5.dp)) {
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(textMain.copy(alpha = 0.12f), cornerRadius = r)
                drawRoundRect(accent, size = Size(size.width * animProg, size.height), cornerRadius = r)
            }
        }
    }
}

/** 当前章节微音律条：播放时 3 根错峰柔顺律动，暂停时安静收低 */
@Composable
private fun MiniWaveBars(playing: Boolean, color: Color, height: Dp) {
    val phase = if (playing) {
        rememberInfiniteTransition(label = "wave").animateFloat(
            initialValue = 0f,
            targetValue = (2 * Math.PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
            label = "wavePhase",
        )
    } else null
    Canvas(Modifier.size(width = 15.dp, height = height)) {
        val barW = 2.8.dp.toPx()
        val gap = (size.width - barW * 3f) / 2f
        val r = CornerRadius(barW / 2f)
        for (i in 0 until 3) {
            val frac = if (phase != null) {
                0.35f + 0.65f * ((kotlin.math.sin(phase.value + i * 1.45f) + 1f) / 2f)
            } else {
                listOf(0.45f, 0.75f, 0.35f)[i]
            }
            val bh = size.height * frac
            drawRoundRect(color, Offset(i * (barW + gap), size.height - bh), Size(barW, bh), r)
        }
    }
}
