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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.remember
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
import com.ryan.xyzcar.ui.components.RoundIconButton
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.card
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.errorText
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.tintOf
import kotlinx.coroutines.launch

/** 个性化推荐首页；其余为官方 19 个兴趣分类 */
private val FOR_YOU = Category("__all", "为你推荐")

private val SUB_TABS = listOf("RECOMMEND" to "为你推荐", "HOT" to "近期热门", "ALL" to "全部")
private const val MAX_RECOMMEND = 36

private class RecommendState {
    var selected by mutableStateOf(FOR_YOU)
    var subTab by mutableStateOf("RECOMMEND")
    var prepended by mutableStateOf<List<Episode>>(emptyList())
    var appended by mutableStateOf<List<Episode>>(emptyList())
    var refreshing by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
}

@Composable
fun RecommendScreen(vm: AppViewModel) {
    val cats = vm.loadHolder("tab:Recommend:cats") { _ -> vm.repo.categories() }
    val st = vm.holder("tab:Recommend:state") { RecommendState() }
    LaunchedEffect(Unit) { cats.ensureLoaded() }
    val all = listOf(FOR_YOU) + cats.data.orEmpty()
    val x = Xyz
    fun fetchBatch(prepend: Boolean) {
        if (st.refreshing || st.loadingMore) return
        if (prepend) st.refreshing = true else st.loadingMore = true
        vm.viewModelScope.launch {
            runCatching { vm.repo.refreshRecommendBatch() }
                .onSuccess { batch ->
                    if (batch.isNotEmpty()) {
                        if (prepend) st.prepended = (batch + st.prepended).distinctBy { it.eid }.take(MAX_RECOMMEND)
                        else st.appended = (st.appended + batch).distinctBy { it.eid }.take(MAX_RECOMMEND)
                    }
                }
                .onFailure { vm.player.messages.value = errorText(it) }
            st.refreshing = false
            st.loadingMore = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            val chipState = rememberLazyListState()
            LazyRow(state = chipState, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
                items(all, key = { it.id }) { c ->
                    CategoryChip(c, c.id == st.selected.id) { st.selected = c; st.subTab = "RECOMMEND"; vm.categoriesOpen = false }
                }
            }
            LaunchedEffect(st.selected.id, all.size) {
                val i = all.indexOfFirst { it.id == st.selected.id }
                if (i >= 0) chipState.animateScrollToItem(maxOf(0, i - 1))
            }
            Spacer(Modifier.width(12.dp))
            AnimatedVisibility(visible = st.selected.id == FOR_YOU.id, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RoundIconButton(Icons.Filled.Refresh, "换一批", plain = true, enabled = !st.refreshing && !st.loadingMore) { fetchBatch(prepend = true) }
                    Spacer(Modifier.width(4.dp))
                }
            }
            val arrow by animateFloatAsState(if (vm.categoriesOpen) 180f else 0f, tween(300), label = "arrow")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .heightIn(min = Dims.touch)
                    .clip(RoundedCornerShape(18.dp))
                    .background(x.fill)
                    .pressable { vm.categoriesOpen = !vm.categoriesOpen }
                    .padding(horizontal = 20.dp),
            ) {
                Text("全部分类", style = MaterialTheme.typography.labelLarge, color = x.text)
                Icon(Icons.Filled.KeyboardArrowDown, null, tint = x.text, modifier = Modifier.size(30.dp).rotate(arrow))
            }
        }

        AnimatedVisibility(
            vm.categoriesOpen,
            enter = expandVertically(tween(380, easing = FastOutSlowInEasing)) + fadeIn(tween(300)),
            exit = shrinkVertically(tween(320, easing = FastOutSlowInEasing)) + fadeOut(tween(200)),
        ) {
            CategoryPanel(all, st.selected) { c -> st.selected = c; st.subTab = "RECOMMEND"; vm.categoriesOpen = false }
        }

        AnimatedContent(
            st.selected.id to st.subTab,
            transitionSpec = { (fadeIn(tween(320)) + slideInVertically(tween(320)) { it / 16 }) togetherWith fadeOut(tween(160)) },
            label = "recommendBody",
            modifier = Modifier.weight(1f),
        ) { (id, sub) ->
            if (id == FOR_YOU.id) ForYouBody(vm, st) { fetchBatch(prepend = false) } else CategoryBody(vm, st, id, sub)
        }
    }
}

