# 开发

## 构建

需要 JDK 17、Android SDK（platform 35、build-tools 35.0.0）。

```bash
./gradlew assembleDebug        # 调试包
./gradlew testDebugUnitTest    # 单元测试
./gradlew assembleRelease      # 正式包，需要 signing/ 目录
```

连不上 `dl.google.com` 时，Gradle 会一直等待。依赖已缓存过的话，在 `local.properties` 写 `gradle.offline=true` 就只用本机缓存；升级依赖时改回 `false`。

调试包有演示模式，不登录也能看到界面，适合截图：

```bash
adb shell am start -n com.ryan.xyzcar/.MainActivity --ez demo true
```

也可以在调试包登录页点「演示模式（调试包）」进入。调试包在 Firebase Test Lab 上会自动进演示模式，云端验证步骤见 `docs/cloud-test.md`。

## 验证真实登录（在电脑上，不需要车机）

`scripts/login-check.sh` 用和 App 完全相同的接口代码走一遍真实登录：显示二维码 → 手机小宇宙 App 扫码确认 → 拉订阅、星标、历史、进度 → 主动刷新 token → 用新 token 再拉订阅和发现页 → 逐个检查榜单、编辑精选、新节目广场、分类、搜索、单集 / 节目详情等页面接口（都是只读，不改账号数据）。某个接口返回 0 条会标 ⚠️，通常是小宇宙改了返回格式。

```bash
./scripts/login-check.sh          # 在你自己的终端里运行，用手机小宇宙 App 扫码并确认
./scripts/login-check.sh check    # 之后复查：用保存的登录态再跑一遍（不用再扫码）
./scripts/login-check.sh show     # 只读：列出发现页各区块、编辑精选、三个榜单的前几条，并检查音频能否访问
./scripts/login-check.sh dump     # 只读：导出公开内容快照，给 debug 演示模式和界面截图用
XYZ_PROBE=<文件> ./scripts/login-check.sh probe  # 只读：按列表探测接口，原始返回存 .logincheck/probe/
```

- `check` 每次运行会主动刷新一次 token（用来验证刷新链路），不要频繁跑。

- 二维码会打印在终端里（适合深色背景），同时保存为 `.logincheck/qr.png` 并自动打开；终端里的扫不出来就扫图片。
- 一个二维码 2 分钟内有效，过期自动换新的；整个过程最多等 4 分钟。
- 每次扫码状态变化都会打印「服务端返回：…」（HTTP 状态码、状态、带回了哪些头和 cookie 的名字），方便排查；不显示 token 值。
- token 保存在 `.logincheck/tokens.properties`（已 gitignore，权限 600）；不需要了直接删掉这个目录。
- 这一步验证的是接口链路（请求头、登录、刷新、数据接口），**不包括 App 界面上的登录流程**；界面上的登录需要把调试包装到任意安卓手机或车机上试。
- 第三方客户端登录可能触发风控，建议先用小号验证。

## 界面截图（不需要模拟器）

```bash
./gradlew recordPaparazziDebug   # 录制到 app/src/test/snapshots/images/ 并自动同步到 docs/screenshots/
```

用公开内容快照和本地封面在电脑上渲染主要界面（横屏 / 分屏窄屏、浅色 / 深色、特大字号、全屏播放页），当前效果打开 `docs/screenshots/index.html` 查看。没有快照时自动用合成数据。

## 复杂特性开发流程与交互原型

复杂新特性与大型界面改版遵循 `.claude/rules/feature-workflow.md`（不 one-shot 梭哈）：

1. **Spec + 访谈**：基于 `docs/specs/_template.md` 在 `docs/specs/<slug>/spec.md` 记录目标、只读接口/代码摸底与访谈拍板决策。
2. **交互式车机 HTML Mockup**：复用 `docs/specs/_kit/`（与 `Theme.kt` / `DisplayScale.kt` / `LocalStore.kt` 同步的零依赖车机原型底座，浏览器直接打开即可测试海豹 08 `1280×600`、分屏、5 档显示大小、浅/深色 450ms 过渡与 `≥72dp` 触控热区标尺），迭代确认手感后再写 Compose。可直接打开 `docs/specs/_kit/demo.html` 体验底座效果。
3. **分块实现与分支熔断**：独立分支 `feat/<slug>` 按垂直切片（纯逻辑单测 → Compose + Paparazzi 对照 Mockup → 集成/门禁）逐步交付；若走偏，先保全 `spec.md`、`mockup.html` 与 Learnings，经用户确认后再清理实验实现并重开。

## 签名密钥（重要）

