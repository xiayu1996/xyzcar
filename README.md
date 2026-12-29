<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="小宇宙车机版图标" />

# 小宇宙车机版

适用于比亚迪 DiLink 车机的非官方小宇宙 FM 客户端。

[![Release](https://img.shields.io/github/v/release/xiayu1996/xyzcar?include_prereleases)](https://github.com/xiayu1996/xyzcar/releases)
[![License](https://img.shields.io/badge/license-PolyForm%20NC%201.0.0-blue)](LICENSE)

[国内下载（Gitee）](https://gitee.com/xiayuryan/xyzcar/releases) · [GitHub 下载](https://github.com/xiayu1996/xyzcar/releases) · [更新日志](CHANGELOG.md)

<img src="docs/screenshots/discoverLight.png" width="720" alt="发现页" />

[全屏播放](docs/screenshots/playerFull.png) · [文字稿](docs/screenshots/playerTranscript.png) · [深色模式](docs/screenshots/discoverDark.png) · [分屏](docs/screenshots/narrowSplitLight.png)

</div>

## 主要功能

- 支持**扫码登录与多账号切换**。
- 手机和车机**同步收听历史、播放进度和播放列表**，上车后可以接着听。
- 查看订阅更新，筛选未听单集。浏览推荐、榜单和每天更新的分类，或直接**搜索节目和单集**。
- 支持后台播放、0.8～2 倍速和自动连播，可开启**人声增强**和**跳过静音**。
- 在**车机媒体中心**查看最近播放和待播列表。
- 按**方向盘**上的「上一曲」后退 15 秒，按「下一曲」前进 30 秒。自动连播开始后 10 秒内，按「下一曲」可换一集。
- 播放页可以收起控制按钮，**专心看文字稿和简介**。点击**章节**或**文字稿**中的句子，跳到对应位置。简介里的外部链接可用手机扫码打开。
- 适配**横屏、竖屏和分屏**，提供 5 档显示大小，深浅色可跟随系统切换。

## 安装与更新

车机需运行 Android 7.0 或更高版本。

1. 从上方下载链接获取最新版 `xyzcar-<版本>.apk`，复制到 U 盘根目录。
2. 将 U 盘插入车机，在文件管理器中打开 APK 安装。
3. 打开车机版，用手机上的小宇宙 App 扫码并确认登录。

后续可在「我的 → 检查更新」手动更新或开启自动升级。

## 反馈问题

遇到闪退等问题，打开「我的」页面最底部的「车机信息」，导出诊断报告，再到 [Issues](https://github.com/xiayu1996/xyzcar/issues) 反馈。先别卸载应用，卸载会清掉记录。

## 使用限制

暂不支持离线下载、播放付费单集或用小迪语音点播节目。能否分屏取决于车机系统。

## 致谢与许可

感谢 [ultrazg/xyz](https://github.com/ultrazg/xyz)、[OpenCLI](https://github.com/jackwener/OpenCLI)、[xiaoyuzhoufm-mcp](https://github.com/MosesHe/xiaoyuzhoufm-mcp)、[xyz-dl](https://github.com/shiquda/xyz-dl) 和 [BYDMate](https://github.com/AndyShaman/BYDMate) 提供参考。

本项目采用 [PolyForm Noncommercial 1.0.0](LICENSE) 许可，禁止商业用途。与小宇宙官方无关，应用图标及节目内容版权归小宇宙及原作者所有。

[开发、构建与发布指南](docs/development.md)

## 适配检测工具

想知道自己的车机支持哪些功能，可以用独立小工具「XYZCar 适配检测」：点一下出结果，拍张照就能反馈。下载和用法见 [probe/README.md](probe/README.md)。
