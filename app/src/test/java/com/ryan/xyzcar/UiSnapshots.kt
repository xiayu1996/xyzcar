package com.ryan.xyzcar

import androidx.compose.foundation.verticalScroll
import com.ryan.xyzcar.ui.screens.TopListsBlock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.ryan.xyzcar.ui.components.PlayerPane
import com.ryan.xyzcar.ui.components.TranscriptUi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density as ResDensity
import com.android.resources.NightMode
import com.android.resources.ScreenOrientation
import com.ryan.xyzcar.data.DemoData
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.data.CHROME_SCALES
import com.ryan.xyzcar.data.SIZE_DEFAULT
import com.ryan.xyzcar.data.SIZE_SCALES
import com.ryan.xyzcar.ui.BottomNav
import com.ryan.xyzcar.ui.CarDisplayScale
import com.ryan.xyzcar.ui.ContentScale
import com.ryan.xyzcar.ui.NavRail
import com.ryan.xyzcar.ui.Tab
import com.ryan.xyzcar.ui.components.AppToast
import com.ryan.xyzcar.ui.components.BigButton
import com.ryan.xyzcar.ui.components.Chip
import com.ryan.xyzcar.ui.components.Cover
import com.ryan.xyzcar.ui.components.EmptyBox
import com.ryan.xyzcar.ui.components.EpisodeRow
import com.ryan.xyzcar.ui.components.ErrorBanner
import com.ryan.xyzcar.ui.components.ErrorBox
import com.ryan.xyzcar.ui.components.FloatingActionNotice
import com.ryan.xyzcar.ui.components.FullPlayer
import com.ryan.xyzcar.ui.components.MiniPlayer
import com.ryan.xyzcar.ui.components.PlayerActions
import com.ryan.xyzcar.ui.components.PodcastRow
import com.ryan.xyzcar.ui.components.ScreenHeader
import com.ryan.xyzcar.ui.components.SectionTitle
import com.ryan.xyzcar.ui.DiscoverMode
import com.ryan.xyzcar.ui.SubsFeedFilter
import com.ryan.xyzcar.ui.SubsView
import com.ryan.xyzcar.ui.screens.DiscoverTopBar
import com.ryan.xyzcar.ui.screens.EpisodePager
import com.ryan.xyzcar.ui.screens.InfoRow
import com.ryan.xyzcar.ui.screens.LoginContent
import com.ryan.xyzcar.ui.screens.MenuRow
import com.ryan.xyzcar.ui.screens.QueueRow
import com.ryan.xyzcar.ui.screens.RecommendCard
import com.ryan.xyzcar.ui.screens.SubscriptionsTopBar
import com.ryan.xyzcar.ui.screens.ThemeCard
import com.ryan.xyzcar.ui.screens.TickSlider
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.data.Category
import com.ryan.xyzcar.ui.theme.Dims
import com.ryan.xyzcar.ui.theme.ThemeMode
import com.ryan.xyzcar.ui.theme.Xyz
import com.ryan.xyzcar.ui.theme.XyzCarTheme
import org.junit.Rule
import org.junit.Test

/** ./gradlew recordPaparazziDebug → app/src/test/snapshots/images/ */
class UiSnapshots {
    companion object {
        /** 快照由 ./scripts/login-check.sh dump 生成 */
        init {
            val f = java.io.File("src/debug/assets/demo_snapshot.json")
            if (f.exists()) DemoData.install(
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(com.ryan.xyzcar.data.DemoSnapshot.serializer(), f.readText()),
            )
        }
    }

