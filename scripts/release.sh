#!/usr/bin/env bash
# 看哪个产物有更新、需要发版；加 --push 才真正打标签发布，没有更新的不会动
# 用法：./scripts/release.sh                 只看状态
#       ./scripts/release.sh --push          给所有准备好的产物打标签并推送
#       ./scripts/release.sh probe --push    只发一个：app（正式版）或 probe（适配检测）
set -euo pipefail
cd "$(dirname "$0")/.."

push=0
products=()
for a in "$@"; do
  case "$a" in
    --push) push=1 ;;
    app|probe) products+=("$a") ;;
    *) sed -n '2,5p' "$0"; exit 2 ;;
  esac
done
[ "${#products[@]}" -gt 0 ] || products=(app probe)

version_of() { sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p'; }

ready=()
blocked=0
for p in "${products[@]}"; do
  if [ "$p" = app ]; then prefix=v; name="正式版"; extra=""; else prefix=probe-v; name="适配检测"; extra="mapbar/src mapbar/build.gradle.kts"; fi
  ver=$(git show "HEAD:$p/build.gradle.kts" | version_of)
  tag="$prefix$ver"
  prev=$(git tag --list "${prefix}[0-9]*" --sort=-v:refname | head -1)
  if [ -z "$prev" ]; then
    n=1
  else
    # 只看会进安装包的文件，测试和文档不算
    n=$(git diff --name-only "$prev" HEAD -- "$p/src/main" "$p/build.gradle.kts" "$p/proguard-rules.pro" $extra | wc -l | tr -d ' ')
  fi
  if [ "$n" -eq 0 ]; then
    echo "${name}：没有更新，最新是 $prev"
  elif git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
    echo "${name}：$prev 之后改了 $n 个文件，还没升版本号"
    blocked=1
  else
    echo "${name}：可以发布 ${tag}（上一版 ${prev:-无}，改了 $n 个文件）"
    ready+=("$tag")
  fi
done

if [ -n "$(git status --porcelain -- app/src/main app/build.gradle.kts probe/src/main probe/build.gradle.kts mapbar)" ]; then
  echo "注意：还有没提交的改动，上面没有算进去"
fi

[ "$push" = 1 ] || exit 0
[ "$blocked" = 0 ] || { echo "有产物改了但没升版本号。先升版本号，或只指定要发的那个" >&2; exit 1; }
[ "${#ready[@]}" -gt 0 ] || { echo "没有需要发布的"; exit 0; }
[ -z "$(git status --porcelain --untracked-files=no)" ] || { echo "还有没提交的改动" >&2; exit 1; }
git fetch -q origin main
git merge-base --is-ancestor HEAD origin/main || { echo "当前提交还没进 origin/main" >&2; exit 1; }

# 先把全部检查跑完再打标签；推送时 pre-push 只补跑快速检查
for t in "${ready[@]}"; do ./scripts/release-check.sh "$t"; done
for t in "${ready[@]}"; do
  git tag "$t"
  # 分开推：一次推超过三个标签时 GitHub 不触发工作流
  RELEASE_SKIP_GRADLE=1 git push origin "refs/tags/$t" || { git tag -d "$t" >/dev/null; exit 1; }
done
echo "已推送：${ready[*]}"
