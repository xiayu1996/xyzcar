package com.ryan.xyzcar.ui.screens

import com.ryan.xyzcar.ui.components.loadPhase
import com.ryan.xyzcar.ui.components.Swap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.ryan.xyzcar.data.Category
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Chip
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.card
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.errorText
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.tintOf
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import com.ryan.xyzcar.ui.components.McIcons

/** 「综合」不是接口分类，用发现页的「为你推荐」 */
internal val ALL = Category("__all", "综合")

/**
 * 分类名里自带 emoji（🎭 人文 / 💼 商业 / 🔬 科技…）。显示时统一剥掉，
 * 改由扁平线性图标表达（原先那张 AutoAwesome 的 ✨ 已去掉，不再作为兜底）。
 */
internal fun Category.plainName(): String =
    name.replace(Regex("[\\p{So}\\p{Sk}\\uFE0F\\u200D\\u20E3]"), "").trim()

/** 关键词 → 线性图标。图标取自 Lucide（stroke 1.1，已转成 vector drawable 放在 res/drawable）。 */
private val CATEGORY_ICONS: List<Pair<String, Int>> = listOf(
    "综合" to com.ryan.xyzcar.R.drawable.cat_all,
    "人文" to com.ryan.xyzcar.R.drawable.cat_humanities,
    "商业" to com.ryan.xyzcar.R.drawable.cat_business,
    "科技" to com.ryan.xyzcar.R.drawable.cat_tech,
    "影视" to com.ryan.xyzcar.R.drawable.cat_film,
    "知识" to com.ryan.xyzcar.R.drawable.cat_knowledge,
    "音乐" to com.ryan.xyzcar.R.drawable.cat_music,
    "运动" to com.ryan.xyzcar.R.drawable.cat_sport,
    "生活" to com.ryan.xyzcar.R.drawable.cat_life,
)

/** 没有匹配到关键词就不给图标，不留装饰性符号 */
internal fun Category.iconRes(): Int? =
    CATEGORY_ICONS.firstOrNull { (k, _) -> plainName().contains(k) }?.second

/** 2026-11 实测接口的两个子 tab */
private val SUB_TABS = listOf("RECOMMEND" to "为你推荐", "HOT" to "近期热门")

internal class RecommendState {
    var selected by mutableStateOf(ALL)
    var subTab by mutableStateOf("RECOMMEND")
    var extra by mutableStateOf<List<Episode>>(emptyList())
    var refreshing by mutableStateOf(false)
}

/**
 * 分类栏（原「推荐」页顶部那一排 chip + 全部分类展开面板）。
 * 2026-12-01：推荐 tab 删除，这套东西整体搬进「发现」页。
 */
@Composable
internal fun CategoryBar(
    all: List<Category>,
    selected: Category,
    open: Boolean,
    onPick: (Category) -> Unit,
    onToggle: () -> Unit,
) {
    val x = Xyz
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        val chipState = rememberLazyListState()
        LazyRow(state = chipState, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
            items(all, key = { it.id }) { c ->
                CategoryChip(c, c.id == selected.id) { onPick(c) }
            }
        }
        LaunchedEffect(selected.id, all.size) {
            val i = all.indexOfFirst { it.id == selected.id }
            if (i >= 0) chipState.animateScrollToItem(maxOf(0, i - 1))
        }
        Spacer(Modifier.width(12.dp))
        val arrow by animateFloatAsState(if (open) 180f else 0f, tween(300), label = "arrow")
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = Dims.touch)
                .clip(RoundedCornerShape(Dims.radiusSmall))
                .background(x.fill)
                .pressable { onToggle() }
                .padding(horizontal = 20.dp),
        ) {
            Text("全部分类", style = MaterialTheme.typography.labelLarge, color = x.text)
            Icon(rememberVectorPainter(Icons.Filled.KeyboardArrowDown), null, tint = x.text, modifier = Modifier.size(30.dp).rotate(arrow))
        }
    }
}

