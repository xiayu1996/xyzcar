# XYZCar 适配检测

检查车机能不能用语音、方向盘、分屏和播放条控制播放。安装包不到 100 KB。

## 下载

- 国内：[Gitee](https://gitee.com/xiayuryan/xyzcar-probe/releases)
- 海外：[GitHub](https://github.com/xiayu1996/xyzcar/releases?q=probe-v)，标签以 `probe-v` 开头

支持 Android 7.0 及以上的车机，和小宇宙车机版互不影响，用完可以直接卸载。

打开时会自动检查新版本，下载好后首页出现「更新到 x.x.x」，点一下安装。有的车机不允许应用内安装，会把安装包存到下载目录，用文件管理打开即可。v0.1.0 没有自动更新，需要手动装一次新版。

## 使用

1. 打开后点「开始检测」，等结果出来。
2. 停车时按需做四项测试：语音点播、方向盘、地图播放条、分屏。做完一项，二维码会自动更新。
3. 用手机拍下整个屏幕。二维码里是完整报告，照片发到 [Issues](https://github.com/xiayu1996/xyzcar/issues) 即可。

## 支持的车型

| 品牌 | 检测内容 |
| --- | --- |
| 比亚迪 | 通用检查，加上语音登记、分屏和系统音乐名单 |
| 极氪、吉利、领克、小鹏 | 通用检查，加上只读识别 |
| 其他 | 通用检查 |

查不到的项目显示为横线，不代表不能用。

## 隐私

- 不登录。只在检查和下载新版本时联网，不上传任何检测结果。
- 不读取车架号、账号、手机号、位置、蓝牙和 Wi-Fi 名称。系统信息里若有类似内容，会先打码。
- 不改系统设置。比亚迪的语音测试会把本工具登记为音乐应用，测完注销。新方式不行时会改用旧方式，旧方式没有注销办法，卸载后是否残留还不清楚。
- 不记录你说的话，只记录车机发来的指令名称。

## 从照片还原报告

在 macOS 上运行 [probe-decode.sh](https://github.com/xiayu1996/xyzcar/blob/main/scripts/probe-decode.sh)：

```bash
./scripts/probe-decode.sh 照片.jpg
```

## 许可

[PolyForm Noncommercial 1.0.0](https://github.com/xiayu1996/xyzcar/blob/main/LICENSE)，禁止商业用途。非官方工具，与小宇宙及各汽车品牌无关。
