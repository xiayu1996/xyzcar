package com.ryan.xyzcar.ui.screens

import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.NumberStyle
import com.ryan.xyzcar.ui.components.SeekBar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.ryan.xyzcar.ui.components.pressable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.ryan.xyzcar.ui.theme.Accented
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.Swap
import com.ryan.xyzcar.ui.theme.Dims
import kotlinx.coroutines.flow.StateFlow

internal fun episodeShownotesPhase(hasText: Boolean, loading: Boolean, hasError: Boolean): Int = when {
    !hasText && loading -> 0
    !hasText && hasError -> 1
    else -> 2
}

internal fun showInlineShownotesRetry(hasText: Boolean, loading: Boolean, hasError: Boolean): Boolean =
    hasText && !loading && hasError

internal fun episodePlayButtonLabel(ep: Episode, playingEid: String?): String = when {
    ep.paid -> "付费单集 · 暂不支持播放"
    playingEid == ep.eid -> "暂停"
    ep.progressSec > 0 -> "继续播放"
    else -> "播放"
}

internal fun guardEpisodeSeek(paid: Boolean, onSeek: (Long) -> Unit): (Long) -> Unit =
    { ms -> if (!paid) onSeek(ms) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EpisodeScreen(vm: AppViewModel, initial: Episode, onBack: (() -> Unit)?) {
    val h = vm.loadHolder("ep:${initial.eid}") { _ -> vm.repo.episode(initial.eid) }
    LaunchedEffect(initial.eid) { h.ensureLoaded() }
    val playingEid by vm.player.playingEid.collectAsState()
    val currentEid by vm.player.currentEid.collectAsState()
    val retainedProgress = vm.holder("ep:${initial.eid}:progress") { RetainedEpisodeProgress() }
    val episodeProgress = rememberEpisodeProgress(
        progressFlow = vm.repo.progressFlow,
        eid = initial.eid,
        retained = retainedProgress,
        episode = initial,
    )
    val ep = remember(h.data, initial, episodeProgress) {
        val base = h.data?.let { it.copy(progressSec = initial.progressSec) } ?: initial
        episodeProgress?.let { base.withLiveProgress(mapOf(base.eid to it)) } ?: base
    }
    val actions = EpisodeActions(vm)
    val hasShownotesText = ep.shownotes.isNotEmpty() || ep.description.isNotEmpty()

    Accented(ep.color) {
        Column {
            ScreenHeader("单集详情", onBack)
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                item {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val compact = maxWidth < 520.dp
                        val coverSize = if (compact) 112.dp else 168.dp
                        val coverRadius = (coverSize.value * 0.1f).coerceAtLeast(6f).dp
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.clip(RoundedCornerShape(coverRadius)).pressable(ep.pid.isNotEmpty(), pressedScale = 0.97f) { vm.push(Route.PodcastDetail(ep.pid)) }) {
                                Cover(ep.coverUrl, coverSize, title = ep.podcastTitle, color = ep.color, radius = coverRadius)
                            }
                            Spacer(Modifier.width(if (compact) 16.dp else 24.dp))
                            Column(Modifier.weight(1f)) {
                                Text(ep.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(8.dp))
                                if (ep.podcastTitle.isNotEmpty()) {
                                    Text(
                                        ep.podcastTitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).pressable(ep.pid.isNotEmpty(), pressedScale = 0.97f) { vm.push(Route.PodcastDetail(ep.pid)) }.padding(vertical = 6.dp),
                                    )
                                }
                                Text(
                                    listOf(Fmt.minutes(ep.durationSec), Fmt.date(ep.pubDate)).filter { it.isNotEmpty() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                item {
                    EpisodeActionBar(
                        ep = ep,
                        playingEid = playingEid,
                        currentEid = currentEid,
                        onPlay = { actions.play(ep) },
                        onPlayNext = { actions.playNext(ep) },
                        onEnqueue = { actions.enqueue(ep) },
                        onOpenPodcast = { vm.push(Route.PodcastDetail(ep.pid)) },
                    )
                }
                item { NowPlayingSeek(vm, ep.eid) }
                item {
                    EpisodeShownotesSection(
                        hasText = hasShownotesText,
                        loading = h.loading,
                        error = h.error,
                        onRetry = { h.load(force = true) },
                    ) {
                        Shownotes(vm, ep)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeActionBar(
    ep: Episode,
    playingEid: String?,
    onPlay: () -> Unit,
    onEnqueue: () -> Unit,
    onOpenPodcast: () -> Unit,
    currentEid: String? = null,
    onPlayNext: (() -> Unit)? = null,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Dims.gap), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BigButton(episodePlayButtonLabel(ep, playingEid), enabled = !ep.paid, onClick = onPlay)
        if (!ep.paid && onPlayNext != null) {
            BigButton("下一集播放", secondary = true, enabled = currentEid != ep.eid, onClick = onPlayNext)
        }
        if (!ep.paid) BigButton("加入播放列表", secondary = true, onClick = onEnqueue)
        if (ep.pid.isNotEmpty()) BigButton("查看节目", secondary = true, onClick = onOpenPodcast)
    }
}

@Composable
internal fun EpisodeShownotesSection(
    hasText: Boolean,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    content: @Composable () -> Unit,
) {
    var lastError by remember { mutableStateOf("") }
    val trimmedError = error?.trim().orEmpty()
    if (trimmedError.isNotEmpty()) lastError = trimmedError

    Swap(episodeShownotesPhase(hasText, loading, error != null)) { phase ->
        when (phase) {
            0 -> Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Xyz.accent)
            }
            1 -> ErrorBox(error.orEmpty(), onRetry)
            else -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                AnimatedVisibility(
                    visible = showInlineShownotesRetry(hasText, loading, error != null),
                    enter = expandVertically(tween(240)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(200)) + fadeOut(tween(160)),
                ) {
                    val prompt = if (lastError.isEmpty()) "完整详情加载失败" else "完整详情加载失败：$lastError"
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Xyz.card)
                            .border(1.dp, Xyz.border, RoundedCornerShape(16.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = prompt,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        BigButton("重试", tinted = true, onClick = onRetry)
                    }
                }
                content()
            }
        }
    }
}

/** 单独成块，只有这里跟着进度重组 */
@Composable
private fun NowPlayingSeek(vm: AppViewModel, eid: String) {
    val currentEid by vm.player.currentEid.collectAsState()
    AnimatedVisibility(
        currentEid == eid,
        enter = expandVertically(tween(320)) + fadeIn(tween(280)),
        exit = shrinkVertically(tween(280)) + fadeOut(tween(180)),
    ) {
        val ps by vm.player.state.collectAsState()
        Column {
            SeekBar(ps, MaterialTheme.colorScheme.primary, Xyz.fill, vm.player::seekTo)
            Row(Modifier.fillMaxWidth()) {
                val num = MaterialTheme.typography.bodyLarge.merge(NumberStyle)
                Text(Fmt.clock(ps.positionMs), style = num, color = Xyz.sub)
                Spacer(Modifier.weight(1f))
                if (ps.durationMs > 0) Text("-" + Fmt.clock(ps.durationMs - ps.positionMs), style = num, color = Xyz.sub)
            }
        }
    }
}

@Composable
fun Shownotes(vm: AppViewModel, ep: Episode) {
    val onSeek = remember(vm, ep) { { ms: Long -> if (!ep.paid) vm.player.playAt(ep, ms) } }
    Shownotes(
        ep = ep,
        currentEidFlow = vm.player.currentEid,
        playerStateFlow = vm.player.state,
        onSeek = onSeek,
        onOpenPodcast = vm::openPodcast,
        onOpenEpisode = vm::openEpisodeById,
    )
}

@Composable
internal fun Shownotes(
    ep: Episode,
    currentEidFlow: StateFlow<String?>,
    playerStateFlow: StateFlow<PlayerUi>,
    onSeek: (Long) -> Unit,
    onOpenPodcast: (String) -> Unit,
    onOpenEpisode: (String) -> Unit,
) {
    val guardedOnSeek = remember(ep.paid, onSeek) { guardEpisodeSeek(ep.paid, onSeek) }
    val chapters = remember(ep.eid, ep.shownotes, ep.description) {
        com.ryan.xyzcar.ui.ShownotesParser.chapters(ep.shownotes.ifEmpty { ep.description })
    }
    val currentEid by currentEidFlow.collectAsState()
    val isCurrent = currentEid == ep.eid
    val playerState = if (isCurrent) playerStateFlow.collectAsState() else null
    val isPlaying by remember(playerState) { derivedStateOf { playerState?.value?.isPlaying == true } }
    val durMs by remember(playerState, ep.durationSec) {
        derivedStateOf { (ep.durationSec * 1000L).coerceAtLeast(playerState?.value?.durationMs ?: 0L) }
    }
    val positionMs = remember(playerState, ep.progressSec) {
        derivedStateOf { playerState?.value?.positionMs ?: (ep.progressSec * 1000L) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        ShownotesView(
            ep, chapters, positionMs, durMs, isPlaying, MaterialTheme.colorScheme.primary, darkGlass = false,
            onSeek = guardedOnSeek, onOpenPodcast = onOpenPodcast, onOpenEpisode = onOpenEpisode,
        )
    }
}
