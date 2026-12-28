package com.ryan.xyzcar.data

/** 只含公开内容，不含账号数据和 token；由 `./scripts/login-check.sh dump` 生成 */
@kotlinx.serialization.Serializable
data class DemoSnapshot(
    val podcasts: List<Podcast>,
    val episodes: List<Episode>,
    val sections: List<DiscoverySection>,
    val topLists: Map<String, List<Episode>> = emptyMap(),
    val editorPicks: List<Episode> = emptyList(),
    val categories: List<Category> = emptyList(),
    val searchPresets: List<String> = emptyList(),
    val podcastEpisodes: Map<String, List<Episode>> = emptyMap(),
)

/** 有快照时用真实公开内容，没有时用下面的合成数据 */
object DemoData {
    fun install(s: DemoSnapshot) {
        podcasts = s.podcasts; episodes = s.episodes; sections = s.sections
        topLists = s.topLists; editorPicks = s.editorPicks.ifEmpty { s.episodes }
        if (s.categories.isNotEmpty()) categories = s.categories
        if (s.searchPresets.isNotEmpty()) searchPresets = s.searchPresets
        podcastEpisodes = s.podcastEpisodes
    }

    fun transcript(): List<TranscriptLine> {
        val s = listOf(
            "哈喽大家好，欢迎收听新一期的节目。", "今天我们想聊一个大家可能都遇到过的问题。", "先说说我自己最近的一个经历吧。",
            "那天我开车在路上，突然想到一件事情。", "其实很多时候我们并没有真正想清楚自己要什么。", "对，我觉得这一点特别重要。",
            "我们先把背景交代一下，方便第一次听的朋友。", "这个话题我们之前也简单聊过一次。", "但是那次没有展开，今天想多说一点。",
            "好，那我们就从最开始说起。",
        )
        return (0 until 100).map { TranscriptLine(it * 12_000L, s[it % s.size]) }
    }

    fun allEpisodes(): List<Episode> =
        (episodes + editorPicks + topLists.values.flatten() + podcastEpisodes.values.flatten() + sections.flatMap { it.episodes }).distinctBy { it.eid }

    var topLists: Map<String, List<Episode>> = emptyMap(); private set
    var podcastEpisodes: Map<String, List<Episode>> = emptyMap(); private set
    var searchPresets = listOf("随机波动", "历史", "商业", "科技"); private set

    private const val COVER = ""
    var podcasts = listOf(
        Podcast("demo-p1", "随机波动", "随机波动", "关于文化与社会的谈话节目", COVER, starred = true, subscribed = true, latestEpisodePubDate = "2026-11-04T08:00:00.000Z", episodeCount = 120, subscriptionCount = 86000, color = ThemeColor("#E4572E", "#F4A28C", "#8C2A12")),
        Podcast("demo-p2", "忽左忽右", "JustPod", "历史与人文", COVER, subscribed = true, latestEpisodePubDate = "2026-11-03T08:00:00.000Z", episodeCount = 120, subscriptionCount = 86000, color = ThemeColor("#2E86AB", "#8CC7E0", "#174A60")),
        Podcast("demo-p3", "声东击西", "声东击西", "科技、文化与生活", COVER, subscribed = true, latestEpisodePubDate = "2026-10-30T08:00:00.000Z", episodeCount = 120, subscriptionCount = 86000, color = ThemeColor("#F2C14E", "#F8DE9C", "#7A5A10")),
        Podcast("demo-p4", "商业就是这样", "第一财经", "商业故事", COVER, subscribed = true, latestEpisodePubDate = "2026-10-28T08:00:00.000Z", episodeCount = 120, subscriptionCount = 86000, color = ThemeColor("#1B998B", "#7FD3C8", "#0C5249")),
        Podcast("demo-p5", "日谈公园", "日谈公园", "聊天节目", COVER, subscribed = true, latestEpisodePubDate = "2026-10-20T08:00:00.000Z", episodeCount = 120, subscriptionCount = 86000, color = ThemeColor("#8E7DBE", "#C9BFE6", "#4A3D78")),
    ); private set
    var episodes = (1..8).map {
        Episode(
            eid = "demo-e$it", pid = "demo-p1", title = "第 ${100 - it} 期：一个比较长的单集标题，用来测试两行截断的效果",
            podcastTitle = "随机波动", durationSec = 3600 + it * 300, pubDate = "2026-11-0${(it % 5) + 1}T08:00:00.000Z",
            progressSec = if (it % 3 == 0) 1200 else 0,
            description = "00:30 开场\n12:05 正题\n1:02:03 结尾", shownotes = "<p>00:30 开场</p><p>12:05 正题</p><p>1:02:03 结尾</p>",
            audioUrl = "https://example.invalid/demo.mp3",
            color = ThemeColor("#E4572E", "#F4A28C", "#8C2A12"),
        )
    }; private set
    var editorPicks: List<Episode> = episodes; private set
    var sections = listOf(
        DiscoverySection("编辑推荐", episodes = episodes.take(4)),
        DiscoverySection("大家都在听", podcasts = podcasts),
        DiscoverySection("新鲜单集", episodes = episodes.drop(4)),
    ); private set
    var categories = listOf("🎭 人文", "💼 商业", "🔬 科技", "🎬 影视", "📚 知识", "🎵 音乐", "🏃 运动", "🍳 生活").mapIndexed { i, n -> Category("c$i", n) }; private set

    fun categoryEntries(): List<CategoryEntry> {
        val covers = allEpisodes().map { it.coverUrl }.distinct()
        val daily = listOf(
            Triple("商业科技", "关注前沿动态，理解现实世界", "#3B81DE"), Triple("自我成长", "探索自我与人生的更多可能", "#89B457"),
            Triple("喜剧闲谈", "在闲聊和笑声里享受片刻快乐", "#F38B23"), Triple("心理疗愈", "理解情绪，安定内心", "#DD2663"),
            Triple("人工智能", "关注 AI 发展，助力职场与生活", "#54B6CC"), Triple("故事奇谈", "聚焦真实故事，体会人间百态", "#895EDF"),
        ).mapIndexed { i, (name, desc, color) ->
            DailyCategory("d$i", name, desc, ThemeColor(color), covers = if (covers.size > i + 1) covers.subList(i, i + 2) else covers)
        }
        val feeds = listOf("商业", "自我成长", "趣味闲谈", "治愈陪伴", "科技", "故事奇谈", "阅读", "文旅", "饮食", "音乐")
        return CategoryFeed.entries(daily, feeds.mapIndexed { i, n -> Category("f$i", n) })
    }

    fun dailyPicks(id: String): List<DailyPicks> {
        val eps = rotated(id)
        val now = System.currentTimeMillis()
        val half = (eps.size / 2).coerceIn(1, 15)
        return listOf(DailyPicks(CategoryFeed.day(now), eps.take(half)), DailyPicks(CategoryFeed.day(now - 86_400_000L), eps.drop(half).take(15)))
    }

    fun categoryFeed(id: String, key: kotlinx.serialization.json.JsonElement?): Page<Episode> =
        if (key != null) Page(emptyList(), null) else Page(rotated(id).takeLast(12), kotlinx.serialization.json.JsonPrimitive("more"))

    private fun rotated(id: String): List<Episode> {
        val all = allEpisodes()
        val offset = id.hashCode().mod(maxOf(1, all.size))
        return all.drop(offset) + all.take(offset)
    }
}
