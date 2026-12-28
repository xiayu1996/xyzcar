package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.ui.components.cellMotion
import com.ryan.xyzcar.data.CategoryEntry
import com.ryan.xyzcar.data.CategoryFeed
import com.ryan.xyzcar.data.CategoryFeedLoader
import com.ryan.xyzcar.data.CategoryItem
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.PagedGridBody
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.XyzColors
import com.ryan.xyzcar.ui.theme.contrastRatio
import com.ryan.xyzcar.ui.theme.parseHex
import com.ryan.xyzcar.ui.theme.tintOf

private val GRID_PADDING = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp)
/** 大卡片和小卡片共用一套网格，列数随宽度变化 */
private const val DAILY_MIN_DP = 400f
private const val MORE_MIN_DP = 196f
private const val GAP_DP = 18f

/** 有每日推荐的分类用大卡片，其余收在「更多分类」 */
@Composable
internal fun CategoryGrid(
    entries: List<CategoryEntry>,
    state: LazyGridState = rememberLazyGridState(),
    onPick: (CategoryEntry) -> Unit,
) {
    val daily = entries.filter { it.dailyId != null }
    val more = entries.filter { it.dailyId == null }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dailyCols = columns(maxWidth.value, DAILY_MIN_DP)
        val moreCols = columns(maxWidth.value, MORE_MIN_DP)
        val total = dailyCols * moreCols
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Fixed(total),
            horizontalArrangement = Arrangement.spacedBy(GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(GAP_DP.dp),
            contentPadding = GRID_PADDING,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(daily, key = { it.key }, span = { GridItemSpan(total / dailyCols) }) { DailyCategoryCard(it) { onPick(it) } }
            if (more.isNotEmpty()) {
                if (daily.isNotEmpty()) item("more-title", span = { GridItemSpan(maxLineSpan) }) {
                    Text("更多分类", style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
                }
                items(more, key = { it.key }, span = { GridItemSpan(total / moreCols) }) { c ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 90.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Xyz.card)
                            .border(1.dp, Xyz.border, RoundedCornerShape(20.dp))
                            .pressable(pressedScale = 0.96f) { onPick(c) }
                            .padding(horizontal = 14.dp),
                    ) {
                        Text(c.name, style = MaterialTheme.typography.titleSmall, color = Xyz.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun columns(widthDp: Float, minDp: Float): Int = ((widthDp + GAP_DP) / (minDp + GAP_DP)).toInt().coerceAtLeast(1)

@Composable
private fun DailyCategoryCard(c: CategoryEntry, onClick: () -> Unit) {
    val x = Xyz
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 148.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(tintOf(c.color, x))
            .pressable(pressedScale = 0.97f) { onClick() }
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(c.name, style = MaterialTheme.typography.titleLarge, color = x.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.description.isNotEmpty()) {
                Text(c.description, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (c.covers.isNotEmpty()) CoverStack(c, Modifier.padding(start = 16.dp))
    }
}

/** 今天推荐的前两张封面，前后叠放 */
@Composable
private fun CoverStack(c: CategoryEntry, modifier: Modifier) {
    Box(modifier.size(width = 132.dp, height = 88.dp)) {
        c.covers.getOrNull(1)?.let {
            Box(Modifier.align(Alignment.CenterStart).graphicsLayer { alpha = 0.75f }) { Cover(it, 70.dp, title = c.name, color = c.color, radius = 12.dp) }
        }
        Box(Modifier.align(Alignment.CenterEnd)) { Cover(c.covers.first(), 88.dp, title = c.name, color = c.color, radius = 14.dp) }
    }
}

@Composable
internal fun CategoryGridSkeleton() = SkeletonCards(DAILY_MIN_DP, 148f)

@Composable
private fun SkeletonCards(minDp: Float, heightDp: Float) {
    val t = rememberInfiniteTransition(label = "cardSkeleton")
    val a by t.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    val fill = Xyz.fill
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = columns(maxWidth.value, minDp)
        Column(Modifier.padding(GRID_PADDING).graphicsLayer { alpha = a }, verticalArrangement = Arrangement.spacedBy(GAP_DP.dp)) {
            repeat(3) {
                Row(horizontalArrangement = Arrangement.spacedBy(GAP_DP.dp)) {
                    repeat(cols) { Box(Modifier.weight(1f).height(heightDp.dp).clip(RoundedCornerShape(24.dp)).background(fill)) }
                }
            }
        }
    }
}

/** 分类主题色做标题；浅色在白底上看不清时逐步往正文色靠 */
internal fun categoryTitleColor(c: ThemeColor?, x: XyzColors): Color {
    val base = parseHex(c?.original.orEmpty()) ?: return x.text
    return listOf(0.2f, 0.4f, 0.6f).map { lerp(base, x.text, it) }.firstOrNull { contrastRatio(it, x.bg) >= 4.5f } ?: x.text
}

private class CategoryPageState {
    var day = ""
}

/** 一页滑到底：各天的每日推荐，然后是同主题的无限流 */
@Composable
fun CategoryDetailScreen(vm: AppViewModel, entry: CategoryEntry, onBack: (() -> Unit)?) {
    val h = vm.holder("cat:${entry.key}:loader") { CategoryFeedLoader(entry, vm.repo::categoryDaily, vm.repo::categoryFeed) }.let { loader ->
        vm.pagedHolder<CategoryItem>("cat:${entry.key}:items", { it.key }) { loader.load(it) }
    }
    val st = vm.holder("cat:${entry.key}:state") { CategoryPageState() }
    LaunchedEffect(entry.key) {
        val today = CategoryFeed.day()
        if (st.day != today) h.refresh() else h.ensureLoaded()
        st.day = today
    }
    val playingEid by vm.player.playingEid.collectAsState()
    val actions = EpisodeActions(vm)
    Column(Modifier.fillMaxSize()) {
        CategoryDetailHeader(entry, onBack)
        PagedGridBody(
            h = h,
            empty = "这个分类下暂时没有内容",
            minCell = 440.dp,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalGap = 20.dp,
            verticalGap = 20.dp,
            prefetchThreshold = 9,
            skeleton = { SkeletonCards(440f, 226f) },
        ) {
            items(
                h.items,
                key = { it.key },
                span = { if (it is CategoryItem.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { it is CategoryItem.Header },
            ) { item ->
                when (item) {
                    is CategoryItem.Header -> CategorySectionHeader(item, cellMotion())
                    is CategoryItem.Ep -> item.episode.let { ep ->
                        RecommendCard(ep, playingEid == ep.eid, { actions.open(ep) }, { actions.play(ep) }, cellMotion())
                    }
                }
            }
        }
    }
}

@Composable
internal fun CategoryDetailHeader(entry: CategoryEntry, onBack: (() -> Unit)?) {
    ScreenHeader(entry.name, onBack, titleColor = categoryTitleColor(entry.color, Xyz)) {
        if (entry.dailyId != null) Text("每天 6:00 更新", style = MaterialTheme.typography.bodyMedium, color = Xyz.sub, maxLines = 1)
    }
}

@Composable
internal fun CategorySectionHeader(h: CategoryItem.Header, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp).semantics { heading() },
    ) {
        Text(h.title, style = MaterialTheme.typography.titleLarge.merge(NumberStyle), color = Xyz.text, fontWeight = FontWeight.Bold, modifier = Modifier.alignByBaseline())
        if (h.hint.isNotEmpty()) Text(h.hint, style = MaterialTheme.typography.bodyMedium, color = Xyz.sub, modifier = Modifier.alignByBaseline())
    }
}
