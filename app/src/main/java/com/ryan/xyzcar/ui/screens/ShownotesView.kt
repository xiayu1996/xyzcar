package com.ryan.xyzcar.ui.screens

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
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.size.Scale
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.components.LocalCoverOverride
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.theme.Xyz

@Composable
fun ShownotesView(vm: AppViewModel, ep: Episode, omitChapters: Boolean = false, modifier: Modifier = Modifier) {
    RichShownotesContent(
        ep = ep,
        textColor = MaterialTheme.colorScheme.onSurface,
        linkColor = MaterialTheme.colorScheme.primary,
        imagePlaceholder = Xyz.fill,
        imageBorder = Xyz.border,
        fontSize = 23.sp,
        omitChapters = omitChapters,
        onSeek = { ms -> vm.player.playAt(ep, ms) },
        onOpenPodcast = vm::openPodcast,
        onOpenEpisode = vm::openEpisodeById,
        modifier = modifier,
    )
}

/**
 * 图文混排 Shownotes 渲染器：
 * - 完整保留段落、加粗、小宇宙节目/单集内链与高亮可点击时间戳
 * - 原生渲染 shownotes 中的配图（圆角卡片 + 微描边，兼容离线截图覆盖）
 */
@Composable
fun RichShownotesContent(
    ep: Episode,
    textColor: Color,
    linkColor: Color,
    imagePlaceholder: Color,
    imageBorder: Color = Color.White.copy(alpha = 0.10f),
    fontSize: TextUnit = 20.sp,
    omitChapters: Boolean = false,
    onSeek: (Long) -> Unit,
    onOpenPodcast: (String) -> Unit = {},
    onOpenEpisode: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val rawHtml = remember(ep.eid, ep.shownotes, ep.description) {
        ep.shownotes.ifEmpty { ep.description.replace("\n", "<br>") }
    }
    val blocks = remember(rawHtml, omitChapters) { ShownotesParser.parseBlocks(rawHtml, omitChapters = omitChapters) }
    val fgArgb = textColor.toArgb()
    val linkArgb = linkColor.toArgb()
    // AndroidView 不读取 Compose 的 LocalDensity，手动换算成像素以跟随自动适配与显示大小
    val textSizePx = with(LocalDensity.current) { fontSize.toPx() }

    if (blocks.isEmpty()) {
        Text("暂无节目简介", style = MaterialTheme.typography.bodyLarge, color = textColor.copy(alpha = 0.55f), modifier = modifier)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = modifier.fillMaxWidth()) {
        blocks.forEachIndexed { idx, block ->
            when (block) {
                is ShownotesParser.ContentBlock.RichText -> {
                    val spanned = remember(ep.eid, idx, block.html) {
                        buildSpannedBlock(block.html, onSeek, onOpenPodcast, onOpenEpisode)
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
                            tv.text = spanned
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
    val override = LocalCoverOverride.current?.invoke(url)
    if (override != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(placeholderBg)
                .border(1.dp, borderColor, RoundedCornerShape(14.dp)),
        ) {
            Image(
                override,
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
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
    val loaded = painter.state is AsyncImagePainter.State.Success
    // 图片加载失败或尚未完成时不占大块灰底占位框，加载成功后平滑展开
    AnimatedVisibility(
        visible = loaded,
        enter = fadeIn(tween(240)) + expandVertically(tween(240)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(placeholderBg)
                .border(1.dp, borderColor, RoundedCornerShape(14.dp)),
        ) {
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            )
        }
    }
}

private val XYZ_LINK = Regex("""xiaoyuzhoufm\.com/(podcast|episode)/([0-9a-zA-Z]+)""")

private fun buildSpannedBlock(
    html: String,
    onSeek: (Long) -> Unit,
    onOpenPodcast: (String) -> Unit,
    onOpenEpisode: (String) -> Unit,
): CharSequence {
    val spanned = SpannableStringBuilder(HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT))
    while (spanned.isNotEmpty() && spanned.first().isWhitespace()) spanned.delete(0, 1)
    while (spanned.isNotEmpty() && spanned.last().isWhitespace()) spanned.delete(spanned.length - 1, spanned.length)
    // 小宇宙节目 / 单集链接在应用内打开：车机多半没有浏览器
    spanned.getSpans(0, spanned.length, URLSpan::class.java).forEach { span ->
        val m = XYZ_LINK.find(span.url) ?: return@forEach
        val (kind, id) = m.destructured
        val start = spanned.getSpanStart(span)
        val end = spanned.getSpanEnd(span)
        spanned.removeSpan(span)
        spanned.setSpan(object : ClickableSpan() {
            override fun onClick(widget: View) = if (kind == "podcast") onOpenPodcast(id) else onOpenEpisode(id)
            override fun updateDrawState(ds: TextPaint) {
                super.updateDrawState(ds)
                ds.isUnderlineText = false
                ds.isFakeBoldText = true
            }
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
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
    return spanned
}

/**
 * Spotify 风格章节列表：与文字稿、播放列表共享同一套设计语言（圆角磨砂卡片 + 当前项左侧弹性 4dp 主题色竖条 + 微音律条 + 章内细进度条）。
 */
@Composable
fun ChapterList(
    chapters: List<ShownotesParser.Chapter>,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    accent: Color,
    darkGlass: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeIdx = remember(chapters, positionMs / 1000L) { ShownotesParser.currentChapter(chapters, positionMs) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        chapters.forEachIndexed { i, ch ->
            val nextSec = chapters.getOrNull(i + 1)?.seconds ?: (durationMs / 1000L).toInt().coerceAtLeast(ch.seconds + 1)
            val isActive = i == activeIdx
            val chapterProgress = when {
                activeIdx >= 0 && i < activeIdx -> 1f
                isActive && nextSec > ch.seconds -> ((positionMs / 1000f - ch.seconds) / (nextSec - ch.seconds)).coerceIn(0f, 1f)
                else -> 0f
            }
            SpotifyChapterRow(
                index = i,
                chapter = ch,
                isActive = isActive,
                playing = playing && isActive,
                chapterProgress = chapterProgress,
                accent = accent,
                darkGlass = darkGlass,
                onClick = { onSeek(ch.seconds * 1000L) },
            )
        }
    }
}

@Composable
private fun SpotifyChapterRow(
    index: Int,
    chapter: ShownotesParser.Chapter,
    isActive: Boolean,
    playing: Boolean,
    chapterProgress: Float,
    accent: Color,
    darkGlass: Boolean,
    onClick: () -> Unit,
) {
    val x = Xyz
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
    val animProg by animateFloatAsState(chapterProgress, tween(420), label = "chProg")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = focusShift.toPx() }
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(16.dp))
            .pressable(pressedScale = 0.985f) { onClick() }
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
        if (isActive && animProg > 0.01f) {
            Canvas(Modifier.fillMaxWidth().height(2.5.dp)) {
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
        ).value
    } else 0f
    Canvas(Modifier.size(width = 15.dp, height = height)) {
        val barW = 2.8.dp.toPx()
        val gap = (size.width - barW * 3f) / 2f
        val r = CornerRadius(barW / 2f)
        for (i in 0 until 3) {
            val frac = if (playing) {
                0.35f + 0.65f * ((kotlin.math.sin(phase + i * 1.45f) + 1f) / 2f)
            } else {
                listOf(0.45f, 0.75f, 0.35f)[i]
            }
            val bh = size.height * frac
            drawRoundRect(color, Offset(i * (barW + gap), size.height - bh), Size(barW, bh), r)
        }
    }
}
