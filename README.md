<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="icon" />

# 小宇宙车机版 · 长安启源 A07

在 [xiayu1996/xyzcar](https://github.com/xiayu1996/xyzcar)（原为比亚迪 DiLink 车机适配）基础上，重做为长安启源 A07 车机风格的「暖白玻璃」界面，并适配车机左侧系统抽屉的展开 / 收起两种形态。

[![Release](https://img.shields.io/github/v/release/chenze2011599146-dotcom/xyzcar?include_prereleases)](https://github.com/chenze2011599146-dotcom/xyzcar/releases)
[![License](https://img.shields.io/badge/license-PolyForm%20NC%201.0.0-blue)](LICENSE)

<img src="docs/screenshots/a07/card.png" width="860" alt="抽屉收起 · 左列播放卡" />

</div>

## 适配目标

| 项 | 值 |
|---|---|
| 车型 / 主机 | 长安启源 A07，BICV C236 |
| 系统 | Android 11（SDK 30） |
| 屏幕 | 2560×1600，densityDpi 160（1dp = 2px），状态栏顶部 inset 160px |
| 系统抽屉 | 左侧应用区 748px = 374dp，显隐由 `Settings.Global["key_screen_show"]` 决定（`-1` 展开 / `0` 全屏） |
| 包名 | `com.loostone.player`（构建时 `-PappId=` 覆盖） |

界面已在实车（启源 A07）与 2560×1600 / 160dpi 模拟器上跑通：卡片态、抽屉收起的全屏详情、抽屉展开的全屏详情、两种抽屉形态之间的形变、浅色与深色均实测。

## 界面

**抽屉收起 · 左列播放卡**：抬头（× / logo / 问候语）→ 封面 → 标题 → 节目名 → 文稿（当前句 + 下一句）→ 时间 + 进度条 → 五键控制排 → 底排（i / 播放列表 / 倍速）。强调色取当前单集的专辑色。

<img src="docs/screenshots/a07/card.png" width="880" alt="左列播放卡" />

**抽屉收起 · 全屏详情**：点卡片进入，封面与标题向左滑出、再从右侧滑回停在右列，文字稿放大到 29sp 接位，进度条 / 控制排 / 底排 / 返回键整体左移，左右各留 100dp（车机 200px）居中，底排左对齐。

<img src="docs/screenshots/a07/detail-drawer-closed.png" width="880" alt="抽屉收起 · 全屏详情" />

**抽屉展开 · 全屏详情**：点底部播放栏从下方推入，避让 374dp 抽屉；封面缩成 76dp 小图，标题与节目名并到右侧一行（超长跑马灯、整组按内容宽度居中），大字稿吃满剩余宽度并在上下做 `bg → 透明` 渐隐，底排按剩余宽度居中，关闭键形变为朝下的细「V」。

<img src="docs/screenshots/a07/detail-drawer-open.png" width="880" alt="抽屉展开 · 全屏详情" />

**深色**：所有自绘控件走 `controlFill` / `controlBorder` / `menuBg` / `menuBorder` 令牌，跟随系统深色切换。

<img src="docs/screenshots/a07/detail-dark.png" width="880" alt="深色详情页" />

详情页两种抽屉形态是**同一套控件**在形变：几何按 `p`（卡片→详情）与 `dw`（抽屉收起→展开）双轴插值，不是两个页面。

## 功能

- 扫码登录，与手机端同一账号，token 自动续期
- 发现 / 推荐 / 订阅 / 搜索 / 我的，与官方 App 一致的导航
- 推荐：综合 + 19 个官方分类，「为你推荐」换一批
- 订阅：「未听 + 在听」单集流，节目网格按最新更新排序
- 搜索：综合 / 节目 / 单集，关键词高亮
- 播放：后台播放、倍速、后退 15 / 前进 30 秒、定时关闭、播放列表、进度与手机同步
- 方向盘按键：上一曲 / 下一曲 = 后退 15 / 前进 30 秒
- 车机布局：抽屉展开时左列卡片 + 底部播放栏；收起时全屏详情，两种形态连续形变
- 浅色 / 深色 / 跟随系统；播放列表在详情页改为底部拖动弹窗
- 应用内更新：下载后校验 SHA-256

已知限制：无离线下载；车机语音助手暂不能直接唤起本应用；抽屉避让依赖 `key_screen_show`，换车型需改 `Theme.kt` 的 `Dims.railWidth`。

## 安装

1. 下载 APK：[Releases](https://github.com/chenze2011599146-dotcom/xyzcar/releases)（本仓库为 A07 适配分支 `qiyuan-A07` 的构建）
2. 装到车机：
   - **U 盘**：APK 放 U 盘根目录，用车机文件管理器打开安装
   - **ADB**：`adb install -r xyzcar_A07_ui76_v0.0.22.apk`
   - **局域网互传**：车机端打开互传服务（如 `http://<车机IP>:9898/`），选「装应用」后上传 APK，车机端直接安装
3. 打开 App，用手机小宇宙扫码并确认登录

## 使用

| 操作 | 说明 |
|---|---|
| 进入全屏详情 | 点左列播放卡任意空白，或点底部播放栏 |
| 退出详情 | 抽屉收起时点左上返回箭头；抽屉展开时点朝下的「V」 |
| 播放列表 | 详情页底排「播放列表」，底部拖动弹窗，下拉或点蒙层关闭 |
| 加入播放列表 | 单集右侧按钮；当前单集播完自动接续 |
| 定时关闭 | 播放页月亮按钮，15 → 30 → 60 分钟 → 关闭 |
| 跳转时间点 | 点大字稿任意一句即可 seek；点单集简介里的时间戳（如 `12:05`） |
| 倍速 | 底排 `1.0x`，0.8 / 1.0 / 1.25 / 1.5 / 2.0 循环 |
| 外观 / 显示大小 | 「我的」页 |

开发、构建、发布见 [docs/development.md](docs/development.md)；A07 适配细节见 [docs/a07-cabin-ui.md](docs/a07-cabin-ui.md)。

## 与上游的关系

- 上游：[xiayu1996/xyzcar](https://github.com/xiayu1996/xyzcar)（比亚迪 DiLink 适配），本仓库基于其 `main`（v0.0.7），全部车机 UI 改动在 `qiyuan-A07` 分支，已提交 PR：[#2](https://github.com/xiayu1996/xyzcar/pull/2)。
- 数据层、播放服务、接口与登录逻辑沿用上游，本次改动集中在 `ui/` 与 `res/`。

## 致谢

- [ultrazg/xyz](https://github.com/ultrazg/xyz)：小宇宙接口定义参考
- [jackwener/OpenCLI](https://github.com/jackwener/OpenCLI)、[MosesHe/xiaoyuzhoufm-mcp](https://github.com/MosesHe/xiaoyuzhoufm-mcp)、[shiquda/xyz-dl](https://github.com/shiquda/xyz-dl)：token 刷新策略参考
- [xiayu1996/xyzcar](https://github.com/xiayu1996/xyzcar)：车机版工程与数据层

## 许可

[PolyForm Noncommercial 1.0.0](LICENSE)，禁止任何商业用途。

非官方客户端，仅供个人学习交流，与小宇宙官方无关；应用图标及节目内容版权归小宇宙及原作者所有。
