package com.ryan.xyzcar

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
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
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.player.loadingEpisode
import com.ryan.xyzcar.ui.components.FullPlayer
import com.ryan.xyzcar.ui.components.PlayerActions
import com.ryan.xyzcar.ui.components.PlayerPane
import com.ryan.xyzcar.ui.components.TranscriptUi
import com.ryan.xyzcar.ui.theme.ThemeMode
import com.ryan.xyzcar.ui.theme.XyzCarTheme
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** 用真实触摸事件横拖播放页，核对松手后停在哪一级、记住了什么 */
class PlayerDragTest {
    private val handler = object : SnapshotHandler {
        override fun close() = Unit
        override fun newFrameHandler(snapshot: Snapshot, frameCount: Int, fps: Int): SnapshotHandler.FrameHandler {
            val type = SnapshotHandler.FrameHandler::class.java
            return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, _ -> null } as SnapshotHandler.FrameHandler
        }
    }

    @get:Rule val paparazzi = Paparazzi(deviceConfig = window(1280), snapshotHandler = handler)

    private fun window(width: Int) = DeviceConfig.PIXEL_C.copy(
        screenWidth = width, screenHeight = 600, density = Density.MEDIUM,
        orientation = ScreenOrientation.LANDSCAPE, softButtons = false,
    )

    private fun drag(width: Int, pane: PlayerPane, focused: Boolean, from: Float, to: Float, down: Float = 0f): List<String> {
        paparazzi.unsafeUpdateConfig(window(width))
        val calls = mutableListOf<String>()
        val view = ComposeView(paparazzi.context)
        view.setContent {
            var state by remember { mutableStateOf(pane to focused) }
            LaunchedEffect(Unit) {
                repeat(3) { withFrameNanos { } }
                val start = SystemClock.uptimeMillis()
                fun touch(action: Int, step: Int) {
                    val k = step / 8f
                    val e = MotionEvent.obtain(start, start + step * 16L, action, from + (to - from) * k, 300f + down * k, 0)
                    e.source = InputDevice.SOURCE_TOUCHSCREEN
                    view.dispatchTouchEvent(e)
                }
                touch(MotionEvent.ACTION_DOWN, 0)
                for (i in 1..8) { withFrameNanos { }; touch(MotionEvent.ACTION_MOVE, i) }
                withFrameNanos { }
                touch(MotionEvent.ACTION_UP, 8)
            }
            XyzCarTheme(ThemeMode.Light) {
                FullPlayer(
                    PlayerUi(Episode("e", "p", "标题", durationSec = 600), isPlaying = true, durationMs = 600_000, connected = true),
                    PlayerActions(
                        {}, {}, {}, {}, {}, {}, {},
                        selectPane = { calls += it.name; state = it to state.second },
                        setFocused = { calls += "focused=$it"; state = state.first to it },
                    ),
                    pane = state.first, focused = state.second,
                    transcript = TranscriptUi.Ready(List(40) { TranscriptLine(it * 5_000L, "第 $it 句") }),
                )
            }
        }
        paparazzi.gif(view, "drag", 0, 900, 25)
        return calls
    }

    @Test fun leftGoesDeeperAndIsRemembered() =
        assertEquals(listOf("focused=true"), drag(1280, PlayerPane.Transcript, false, 1000f, 500f))

    @Test fun rightGivesControlsBack() =
        assertEquals(listOf("focused=false"), drag(1280, PlayerPane.Transcript, true, 500f, 800f))

    @Test fun leftFromBigButtonsOpensTheTranscript() =
        assertEquals(listOf("Transcript", "focused=false"), drag(1280, PlayerPane.Cover, false, 1000f, 700f))

    @Test fun smallWindowDoesNotChangeTheHabit() =
        assertEquals(listOf("Cover"), drag(640, PlayerPane.Transcript, false, 300f, 600f))

    @Test fun verticalScrollIsNotADrag() =
        assertEquals(emptyList<String>(), drag(1280, PlayerPane.Transcript, false, 1000f, 980f, down = -200f))

    @Test fun loadingBelongsToTheEpisodeJustTapped() {
        val old = PlayerUi(episode = Episode("old", "p", "旧"))
        assertEquals("new", loadingEpisode(old.copy(resolving = true), "new"))
        assertEquals("old", loadingEpisode(old.copy(resolving = true), null))
        assertEquals("old", loadingEpisode(old.copy(waiting = true), null))
        assertNull(loadingEpisode(old.copy(waiting = true, isPlaying = true), "new"))
        assertNull(loadingEpisode(old.copy(buffering = true), "new"))
    }
}
