package com.ryan.xyzcar

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.ryan.xyzcar.data.CarLab
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.RunState
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.CarDisplayScale
import com.ryan.xyzcar.ui.MainLayout
import com.ryan.xyzcar.ui.screens.LoginScreen
import com.ryan.xyzcar.ui.theme.XyzCarTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private var configEpoch by mutableIntStateOf(0)

    override fun onStart() {
        super.onStart()
        RunState.onForeground(true)
        vm.player.onForeground()
        App.instance.queueSync.refresh()
        // 车机进程常几天不退出，所以每次回前台都查（成功后 24 小时、失败后 1 小时内不重复）
        if (vm.loggedIn) vm.checkUpdate(silent = true)
    }

    override fun onStop() {
        super.onStop()
        RunState.onForeground(false)
        vm.player.onBackground()
        if (vm.loggedIn) {
            com.ryan.xyzcar.player.PlaybackService.current?.flushIfDirty()
        }
    }

    /** Test Lab 设备上为 "true"：进演示模式，避免 Robo 往登录框乱填号码发短信 */
    private fun inTestLab(): Boolean =
        runCatching { android.provider.Settings.System.getString(contentResolver, "firebase.test.lab") == "true" }.getOrDefault(false)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        DebugLog.log("launch", CarLab.describe(this, intent, "onNewIntent"))
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        configEpoch++
        DebugLog.log("window", CarLab.window(this))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        configEpoch++
        DebugLog.log("window", CarLab.window(this))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.log("launch", CarLab.describe(this, intent, if (savedInstanceState == null) "onCreate" else "onCreate_recreated"))
        enableEdgeToEdge()
        if (BuildConfig.DEBUG && (intent.getBooleanExtra("demo", false) || inTestLab())) vm.enableDemo()
        setContent {
            LaunchedEffect(Unit) { snapshotFlow { vm.pageTag }.collect(RunState::onPage) }
            CarDisplayScale(vm.chromeScale, configEpoch) {
                XyzCarTheme(vm.themeMode) {
                    // 根节点用 Surface，保证深色模式下默认文字是浅色
                    androidx.compose.material3.Surface(
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ) {
                        androidx.compose.animation.Crossfade(vm.loggedIn, animationSpec = androidx.compose.animation.core.tween(300), label = "auth") { inApp ->
                            androidx.compose.runtime.CompositionLocalProvider(com.ryan.xyzcar.ui.LocalRichMotion provides vm.richMotion) {
                                if (inApp) MainLayout(vm) else LoginScreen(vm)
                            }
                        }
                    }
                }
            }
        }
    }
}
