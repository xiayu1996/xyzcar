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
import com.ryan.xyzcar.data.isCompletedAt
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.ui.SubsFeedFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.runningFold

internal class RetainedProgress {
    var map: Map<String, Repository.EpisodeProgress> = emptyMap()
    var baseByEid: Map<String, Repository.EpisodeProgress> = emptyMap()
    var lastRefreshVersion: Long = 0L

    /**
     * 当列表发生网络刷新或某个单集自身的基础进度快照变化时，清理对应条目的陈旧保留值，
     * 避免已从全局缓存淘汰的旧快照反向覆盖刚从网络拉回的新 [Episode]。
     */
    fun syncWithItems(
        items: List<Episode>,
        refreshVersion: Long = 0L,
        refreshedGen: ((String) -> Long)? = null,
    ) {
        if (items.isEmpty()) {
            map = emptyMap()
            baseByEid = emptyMap()
            lastRefreshVersion = maxOf(lastRefreshVersion, refreshVersion)
            return
        }
        val nextBase = HashMap<String, Repository.EpisodeProgress>(items.size)
        var pruned: HashMap<String, Repository.EpisodeProgress>? = null
        val prevMap = map
        val prevBase = baseByEid
        val prevRefresh = lastRefreshVersion
        val hasRefresh = refreshVersion > prevRefresh

        for (ep in items) {
            val base = Repository.EpisodeProgress(ep.progressSec, ep.isCompletedAt())
            nextBase[ep.eid] = base
            val retained = prevMap[ep.eid] ?: continue
            val itemRefreshed = hasRefresh && (refreshedGen == null || refreshedGen(ep.eid) > prevRefresh)
            val baseChanged = prevBase[ep.eid]?.let { it != base } == true
            if (!itemRefreshed && !baseChanged) {
                if (pruned == null) pruned = HashMap()
                pruned[ep.eid] = retained
            }
        }
        map = pruned ?: emptyMap()
        baseByEid = nextBase
        lastRefreshVersion = maxOf(prevRefresh, refreshVersion)
    }
}

internal class RetainedEpisodeProgress {
    var value: Repository.EpisodeProgress? = null
    var base: Repository.EpisodeProgress? = null

    fun syncWithEpisode(episode: Episode?) {
        if (episode == null) return
        val nextBase = Repository.EpisodeProgress(episode.progressSec, episode.isCompletedAt())
        if (base != null && base != nextBase) {
            value = null
        }
        base = nextBase
    }
}

/**
 * Extracts only the progress entries whose [Episode.eid] is in [eids].
 * Returns [emptyMap] with zero allocation when no episode matches.
 */
internal fun projectRelevantProgress(
    allProgress: Map<String, Repository.EpisodeProgress>,
    eids: Set<String>,
): Map<String, Repository.EpisodeProgress> =
    mergeRelevantProgress(emptyMap(), allProgress, eids)

/**
 * Merges live [allProgress] into [previous] for [eids], retaining already-observed entries for the
 * current page when they are evicted from the global 500-entry LRU cache.
 *
 * Explicit updates in [allProgress] always override [previous] (including seeks back to 0 or fresh
 * server refreshes), removed [eids] are pruned, and an empty [allProgress] (account reset / logout)
 * clears the retained snapshot.
 */
internal fun mergeRelevantProgress(
    previous: Map<String, Repository.EpisodeProgress>,
    allProgress: Map<String, Repository.EpisodeProgress>,
    eids: Set<String>,
): Map<String, Repository.EpisodeProgress> {
    if (eids.isEmpty() || allProgress.isEmpty()) return emptyMap()
    var result: HashMap<String, Repository.EpisodeProgress>? = null
    for (eid in eids) {
        val p = allProgress[eid] ?: previous[eid] ?: continue
        if (result == null) result = HashMap()
        result[eid] = p
    }
    val next = result ?: emptyMap()
    return if (next == previous) previous else next
}

internal fun mergeEpisodeProgress(
    previous: Repository.EpisodeProgress?,
    allProgress: Map<String, Repository.EpisodeProgress>,
    eid: String,
): Repository.EpisodeProgress? =
    if (eid.isEmpty() || allProgress.isEmpty()) null
    else allProgress[eid] ?: previous

internal fun relevantProgressFlow(
    progressFlow: Flow<Map<String, Repository.EpisodeProgress>>,
    eids: Set<String>,
    initial: Map<String, Repository.EpisodeProgress> = emptyMap(),
): Flow<Map<String, Repository.EpisodeProgress>> =
    if (eids.isEmpty()) flowOf(emptyMap())
    else progressFlow.runningFold(initial) { prev, all ->
        mergeRelevantProgress(prev, all, eids)
    }.drop(1).distinctUntilChanged()

internal fun episodeProgressFlow(
    progressFlow: Flow<Map<String, Repository.EpisodeProgress>>,
    eid: String,
    initial: Repository.EpisodeProgress? = null,
): Flow<Repository.EpisodeProgress?> =
    if (eid.isEmpty()) flowOf(null)
    else progressFlow.runningFold(initial) { prev, all ->
        mergeEpisodeProgress(prev, all, eid)
    }.drop(1).distinctUntilChanged()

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
    retained: RetainedProgress = remember(progressFlow) { RetainedProgress() },
    refreshVersion: Long = 0L,
    refreshedGen: ((String) -> Long)? = null,
): Map<String, Repository.EpisodeProgress> {
    if (!enabled) return retained.map
    val eids = remember(items) {
        if (items.isEmpty()) emptySet()
        else items.mapTo(HashSet(items.size)) { it.eid }
    }
    val initial = remember(progressFlow, items, refreshVersion, retained) {
        retained.syncWithItems(items, refreshVersion, refreshedGen)
        mergeRelevantProgress(retained.map, progressFlow.value, eids).also { retained.map = it }
    }
    val scopedFlow = remember(progressFlow, eids, retained, initial) {
        relevantProgressFlow(progressFlow, eids, initial = initial)
    }
    val state = remember(progressFlow, items, refreshVersion, retained) { mutableStateOf(initial) }
    LaunchedEffect(scopedFlow, state) {
        scopedFlow.collect {
            retained.map = it
            state.value = it
        }
    }
    return state.value
}

@Composable
internal fun rememberEpisodeProgress(
    progressFlow: StateFlow<Map<String, Repository.EpisodeProgress>>,
    eid: String,
    retained: RetainedEpisodeProgress = remember(progressFlow, eid) { RetainedEpisodeProgress() },
    episode: Episode? = null,
): Repository.EpisodeProgress? {
    val initial = remember(progressFlow, eid, episode, retained) {
        retained.syncWithEpisode(episode)
        mergeEpisodeProgress(retained.value, progressFlow.value, eid).also { retained.value = it }
    }
    val scopedFlow = remember(progressFlow, eid, retained, initial) {
        episodeProgressFlow(progressFlow, eid, initial = initial)
    }
    val state = remember(progressFlow, eid, episode, retained) { mutableStateOf(initial) }
    LaunchedEffect(scopedFlow, state) {
        scopedFlow.collect {
            retained.value = it
            state.value = it
        }
    }
    return state.value
}