@Composable
internal fun CategoryChip(c: Category, selected: Boolean, onClick: () -> Unit) {
    val x = Xyz
    // 选中态改成 2px 白色描边（1dp = 2px），不再用 3dp 的棕色/强调色粗边
    val border by animateColorAsState(if (selected) Color.White else x.border, tween(250), label = "catBorder")
    val bg by animateColorAsState(if (selected) x.accentFill else x.card, tween(250), label = "catBg")
    val w by animateDpAsState(if (selected) 1.dp else 1.dp, tween(250), label = "catW")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = Dims.touch)
            .clip(RoundedCornerShape(Dims.radiusSmall))
            .background(bg)
            .border(w, border, RoundedCornerShape(Dims.radiusSmall))
            .pressable(pressedScale = 0.94f) { onClick() }
            .padding(horizontal = 18.dp),
    ) {
        CategoryIcon(c, 30.dp)
        Spacer(Modifier.width(8.dp))
        Text(c.plainName(), style = MaterialTheme.typography.labelLarge, color = if (selected) x.accentText else x.text, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun CategoryIcon(c: Category, size: androidx.compose.ui.unit.Dp) {
    if (c.iconUrl.isNotEmpty()) {
        AsyncImage(c.iconUrl, null, contentScale = ContentScale.Fit, modifier = Modifier.size(size))
    } else {
        c.iconRes()?.let { res ->
            androidx.compose.foundation.Image(
                androidx.compose.ui.res.painterResource(res), null,
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Xyz.accent),
                modifier = Modifier.size(size),
            )
        }
    }
}

@Composable
internal fun CategoryPanel(all: List<Category>, selected: Category, onPick: (Category) -> Unit) {
    val x = Xyz
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        val cols = (maxWidth / 150.dp).toInt().coerceIn(3, 8)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            all.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { c ->
                        val sel = c.id == selected.id
                        val rot by animateFloatAsState(if (sel) -3f else 0f, spring(Spring.DampingRatioMediumBouncy), label = "tilt")
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .rotate(rot)
                                .clip(RoundedCornerShape(Dims.radiusSmall))
                                .background(if (sel) x.accentFill else x.fill)
                                .border(if (sel) 1.dp else 0.dp, if (sel) Color.White else Color.Transparent, RoundedCornerShape(Dims.radiusSmall))
                                .pressable(pressedScale = 0.94f) { onPick(c) }
                                .padding(vertical = 14.dp),
                        ) {
                            Text(c.plainName(), style = MaterialTheme.typography.labelLarge, color = if (sel) x.accentText else x.text, maxLines = 1)
                            Spacer(Modifier.height(6.dp))
                            CategoryIcon(c, 40.dp)
                        }
                    }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun CategoryBody(vm: AppViewModel, st: RecommendState, id: String, sub: String) {
    val h = vm.loadHolder("tab:Recommend:cat:$id:$sub") { force -> vm.repo.categoryEpisodes(id, sub, force) }
    LaunchedEffect(id, sub) { h.ensureLoaded() }
    CardsBody(vm, h.data.orEmpty(), h.loading && h.data == null, h.error.takeIf { h.data == null }, { h.load(true) }, header = {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SUB_TABS.forEach { (k, label) -> Chip(label, selected = sub == k) { st.subTab = k } }
        }
    })
}

@Composable
internal fun CardsBody(
    vm: AppViewModel,
    list: List<Episode>,
    loading: Boolean,
    error: String?,
    retry: () -> Unit,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val playingEid by vm.player.playingEid.collectAsState()
    val actions = EpisodeActions(vm)
    Swap(loadPhase(loading, error != null, false)) { phase -> when (phase) {
        0 -> SkeletonRows()
        1 -> ErrorBox(error.orEmpty(), retry)
        else -> LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 440.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (header != null) item(span = { GridItemSpan(maxLineSpan) }) { header() }
            if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyBox("暂时没有推荐内容") }
            items(list, key = { it.eid }) { ep ->
                RecommendCard(ep, playingEid == ep.eid, { actions.open(ep) }, { actions.play(ep) }, Modifier.animateItem())
            }
            if (footer != null) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { footer() } }
        }
    } }
}

@Composable
internal fun RecommendCard(ep: Episode, playing: Boolean, onOpen: () -> Unit, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val x = Xyz
    val bg = tintOf(ep.color, x)
    val shape = RoundedCornerShape(Dims.radius)
    val cardH = 176.dp
    Row(
        modifier
            .fillMaxWidth()
            .height(cardH)
            .card(shape, bg, x.shadow, null, 10.dp)
            .clip(shape)
            // 卡片本身没有播放键：点卡片就播；点「正在播」的这张卡才进详情
            .pressable(pressedScale = 0.98f) { if (playing) onOpen() else onPlay() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 封面：完全占领卡片左侧，和卡片同高、零内边距（只在左上/左下跟着卡片圆角）
        Cover(
            ep.coverUrl, cardH,
            title = ep.podcastTitle,
            color = ep.color,
            radius = 0.dp,
            modifier = Modifier
                .height(cardH)
                .clip(RoundedCornerShape(topStart = Dims.radius, bottomStart = Dims.radius, topEnd = 0.dp, bottomEnd = 0.dp)),
        )
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp)) {
            Text(ep.title, style = MaterialTheme.typography.titleLarge, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            val desc = ep.description.replace(Regex("""\[[^\]]*\.(png|jpe?g|gif|webp)]""", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").trim()
            if (desc.isNotEmpty()) {
                Text(desc, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 正在播的那张卡：给一个细播放条，代替原来的播放胶囊
                if (playing) {
                    Icon(McIcons.wave, "正在播放", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(ep.podcastTitle, style = MaterialTheme.typography.bodyMedium, color = x.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(12.dp))
                Text(Fmt.minutes(ep.durationSec).ifEmpty { "播放" }, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 1)
                if (ep.playCount > 0) {
                    Spacer(Modifier.width(12.dp))
                    Icon(rememberVectorPainter(Icons.Outlined.Headphones), null, tint = x.sub, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(Fmt.count(ep.playCount), style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 1)
                }
            }
        }
    }
}
