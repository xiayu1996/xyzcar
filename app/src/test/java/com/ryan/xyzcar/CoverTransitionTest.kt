package com.ryan.xyzcar

import android.graphics.Color
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.ComposeView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.components.MiniPlayer
import com.ryan.xyzcar.ui.components.PlayerActions
import com.ryan.xyzcar.ui.theme.ThemeMode
import com.ryan.xyzcar.ui.theme.XyzCarTheme
import java.lang.reflect.Proxy
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 回归 1362479。退场内容若错误地引用新单集，过渡帧就不再同时含有新旧封面的颜色。 */
class CoverTransitionTest {
    private val pixels = mutableListOf<Int>()
    private val handler = object : SnapshotHandler {
        override fun close() = Unit
        override fun newFrameHandler(snapshot: Snapshot, frameCount: Int, fps: Int): SnapshotHandler.FrameHandler {
            // Android 编译路径不含 java.awt，运行时读取 Paparazzi 帧的封面中心像素。
            val type = SnapshotHandler.FrameHandler::class.java
            return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                if (method.name == "handle") {
                    val image = args!![0]
                    pixels += image.javaClass.getMethod("getRGB", Integer.TYPE, Integer.TYPE).invoke(image, 120, 42) as Int
                }
                null
            } as SnapshotHandler.FrameHandler
        }
    }

    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_C.copy(
            screenWidth = 640, screenHeight = 96, density = Density.MEDIUM,
            orientation = ScreenOrientation.LANDSCAPE, softButtons = false,
        ),
        snapshotHandler = handler,
    )

    @Test fun eachSwitchBlendsBothCoversAndSettlesOnTarget() {
        val colors = listOf("#FF0000", "#0000FF", "#00FF00", "#FF0000")
        val actions = PlayerActions({}, {}, {}, {}, {}, {}, {})
        val view = ComposeView(paparazzi.context)
        view.setContent {
            var index by remember { mutableStateOf(0) }
            LaunchedEffect(Unit) {
                for (i in 1..colors.lastIndex) {
                    repeat(10) { withFrameNanos { } }
                    index = i
                }
            }
            val ep = Episode("e$index", "p", "", color = ThemeColor(original = colors[index]))
            XyzCarTheme(ThemeMode.Light) { MiniPlayer(PlayerUi(episode = ep), 0, actions) }
        }
        paparazzi.gif(view, "covers", 0, 2200, 20)
        val channels = listOf(Color::red, Color::blue, Color::green)
        for (i in channels.indices) {
            val from = channels[i]
            val to = channels[(i + 1) % 3]
            val other = channels[(i + 2) % 3]
            val interval = pixels.subList(10 * i + 6, 10 * i + 19)
            assertTrue("switch $i start $interval", from(interval.first()) > 240 && to(interval.first()) < 15)
            assertTrue("switch $i blend $interval", interval.any { from(it) > other(it) + 10 && to(it) > other(it) + 10 })
            assertTrue("switch $i end $interval", to(interval.last()) > 240 && from(interval.last()) < 15)
        }
    }
}