@Composable
internal fun CategoryChip(c: Category, selected: Boolean, onClick: () -> Unit) {
    val x = Xyz
    val border by animateColorAsState(if (selected) x.accent else x.border, tween(250), label = "catBorder")
    val bg by animateColorAsState(if (selected) x.accentFill else x.card, tween(250), label = "catBg")
    val w by animateDpAsState(if (selected) 3.dp else 1.dp, tween(250), label = "catW")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = Dims.touch)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .border(w, border, RoundedCornerShape(18.dp))
            .pressable(pressedScale = 0.94f) { onClick() }
            .padding(horizontal = 18.dp),
    ) {
        CategoryIcon(c, 30.dp)
        Spacer(Modifier.width(8.dp))
        Text(c.name, style = MaterialTheme.typography.labelLarge, color = if (selected) x.accentText else x.text, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun CategoryIcon(c: Category, size: androidx.compose.ui.unit.Dp) {
    if (c.iconUrl.isNotEmpty()) {
        AsyncImage(c.iconUrl, null, contentScale = ContentScale.Fit, modifier = Modifier.size(size))
    } else {
        Icon(Icons.Filled.AutoAwesome, null, tint = Xyz.accent, modifier = Modifier.size(size))
    }
}

@Composable
internal fun CategoryPanel(all: List<Category>, selected: Category, onPick: (Category) -> Unit) {
    val x = Xyz
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        val cols = (maxWidth / 150.dp).toInt().coerceIn(2, 8)
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
        ) {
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
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (sel) x.accentFill else x.fill)
                                .border(if (sel) 3.dp else 0.dp, if (sel) x.accent else Color.Transparent, RoundedCornerShape(18.dp))
                                .pressable(pressedScale = 0.94f) { onPick(c) }
                                .padding(vertical = 14.dp),
                        ) {
                            Text(c.name, style = MaterialTheme.typography.labelLarge, color = if (sel) x.accentText else x.text, maxLines = 1)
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
private fun ForYouBody(vm: AppViewModel, st: RecommendState, onLoadMore: () -> Unit) {
    val h = vm.loadHolder("tab:Recommend:all") { force -> vm.repo.recommend(force) }
    LaunchedEffect(Unit) { h.ensureLoaded() }
    val list = (st.prepended + h.data.orEmpty() + st.appended).distinctBy { it.eid }.take(MAX_RECOMMEND)
    CardsBody(
        vm, list, h.loading && h.data == null, h.error.takeIf { h.data == null }, { h.load(true) },
        footer = if (list.isNotEmpty() && list.size < MAX_RECOMMEND) {
            {
                BigButton(
                    if (st.loadingMore) "加载中…" else "加载更多",
                    secondary = true, icon = Icons.Filled.Refresh, enabled = !st.loadingMore && !st.refreshing,
                ) { onLoadMore() }
            }
        } else null,
    )
}

@Composable
private fun CategoryBody(vm: AppViewModel, st: RecommendState, id: String, sub: String) {
    var forceFirst by remember(id, sub) { mutableStateOf(false) }
    val h = vm.pagedHolder<Episode>("tab:Recommend:cat:$id:$sub", { it.eid }) { key ->
        vm.repo.categoryEpisodes(id, sub, key, forceFirst).also { forceFirst = false }
    }
    LaunchedEffect(id, sub) { h.ensureLoaded() }
    val playingEid by vm.player.playingEid.collectAsState()
    val actions = EpisodeActions(vm)
    val grid = remember(id, sub) { LazyGridState() }
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        ) {
            SUB_TABS.forEach { (k, label) -> Chip(label, selected = sub == k) { st.subTab = k } }
            Spacer(Modifier.weight(1f))
            RoundIconButton(Icons.Filled.Refresh, "刷新", plain = true, enabled = !h.loading) {
                forceFirst = true; h.refresh()
            }
        }
        Swap(loadPhase(!h.loadedOnce && h.loading, h.error != null && h.items.isEmpty(), h.loadedOnce && h.items.isEmpty()), Modifier.weight(1f)) { phase ->
            when (phase) {
                0 -> SkeletonRows()
                1 -> ErrorBox(h.error.orEmpty()) { forceFirst = true; h.refresh() }
                2 -> EmptyBox("这个分类下暂时没有内容")
                else -> AutoLoadGrid(h, grid, 440.dp, verticalGap = 20.dp, horizontalGap = 20.dp) {
                    items(h.items, key = { it.eid }) { ep ->
                        RecommendCard(ep, playingEid == ep.eid, { actions.open(ep) }, { actions.play(ep) }, Modifier.animateItem())
                    }
                }
            }
        }
    }
}

@Composable
private fun CardsBody(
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
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .card(RoundedCornerShape(24.dp), bg, x.shadow, null, 10.dp)
            .pressable(pressedScale = 0.98f) { onOpen() },
    ) {
        val compact = maxWidth < 380.dp
        val coverSize = if (compact) 84.dp else 112.dp
        val pad = if (compact) 14.dp else 18.dp
        Column(Modifier.fillMaxWidth().padding(pad)) {
            Row {
                Column(Modifier.weight(1f).heightIn(min = coverSize)) {
                    Text(ep.title, style = MaterialTheme.typography.titleLarge, color = x.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    val desc = ep.description.replace(Regex("""\[[^\]]*\.(png|jpe?g|gif|webp)]""", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").trim()
                    if (desc.isNotEmpty()) Text(desc, style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(if (compact) 12.dp else 18.dp))
                Cover(ep.coverUrl, coverSize, title = ep.podcastTitle, color = ep.color, radius = 16.dp)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 播放胶囊放左下：靠驾驶位一侧
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .heightIn(min = if (compact) 60.dp else Dims.touch)
                        .clip(RoundedCornerShape(50))
                        .background(x.card.copy(alpha = if (x.dark) 0.6f else 0.85f))
                        .pressable(!ep.paid, pressedScale = 0.92f) { onPlay() }
                        .padding(horizontal = if (compact) 16.dp else 20.dp),
                ) {
                    AnimatedContent(playing, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "cardPlay") { p ->
                        Icon(if (p) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (p) "暂停" else "播放", tint = x.accent, modifier = Modifier.size(if (compact) 28.dp else 32.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (ep.paid) "付费" else Fmt.minutes(ep.durationSec).ifEmpty { "播放" }, style = MaterialTheme.typography.labelLarge, color = x.text)
                }
                Spacer(Modifier.width(14.dp))
                Text(ep.podcastTitle, style = MaterialTheme.typography.bodyMedium, color = x.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (ep.playCount > 0) {
                    Spacer(Modifier.width(12.dp))
                    Icon(Icons.Outlined.Headphones, null, tint = x.sub, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(Fmt.count(ep.playCount), style = MaterialTheme.typography.bodyMedium, color = x.sub, maxLines = 1)
                }
            }
        }
    }
}
