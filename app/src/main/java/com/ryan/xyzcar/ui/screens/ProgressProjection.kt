package com.ryan.xyzcar.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.ui.SubsFeedFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Extracts only the progress entries whose [Episode.eid] is in [eids].
 * Returns [emptyMap] with zero allocation when no episode matches.
 */
internal fun projectRelevantProgress(
    allProgress: Map<String, Repository.EpisodeProgress>,
    eids: Set<String>,
): Map<String, Repository.EpisodeProgress> {
    if (allProgress.isEmpty() || eids.isEmpty()) return emptyMap()
    var result: HashMap<String, Repository.EpisodeProgress>? = null
    for (eid in eids) {
        val p = allProgress[eid] ?: continue
        if (result == null) result = HashMap()
        result[eid] = p
    }
    return result ?: emptyMap()
}

internal fun relevantProgressFlow(
    progressFlow: Flow<Map<String, Repository.EpisodeProgress>>,
    eids: Set<String>,
): Flow<Map<String, Repository.EpisodeProgress>> =
    if (eids.isEmpty()) flowOf(emptyMap())
    else progressFlow.map { projectRelevantProgress(it, eids) }.distinctUntilChanged()

internal fun episodeProgressFlow(
    progressFlow: Flow<Map<String, Repository.EpisodeProgress>>,
    eid: String,
): Flow<Repository.EpisodeProgress?> =
    if (eid.isEmpty()) flowOf(null)
    else progressFlow.map { it[eid] }.distinctUntilChanged()

internal fun projectSubscriptionsInbox(
    items: List<Episode>,
    filter: SubsFeedFilter,
    relevantProgress: Map<String, Repository.EpisodeProgress>,
): List<Episode> {
    val inboxWithLive = items.map { it.withLiveProgress(relevantProgress) }
    return if (filter == SubsFeedFilter.Todo) inboxWithLive.filter { it.isTodo() } else inboxWithLive
}

internal fun projectHistoryItems(
    items: List<Episode>,
    listeningOnly: Boolean,
    relevantProgress: Map<String, Repository.EpisodeProgress>,
): List<Episode> {
    val itemsWithLive = items.map { it.withLiveProgress(relevantProgress) }
    return if (listeningOnly) itemsWithLive.filter { it.progressSec > 0 && it.isTodo() } else itemsWithLive
}

internal fun projectPodcastEpisodes(
    items: List<Episode>,
    relevantProgress: Map<String, Repository.EpisodeProgress>,
    podcast: Podcast?,
): List<Episode> = items.map { raw ->
    val ep = raw.withLiveProgress(relevantProgress)
    if (ep.podcastTitle.isEmpty()) {
        ep.copy(
            podcastTitle = podcast?.title.orEmpty(),
            coverUrl = ep.coverUrl.ifEmpty { podcast?.coverUrl.orEmpty() },
            color = ep.color ?: podcast?.color,
        )
    } else ep
}

/**
 * Snapshots a [List] (including Compose `SnapshotStateList`) via `derivedStateOf` so
 * downstream `remember(snapshot, ...)` invalidates on in-place mutations while preserving
 * reference identity across unrelated recompositions.
 */
@Composable
internal fun rememberEpisodeSnapshot(items: List<Episode>): List<Episode> {
    val snapshot by remember(items) { derivedStateOf { items.toList() } }
    return snapshot
}

@Composable
internal fun rememberRelevantProgress(
    progressFlow: StateFlow<Map<String, Repository.EpisodeProgress>>,
    items: List<Episode>,
    enabled: Boolean = true,
): Map<String, Repository.EpisodeProgress> {
    val eids = remember(items, enabled) {
        if (!enabled || items.isEmpty()) emptySet()
        else items.mapTo(HashSet(items.size)) { it.eid }
    }
    val scopedFlow = remember(progressFlow, eids) { relevantProgressFlow(progressFlow, eids) }
    val state = remember(progressFlow, eids) {
        mutableStateOf(projectRelevantProgress(progressFlow.value, eids))
    }
    LaunchedEffect(scopedFlow) {
        scopedFlow.collect { state.value = it }
    }
    return state.value
}

@Composable
internal fun rememberEpisodeProgress(
    progressFlow: StateFlow<Map<String, Repository.EpisodeProgress>>,
    eid: String,
): Repository.EpisodeProgress? {
    val scopedFlow = remember(progressFlow, eid) { episodeProgressFlow(progressFlow, eid) }
    val state = remember(progressFlow, eid) {
        mutableStateOf(if (eid.isEmpty()) null else progressFlow.value[eid])
    }
    LaunchedEffect(scopedFlow) {
        scopedFlow.collect { state.value = it }
    }
    return state.value
}
