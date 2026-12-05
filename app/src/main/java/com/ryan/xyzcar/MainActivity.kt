@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.ryan.xyzcar

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.MainLayout
import com.ryan.xyzcar.ui.screens.LoginScreen
import com.ryan.xyzcar.ui.theme.XyzCarTheme

/** 与 values/colors.xml + values-night/colors.xml 的 window_bg 对应；深色时自动取深色值 */
private fun barColor(ctx: android.content.Context): Int =
    androidx.core.content.ContextCompat.getColor(ctx, R.color.window_bg)

private fun isNight(ctx: android.content.Context): Boolean =
    (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onStart() {
        super.onStart()
        // 监听车机左侧/右侧卡片区状态（Settings.Global: key_screen_show），幂等
        vm.bindScreenMode(applicationContext)
        if (vm.loggedIn) vm.player.onForeground()
        // 车机进程常几天不退出，所以每次回前台都查（成功后 24 小时、失败后 1 小时内不重复）
        if (vm.loggedIn) vm.checkUpdate(silent = true)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
    }

    /**
     * 方向盘按键兜底。
     *
     * 车机方向盘/面板键没有稳定地走 MediaSession 的 MEDIA_BUTTON（播放键点了没反应就是证据），
     * 有一部分是以普通 KeyEvent 直接派给前台窗口的，这里接住：
     *   · 播放/暂停/接听键 → 切换播放（和 App 内播放键同一套逻辑）
     *   · 上/下一首键      → 回退 15s / 前进 30s（产品口径：方向盘不再换集）
     * 返回 true 表示已消费，音量键等其它键照常交给系统。
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val handled = when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
            android.view.KeyEvent.KEYCODE_MEDIA_STOP,
            android.view.KeyEvent.KEYCODE_HEADSETHOOK,
            -> {
                if (event.action == android.view.KeyEvent.ACTION_DOWN) vm.player.togglePlay()
                true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT,
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            -> {
                if (event.action == android.view.KeyEvent.ACTION_DOWN) vm.player.seekForward()
                true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
            -> {
                if (event.action == android.view.KeyEvent.ACTION_DOWN) vm.player.seekBack()
                true
            }
            else -> false
        }
        if (handled) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** ui44：焦点变化不再碰状态栏（原因见上面 applyBars 的注释块）。 */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
    }

    /**
     * ui44：**运行时不再对状态栏做任何声明**——这是最后一条，也是唯一稳定的一条。
     *
     * 证据链（全部实车）：
     * 1. splash 阶段（只有主题声明）图标是深色，正确；
     * 2. 进 onCreate 写入 statusBarColor / FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS 后看着也对；
     * 3. 但**切屏再回来就变白**，而且 ui43 把"焦点回调里重设"删掉后仍然白 →
     *    说明不是"我们重设"造成的，而是**只要窗口属性里的这些值与主题初始值不同**，
     *    车机在窗口 relayout（切屏回来必然发生）时按这份属性重算顶栏，就撤背景、给白图标。
     * 4. 探针 App 从头到尾没碰过状态栏（`SysBarActivity` 只在切模式时 `show/hide`），
     *    它的窗口属性永远等于主题初始值，所以切屏回来一直稳。
     *
     * 结论：这一层交给主题（`res/values/themes.xml` 的 statusBarColor + windowLightStatusBar，
     * 以及 `values-night` 的翻转）。代码里任何一次 `setStatusBarColor` /
     * `systemUiVisibility` / `isAppearanceLightStatusBars` 都是多余的，都会在 relayout 时被车机读成
     * 「应用自己管状态栏」而把顶栏画成白色。原 `applyBars()` / `applyLegacyBarFlags()` 已整体删除。
     */

    @androidx.annotation.OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {        super.onCreate(savedInstanceState)
        // 状态栏交给主题（values / values-night），代码这里不做任何声明，见上方 ui44 注释块
        // ui45：ui44 把状态栏声明全删光后，切屏回来仍是白 —— 说明问题不在声明，在**窗口矩形本身**。
        // 我们窗口是 0,0,2560,1600（覆盖状态栏那条 160px），车机首次可能算对、relayout 一次就按
        // 「应用盖住状态栏」判白；探针窗口默认从状态栏下方起，物理上不重叠，所以它稳。
        // 这里直接把窗口摆到 160..1600（高 1440），顶栏那条 160px 完全交还给 SystemUI 自己画。
        runCatching {
            val lp = window.attributes
            lp.x = 0
            lp.y = 160
            lp.width = 2560
            lp.height = 1440
            window.attributes = lp
        }
        // 键盘绝对不能压缩窗口/内容：车机 IME 是独立窗口，这里再显式声明一次不 resize
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        // 演示模式（--ez demo true / Test Lab）已整体下线（ui48）：
        // 之前用它做无账号时的 UI 预览，现在模拟器上已登录真账号，demo 一旦开过就再也退不回来
        // （repo.demo 是进程内的开关，内容接口全部短路到 DemoData），表现就是「登录了但全是占位内容」。
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            // 车机 densityDpi = 160、1dp ≡ 1px。App 内部按「1280×800 设计稿」写 dp/sp，
            // 这里统一 ×2 落地成 2560×1600 的物理像素（A07 原生规格），无需再改系统 dpi。
            val base = LocalDensity.current
            // 全局关掉 overscroll（下拉/上推到底的水波纹+回弹）。车机触摸屏上这个效果没有意义，
            // 而且松手后有一段"橡皮筋"复位时间，期间列表滚不动，用户反馈「翻到底就卡一下」。
            CompositionLocalProvider(
                LocalDensity provides Density(base.density * 2f, 1f),
                androidx.compose.foundation.LocalOverscrollConfiguration provides null,
            ) {
                // 状态栏只走 enableEdgeToEdge(SystemBarStyle.light) 这一条标准声明，
                // 不再叠加 InsetsController / systemUiVisibility 的二次强制（那股强制反而和车机打架）。
                XyzCarTheme {
                    // 根节点用 Surface，保证深色模式下默认文字是浅色
                    androidx.compose.material3.Surface(
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ) {
                        // 状态栏已改回「不透明底色 + FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS」，
                        // 与车机应用中心同一套声明，不再在画布上盖深色渐变垫底（ui39 方案已回退）。
                        androidx.compose.animation.Crossfade(vm.loggedIn, animationSpec = androidx.compose.animation.core.tween(300), label = "auth") { inApp ->
                            if (inApp) MainLayout(vm) else LoginScreen(vm)
                        }
                    }
                }
            }
        }
    }
}
