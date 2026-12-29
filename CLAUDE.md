# xyzcar

小宇宙 FM 非官方车机客户端。Kotlin + Jetpack Compose + Media3，个人非商用（PolyForm NC 1.0.0）。

- 需求：`docs/PRD.md`；进度：`task.md`；开发 / 发布：`docs/development.md`；复杂特性工作流：`.claude/rules/feature-workflow.md`（规格与原型：`docs/specs/`）
- 适配检测工具：`probe/`，独立安装、独立版本；只有 `Update.kt` 可以联网，说明见 `probe/README.md`
- 接口：`app/src/main/java/com/ryan/xyzcar/data/api/XyzApi.kt`（参考 ultrazg/xyz，只参考路径和参数）
- 回复用中文

## 目标设备

- 海豹 08 EV，DiLink 150，OTA V1.3.0，优先适配
- 车机优先：大触控区、横屏侧边导航，窄屏（分屏、竖屏）切底部导航
- 视觉参考官方 iOS 日间风格，提炼而非照搬

## MUST

1. 所有切换（页面、Tab、筛选、面板、主题）带顺滑动画。
2. 能自己验证的先自己验证（只读接口探测、开源项目、网上检索），再找用户讨论。
3. `task.md` 只追加新记录，不改已有记录。
4. versionName 与 versionCode 同步递增，发布只靠推标签：正式版 `v<versionName>`，适配检测 `probe-v<versionName>`。两者各自发版，没有更新的不发；用 `./scripts/release.sh` 查看，用户要求发版后才加 `--push`。
5. 提交遵守 `.claude/rules/git-commit.md`。
6. 推送 GitHub 前检查私人信息。
7. 每次发版前必须检查并同步各类文档（`CHANGELOG.md`、`README.md`、`docs/PRD.md`、`docs/development.md`、`docs/cloud-test.md`、`docs/screenshots/index.html`、`task.md`）。只发适配检测时，同步 `probe/CHANGELOG.md`、`probe/README.md`、`docs/development.md`、`task.md`。
8. 复杂新特性与大型改版遵循 `.claude/rules/feature-workflow.md`（Spec 访谈 → 交互式 HTML Mockup → 分块实现 → 走偏即熔断重来），禁止 one-shot 梭哈。

## NEVER

1. 未经确认执行账号写操作：订阅 / 取消、星标、评论、改资料、删历史、退出登录、发消息。读与播放控制已授权。
2. 主动或定时刷新 token；只在 401 时刷新，间隔 ≥ 60 秒，不重放旧 refresh token。
3. 打印或保存 token、手机号、验证码；绕过人机验证。
4. 提交 `signing/`、`.logincheck/`、`local.properties`、`dist/`、`app/src/debug/assets/demo_snapshot.json`。
5. 本地跑模拟器；云端验证用 `scripts/testlab.sh`（免费额度每天 10 次，一次占 2 次）。
6. 复制参考项目代码（BYDMate 等），只借鉴思路。
7. 未经要求 commit / push / 打 tag；替用户设置仓库 Secrets。

## 常用命令

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew recordPaparazziDebug       # 截图 → docs/screenshots/
./scripts/release.sh                 # 看哪个产物有更新、能不能发版
./scripts/login-check.sh check       # 会刷新一次 token，勿频繁跑
./scripts/testlab.sh                 # Test Lab Robo，横竖各一台，结果在 .testlab/
```
