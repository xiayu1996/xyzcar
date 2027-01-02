#!/usr/bin/env bash
# 仓库静态规则与卫生体检（本地、git hook、GitHub CI 共用）
# 用法：./scripts/check-code.sh
set -euo pipefail
cd "$(dirname "$0")/.."

errors=0
warnings=0
err()  { echo "ERROR: $*" >&2; errors=$((errors + 1)); }
warn() { echo "WARN:  $*" >&2; warnings=$((warnings + 1)); }

# 1. 禁止跟踪的敏感/产物文件
forbidden=$(git ls-files \
  'signing/*' '.logincheck/*' 'local.properties' 'dist/*' \
  'app/src/debug/assets/demo_snapshot.json' '*.jks' '*.keystore' 2>/dev/null || true)
if [ -n "$forbidden" ]; then
  err "发现禁止提交的文件：$forbidden"
fi

# 2. YAML / JSON 语法校验
for f in .github/workflows/*.yml .github/ISSUE_TEMPLATE/*.yml; do
  [ -f "$f" ] || continue
  if command -v ruby >/dev/null 2>&1; then
    ruby -ryaml -e 'YAML.load_file(ARGV[0])' "$f" >/dev/null || err "YAML 语法错误：$f"
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c 'import sys, yaml; yaml.safe_load(open(sys.argv[1]))' "$f" >/dev/null 2>&1 || true
  fi
done
for f in docs/testlab/*.json .claude/settings.json; do
  [ -f "$f" ] || continue
  python3 -m json.tool "$f" >/dev/null || err "JSON 语法错误：$f"
done

# 2b. 回归 44b277c，旧车机需要 API 24 和兼容签名，最终签名仍以打包结果为准
for setting in 'minSdk = 24' 'isCoreLibraryDesugaringEnabled = true' 'enableV1Signing = true' 'enableV2Signing = true'; do
  grep -Eq "^[[:space:]]*${setting// /[[:space:]]*}[[:space:]]*(//.*)?$" app/build.gradle.kts \
    || err "车机兼容配置缺失：$setting"
done

for setting in 'minSdk = 24' 'enableV1Signing = true' 'enableV2Signing = true'; do
  grep -Eq "^[[:space:]]*${setting// /[[:space:]]*}[[:space:]]*(//.*)?$" probe/build.gradle.kts \
    || err "适配检测兼容配置缺失：$setting"
  grep -Eq "^[[:space:]]*${setting// /[[:space:]]*}[[:space:]]*(//.*)?$" mapbar/build.gradle.kts \
    || err "播放条组件兼容配置缺失：$setting"
done
# 适配检测对用户承诺只在检查和下载更新时联网，网络代码只能放在 Update.kt
leaks=$(grep -rlE 'java\.net\.|javax\.net\.|okhttp|android\.webkit|DownloadManager' probe/src/main mapbar/src --include='*.kt' | grep -v '/Update\.kt$' || true)
[ -z "$leaks" ] || err "适配检测的网络代码只能放在 Update.kt：$leaks"

# 3. 截图目录与 docs/screenshots/index.html 双向对账
python3 - <<'PY' || errors=$((errors + 1))
import os, re, sys

base = "docs/screenshots"
index = os.path.join(base, "index.html")
if not os.path.isfile(index):
    sys.exit(0)

html = open(index, encoding="utf-8").read()
refs = set(re.findall(r'<img\s+[^>]*src="([^"]+\.png)"', html))
actual = set()
for root, _, files in os.walk(base):
    for fn in files:
        if fn.endswith(".png"):
            rel = os.path.relpath(os.path.join(root, fn), base).replace(os.sep, "/")
            actual.add(rel)

missing = sorted(refs - actual)
orphans = sorted(actual - refs)
bad = False
if missing:
    print(f"ERROR: docs/screenshots/index.html 引用了不存在的截图: {missing}", file=sys.stderr)
    bad = True
if orphans:
    print(f"ERROR: docs/screenshots/ 存在未登记到 index.html 的截图: {orphans}", file=sys.stderr)
    bad = True
sys.exit(1 if bad else 0)
PY

# 4. Compose 圆形/圆角按钮波纹裁剪、日志脱敏、术语与本机路径检查
python3 - <<'PY' || errors=$((errors + 1))
import os, re, sys

bad = False

# 4a. 扫描 Modifier 链：若 .pressable/.clickable 前后出现 CircleShape/RoundedCornerShape 却未在点击前 .clip(，提醒漏裁剪
shape_re = re.compile(r'\b(?:CircleShape|RoundedCornerShape)\b')
clip_re = re.compile(r'\.clip\s*\(')

# 4b. 禁止日志打印敏感字段
log_call_re = re.compile(r'\b(?:DebugLog\.\w+|Log\.[vdiew])\s*\(([^\n]+)\)')
secret_var_re = re.compile(r'\b(?:accessToken|refreshToken|mobilePhoneNumber|smsCode|verifyCode)\b')

# 4c. 已弃用 UI 术语（排除注释）
deprecated_terms = ["待播队列", "待播列表", "自动续播", "也播订阅"]

for root, _, files in os.walk("app/src/main/java"):
    for fn in sorted(files):
        if not fn.endswith(".kt"):
            continue
        path = os.path.join(root, fn)
        src = open(path, encoding="utf-8").read()
        lines = src.splitlines()

        # 检查每个含 .pressable( 或 .clickable( 的语句块是否带形状却漏 .clip(
        for i, line in enumerate(lines):
            if "clip-ok" in line:
                continue
            if re.search(r'\.(?:pressable|clickable)\s*(?:\(|\{)', line):
                # 向上回溯当前 Modifier 表达式（最多 8 行，遇空行或声明边界停止）
                start = max(0, i - 8)
                block = "\n".join(lines[start:i + 1])
                # 只取最后一个 Modifier. 开头到当前行
                m_idx = block.rfind("Modifier")
                chain = block[m_idx:] if m_idx != -1 else line
                click_pos = max(chain.rfind(".pressable"), chain.rfind(".clickable"))
                before_click = chain[:click_pos]
                # 如果当前行或前文画了圆角/圆形底色或边框，但点击之前没有 .clip(，即可能产生方形波纹
                if shape_re.search(before_click) and not clip_re.search(before_click):
                    # 若整条链里带 background/border(..., CircleShape/RoundedCornerShape) 则需要前置 .clip
                    if re.search(r'\.(?:background|border)\s*\([^)]*(?:CircleShape|RoundedCornerShape)', before_click):
                        print(f"ERROR: {path}:{i+1} 在带圆角/圆形样式的点击区域前缺少 .clip(...)（如确有需要可加 // clip-ok）", file=sys.stderr)
                        bad = True

            # 日志敏感字段检查
            m = log_call_re.search(line)
            if m and secret_var_re.search(m.group(1)):
                print(f"ERROR: {path}:{i+1} 疑似将敏感字段写入日志: {line.strip()}", file=sys.stderr)
                bad = True

            # 弃用术语检查（跳过纯注释行）
            stripped = line.strip()
            if not stripped.startswith("//") and not stripped.startswith("*"):
                code_only = re.sub(r'//.*$', '', line)
                for term in deprecated_terms:
                    if f'"{term}' in code_only or f'{term}"' in code_only or (f'{term}' in code_only and '"' in code_only):
                        print(f"ERROR: {path}:{i+1} 出现已弃用术语「{term}」: {stripped}", file=sys.stderr)
                        bad = True

# 4d. 检查 refresh-token 接口调用是否仅收敛在 XyzApi.kt
for root, _, files in os.walk("app/src/main/java"):
    for fn in sorted(files):
        if not fn.endswith(".kt") or fn == "XyzApi.kt":
            continue
        path = os.path.join(root, fn)
        src = open(path, encoding="utf-8").read()
        if "app_auth_tokens.refresh" in src:
            print(f"ERROR: {path} 违规直接引用 token 刷新接口，必须收敛在 XyzApi.kt", file=sys.stderr)
            bad = True

# 4e. 检查已跟踪源码与文档是否泄漏本机绝对路径或明显密钥
leaked_re = re.compile(r'(/Users/[A-Za-z0-9._-]+/|C:\\\\Users\\\\[A-Za-z0-9._-]+\\\\|ghp_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{30,}|eyJhbGciOi[A-Za-z0-9_-]{20,})')
import subprocess
tracked = subprocess.check_output(["git", "ls-files"], text=True).splitlines()
for p in tracked:
    if not os.path.isfile(p):
        continue
    if p.endswith((".png", ".jpg", ".jpeg", ".webp", ".jar", ".keystore", ".jks", ".apk")):
        continue
    if p == "scripts/check-code.sh":
        continue
    try:
        txt = open(p, encoding="utf-8").read()
    except UnicodeDecodeError:
        continue
    for idx, l in enumerate(txt.splitlines(), 1):
        if leaked_re.search(l):
            print(f"ERROR: {p}:{idx} 疑似包含本机路径或密钥泄漏", file=sys.stderr)
            bad = True

sys.exit(1 if bad else 0)
PY

if [ "$errors" -gt 0 ]; then
  echo "[check-code] 发现 $errors 项错误，$warnings 项警告" >&2
  exit 1
fi

# 5. 复杂特性规格与车机原型底座检查（JS 语法、缩放数组与 LocalStore.kt 对齐、HTML 资源引用、含未跟踪文件隐私扫描）
if [ -d "docs/specs" ]; then
  if [ -f "docs/specs/_kit/car-kit.js" ] && command -v node >/dev/null 2>&1; then
    node --check docs/specs/_kit/car-kit.js >/dev/null || err "docs/specs/_kit/car-kit.js 语法错误"
  fi
  python3 - <<'PY' || errors=$((errors + 1))
import os, re, sys
from html.parser import HTMLParser
from urllib.parse import urlsplit

bad = False

# 5a. 校验 car-kit.js 与 LocalStore.kt 的 CHROME_SCALES / SIZE_SCALES 同步
kt_path = "app/src/main/java/com/ryan/xyzcar/data/LocalStore.kt"
js_path = "docs/specs/_kit/car-kit.js"
if os.path.isfile(kt_path) and os.path.isfile(js_path):
    kt_src = open(kt_path, encoding="utf-8").read()
    js_src = open(js_path, encoding="utf-8").read()
    for name in ("CHROME_SCALES", "SIZE_SCALES"):
        m_kt = re.search(rf'val\s+{name}\s*=\s*listOf\(([^)]+)\)', kt_src)
        m_js = re.search(rf'var\s+{name}\s*=\s*\[([^\]]+)\]', js_src)
        if not m_kt or not m_js:
            print(f"ERROR: 无法提取 {name} 进行 Kotlin/JS 同步比对", file=sys.stderr)
            bad = True
            continue
        kt_vals = [float(x.strip().rstrip("fF")) for x in m_kt.group(1).split(",") if x.strip()]
        js_vals = [float(x.strip()) for x in m_js.group(1).split(",") if x.strip()]
        if kt_vals != js_vals:
            print(f"ERROR: {js_path} 的 {name}={js_vals} 与 {kt_path} 的 {kt_vals} 不一致", file=sys.stderr)
            bad = True

# 5b. 校验 docs/specs/ 下 HTML 引用的本地相对资源存在（HTMLParser + urlsplit 兼容单/双引号与 ?/#）
#     + 全量（含未跟踪文件）隐私/路径/手机号/鉴权头扫描（与 .githooks/pre-commit 同口径）
secret_re = re.compile(
    r'(/Users/[A-Za-z0-9._-]+/|C:\\{1,2}Users\\{1,2}[A-Za-z0-9._-]+\\{1,2}'
    r'|ghp_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{30,}|eyJhbGciOi[A-Za-z0-9_-]{20,}'
    r'|(?i:x-jike-(?:access|refresh)-token)["\']?\s*[:=]\s*["\']?[A-Za-z0-9._-]{20,})'
)
phone_re = re.compile(r'(?<!\d)(1[3-9]\d{9})(?!\d)')
safe_phones = {"13800138000", "13900000000", "13000000000", "18800000000"}
non_phone_ctx_re = re.compile(r'(?:time|ts|ms|epoch|id|stamp)', re.I)

class RefCollector(HTMLParser):
    def __init__(self):
        super().__init__()
        self.refs = []
    def handle_starttag(self, tag, attrs):
        for k, v in attrs:
            if k in ("src", "href") and v:
                self.refs.append(v.strip())

for root, _, files in os.walk("docs/specs"):
    for fn in sorted(files):
        p = os.path.join(root, fn)
        if fn.endswith((".png", ".jpg", ".jpeg", ".webp")):
            continue
        try:
            txt = open(p, encoding="utf-8").read()
        except UnicodeDecodeError:
            continue
        for idx, line in enumerate(txt.splitlines(), 1):
            if secret_re.search(line):
                print(f"ERROR: {p}:{idx} 疑似包含本机路径或密钥泄漏", file=sys.stderr)
                bad = True
            for m in phone_re.finditer(line):
                num = m.group(1)
                if num not in safe_phones and not re.fullmatch(r'1\d0{9}', num):
                    # 仅检查号码两侧上下文（不含号码自身），避免 166/177 手机号被误当时间戳放行
                    around = line[max(0, m.start() - 16):m.start()] + " " + line[m.end():m.end() + 16]
                    if not non_phone_ctx_re.search(around):
                        print(f"ERROR: {p}:{idx} 疑似包含真实手机号（请脱敏）", file=sys.stderr)
                        bad = True
        if fn.endswith(".html"):
            parser = RefCollector()
            parser.feed(txt)
            for ref in parser.refs:
                if ref.startswith(("#", "//", "javascript:", "mailto:", "data:")):
                    continue
                parsed = urlsplit(ref)
                if parsed.scheme in ("http", "https"):
                    continue
                rel_path = parsed.path
                if not rel_path:
                    continue
                target = os.path.normpath(os.path.join(root, rel_path))
                if not os.path.exists(target):
                    print(f"ERROR: {p} 引用了不存在的本地资源: {ref}", file=sys.stderr)
                    bad = True

sys.exit(1 if bad else 0)
PY
fi

if [ "$errors" -gt 0 ]; then
  echo "[check-code] 发现 $errors 项错误，$warnings 项警告" >&2
  exit 1
fi
echo "[check-code] 全部通过（$warnings 项警告）"
