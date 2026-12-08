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
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.ShownotesParser

@Composable
fun ShownotesView(vm: AppViewModel, ep: Episode, modifier: Modifier = Modifier) {
    val text = remember(ep.eid, ep.shownotes, ep.description) { buildShownotes(vm, ep) }
    val fg = MaterialTheme.colorScheme.onSurface.toArgb()
    val link = MaterialTheme.colorScheme.primary.toArgb()
    // AndroidView 不读取 Compose 的 LocalDensity，必须手动换算成像素以跟随自动适配与显示大小
    val textSizePx = with(LocalDensity.current) { 24.sp.toPx() }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextView(ctx).apply {
                setLineSpacing(0f, 1.35f)
                movementMethod = LinkMovementMethod.getInstance()
            }
        },
        update = { tv ->
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
            tv.setTextColor(fg)
            tv.setLinkTextColor(link)
            tv.text = text
        },
    )
}

private val XYZ_LINK = Regex("""xiaoyuzhoufm\.com/(podcast|episode)/([0-9a-zA-Z]+)""")

private fun buildShownotes(vm: AppViewModel, ep: Episode): CharSequence {
    val html = ep.shownotes.ifEmpty { ep.description.replace("\n", "<br>") }
        .replace(Regex("<img[^>]*>", RegexOption.IGNORE_CASE), "")
    val spanned = SpannableStringBuilder(HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT))
    while (spanned.isNotEmpty() && spanned.last().isWhitespace()) spanned.delete(spanned.length - 1, spanned.length)
    // 小宇宙节目 / 单集链接在应用内打开：车机多半没有浏览器
    spanned.getSpans(0, spanned.length, URLSpan::class.java).forEach { span ->
        val m = XYZ_LINK.find(span.url) ?: return@forEach
        val (kind, id) = m.destructured
        val start = spanned.getSpanStart(span); val end = spanned.getSpanEnd(span)
        spanned.removeSpan(span)
        spanned.setSpan(object : ClickableSpan() {
            override fun onClick(widget: View) = if (kind == "podcast") vm.openPodcast(id) else vm.openEpisodeById(id)
            override fun updateDrawState(ds: TextPaint) { super.updateDrawState(ds); ds.isUnderlineText = false; ds.isFakeBoldText = true }
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    ShownotesParser.timestamps(spanned.toString()).forEach { st ->
        spanned.setSpan(object : ClickableSpan() {
            override fun onClick(widget: View) = vm.player.playAt(ep, st.seconds * 1000L)
            override fun updateDrawState(ds: TextPaint) {
                super.updateDrawState(ds)
                ds.isUnderlineText = false
                ds.isFakeBoldText = true
            }
        }, st.start, st.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return spanned
}
