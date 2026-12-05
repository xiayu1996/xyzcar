# 长安启源 A07 车机适配（Cabin UI）

本分支把 xyzcar 的手机端界面改造成适配长安启源 A07 车机（BICV C236 / Android 11 / 2560×1600 @160dpi）的「暖白玻璃」风格，并补齐车机特有的形态切换（系统抽屉展开/收起）。

## 屏幕与避让

- 主屏 2560×1600，densityDpi 160 → 1dp = 2px；状态栏 inset 顶部 160px。
- 系统抽屉（左侧应用区）宽 748px = 374dp（`Dims.railWidth`）。
- 是否展开由 `Settings.Global["key_screen_show"]` 决定：`-1` = 抽屉展开、`0` = 全屏，`AppViewModel.compact` 据此切换布局形态。

## 左列播放卡（抽屉展开态）

抬头（×/logo/问候语）→ 封面卡 → 标题 → 节目名 → 文稿（当前句 + 下一句）→ 时间 + 进度条 → 五键控制排 → 底排（i / 播放列表 / 倍速）。

- 主题强调色取当前单集的专辑色（`pickAccent`），底排与上/下一首使用浅棕 `#97918D`。
- 进度条：低透明蒙版 + 专辑色 0.02→0.20 渐变 + 专辑色指针；播放键 loading 需 `buffering && playing` 且 stale 700ms 才显示，避免闪。
- 倍速弹层与播放列表：`Popup` 不继承 Activity 的 ×2 密度，内部用 `CompositionLocalProvider(LocalDensity)` 补齐；进出场用 `graphicsLayer` 而非 `AnimatedVisibility`（后者首帧 0 尺寸会被误判关闭）。

## 全屏详情页（两种抽屉形态共用一套控件）

点卡片或底部播放栏进入详情，所有几何按两个因子插值，不做「换一套页面」：

- `p`：卡片 → 详情的推进系数；
- `dw`：抽屉收起 → 展开的系数。

抽屉收起态：封面与标题在右列、左侧大字稿、底排左对齐、左右各留 100dp（车机 200px）居中。

抽屉展开态（避让 374dp）：封面缩成 76dp 小图居左上，标题与节目名并到右侧一行并按内容宽度整组居中，大字稿吃满剩余宽度、上下各 40dp 的 `bg → 透明` 遮罩（不再硬切），底排在剩余区域居中；关闭键由返回箭头形变为自绘细「V」（Canvas 两条 Round-cap，tint 走主题色以适配深色）。

`AlbumCard.kt` 的 `drawerFactor` 即 `dw`，`MainLayout.kt` 负责 `detail` / `fromBar` / `detailP` / `dw` 的状态与「从底部推入」的入场动画。

## 主题

`ui/theme/Theme.kt` 定义 `Dims`（gap / radius / railWidth 等）与 `XyzColors`（`warm`、`controlFill`、`controlBorder`、`menuBg`、`menuBorder`），浅色 bg `#F1EEEB`、卡片 `0x66FFFFFF`、正文 `#5A5552`、次级 `#97918D`，深色走同名令牌，因此所有自绘控件都能随 `cmd uimode night` 切换。
