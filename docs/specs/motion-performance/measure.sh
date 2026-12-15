#!/usr/bin/env bash
# 只在临时项目内插桩，使用合成数据和本机已有的 Gradle 缓存。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
src=$PWD
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
unset XYZ_STEP
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
git archive f7a8a3d app gradlew gradle gradle.properties build.gradle.kts settings.gradle.kts | tar -x -C "$work"
cd "$work"
for version in baseline current; do
    if [[ $version == current ]]; then
        cp -R "$src/app/src/main/java/." app/src/main/java/
    fi
    python3 - <<'PY'
from pathlib import Path

def count_compositions(source, name):
    index = source.index(') {', source.index('fun ' + name + '(')) + 3
    effect = '\n    androidx.compose.runtime.SideEffect { println("probe:' + name + '") }'
    return source[:index] + effect + source[index:]

root = Path('app/src/main/java/com/ryan/xyzcar/ui')
panel = root / 'components/PlayerPanel.kt'
source = count_compositions(panel.read_text(), 'PlayFab')
source = count_compositions(source, 'AmbientBackdrop')
index = source.index('val w = size.width', source.index('fun AmbientBackdrop('))
source = source[:index] + 'println("probe:brushes")\n        ' + source[index:]
# 原版每次画背景必建笔刷。新版在绘制阶段读取 drift。
marker = 'val t = drift?.value ?: 0.5f' if 'val t = drift?.value' in source else 'println("probe:brushes")'
panel.write_text(source.replace(marker, 'println("probe:draw")\n            ' + marker, 1))

notes = root / 'screens/ShownotesView.kt'
source = count_compositions(notes.read_text(), 'ChapterList')
source = count_compositions(source, 'MiniWaveBars')
needle = 'val animProg by animateFloatAsState('
index = source.index(needle, source.index('fun SpotifyChapterRow('))
active = 'if (isActive) ' if 'animateFloatAsState(chapterProgress,' in source else ''
effect = 'androidx.compose.runtime.SideEffect { println("probe:activeRow") }\n            '
notes.write_text(source[:index] + active + effect + source[index:])

test = Path('app/src/test/java/com/ryan/xyzcar/UiSnapshots.kt')
source = test.read_text()
if 'fun frameProbe()' not in source:
    i = source.index('    @Test fun playerNotes()')
    source = source[:i]+'''    @Test fun frameProbe() = measurePlayer(false)
    @Test fun tickProbe() = measurePlayer(true)

    private fun measurePlayer(ticks: Boolean) {
        paparazzi.unsafeUpdateConfig(config(night = false).copy(screenWidth=960,screenHeight=450,density=ResDensity.LOW))
        val view = androidx.compose.ui.platform.ComposeView(paparazzi.context)
        val initial = playing
        val queue = eps.take(4)
        val position = androidx.compose.runtime.mutableLongStateOf(initial.positionMs)
        view.setContent {
            if (ticks) androidx.compose.runtime.LaunchedEffect(Unit) {
                repeat(4) {
                    repeat(5) { androidx.compose.runtime.withFrameNanos { } }
                    position.longValue += 500L
                    println("probe:tick")
                }
            }
            XyzCarTheme(ThemeMode.Light) {
                FullPlayer(initial.copy(positionMs = position.longValue), noop, queue = queue, pane = PlayerPane.Notes)
            }
        }
        if (ticks) paparazzi.gif(view, "ticks", 0, 2200, 10)
        else paparazzi.gif(view, "frames", 0, 1000, 30)
    }

''' + source[i:]
    test.write_text(source)
PY
    for probe in frameProbe tickProbe; do
        ./gradlew -q --offline --max-workers=2 testDebugUnitTest --tests "*.UiSnapshots.$probe"
        echo "$version $probe"
        grep -o 'probe:[a-zA-Z]*' app/build/test-results/testDebugUnitTest/TEST-*.xml | sort | uniq -c
    done
done
cp "$src/docs/specs/motion-performance/HotPathTiming.kt" app/src/test/java/com/ryan/xyzcar/
./gradlew -q --offline --max-workers=2 testDebugUnitTest --tests '*.HotPathTiming'
grep 'timing ' app/build/test-results/testDebugUnitTest/TEST-*.xml
