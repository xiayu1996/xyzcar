# 车机交互原型底座（Car Mockup Kit）

供 `docs/specs/<slug>/mockup.html` 复用的零依赖车机交互原型底座，直接在浏览器打开（支持 `file://`），无需任何构建步骤或本地服务器。

## 与真实代码同源的参数

| 维度 | 源码位置 | 底座同步内容 |
| --- | --- | --- |
| 颜色 / 主题渐变 | `app/src/main/java/com/ryan/xyzcar/ui/theme/Theme.kt` | `LightColors` / `DarkColors` / `Chroma` / 450ms 颜色过渡 |
| 导航与内容断点 | `Theme.kt`（`Dims`）& `MainLayout.kt` | 导航断点 `navLayout`：`narrow < 600dp`（底栏）、`medium < 780dp`（92dp 紧凑侧栏）、`wide ≥ 780dp`（112dp 标准侧栏）；内容双栏断点 `contentWide`：`contentLogicalW ≥ 960dp` |
| 导航与播放条适配 | `MainLayout.kt` & `PlayerPanel.kt` | 侧栏单项动态高度 `72–104dp`（`<84dp` 隐藏文字）、图标 `30/34dp`；底栏 `68/76dp`；迷你播放条 `≥760dp` 才显 `-15/+30`、`<400dp` 紧缩热区 `58dp`、带播放列表按钮与角标；全屏播放页按 `landscape` / `520dp` / `460dp` 自适应防裁切 |
| 5 档显示大小 | `data/LocalStore.kt` & `ui/DisplayScale.kt` | `CHROME_SCALES=[0.86, 0.93, 1.00, 1.10, 1.22]`、`SIZE_SCALES=[0.68, 0.74, 0.80, 0.94, 1.10]`（300ms 缩放过渡） |
| 视口基准 | `DisplayScale.kt` & `UiSnapshots.kt` | 海豹 08 `1280×600`、3K 归一化基准 `1280×640`（`2880×1440 / 2.25`）、7:3 分屏 `896×600` / `384×600`、1/2 分屏 `640×600`、1/3 窄屏 `420×600`、超宽屏 `1440×640` |

> `./scripts/check-code.sh` 会自动校验 `car-kit.js` 语法及 `CHROME_SCALES` / `SIZE_SCALES` 与 `LocalStore.kt` 是否一致。

## 触控热区标尺口径（`≥72dp`）

给任意交互元素加上 `data-touch` 属性，开启顶部「热区标尺 ≥72dp」后：

- **判定口径**：基于未取整的**物理等效 dp**（考虑当前档位的 `chromeScale` / `uiScale` 缩放后，呈现在屏幕上的真实可点尺寸）：
  - `min(effW, effH) >= 72`：绿框通过
  - `64 <= min(effW, effH) < 72`：琥珀框提醒
  - `min(effW, effH) < 64`：红框警告
- **角标显示**：若元素处于内容缩放区内导致设计尺寸与物理等效尺寸不同，会同时展示物理等效尺寸与设计尺寸（例如 `58×58dp (设72)`），方便区分“组件设计小于 72dp”还是“标准档内容 0.8× 缩放后的物理表现”。
- **溢出裁剪感知**：已被滚动容器完全滚出可见区的按钮不绘制标尺；部分滚出时按可见交集裁剪框体并标注 `✂`。

## 快速新建一个特性原型

1. 复制 `docs/specs/_template.md` 为 `docs/specs/<slug>/spec.md`。
2. 新建 `docs/specs/<slug>/mockup.html`，引入底座：

```html
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>特性名 · xyzcar 原型</title>
  <link rel="stylesheet" href="../_kit/car-kit.css" />
</head>
<body>
  <div id="app"></div>
  <script src="../_kit/car-kit.js"></script>
  <script>
    XyzCarKit.mount({
      mountEl: '#app',
      title: '特性名',
      activeTab: 'subscriptions',
      states: [
        { key: 'normal', label: '正常' },
        { key: 'empty', label: '空态' },
        { key: 'loading', label: '加载中' },
        { key: 'error', label: '报错' },
      ],
      renderContent(ctx) {
        return `<div class="xyz-page-head"><h1 class="xyz-h1">示例页</h1></div>`;
      },
    });
  </script>
</body>
</html>
```

3. 浏览器打开 `docs/specs/_kit/demo.html` 可查看完整示范（含多屏断点、亮暗过渡、5 档缩放、72dp 触控热区标尺、筛选与 Tab 过渡动画、播放状态三端联动与自适应全屏播放页）。

## 隐私与卫生

- 原型只允许使用脱敏合成数据，禁止引入 `.logincheck/`、`demo_snapshot.json` 或任何个人账号信息。
- 颜色与文本字段请使用 `XyzCarKit.safeColor()` 与 `XyzCarKit.esc()`，避免复用时产生注入风险。
- **滚动条一致性**：与实机 Jetpack Compose 一致，主内容区、侧边导航与 `.xyz-scroll` 默认保留滚动能力但隐藏浏览器原生滚动条；仅在模拟实机显式调用 `Modifier.verticalScrollbar` 的局部容器（如更新说明卡片/弹窗）时，再手动加 `.xyz-scrollbar`。
