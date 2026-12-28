package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.requiredSize
import com.ryan.xyzcar.ui.components.MorphPlayPauseIcon
import com.ryan.xyzcar.ui.components.LoadingArc
import com.ryan.xyzcar.ui.components.flightStart
import com.ryan.xyzcar.ui.components.rememberCoverSpot
import com.ryan.xyzcar.ui.components.LocalCoverFlight
import com.ryan.xyzcar.ui.components.rememberLoading
import com.ryan.xyzcar.ui.components.cellMotion
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.LoadHolder
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.RefreshErrorBanner
import com.ryan.xyzcar.ui.components.SkeletonRows
import com.ryan.xyzcar.ui.components.Swap
import com.ryan.xyzcar.ui.components.card
import com.ryan.xyzcar.ui.components.loadPhase
import com.ryan.xyzcar.ui.components.pressable
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.tintOf

private val WHITESPACE_REGEX = Regex("\\s+")
internal const val MAX_RECOMMEND = 36

internal fun sanitizeDescription(description: String): String =
    description.replace(ShownotesParser.imgTag, "").replace(WHITESPACE_REGEX, " ").trim()

internal class RecommendState {
    var prepended by mutableStateOf<List<Episode>>(emptyList())
    var appended by mutableStateOf<List<Episode>>(emptyList())
    var refreshing by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var batchError by mutableStateOf<String?>(null)
    var lastBatchPrepend by mutableStateOf(true)
    val gridState = LazyGridState()
}

@Composable
internal fun ForYouBody(
    vm: AppViewModel,
    h: LoadHolder<List<Episode>>,
    st: RecommendState,
    onLoadMore: () -> Unit,
    onRetryBatch: () -> Unit,
) {
    val list = (st.prepended + h.data.orEmpty() + st.appended).distinctBy { it.eid }.take(MAX_RECOMMEND)
    val bannerError = if (list.isNotEmpty() || h.data != null) st.batchError ?: h.error else null
    Column(Modifier.fillMaxSize()) {
        RefreshErrorBanner(
            message = bannerError,
            onRetry = { if (st.batchError != null) onRetryBatch() else h.load(true) },
            retrying = st.refreshing || st.loadingMore || h.loading,
        )
        CardsBody(
            vm, list, st.gridState, h.loading && h.data == null, h.error.takeIf { h.data == null }, { h.load(true) },
            modifier = Modifier.weight(1f).fillMaxWidth(),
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
}

@Composable
private fun CardsBody(
    vm: AppViewModel,
    list: List<Episode>,
    gridState: LazyGridState,
    loading: Boolean,
    error: String?,
    retry: () -> Unit,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null,
) {
    val playingEid by vm.player.playingEid.collectAsState()
    val actions = EpisodeActions(vm)
    Swap(loadPhase(loading, error != null, false), modifier = modifier) { phase ->
        when (phase) {
            0 -> SkeletonRows()
            1 -> ErrorBox(error.orEmpty(), retry)
            else -> LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 440.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyBox("暂时没有推荐内容") }
                items(list, key = { it.eid }) { ep ->
                    RecommendCard(ep, playingEid == ep.eid, { actions.open(ep) }, { actions.play(ep) }, cellMotion())
                }
                if (footer != null) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { footer() } }
            }
        }
    }
}

@Composable
internal fun RecommendCard(ep: Episode, playing: Boolean, onOpen: () -> Unit, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val x = Xyz
    val bg = tintOf(ep.color, x)
    val loading by rememberLoading(ep.eid)
    val flight = LocalCoverFlight.current
    val spot = rememberCoverSpot()
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .alpha(if (ep.paid) 0.55f else 1f)
            .card(RoundedCornerShape(24.dp), bg, x.shadow, null, 10.dp)
            .pressable(pressedScale = 0.98f) { flight?.depart(ep, spot.at); onOpen() },
    ) {
        val compact = maxWidth < 380.dp
        val coverSize = if (compact) 84.dp else 104.dp
        val titleMinH = maxOf(coverSize, 108.dp)
        val pad = if (compact) 14.dp else 18.dp
        Column(Modifier.fillMaxWidth().padding(pad)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).heightIn(min = titleMinH), verticalArrangement = Arrangement.Center) {
                    Text(ep.title, style = MaterialTheme.typography.titleLarge, color = x.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(if (compact) 12.dp else 18.dp))
                Cover(ep.coverUrl, coverSize, Modifier.flightStart(flight, ep.eid, spot), title = ep.podcastTitle, color = ep.color, radius = 16.dp)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 播放胶囊放左下：靠驾驶位一侧
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .heightIn(min = if (compact) 64.dp else Dims.touch)
                        .clip(RoundedCornerShape(50))
                        .background(x.card.copy(alpha = if (x.dark) 0.6f else 0.85f))
                        .pressable(!ep.paid, pressedScale = 0.92f) { onPlay() }
                        .padding(horizontal = if (compact) 16.dp else 20.dp),
                ) {
                    if (ep.paid) {
                        Icon(
                            Icons.Outlined.Lock,
                            contentDescription = "付费单集暂不支持播放",
                            tint = x.sub,
                            modifier = Modifier.size(if (compact) 24.dp else 28.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (compact) "付费 · 不可播" else "付费 · 暂不支持播放",
                            style = MaterialTheme.typography.labelLarge,
                            color = x.sub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        val icon = if (compact) 28.dp else 32.dp
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(icon).semantics { contentDescription = if (playing || loading) "暂停" else "播放" }) {
                            if (loading) LoadingArc(x.accent, 2.5.dp, Modifier.requiredSize(icon + 8.dp))
                            MorphPlayPauseIcon(playing || loading, x.accent, Modifier.size(icon * 0.72f))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(Fmt.minutes(ep.durationSec).ifEmpty { "播放" }, style = MaterialTheme.typography.labelLarge, color = x.text)
                    }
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
