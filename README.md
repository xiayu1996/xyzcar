<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="icon" />

# 小宇宙车机版

为比亚迪 DiLink 车机（优先海豹 08 EV）适配的非官方小宇宙 FM 客户端

[![Release](https://img.shields.io/github/v/release/xiayu1996/xyzcar?include_prereleases)](https://github.com/xiayu1996/xyzcar/releases)
[![License](https://img.shields.io/badge/license-PolyForm%20NC%201.0.0-blue)](LICENSE)

<img src="docs/screenshots/discoverLight.png" width="720" alt="发现页" />

更多界面预览见 [界面截图总览](docs/screenshots/index.html)（含深色模式、推荐页、全屏播放页、文字稿、章节简介与分屏适配）。

</div>

## 功能

- 扫码登录与多账号切换，与手机端同一账号，token 401 时按需续期
- 发现 / 推荐 / 订阅 / 搜索 / 我的，功能分区清晰：
  - **发现（广场）**：最热榜 / 锋芒榜 / 新星榜（各 15 集横向分页）、编辑精选、专题与精选节目
  - **推荐**：个性化「为你推荐」（首屏多卡展示，支持换一批 / 加载更多）+ 19 个官方分类（为你推荐 / 近期热门 / 全部，支持翻页）
  - **订阅**：「未听 + 在听 / 正在听 / 全部」单集流（跨端实时同步在听列表与进度），节目网格按最新更新排序
  - **搜索**：综合 / 节目 / 单集，关键词高亮
- 播放与多端同步：后台播放、倍速、后退 15 / 前进 30 秒、播放列表、播完自动连播；登录、切账号、启动与回到前台自动同步手机端最新进度与「正在听」，本端收听实时回写且不反向污染其他端
- 全屏播放页：封面主题色氛围光晕，车机三键主控（播放键外环平滑映射进度，一圈 = 100%）+ 居中纯图标操作栏（仅非 1x 显示倍速数值），横屏右侧支持丝滑切换默认文字稿、播放列表、一体化图文简介（支持配图）与章节列表及封面
- 方向盘按键：上一曲 / 下一曲 = 后退 15 / 前进 30 秒（自动连播 10 秒内按下一曲可换一集）
- 车机布局与适配：横屏侧边导航，窄屏（分屏、竖屏）自动切底部导航；多车型分辨率自动密度归一化 + 全局 5 档显示大小，浅色 / 深色 / 跟随系统，全程过渡动画
- 应用内更新：国内走 Gitee，失败自动换 GitHub，校验 SHA-256；支持自动升级 / 仅手动检查、跨版本中文更新说明，下载完成优先直接唤起系统覆盖更新

## 安装

系统要求：Android 7.0（API 24）及以上（覆盖 2018 款及以后主流比亚迪 DiLink 车机）。

1. 下载 `xyzcar-<版本>.apk`：国内用 [Gitee 发行版](https://gitee.com/xiayuryan/xyzcar/releases)，或 [GitHub Releases](https://github.com/xiayu1996/xyzcar/releases)
2. 任选一种方式装到车机：
   - **U 盘**：APK 放 U 盘根目录，用车机文件管理器打开安装
   - **ADB**：车机开启调试后执行 `adb install -r xyzcar-<版本>.apk`
3. 打开 App，用手机小宇宙扫码并确认登录

## 使用

| 操作 | 说明 |
|---|---|
| 展开播放页 | 点底部迷你播放条；横屏右侧可切文字稿 / 播放列表 / 简介与章节 / 封面 |
| 加入播放列表 | 单集右侧按钮；当前单集播完自动接续 |
| 跳转时间点 | 点单集图文简介、播放页右侧章节或文字稿任意一句 |
| 外观 / 显示大小 | 「我的」页 |
| 车机信息 | 我的 → 车机信息（仅展示排查所需参数，设备型号与系统版本默认模糊保护，点按可查看） |
| 检查更新 | 我的 → 检查更新（支持在右侧切换自动升级或仅手动检查）；下载后优先直接拉起系统覆盖更新，车机不支持时自动存到「下载/xyzcar/」并打开文件管理安装 |

已知限制：无离线下载；小迪语音暂不能打开本应用；能否进入分屏取决于车机系统。

开发、构建、发布见 [docs/development.md](docs/development.md)。

## 致谢

- [ultrazg/xyz](https://github.com/ultrazg/xyz)：小宇宙接口定义参考
- [jackwener/OpenCLI](https://github.com/jackwener/OpenCLI)、[MosesHe/xiaoyuzhoufm-mcp](https://github.com/MosesHe/xiaoyuzhoufm-mcp)、[shiquda/xyz-dl](https://github.com/shiquda/xyz-dl)：token 刷新策略参考
- [AndyShaman/BYDMate](https://github.com/AndyShaman/BYDMate)：比亚迪车机分屏适配思路参考

## 许可

[PolyForm Noncommercial 1.0.0](LICENSE)，禁止任何商业用途。

非官方客户端，仅供个人学习交流，与小宇宙官方无关；应用图标及节目内容版权归小宇宙及原作者所有。
