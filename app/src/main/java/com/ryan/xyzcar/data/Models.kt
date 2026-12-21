package com.ryan.xyzcar.data

import kotlinx.serialization.Serializable

/** 接口 color 字段，取自封面 */
@Serializable
data class ThemeColor(val original: String = "", val light: String = "", val dark: String = "")

@Serializable
data class Podcast(
    val pid: String,
    val title: String,
    val author: String = "",
    val description: String = "",
    val coverUrl: String = "",
    val subscriptionCount: Int = 0,
    val episodeCount: Int = 0,
    val latestEpisodePubDate: String = "",
    val subscribed: Boolean = false,
    val starred: Boolean = false,
    val color: ThemeColor? = null,
)

@Serializable
data class Episode(
    val eid: String,
    val pid: String,
    val title: String,
    val podcastTitle: String = "",
    val description: String = "",
    val shownotes: String = "",
    val durationSec: Int = 0,
    val pubDate: String = "",
    val audioUrl: String = "",
    val coverUrl: String = "",
    val playCount: Int = 0,
    /** 服务端记录的进度（秒） */
    val progressSec: Int = 0,
    val color: ThemeColor? = null,
    /** payType 不是 FREE，第三方客户端拿不到音频 */
    val paid: Boolean = false,
    val finished: Boolean = false,
    /** 空表示没有文字稿 */
    val transcriptMediaId: String = "",
)

data class TranscriptLine(val startMs: Long, val text: String)

/** 列表要缓存很多集，去掉常有几 KB 的 shownotes、截短简介，完整内容打开详情时再取 */
fun Episode.lite(): Episode = if (shownotes.isEmpty() && description.length <= LITE_DESC) this
    else copy(shownotes = "", description = description.take(LITE_DESC))

private const val LITE_DESC = 300

/**
 * 列表完成态判定（与播放器续播有意区分）：
 * - 列表层面尊重服务端历史 finished 标记；播放器续播允许重听中途按实际 progressSec 恢复
 * - 长单集距片尾 30 秒视作听完；≤30 秒的极短单集播满全长才视作听完
 */
fun isEpisodeCompleted(durationSec: Int, progressSec: Int, finished: Boolean = false): Boolean {
    if (finished) return true
    if (durationSec <= 0) return false
    val cutoff = if (durationSec > 30) durationSec - 30 else durationSec
    return progressSec >= cutoff
}

fun Episode.isCompletedAt(progressSec: Int = this.progressSec): Boolean =
    isEpisodeCompleted(durationSec, progressSec, finished)

fun Episode.isTodo(): Boolean = !isCompletedAt()

fun Episode.withLiveProgress(live: Map<String, Repository.EpisodeProgress>): Episode {
    val p = live[eid] ?: return this
    if (p.reset) {
        return if (progressSec == 0 && !finished) this
        else copy(progressSec = 0, finished = false)
    }
    val nextFinished = if (p.manualOverride) p.finished else (finished || p.finished)
    return if (p.progressSec == progressSec && nextFinished == finished) this
    else copy(progressSec = p.progressSec, finished = nextFinished)
}

/** 接口还返回手机号等，一律不解析、不保存 */
@Serializable
data class User(
    val uid: String,
    val nickname: String = "",
    val avatarUrl: String = "",
)

/** loadMoreKey 原样保存接口返回的 JSON */
data class Page<T>(val items: List<T>, val loadMoreKey: kotlinx.serialization.json.JsonElement?)

/** [topCategory] 非空时是榜单 */
@Serializable
data class DiscoverySection(
    val title: String,
    val podcasts: List<Podcast> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val topCategory: String = "",
)

val TOP_LIST_TITLES = linkedMapOf(
    "HOT_EPISODES_IN_24_HOURS" to "最热榜",
    "SKYROCKET_EPISODES" to "锋芒榜",
    "NEW_STAR_EPISODES" to "新星榜",
)

@Serializable
data class Category(val id: String, val name: String, val iconUrl: String = "")

data class TopList(val title: String, val category: String, val episodes: List<Episode>)

data class SearchResult(val podcasts: List<Podcast>, val episodes: List<Episode>, val highlight: List<String> = emptyList())
