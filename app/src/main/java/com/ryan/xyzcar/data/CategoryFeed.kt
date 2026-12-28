package com.ryan.xyzcar.data

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** 每日推荐里的一个分类 */
data class DailyCategory(
    val id: String,
    val name: String,
    val description: String = "",
    val color: ThemeColor? = null,
    val iconUrl: String = "",
    val covers: List<String> = emptyList(),
)

/** 某一天的每日推荐，[date] 形如 2026-12-28 */
data class DailyPicks(val date: String, val episodes: List<Episode>)

/**
 * 发现页的一个分类。[dailyId] 用来取每日推荐；[feedIds] 是看完后接着往下滑的同主题分类。
 * 两套 ID 来自不同接口，不能混用。
 */
data class CategoryEntry(
    val name: String,
    val description: String = "",
    val color: ThemeColor? = null,
    val iconUrl: String = "",
    val covers: List<String> = emptyList(),
    val dailyId: String? = null,
    val feedIds: List<String> = emptyList(),
) {
    val key: String get() = dailyId ?: feedIds.joinToString("+")
}

/** 分类页里从上到下的一项 */
sealed interface CategoryItem {
    val key: String
    data class Header(val title: String, val hint: String = "") : CategoryItem {
        override val key get() = "header:$title"
    }
    data class Ep(val episode: Episode) : CategoryItem {
        override val key get() = episode.eid
    }
}

object CategoryFeed {
    /** 每日推荐分类 → 同主题的无限流分类（2026-12-28 按名称核对）；没列出的按同名匹配 */
    private val FEED_NAMES = mapOf(
        "商业科技" to listOf("商业"),
        "喜剧闲谈" to listOf("趣味闲谈"),
        "心理疗愈" to listOf("治愈陪伴"),
        "人工智能" to listOf("科技"),
        "学习提升" to listOf("自我成长"),
        "人文历史" to listOf("人文"),
        "社会观察" to listOf("社会"),
        "艺术娱乐" to listOf("影视娱乐", "艺术"),
        "睡前时刻" to listOf("治愈陪伴"),
    )

    /** 有每日推荐的在前，其余没被接上的分类排在后面 */
    fun entries(daily: List<DailyCategory>, all: List<Category>): List<CategoryEntry> {
        val byName = all.associateBy { it.name }
        val used = HashSet<String>()
        val top = daily.map { d ->
            val feeds = (FEED_NAMES[d.name] ?: listOf(d.name)).mapNotNull { byName[it]?.id }
            used += feeds
            CategoryEntry(d.name, d.description, d.color, d.iconUrl, d.covers, d.id, feeds)
        }
        return top + all.filter { it.id !in used }.map { CategoryEntry(it.name, iconUrl = it.iconUrl, feedIds = listOf(it.id)) }
    }

    /** 每日推荐每天 6:00 更新，6 点前仍算前一天 */
    fun day(nowMs: Long = System.currentTimeMillis()): String = dateFormat().format(nowMs - 6 * 3_600_000L)

    fun header(date: String, nowMs: Long = System.currentTimeMillis()): CategoryItem.Header {
        val fmt = dateFormat()
        val time = runCatching { fmt.parse(date) }.getOrNull() ?: return CategoryItem.Header(date)
        val cal = Calendar.getInstance(CHINA).apply { this.time = time }
        val hint = when (date) {
            fmt.format(nowMs) -> "今天"
            fmt.format(nowMs - DAY_MS) -> "昨天"
            else -> ""
        }
        return CategoryItem.Header("${cal.get(Calendar.MONTH) + 1}.${cal.get(Calendar.DAY_OF_MONTH)}", hint)
    }

    private fun dateFormat() = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = CHINA }
    private val CHINA: TimeZone = TimeZone.getTimeZone("GMT+8")
    private const val DAY_MS = 86_400_000L
}

/** 一个分类页的加载顺序：各天的每日推荐 → 同主题无限流。每个页面一份，记住已出现的单集 */
class CategoryFeedLoader(
    private val entry: CategoryEntry,
    private val daily: suspend (id: String) -> List<DailyPicks>,
    private val feed: suspend (id: String, key: JsonElement?) -> Page<Episode>,
) {
    private val seen = HashSet<String>()
    private var keys = arrayOfNulls<JsonElement>(entry.feedIds.size)
    private var open = entry.feedIds.indices.toMutableList()
    private var turn = 0

    suspend fun load(key: JsonElement?): Page<CategoryItem> {
        if (key == null) {
            val days = entry.dailyId?.let { daily(it) }.orEmpty().filter { it.episodes.isNotEmpty() }
            reset()
            if (days.isEmpty()) return feedPage()
            val items = days.flatMap { d ->
                val eps = d.episodes.filter { seen.add(it.eid) }
                if (eps.isEmpty()) emptyList() else listOf(CategoryFeed.header(d.date)) + eps.map { CategoryItem.Ep(it) }
            }
            return Page(items, FEED_START.takeIf { open.isNotEmpty() })
        }
        val page = feedPage()
        return if (key == FEED_START && page.items.isNotEmpty()) {
            Page(listOf(CategoryItem.Header("更多${entry.name}")) + page.items, page.loadMoreKey)
        } else page
    }

    /** 接口会一直说「还有更多」，连续几页都是看过的就停，避免不停请求 */
    private suspend fun feedPage(): Page<CategoryItem> {
        repeat(MAX_REPEATED_PAGES) {
            if (open.isEmpty()) return Page(emptyList(), null)
            val at = open[turn % open.size]
            val page = feed(entry.feedIds[at], keys[at])
            keys[at] = page.loadMoreKey
            if (page.loadMoreKey == null || page.items.isEmpty()) open.remove(at) else turn++
            val fresh = page.items.filter { it.eid !in seen }.distinctBy { it.eid }
            if (fresh.isNotEmpty()) {
                fresh.forEach { seen += it.eid }
                return Page(fresh.map { CategoryItem.Ep(it) }, FEED_NEXT.takeIf { open.isNotEmpty() })
            }
        }
        return Page(emptyList(), null)
    }

    private fun reset() {
        seen.clear()
        keys = arrayOfNulls(entry.feedIds.size)
        open = entry.feedIds.indices.toMutableList()
        turn = 0
    }

    private companion object {
        val FEED_START = JsonPrimitive("feed-start")
        val FEED_NEXT = JsonPrimitive("feed-next")
        const val MAX_REPEATED_PAGES = 3
    }
}