`signing/release.jks` 和 `signing/signing.properties` 是正式包的签名，已加入 `.gitignore`。**请自行备份**：之后升级安装必须用同一个密钥，丢了就只能卸载重装（本地播放队列和设置会丢，账号数据在服务端不受影响）。

## 发布

一个仓库两个产物，各有版本号、更新日志和标签，谁有更新发谁：

| | 正式版 | 适配检测 |
| --- | --- | --- |
| 目录 | `app/` | `probe/` |
| 标签 | `v<版本>` | `probe-v<版本>` |
| 更新日志 | `CHANGELOG.md` | `probe/CHANGELOG.md` |
| 工作流 | `release.yml` | `probe-release.yml` |
| GitHub | 最新版 | 预发布，不会成为最新版，不影响正式版「检查更新」 |
| Gitee | `xyzcar` | `xyzcar-probe` |

```bash
./scripts/release.sh                 # 只看状态：谁有更新、谁还没升版本号
./scripts/release.sh --push          # 检查通过后，给有更新的产物打标签并推送
./scripts/release.sh probe --push    # 只发其中一个
```

只有会进安装包的改动才算更新，测试和文档不算。要先合并到 `main` 才能发。CI 每次运行都会在摘要里列出同样的状态。

### 发版前检查清单

发版前可直接运行一键门禁脚本 `./scripts/release-check.sh v<版本号>` 或 `probe-v<版本号>`（推送这两种标签时 `.githooks/pre-push` 也会自动执行）：

1. **版本与日志**：`versionName` 与标签一致、`versionCode` 严格递增、`CHANGELOG.md` 已归档对应 `## v<版本号>` 中文段落（无残留 `Unreleased`）。
2. **文档同步**：确认 `README.md`、`docs/PRD.md`、`docs/development.md`、`docs/cloud-test.md`、`docs/screenshots/index.html`、`task.md` 已与当前功能同步。
3. **自动体检与测试**：`./scripts/check-code.sh`（隐私/密钥/本机路径、YAML/JSON、截图对账、圆角裁剪、日志脱敏、术语一致）、全量纯单测（`-PpureUnitTests`）、Android Lint（`NewApi = error`）、`compileReleaseKotlin` 及本地 `verifyPaparazziDebug`。
4. **日常提交与 CI**：`.githooks/pre-commit` 在每次提交前自动拦截敏感文件/隐私泄漏、`task.md` 篡改旧记录与基础卫生问题；推送 `main` 或发起 PR 时 `.github/workflows/ci.yml` 自动跑全量单测、Lint 与 Release 编译。

### 正式版发布流程

推送 `v<versionName>` 标签触发 `.github/workflows/release.yml`：

