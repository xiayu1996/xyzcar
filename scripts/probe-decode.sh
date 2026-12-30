#!/usr/bin/env bash
# 从「XYZCar 适配检测」的结果照片还原完整报告（macOS，自带的图像识别，不联网）
# 用法：./scripts/probe-decode.sh 照片.jpg [更多照片...]
#       ./scripts/probe-decode.sh --text 'XP1:...'   # 手机扫码得到的文字
set -euo pipefail
[ $# -gt 0 ] || { sed -n '2,4p' "$0"; exit 2; }

unpack() {
  python3 -I -c '
import sys, zlib
A = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
s = sys.stdin.read().strip("\r\n")
if not s.startswith("XP1:"): sys.exit("不是适配检测的二维码")
s = s[4:]; out = bytearray()
try:
    for i in range(0, len(s), 3):
        c = s[i:i+3]; v = sum(A.index(ch) * 45**k for k, ch in enumerate(c))
        out += v.to_bytes(len(c) - 1, "big")
    d = zlib.decompressobj(-15); t = d.decompress(bytes(out), 65536)
except (ValueError, OverflowError, zlib.error) as e: sys.exit(f"二维码内容不完整：{e}")
sys.stdout.write("".join(ch for ch in t.decode("utf-8", "replace") if ch == "\n" or ch.isprintable()))
'
}

if [ "$1" = "--text" ]; then printf '%s' "${2:?缺少文字}" | unpack; exit; fi

bin="${TMPDIR:-/tmp}/xyzcar-probe-decode-$(id -u)-$(shasum "$0" | cut -c1-12)"
if [ ! -x "$bin" ]; then
  src=$(mktemp -d)
  trap 'rm -rf "$src"' EXIT
  cat > "$src/main.swift" <<'S'
import Foundation
import Vision
let r = VNDetectBarcodesRequest()
r.symbologies = [.qr]
do { try VNImageRequestHandler(url: URL(fileURLWithPath: CommandLine.arguments[1])).perform([r]) } catch { exit(3) }
guard let s = (r.results ?? []).compactMap({ $0.payloadStringValue }).first(where: { $0.hasPrefix("XP1:") }) else { exit(4) }
print(s)
S
  swiftc -O "$src/main.swift" -o "$src/out" && mv "$src/out" "$bin"
fi
rc=0
for f in "$@"; do
  [ $# -eq 1 ] || echo "== $f"
  if s=$("$bin" "$f"); then printf '%s\n' "$s" | unpack || rc=1; else echo "没有认出二维码：${f}（靠近一点、避开反光再拍）" >&2; rc=1; fi
done
exit $rc
