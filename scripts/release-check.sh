#!/usr/bin/env bash
# 发版前一站式检查脚本（也可由 .githooks/pre-push 在推 v* 标签时自动调用）
# 用法：./scripts/release-check.sh [v0.1.4]
# 环境变量：
#   RELEASE_SKIP_GRADLE=1   仅跑轻量静态校验（不跑 Gradle 构建/单测）
#   RELEASE_SKIP_PAPARAZZI=1 跳过本地截图比对
set -euo pipefail
cd "$(dirname "$0")/.."

ver=$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' app/build.gradle.kts)
code=$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+).*/\1/p' app/build.gradle.kts)
target="${1:-v$ver}"
target_ver="${target#v}"

fail() { echo "[release-check] FAILED: $*" >&2; exit 1; }
info() { echo "[release-check] $*"; }

info "目标版本 v${target_ver}（gradle: versionName=${ver}, versionCode=${code}）"

# 1. versionName 一致性 + versionCode 严格递增
[ "$ver" = "$target_ver" ] || fail "app/build.gradle.kts 的 versionName(${ver}) 与目标版本(${target_ver})不一致"

prev_tag=$(git tag --list 'v*' --sort=-v:refname | grep -Fxv "v${target_ver}" | head -1 || true)
if [ -n "$prev_tag" ]; then
  prev_code=$(git show "${prev_tag}:app/build.gradle.kts" 2>/dev/null | sed -nE 's/^[[:space:]]*versionCode = ([0-9]+).*/\1/p' || true)
  if [ -n "$prev_code" ] && [ "$code" -le "$prev_code" ]; then
    fail "versionCode(${code}) 未大于上个版本 ${prev_tag} 的 versionCode(${prev_code})"
  fi
  info "版本递增校验通过：${prev_tag}(code=${prev_code:-?}) → v${target_ver}(code=${code})"
fi

# 2. CHANGELOG.md 对应版本中文段落存在且非空
notes=$(awk -v tag="v${target_ver}" '
  $0 ~ "^## " tag "([[:space:]]|$)" { found=1; next }
  /^## / && found { exit }
  found { print }
' CHANGELOG.md | sed '/^[[:space:]]*$/d' || true)
[ -n "$notes" ] || fail "CHANGELOG.md 缺少非空的「## v${target_ver}」中文更新段落"

unreleased=$(awk '
  /^## Unreleased([[:space:]]|$)/ { found=1; next }
  /^## / && found { exit }
  found { print }
' CHANGELOG.md | sed '/^[[:space:]]*$/d' || true)
if [ -n "$unreleased" ]; then
  fail "CHANGELOG.md 仍存在未归档的「## Unreleased」内容，发版前请先合并进「## v${target_ver}」"
fi
info "CHANGELOG.md 中文更新说明校验通过"

# 3. 文档同步核查（对比上个 tag）
if [ -n "$prev_tag" ]; then
  app_changed=$(git diff --name-only "${prev_tag}"..HEAD -- app/src/main/ 2>/dev/null || true)
  if [ -n "$app_changed" ]; then
    task_changed=$(git diff --name-only "${prev_tag}"..HEAD -- task.md 2>/dev/null || true)
    [ -n "$task_changed" ] || fail "自 ${prev_tag} 起改动了 app/src/main/，但 task.md 尚未追加记录"
    echo "[release-check] 自 ${prev_tag} 起的文档同步状态："
    for doc in README.md docs/PRD.md docs/development.md docs/cloud-test.md docs/screenshots/index.html; do
      if [ -n "$(git diff --name-only "${prev_tag}"..HEAD -- "$doc" 2>/dev/null || true)" ]; then
        echo "  [已更新] $doc"
      else
        echo "  [未改动] ${doc}（请确认是否无需同步）"
      fi
    done
  fi
fi

# 4. 静态代码与卫生检查
./scripts/check-code.sh

if [ "${RELEASE_SKIP_GRADLE:-0}" = "1" ]; then
  info "已跳过 Gradle 校验（RELEASE_SKIP_GRADLE=1）"
  exit 0
fi

# 5. 全量纯单测 + Android Lint（NewApi=error）+ Release Kotlin 编译
info "运行全量纯单元测试 + Android Lint + Release 编译..."
./gradlew --no-daemon :app:testDebugUnitTest -PpureUnitTests :app:lintDebug :app:compileReleaseKotlin

# 6. 本地具备快照数据时，校验截图未过期（含最新版本号）
if [ "${RELEASE_SKIP_PAPARAZZI:-0}" != "1" ] && [ -f app/src/debug/assets/demo_snapshot.json ]; then
  info "校验本地 Paparazzi 截图与当前 UI / 版本号一致..."
  ./gradlew --no-daemon :app:verifyPaparazziDebug --tests "com.ryan.xyzcar.UiSnapshots"
fi

info "全部发版前检查通过！"