1. 校验标签与 `app/build.gradle.kts` 的 versionName 一致 → 单元测试 → 签名构建 → 核对证书指纹
2. 创建 GitHub Release，上传 `xyzcar-<版本>.apk` 和 `.sha256`；更新说明优先提取 `CHANGELOG.md` 对应版本的中文段落，未命中时回退上个 tag 以来的 `feat` / `fix` / `perf` 提交标题
3. 同步到 [Gitee](https://gitee.com/xiayuryan/xyzcar)：仓库只保留一个 README 提交（不含源码），创建同名发行版并上传同样两个文件

App 的「检查更新」先读 Gitee 最新发行版，失败再读 GitHub；下载同样 Gitee 优先，SHA-256 不一致就换源。Gitee 的下载页会单独限流（HTTP 429），所以下载顺序是 Gitee 下载页 → Gitee 附件接口 → GitHub；遇到 429 时最多等 20 秒再试一次 Gitee。走了哪条线路记在诊断报告的 `[update] ready route=`。

补发某个已有 tag 到 Gitee：Actions → release → Run workflow，填 tag。

仓库 Secrets：`SIGNING_KEYSTORE_BASE64`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD`、`GITEE_TOKEN`（Gitee 私人令牌，`projects` 权限）。

## 适配检测工具（`:probe`）

独立的小应用「XYZCar 适配检测」，在车上检查语音、方向盘、分屏和播放条能不能用。不登录，只在检查和下载更新时联网，结果拍照带走。规格见 `docs/specs/car-probe/spec.md`。

```bash
./gradlew :probe:assembleRelease                        # 正式包，上限 300 KB
./gradlew :probe:assembleRelease -Pidentity=cosmos      # 换包名测试用的版本，可选 netease、cosmos、lunacar、luna
./gradlew :probe:testDebugUnitTest -PpureUnitTests      # 单元测试
./gradlew :probe:recordPaparazziDebug                   # 界面截图，存 probe/src/test/snapshots/（不进仓库）
./scripts/probe-decode.sh 照片1.jpg [照片2.jpg]         # 从结果照片还原完整报告（macOS），分页的一起传
```

打开时自动检查更新：先读 Gitee 的 `xyzcar-probe` 仓库，连不上再从 GitHub 发行版里挑 `probe-v*`；`.sha256` 一致才提示安装。

「换包名测试」用的四个版本和主工具同一份代码、同一个签名，随同一个标签发布，文件名是 `xyzcar-probe-<代号>-<版本>.apk`。正式版不使用这些包名。

「播放条组件」是独立模块 `mapbar/`，包名 `app.podcast.cosmos`，打包时自动放进主工具的 `assets/mapbar.apk`，不单独发布。声音由主工具放，组件只登记播放信息并把操作转回来，两边约定在 `MapBarProtocol.kt`，只认同一签名。改了组件要同时加 `versionCode` 和 `MapBarProtocol.VERSION`。真机检查用 `probe/src/androidTest` 的 `MapBarTest`：先装同签名的组件，再跑测试；云端用 `gcloud firebase test android run --type instrumentation --additional-apks <组件>`。

测过的结果存在本机（`Saved.kt`）。改了某一项的测法、旧结果不能再用时，给 `HandsOn` 里那一项的 `rev` 加一；改了自动检查就给 `CHECK_REV` 加一，不要让用户从头测。二维码里前面带 `~` 的是以前测的。

报告里的过程记录（`v1.play`、`bar`、`wheel` 等）写成 `事件@秒`，用 `|` 分隔。`searchMusic[...]` 里是节目名被放进了哪一栏：`=` 完整，`~` 只有一部分，`?` 是别的文字：

| 事件 | 意思 |
| --- | --- |
| `voice:` / `broadcast:` / `intent:` | 语音助手发来的指令，`(named)` 表示带了节目名 |
| `ask:` | 语音助手只是来询问状态 |
| `media:` / `key:` / `ui:` | 播放控制 / 媒体按键 / 直接发给界面的按键 |
| `focus:` | 音频焦点；`loss` 表示别的应用开始播放，`short`、`duck` 多半是语音助手或导航在说话 |
| `src:` / `title:` / `mc:` | 媒体中心认为谁在放 / 是不是本工具的标题 / 播放状态 |

`v1.*.saw` 是用户看到的结果：`ok` 照做了，`other` 别的应用播放了，`refused` 说做不到，`silent` 没有动静。重测时前缀是 `v2.`。`s1.*`、`s2.*` 是点播的几种说法，`*.got` 是收到的指令，点播时是小迪发来的文字，`dm` 是当时选的默认音乐，`comp.*` 是播放条组件（`m0`–`m3` 是四种配合方式下车机认的来源：都开着、组件再放静音、只开组件、只开组件再放静音），`rival.*` 是对比的其他应用，`*.card` 是媒体中心画出的卡片上是谁（`self` 本工具、`other` 别的应用、`blank` 空白），`id` 是当前用的包名，`upd` 是每条更新线路的结果。

## 提交规范

见 `.claude/rules/git-commit.md`。clone 后执行一次 `git config core.hooksPath .githooks`。

## 排查闪退

覆盖安装后打开「我的 → 车机信息」（页脚），看「异常退出」，再保存报告或扫码下载。不要卸载重装，旧的崩溃记录会丢。

报告从上到下：

| 段落 | 内容 |
| --- | --- |
| `device` | 系统、屏幕、内存、分屏支持 |
| `exits` | 系统记录的最近 16 次退出，竖线后是退出前的状态：版本、运行分钟数、前后台（`fg` / `bg`）、播放状态、内存、页面 |
| `crashes` | 最近 3 次崩溃堆栈，每层原因都保留 |
| `log` | 操作时间线：`start` 启动、`exit` 上次怎么退出的、`state` 页面 / 前后台 / 播放变化、`mem` 播放中每 5 分钟的内存、`error` 被兜底的后台错误 |

常见 `exits`：

| 记录 | 含义 | 先看 |
| --- | --- | --- |
| `low_memory`，或 `signaled status=9` | 被系统回收 | `mem` 是否一路上涨，`free` 是否很低 |
| `anr` | 界面卡死 | `anr main thread` |
| `crash` | 代码出错 | `crashes` |
| `crash_native` | 底层崩溃 | `native crash` 的线程和库 |
| `user_requested` | 被强行停止，可能是车机清理后台；`quickboot` 是熄火，`REMOVE TASK` 是用户划掉，都正常 | 当时是否在后台播放 |

有启动记录、前面却没有 `exit`，多半是整车断电。