    /** Paparazzi 不能联网、Coil 预览模式只画占位，封面只能读本地文件 */
    private val coverCache = HashMap<String, androidx.compose.ui.graphics.ImageBitmap?>()
    private val localCover: (String) -> androidx.compose.ui.graphics.ImageBitmap? = { url ->
        coverCache.getOrPut(url) {
            java.io.File("src/test/resources/covers", coverName(url)).takeIf { it.exists() }?.let {
                android.graphics.BitmapFactory.decodeFile(it.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 })
            }?.asImageBitmap()
        }
    }

    private fun shot(content: @Composable () -> Unit) = paparazzi.snapshot {
        CompositionLocalProvider(com.ryan.xyzcar.ui.components.LocalCoverOverride provides localCover) { content() }
    }

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_C.copy(
            screenWidth = 1920, screenHeight = 1080, xdpi = 240, ydpi = 240,
            density = ResDensity.HIGH, orientation = ScreenOrientation.LANDSCAPE, softButtons = false,
        ),
        maxPercentDifference = 1.0,
    )

    private val noop = PlayerActions({}, {}, {}, {}, {}, {}, {})
    private val sampleEpisode get() = DemoData.episodes.getOrElse(1) { DemoData.episodes.first() }.let { e ->
        if (com.ryan.xyzcar.ui.ShownotesParser.chapters(e.shownotes.ifEmpty { e.description }).isNotEmpty()) e
        else e.copy(shownotes = "<p>00:30 开场与背景介绍</p><p>12:05 核心话题展开</p><p>38:40 深度案例拆解</p><p>58:10 总结与延伸推荐</p><p>${e.description}</p>")
    }
    private val playing get() = PlayerUi(
        episode = sampleEpisode, isPlaying = true, positionMs = 754_000, durationMs = 4_200_000, speed = 1.25f, connected = true,
    )

    /** 1920×900 @ 240dpi = 1280×600dp，海豹 08 实车窗口大小 */
    private fun config(night: Boolean, portrait: Boolean = false, widthPx: Int = 1920) = DeviceConfig.PIXEL_C.copy(
        screenWidth = if (portrait) 1080 else widthPx, screenHeight = if (portrait) 1920 else 900, xdpi = 240, ydpi = 240,
        density = ResDensity.HIGH, softButtons = false,
        // 窗口竖长时要写明方向，否则宽高会被对调
        orientation = if (portrait || widthPx < 900) ScreenOrientation.PORTRAIT else ScreenOrientation.LANDSCAPE,
        nightMode = if (night) NightMode.NIGHT else NightMode.NOTNIGHT,
    )

    @Composable
    private fun Landscape(
        tab: Tab?,
        level: Int = SIZE_DEFAULT,
        displayWidthPx: Int = 1920,
        displayHeightPx: Int = 1080,
        content: @Composable () -> Unit,
    ) {
        val chrome = CHROME_SCALES[level]
        val contentRel = SIZE_SCALES[level] / chrome
        CarDisplayScale(chrome, displayWidthPx = displayWidthPx, displayHeightPx = displayHeightPx) {
            androidx.compose.material3.Surface(color = Xyz.bg, contentColor = Xyz.text) {
                Row(Modifier.fillMaxSize().background(Xyz.bg)) {
                    NavRail(tab) {}
                    Column(Modifier.weight(1f).fillMaxHeight().padding(end = 24.dp, bottom = 16.dp)) {
                        Column(Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, top = 12.dp)) {
                            ContentScale(contentRel) { Column { content() } }
                        }
                        Spacer(Modifier.height(12.dp))
                        MiniPlayer(playing, 3, noop)
                    }
                }
            }
        }
    }

    private val eps get() = DemoData.allEpisodes()

    @Composable
    private fun Discover() {
        DiscoverTopBar(
            mode = DiscoverMode.Square,
            refreshing = false,
            onSelectMode = {},
            onRefresh = {},
        )
        androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            val tops = com.ryan.xyzcar.data.TOP_LIST_TITLES.map { (cat, title) ->
                com.ryan.xyzcar.data.DiscoverySection(title, episodes = DemoData.topLists[cat].orEmpty().ifEmpty { eps }.take(15), topCategory = cat)
            }
            TopListsBlock(tops, 0, {}, playing.episode?.eid, {}, {}) {}
            SectionTitle("编辑精选", "全部") {}
            EpisodePager(DemoData.editorPicks.ifEmpty { eps }.take(15), playing.episode?.eid, {}, {})
        }
    }

    @Test fun discoverLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(Tab.Discover) { Discover() } } }
    }

    @Test fun discoverTopLists() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot {
            XyzCarTheme(ThemeMode.Light) {
                Landscape(Tab.Discover) {
                    val tops = com.ryan.xyzcar.data.TOP_LIST_TITLES.map { (cat, title) ->
                        com.ryan.xyzcar.data.DiscoverySection(title, episodes = DemoData.topLists[cat].orEmpty().ifEmpty { eps }.take(15), topCategory = cat)
                    }
                    TopListsBlock(tops, 1, {}, playing.episode?.eid, {}, {}) {}
                    SectionTitle("编辑精选", "全部") {}
                    EpisodePager(DemoData.editorPicks.ifEmpty { eps }.take(6), playing.episode?.eid, {}, {})
                }
            }
        }
    }

    @Test fun discoverDark() {
        paparazzi.unsafeUpdateConfig(config(night = true))
        shot { XyzCarTheme(ThemeMode.Dark) { Landscape(Tab.Discover) { Discover() } } }
    }

    @Composable
    private fun Recommend() {
        DiscoverTopBar(
            mode = DiscoverMode.ForYou,
            refreshing = false,
            onSelectMode = {},
            onRefresh = {},
        )
        val list = eps.take(9)
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(440.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(list.size) { i -> RecommendCard(list[i], i == 1, {}, {}) }
        }
    }

    @Test fun recommendLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(Tab.Discover) { Recommend() } } }
    }

    @Test fun recommendDark() {
        paparazzi.unsafeUpdateConfig(config(night = true))
        shot { XyzCarTheme(ThemeMode.Dark) { Landscape(Tab.Discover) { Recommend() } } }
    }

    @Composable
    private fun Categories() {
        DiscoverTopBar(mode = DiscoverMode.Categories, refreshing = false, onSelectMode = {}, onRefresh = {})
        com.ryan.xyzcar.ui.screens.CategoryGrid(DemoData.categoryEntries()) {}
    }

    @Test fun categoryGridLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(Tab.Discover) { Categories() } } }
    }

    @Test fun categoryDetailDark() {
        paparazzi.unsafeUpdateConfig(config(night = true))
        val entry = DemoData.categoryEntries().last { it.dailyId != null }
        shot {
            XyzCarTheme(ThemeMode.Dark) {
                Landscape(Tab.Discover) {
                    com.ryan.xyzcar.ui.screens.CategoryDetailHeader(entry) {}
                    com.ryan.xyzcar.ui.screens.CategorySectionHeader(com.ryan.xyzcar.data.CategoryItem.Header("12.28", "今天"))
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(440.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) { items(6) { i -> RecommendCard(eps[i], i == 1, {}, {}) } }
                }
            }
        }
    }

    /** 横图、竖图、方图、小图同宽左对齐，按原比例显示，不加灰边 */
    /** 中英混排、小标题、链接、时间戳；上半是详情页，下半是播放页的大字号 */
    @Test fun shownotesText() {
        paparazzi.unsafeUpdateConfig(tall(1500))
        val ep = sampleEpisode.copy(
            shownotes = "<h3>本期内容</h3><p>这一期我们请来做大模型推理的朋友，聊聊 OpenAI 和 Anthropic 最近的进展，也聊聊为什么同一个 Transformer 能长出这么多不同的产品，以及普通人该怎么用好它们。</p>" +
                "<p>Attention Is All You Need is still worth reading in 2026.</p><p>第二段只有中文，用来看段落之间和行与行之间的距离是不是一致。</p>" +
                "<h3>延伸阅读</h3><p>论文 <a href=\"https://arxiv.org/abs/1706.03762\">arxiv.org/abs/1706.03762</a>，以及《深度学习入门》。</p>",
        )
        val view = @androidx.compose.runtime.Composable { glass: Boolean, level: Int ->
            com.ryan.xyzcar.ui.screens.ShownotesView(
                ep, emptyList(), androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(0L) }, 0L, false,
                androidx.compose.ui.graphics.Color(0xFF18D3D3), darkGlass = glass,
                onSeek = {}, onOpenPodcast = {}, onOpenEpisode = {}, sizeLevel = level,
            )
        }
        shot { XyzCarTheme(ThemeMode.Light) { Column(Modifier.fillMaxSize().background(Xyz.bg)) {
            Column(Modifier.padding(24.dp)) { view(false, 1) }
            Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF1C4A4E)).padding(24.dp)) { view(true, 2) }
        } } }
    }

    @Test fun shownotesImages() {
        paparazzi.unsafeUpdateConfig(tall(2600))
        val sizes = mapOf("wide" to (1000 to 666), "tall" to (800 to 1010), "pano" to (1270 to 526), "emoji" to (96 to 96))
        val cover: (String) -> androidx.compose.ui.graphics.ImageBitmap? = { url ->
            sizes[url.substringAfterLast('/')]?.let { (w, h) ->
                android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF6FA08B.toInt()) }.asImageBitmap()
            }
        }
        val ep = sampleEpisode.copy(shownotes = sizes.keys.joinToString("") { "<p>配图：$it</p><img src=\"https://img.example/$it\">" })
        paparazzi.snapshot {
            CompositionLocalProvider(com.ryan.xyzcar.ui.components.LocalCoverOverride provides cover) {
                XyzCarTheme(ThemeMode.Light) {
                    Column(Modifier.fillMaxSize().background(Xyz.bg).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        com.ryan.xyzcar.ui.screens.ShownotesView(
                            ep, emptyList(), androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(0L) }, 0L, false, Xyz.accent, false, {}, {}, {},
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Updates() {
        SubscriptionsTopBar(
            view = SubsView.Feed,
            filter = SubsFeedFilter.Todo,
            filterSheetOpen = false,
            showsCountText = "28",
            refreshing = false,
            onSelectFilter = {},
            onToggleFilterSheet = {},
            onSelectShows = {},
            onRefresh = {},
        )
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(560.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            val list = eps.take(8).mapIndexed { i, e -> if (i == 0) e.copy(progressSec = e.durationSec / 3) else e }
            items(list.size) { i -> EpisodeRow(list[i], {}, {}, {}, playing = i == 1, queued = i == 2) }
        }
    }

    @Test fun updatesLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(Tab.Subscriptions) { Updates() } } }
    }

    @Test fun updatesDarkLargest() {
        paparazzi.unsafeUpdateConfig(config(night = true))
        shot { XyzCarTheme(ThemeMode.Dark) { Landscape(Tab.Subscriptions, SIZE_SCALES.lastIndex) { Updates() } } }
    }

    /** 小鹏 P7（2400×1200 @ 160dpi）右侧 2/3 分屏窗口（1600×1050）：自动归一化后不再缩成蚂蚁且收成舒适单列 */
    @Test fun xpengP7Split() {
        paparazzi.unsafeUpdateConfig(
            DeviceConfig.PIXEL_C.copy(
                screenWidth = 1600, screenHeight = 1050, xdpi = 160, ydpi = 160,
                density = ResDensity.MEDIUM, softButtons = false,
                orientation = ScreenOrientation.LANDSCAPE, nightMode = NightMode.NOTNIGHT,
            ),
        )
        shot {
            XyzCarTheme(ThemeMode.Light) {
                Landscape(Tab.Subscriptions, displayWidthPx = 2400, displayHeightPx = 1200) { Updates() }
            }
        }
    }

    /** 3K 车机（2880×1620 @ 160dpi，窗口 2880×1440）：自动归一化到海豹 08 基准 */
    @Test fun car3kUpdates() {
        paparazzi.unsafeUpdateConfig(
            DeviceConfig.PIXEL_C.copy(
                screenWidth = 2880, screenHeight = 1440, xdpi = 160, ydpi = 160,
                density = ResDensity.MEDIUM, softButtons = false,
                orientation = ScreenOrientation.LANDSCAPE, nightMode = NightMode.NOTNIGHT,
            ),
        )
        shot {
            XyzCarTheme(ThemeMode.Light) {
                Landscape(Tab.Subscriptions, displayWidthPx = 2880, displayHeightPx = 1620) { Updates() }
            }
        }
    }

    @Test fun searchResultsLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        val k = eps.first().title.take(2)
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(Tab.Search) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                Chip("综合", selected = true) {}; Chip("节目") {}; Chip("单集") {}
            }
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(Modifier.width(440.dp)) {
                    SectionTitle("相关节目", "更多") {}
                    DemoData.podcasts.take(3).forEach { PodcastRow(it, listOf(k)) {} }
                }
                Column(Modifier.weight(1f)) {
                    SectionTitle("单集", "更多") {}
                    eps.take(4).forEachIndexed { i, e -> EpisodeRow(if (i == 3) e.copy(paid = true) else e, {}, {}, {}, highlightWords = listOf(k)) }
                }
            }
        } } }
    }

    @Composable
    private fun Me() {
        Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) {
            Column(Modifier.width(520.dp)) {
                Text("演示账号", style = MaterialTheme.typography.headlineLarge, color = Xyz.text)
                Spacer(Modifier.height(12.dp))
                MenuRow(Icons.Filled.PersonAdd, "添加账号") {}
                com.ryan.xyzcar.ui.screens.MeGroupTitle("我的收听")
                MenuRow(Icons.Filled.History, "收听历史") {}
                MenuRow(Icons.AutoMirrored.Filled.QueueMusic, "播放列表") {}
                com.ryan.xyzcar.ui.screens.MeGroupTitle("应用与设备")
                MenuRow(Icons.Filled.SystemUpdate, "检查更新", BuildConfigInfo.VERSION) {}
            }
            Column(Modifier.weight(1f)) {
                Text("外观", style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.padding(bottom = 14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    ThemeMode.entries.forEach { m -> ThemeCard(m, m == ThemeMode.System, Modifier.weight(1f)) {} }
                }
                Text("显示大小", style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.padding(top = 36.dp))
                TickSlider(2, com.ryan.xyzcar.data.SIZE_LABELS) {}
                com.ryan.xyzcar.ui.screens.MotionSettings(true) {}
            }
        }
    }

    @Test fun meLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(Tab.Me) { Me() } } }
    }

    private fun tall(heightPx: Int) = DeviceConfig.PIXEL_C.copy(
        screenWidth = 1920, screenHeight = heightPx, xdpi = 240, ydpi = 240,
        density = ResDensity.HIGH, softButtons = false, orientation = ScreenOrientation.PORTRAIT, nightMode = NightMode.NOTNIGHT,
    )

    @Test fun meFullPage() {
        paparazzi.unsafeUpdateConfig(tall(2100))
        shot { XyzCarTheme(ThemeMode.Light) { androidx.compose.material3.Surface(color = Xyz.bg, contentColor = Xyz.text) {
            Row(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                Column(Modifier.width(520.dp)) {
                    Text("演示账号", style = MaterialTheme.typography.headlineLarge, color = Xyz.text)
                    Spacer(Modifier.height(12.dp))
                    MenuRow(Icons.Filled.PersonAdd, "添加账号") {}
                    com.ryan.xyzcar.ui.screens.MeGroupTitle("我的收听")
                    MenuRow(Icons.Filled.History, "收听历史") {}
                    MenuRow(Icons.AutoMirrored.Filled.QueueMusic, "播放列表") {}
                    com.ryan.xyzcar.ui.screens.MeGroupTitle("应用与设备")
                    MenuRow(Icons.Filled.SystemUpdate, "检查更新", BuildConfigInfo.VERSION) {}
                    com.ryan.xyzcar.ui.screens.UpdateNotesCard(
                        currentVersion = "v0.1.0",
                        release = com.ryan.xyzcar.data.Updater.Release(
                            tag = "v0.1.4",
                            notes = "",
                            changelog = listOf(
                                com.ryan.xyzcar.data.Updater.VersionNotes("v0.1.4", "【新功能】\n• 多端播放进度与「正在听」无缝同步\n• 节目简介支持图文混排与 Spotify 风格章节列表\n【优化】\n• 自动升级单选偏好与下载后一键覆盖更新\n• 修复圆形按钮点击波纹形状"),
                                com.ryan.xyzcar.data.Updater.VersionNotes("v0.1.3", "• 修复：向下兼容 Android 7.0+ 老车机\n• 修复：启用 V1 + V2 双签名"),
                                com.ryan.xyzcar.data.Updater.VersionNotes("v0.1.2", "• 新增：多车型分辨率自动密度适配\n• 优化：全局 5 档缩放协同"),
                            ),
                        ),
                        state = com.ryan.xyzcar.ui.UpdateState.Available(com.ryan.xyzcar.data.Updater.Release("v0.1.4", "")),
                        progress = 0f,
                        onUpdate = {},
                        onSkip = {},
                    )
                    MenuRow(Icons.AutoMirrored.Filled.Logout, "退出登录") {}
                    InfoRow("版本", BuildConfigInfo.VERSION)
                    InfoRow("源码地址", "github.com/xiayu1996/xyzcar", link = true) {}
                    InfoRow("许可协议", "PolyForm 非商用 1.0.0")
                    InfoRow("车机信息", "查看与导出报告", link = true) {}
                }
                Column(Modifier.weight(1f)) {
                    Text("外观", style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.padding(bottom = 14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        ThemeMode.entries.forEach { m -> ThemeCard(m, m == ThemeMode.System, Modifier.weight(1f)) {} }
                    }
                    Text("显示大小", style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.padding(top = 36.dp))
                    TickSlider(2, com.ryan.xyzcar.data.SIZE_LABELS) {}
                com.ryan.xyzcar.ui.screens.MotionSettings(true) {}
                    Text("播放", style = MaterialTheme.typography.titleLarge, color = Xyz.text, modifier = Modifier.padding(top = 36.dp, bottom = 12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        com.ryan.xyzcar.ui.components.CarToggleCard("播完自动连播", "听完后自动接着播下一集或未听完的单集", true, {})
                        com.ryan.xyzcar.ui.components.CarToggleCard("连播近期新更新", "没有未听完单集时，自动播最近 3 天订阅的新单集", false, {})
                    }
                    com.ryan.xyzcar.ui.screens.AutoUpdateSettings(true) {}
                    Spacer(Modifier.height(28.dp))
                    Text("实验功能", style = MaterialTheme.typography.titleMedium, color = Xyz.sub, modifier = Modifier.padding(bottom = 12.dp))
                    com.ryan.xyzcar.ui.screens.CarLabMusicRoleCard(
                        state = com.ryan.xyzcar.ui.screens.CarLabMusicRoleState(
                            loading = false,
                            currentPkg = "com.byd.mediacenter",
                            currentLabel = "媒体中心",
                            isSelf = false,
                        ),
                        onAction = {},
                    )
                }
            }
        } } }
    }

    @Test fun settingsCarCardsDarkNarrow() {
        paparazzi.unsafeUpdateConfig(
            DeviceConfig.PIXEL_C.copy(
                screenWidth = 630, screenHeight = 1600, xdpi = 240, ydpi = 240,
                density = ResDensity.HIGH, softButtons = false,
                orientation = ScreenOrientation.PORTRAIT, nightMode = NightMode.NIGHT,
            ),
        )
        shot { XyzCarTheme(ThemeMode.Dark) { androidx.compose.material3.Surface(color = Xyz.bg, contentColor = Xyz.text) {
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("播放", style = MaterialTheme.typography.titleLarge, color = Xyz.text)
                com.ryan.xyzcar.ui.components.CarToggleCard("播完自动连播", "听完后自动接着播下一集或未听完的单集", true, {})
                com.ryan.xyzcar.ui.components.CarToggleCard("连播近期新更新", "没有未听完单集时，自动播最近 3 天订阅的新单集", false, {})
                Spacer(Modifier.height(8.dp))
                Text("实验功能", style = MaterialTheme.typography.titleLarge, color = Xyz.text)
                com.ryan.xyzcar.ui.screens.CarLabMusicRoleCard(
                    state = com.ryan.xyzcar.ui.screens.CarLabMusicRoleState(
                        loading = false,
                        currentPkg = "com.ryan.xyzcar",
                        currentLabel = "小宇宙车机版",
                        isSelf = true,
                        feedback = "已设为小宇宙车机版（原来是 媒体中心）",
                    ),
                    onAction = {},
                )
                com.ryan.xyzcar.ui.screens.CarLabMusicRoleCard(
                    state = com.ryan.xyzcar.ui.screens.CarLabMusicRoleState(
                        loading = false,
                        currentPkg = "com.byd.mediacenter",
                        currentLabel = "媒体中心",
                        isSelf = false,
                        feedback = "设置失败（系统未接受写入）",
                        isError = true,
                    ),
                    onAction = {},
                )
            }
        } } }
    }

    @Test fun autoNextBanner() {
        paparazzi.unsafeUpdateConfig(
            DeviceConfig.PIXEL_C.copy(
                screenWidth = 1200, screenHeight = 1480, xdpi = 240, ydpi = 240,
                density = ResDensity.HIGH, softButtons = false,
                orientation = ScreenOrientation.PORTRAIT, nightMode = NightMode.NOTNIGHT,
            ),
        )
        shot { XyzCarTheme(ThemeMode.Light) { androidx.compose.material3.Surface(color = Xyz.bg, contentColor = Xyz.text) {
            Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                com.ryan.xyzcar.ui.components.AutoNextBar(
                    com.ryan.xyzcar.ui.components.AutoNextNotice(
                        label = "即将连播 · 同节目下一集",
                        title = "vol.276 一个很长很长的单集标题，用来看截断效果是否正常",
                        action = "取消",
                        swap = false,
                        coverUrl = eps[0].coverUrl,
                        podcastTitle = eps[0].podcastTitle,
                        color = eps[0].color,
                    ),
                ) {}
                com.ryan.xyzcar.ui.components.AutoNextBar(
                    com.ryan.xyzcar.ui.components.AutoNextNotice(
                        label = "已连播 · 未听完单集",
                        title = "vol.275 桃酥辣条干脆面",
                        action = "换一集",
                        swap = true,
                        coverUrl = eps[1].coverUrl,
                        podcastTitle = eps[1].podcastTitle,
                        color = eps[1].color,
                    ),
                ) {}
                com.ryan.xyzcar.ui.components.AppToast("已加入播放列表：E88. 中餐出海：餐饮是最难全球化的消费品？")
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    com.ryan.xyzcar.ui.components.AppToast("已标记为已听完")
                    com.ryan.xyzcar.ui.components.AppToast("付费单集暂不支持播放")
                }
                com.ryan.xyzcar.ui.components.FloatingActionNotice(
                    message = "已清空播放列表（5 集）",
                    actionLabel = "撤销",
                    onAction = {},
                    onDismiss = {},
                    isUndo = true,
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(androidx.compose.ui.graphics.Color(0xFF141B24))
                        .padding(24.dp),
                ) {
                    CompositionLocalProvider(com.ryan.xyzcar.ui.theme.LocalOnDarkBackdrop provides true) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            com.ryan.xyzcar.ui.components.AutoNextBar(
                                com.ryan.xyzcar.ui.components.AutoNextNotice(
                                    label = "即将连播 · 全屏常暗底叠加",
                                    title = "vol.276 深色氛围底自动切换不透明暗色卡片",
                                    action = "取消",
                                    swap = false,
                                    coverUrl = eps[2].coverUrl,
                                    podcastTitle = eps[2].podcastTitle,
                                    color = eps[2].color,
                                ),
                            ) {}
                            com.ryan.xyzcar.ui.components.AppToast("已设为下一集播放：24.法国动乱分析+美国中期选举前瞻")
                            com.ryan.xyzcar.ui.components.FloatingActionNotice(
                                message = "手机端进度更靠前（42:10）",
                                actionLabel = "同步进度",
                                onAction = {},
                                onDismiss = {},
                            )
                        }
                    }
                }
            }
        } } }
    }

    private val sampleExits = listOf(
        com.ryan.xyzcar.data.ExitLog.Recent(1_766_890_920_000L, "内存不足，被系统关闭", "播放中 · 在后台"),
        com.ryan.xyzcar.data.ExitLog.Recent(1_766_801_340_000L, "程序出错", "IllegalArgumentException @ DiscoverScreens.kt:460"),
    )

    /** 比亚迪相关段落只在车上出现，截图里没有 */
    @Test fun diagnosticsFullPage() {
        paparazzi.unsafeUpdateConfig(tall(1300))
        shot { XyzCarTheme(ThemeMode.Light) { androidx.compose.material3.Surface(color = Xyz.bg, contentColor = Xyz.text) {
            Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp)) { com.ryan.xyzcar.ui.screens.DiagnosticsScreen(onBack = {}, exits = sampleExits) }
        } } }
    }

    @Test fun diagnosticsDarkNarrow() {
        paparazzi.unsafeUpdateConfig(
            DeviceConfig.PIXEL_C.copy(
                screenWidth = 630, screenHeight = 1400, xdpi = 240, ydpi = 240,
                density = ResDensity.HIGH, softButtons = false,
                orientation = ScreenOrientation.PORTRAIT, nightMode = NightMode.NIGHT,
            ),
        )
        shot { XyzCarTheme(ThemeMode.Dark) { androidx.compose.material3.Surface(color = Xyz.bg, contentColor = Xyz.text) {
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) { com.ryan.xyzcar.ui.screens.DiagnosticsScreen(onBack = {}, exits = sampleExits) }
        } } }
    }

    @Test fun playerFull() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { FullPlayer(playing.copy(speed = 1f), noop, queue = eps.take(4), pane = PlayerPane.Cover) } }
    }

    /** 海豹 08「大」档全屏播放页（1.10× → 1163×545dp）：验证两行标题 + 章节下底部四键绝不被压扁 */
    @Test fun playerFullLarge() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot {
            CarDisplayScale(CHROME_SCALES[3], displayWidthPx = 1920, displayHeightPx = 1080) {
                XyzCarTheme(ThemeMode.Light) {
                    FullPlayer(playing, noop, queue = eps.take(4), pane = PlayerPane.Cover)
                }
            }
        }
    }

    /** 海豹 08「特大」档全屏播放页（1.22× → 1049×492dp）：验证矮横屏缩放无裁切 */
    @Test fun playerFullLargest() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot {
            CarDisplayScale(CHROME_SCALES.last(), displayWidthPx = 1920, displayHeightPx = 1080) {
                XyzCarTheme(ThemeMode.Light) {
                    FullPlayer(playing, noop, queue = eps.take(4), pane = PlayerPane.Transcript, transcript = TranscriptUi.Ready(DemoData.transcript()), transcriptSize = 1)
                }
            }
        }
    }

    /** 超宽带鱼屏（3840×1080 @ 160dpi，窗口 3840×960）：短边保护 + 最大宽居中 */
    @Test fun playerUltrawide() {
        paparazzi.unsafeUpdateConfig(
            DeviceConfig.PIXEL_C.copy(
                screenWidth = 3840, screenHeight = 960, xdpi = 160, ydpi = 160,
                density = ResDensity.MEDIUM, softButtons = false,
                orientation = ScreenOrientation.LANDSCAPE, nightMode = NightMode.NOTNIGHT,
            ),
        )
        shot {
            CarDisplayScale(CHROME_SCALES[SIZE_DEFAULT], displayWidthPx = 3840, displayHeightPx = 1080) {
                XyzCarTheme(ThemeMode.Light) {
                    FullPlayer(playing, noop, queue = eps.take(4), pane = PlayerPane.Transcript, transcript = TranscriptUi.Ready(DemoData.transcript()), transcriptSize = 1)
                }
            }
        }
    }

    /** 准方形大窗（900×780dp）：验证不再误落为矮分屏小窗，可正常显示文字稿 */
    @Test fun playerSquare() {
        paparazzi.unsafeUpdateConfig(
            DeviceConfig.PIXEL_C.copy(
                screenWidth = 1350, screenHeight = 1170, xdpi = 240, ydpi = 240,
                density = ResDensity.HIGH, softButtons = false,
                orientation = ScreenOrientation.LANDSCAPE, nightMode = NightMode.NOTNIGHT,
            ),
        )
        shot {
            XyzCarTheme(ThemeMode.Light) {
                FullPlayer(playing, noop, queue = eps.take(4), pane = PlayerPane.Transcript, transcript = TranscriptUi.Ready(DemoData.transcript()), transcriptSize = 1)
            }
        }
    }

    @Test fun playerQueue() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { FullPlayer(playing.copy(speed = 1f), noop, queue = eps.filter { it.eid != sampleEpisode.eid }.take(5), pane = PlayerPane.Queue) } }
    }

    @Test fun playerTranscript() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot {
            XyzCarTheme(ThemeMode.Light) {
                FullPlayer(playing, noop, queue = eps.take(4), pane = PlayerPane.Transcript, transcript = TranscriptUi.Ready(DemoData.transcript()), transcriptSize = 1)
            }
        }
    }

    @Composable
    private fun Reading(pane: PlayerPane = PlayerPane.Transcript, size: Int = 1) = FullPlayer(
        playing.copy(positionMs = 747_000), noop, queue = eps.take(4), pane = pane, focused = true,
        transcript = TranscriptUi.Ready(DemoData.transcript()), transcriptSize = size,
    )

    @Test fun playerFocus() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Reading() } }
    }

    @Test fun playerFocusNotes() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Reading(PlayerPane.Notes) } }
    }

    @Test fun playerFocusHalf() {
        paparazzi.unsafeUpdateConfig(config(night = false, widthPx = 960))
        shot { XyzCarTheme(ThemeMode.Light) { Reading() } }
    }

    @Test fun playerFocusNarrow() {
        paparazzi.unsafeUpdateConfig(config(night = false, widthPx = 630))
        shot { XyzCarTheme(ThemeMode.Light) { Reading() } }
    }

    @Test fun playerNotes() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { FullPlayer(playing.copy(positionMs = 2_600_000), noop, queue = eps.take(4), pane = PlayerPane.Notes) } }
    }

    /** 整页错误 / 空态、页内横条、悬浮卡、轻提示的图标与文字比例一致 */
    @Test fun notices() {
        paparazzi.unsafeUpdateConfig(tall(1080))
        shot {
            XyzCarTheme(ThemeMode.Light) {
                Column(
                    Modifier.fillMaxSize().background(Xyz.bg).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row {
                        Box(Modifier.weight(1f)) { ErrorBox("网络连接失败，请稍后重试") {} }
                        Box(Modifier.weight(1f)) { EmptyBox("暂无待播单集") }
                    }
                    ErrorBanner("完整详情加载失败", onRetry = {}, hint = "网络连接失败，请稍后重试")
                    FloatingActionNotice("无法加载节目，请检查网络", "重试", {}, {}, isError = true)
                    AppToast("已加入播放列表：Vol.48 示例节目")
                }
            }
        }
    }

    @Test fun playerTimeline() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        val shortEp = playing.episode!!.copy(
            shownotes = """<p>本期围绕车机场景的播客收听体验展开，聊聊大触控交互、多端进度同步与音频内容排版。</p>
                |<p>00:00 开场与本期主题引入</p>
                |<p>12:05 核心话题展开</p>
                |<p>38:40 深度案例拆解</p>
                |<p>58:10 总结与延伸推荐</p>""".trimMargin(),
        )
        shot {
            XyzCarTheme(ThemeMode.Light) {
                FullPlayer(playing.copy(episode = shortEp, positionMs = 2_600_000), noop, queue = eps.take(4), pane = PlayerPane.Notes)
            }
        }
    }

    /** 分屏 1/2 */
    @Test fun playerSplit() {
        paparazzi.unsafeUpdateConfig(config(night = false, widthPx = 960))
        shot { XyzCarTheme(ThemeMode.Light) { FullPlayer(playing, noop, pane = PlayerPane.Cover) } }
    }

    /** 分屏 1/3 */
    @Test fun playerNarrow() {
        paparazzi.unsafeUpdateConfig(config(night = false, widthPx = 630))
        shot { XyzCarTheme(ThemeMode.Light) { FullPlayer(playing.copy(speed = 1f), noop, pane = PlayerPane.Cover) } }
    }

    /** 分屏 1/3 */
    @Test fun narrowSplitLight() {
        paparazzi.unsafeUpdateConfig(config(night = false, widthPx = 630))
        shot { XyzCarTheme(ThemeMode.Light) { androidx.compose.material3.Surface(color = Xyz.bg) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) { ContentScale(SIZE_SCALES[SIZE_DEFAULT]) { Column {
                    SubscriptionsTopBar(
                        view = SubsView.Feed,
                        filter = SubsFeedFilter.Todo,
                        filterSheetOpen = false,
                        showsCountText = "28",
                        refreshing = false,
                        onSelectFilter = {},
                        onToggleFilterSheet = {},
                        onSelectShows = {},
                        onRefresh = {},
                    )
                    eps.take(5).forEach { EpisodeRow(it, {}, {}) }
                } } }
                MiniPlayer(playing, 3, noop, Modifier.padding(horizontal = 12.dp))
                BottomNav(Tab.Subscriptions) {}
            }
        } } }
    }

    private val fakeQr = XyzApi.LoginQr("demo", "https://h5.xiaoyuzhoufm.com/oauth?qrcode_id=000000000000000000000000")

    @Test fun loginLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.background) {
            LoginContent(fakeQr, XyzApi.QrState.WAITING, null, {}, {})
        } } }
    }

    @Test fun loginDarkScannedPortrait() {
        paparazzi.unsafeUpdateConfig(config(night = true, portrait = true))
        shot { XyzCarTheme(ThemeMode.Dark) { androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.background) {
            LoginContent(fakeQr, XyzApi.QrState.SCANNED, null, {}, null)
        } } }
    }

    @Composable
    private fun Queue() {
        val q = DemoData.episodes.take(4)
        ScreenHeader("播放列表", {}) { BigButton("清空", secondary = true) {} }
        LazyColumn {
            items(q.size) { i -> QueueRow(q[i], i == 0, {}, {}, {}, {}) }
        }
    }

    @Test fun queueLight() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(null) { Queue() } } }
    }

    /** 放大到特大时排序按钮换到第二行，标题不被挤 */
    @Test fun queueLightLargest() {
        paparazzi.unsafeUpdateConfig(config(night = false))
        shot { XyzCarTheme(ThemeMode.Light) { Landscape(null, SIZE_SCALES.lastIndex) { Queue() } } }
    }
}
