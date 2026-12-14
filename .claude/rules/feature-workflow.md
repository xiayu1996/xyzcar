# 复杂特性开发工作流（Spec → Mockup → Slice）

用于防止从一句话或粗略需求直接 one-shot 梭哈整块复杂功能，导致方向偏差、UI 反复返工或车机多形态适配失控。

---

## 0. 分级触发

并非所有任务都需要走完本流程，先判断复杂度：

| 级别 | 典型场景 | 做法 |
| --- | --- | --- |
| **轻量直通** | 明确的小 bugfix、API 字段补全、文案/间距微调、单点门禁或单测补充 | 直接调研 → 修改 → 验证，跳过本流程 |
| **完整 5 步** | 新独立模块、跨多页核心流程、大型 UI / 信息架构改版、交互手感或车机约束不明确的需求 | 严格按下方 5 步推进，禁止 one-shot 全量实现 |

---

## 1. Spec + 反向访谈（`docs/specs/<slug>/spec.md`）

1. **只读前置摸底**：先检查现有代码、接口能力（必要时用只读 `./scripts/login-check.sh probe`）与目标车机（海豹 08 EV / DiLink 150）限制，确保方案建立在已验证事实上。
2. **起草 Spec**：基于 [docs/specs/_template.md](../../docs/specs/_template.md) 创建 `docs/specs/<slug>/spec.md`，写清目标、非目标、核心状态机、接口契约、多形态约束与异常态。
3. **反向访谈（Interview）**：主动向用户追问未拍板的关键分歧（交互路径、信息取舍、降级策略、与存量功能的兼容），把每次确认的结论写入 `spec.md` 的「访谈已确认决策」区，直至没有模糊假设。

---

## 2. 交互式车机 HTML Mockup（`docs/specs/<slug>/mockup.html`）

因项目禁用本地模拟器、Paparazzi 为静态截图、Test Lab 与实车验证周期较长，凡涉及界面或交互流程的特性，在写 Kotlin / Compose 代码前先做交互式 HTML 原型（**纯逻辑/底层同步/构建类无 UI 改动特性可跳过本步，在 `spec.md` 中注明原因即可**）：

1. **复用车机底座**：引用 `docs/specs/_kit/car-kit.css` 与 `docs/specs/_kit/car-kit.js`（与 `Theme.kt` / `DisplayScale.kt` / `LocalStore.kt` / `MainLayout.kt` 保持同源），无需构建工具，浏览器直接打开即可交互。
2. **必检维度**：在调试条里逐项验过：
   - 视口：海豹 08 横屏 `1280×600`、1/2 分屏 `640×600`、1/3 窄分屏 `420×600`、3K 标准 `1280×640`（及按需检查超宽屏 `1440×640`）
   - 外观：浅色 / 深色切换（450ms 过渡）
   - 缩放：5 档显示大小（`较小 / 小 / 标准 / 大 / 特大`，300ms 过渡）
   - 热区：开启 `≥72dp` 触控热区标尺，确认主控与高频点击项不小于 72dp（标尺同时参考物理等效 dp 与设计 dp）
   - 边界态：空态、加载中、断网/报错、超长标题、列表滚动与可见滚动条
3. **迭代定稿**：围绕手感、视觉层次与动效节奏反复微调 HTML，直到用户明确确认“可以按这个做”再进入代码阶段。
4. **隐私底线**：Mockup 只使用脱敏合成样例数据，绝不引入 `.logincheck/`、`demo_snapshot.json` 或任何个人账号信息。

---

## 3. 分块实现（Piece-by-Piece）

以定稿的 `spec.md` + `mockup.html` 为固定上下文，按垂直切片（Slice）逐步交付，每完成一片汇报一次并验证：

1. **Slice 1 · 数据与纯逻辑**：Model、Parser、Sync 决策器、Api/Repository 改动 + 纯单元测试（`./gradlew testDebugUnitTest -PpureUnitTests`），先锁住行为正确性。
2. **Slice 2 · Compose UI 与动效**：严格对照 `mockup.html` 实现界面、动画、圆角 `.clip(...)` 裁剪与主题色/缩放，执行 `./gradlew recordPaparazziDebug` 将真实渲染截图与 Mockup 并排核对。
3. **Slice 3 · 集成与边界态**：接入 ViewModel / PlaybackService / 状态恢复与异常降级；运行 `./scripts/check-code.sh`、`./gradlew lintDebug`、`./gradlew compileReleaseKotlin`，涉及多页流转时补跑 `./scripts/testlab.sh`。

---

## 4. 迭代与文档同步（Iterate）

- 局部问题在对应 Slice 内增量修补；若涉及设计变更，先更新 `spec.md` 再改代码，避免文档与实现分叉。
- 完成后按 `CLAUDE.md` 规范将结果追加到 `task.md`（只追加，不改旧记录），发版前统一同步 `docs/PRD.md` 等文档。

---

## 5. 分支隔离与熔断重来（Throw out & Restart）

让“发现走偏时推倒重来”成为低成本常规选项，而非沉没成本陷阱：

- **独立分支**：复杂特性进入实现阶段前，经用户确认在独立分支 `feat/<slug>`（或 git worktree）上开发，保持 `main` 干净（仍遵守未经要求不 commit / push / 打 tag）。
- **熔断信号**（命中任一条即主动向用户提出熔断评估）：
  1. 为绕开架构/状态冲突已打了 ≥ 3 层临时补丁，代码开始难以推理；
  2. 实测发现服务端接口或车机系统限制推翻了 `spec.md` 的核心前提；
  3. 连续 2 轮 UI 调整引发其他断点/缩放档位连锁错位，与 `mockup.html` 严重偏离。
- **执行重置（严格按顺序，先保全设计成果再清理实现）**：
  1. **提交熔断评估**：向用户列出拟保留的设计资产（`spec.md`、`mockup.html`、新增 Learnings）与拟丢弃的实验实现文件/分支；
  2. **保全并核验设计成果**：先把本轮踩坑学到的新事实写入 `docs/specs/<slug>/spec.md` 的 `## Learnings / 决策变更`，确认 `spec.md`、`mockup.html` 及用户原有改动已在安全位置完整保留（避免因尚未 commit 而随实验分支或 worktree 一并丢失）；
  3. **获用户明确授权后清理实验实现**：仅在用户确认后才丢弃实验代码或删除实验分支/worktree；
  4. **干净重开**：基于保全并更新后的 Spec（及必要时更新的 Mockup）重新开分支按 Slice 实现，全程继续遵守未经要求不 commit / push / 打 tag。
