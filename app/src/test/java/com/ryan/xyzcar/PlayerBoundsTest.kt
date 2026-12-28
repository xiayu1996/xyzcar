package com.ryan.xyzcar

import androidx.compose.ui.geometry.Rect
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.ui.components.PlayerBounds
import com.ryan.xyzcar.ui.components.Spot
import com.ryan.xyzcar.ui.components.transcriptFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerBoundsTest {
    private val windows = listOf(
        1280f to 720f, 1280f to 600f, 1440f to 640f, 1066f to 600f, 960f to 720f, 853f to 600f, 640f to 600f, 640f to 720f,
        420f to 600f, 420f to 720f, 350f to 600f, 720f to 1280f, 900f to 780f, 1280f to 400f, 2560f to 720f,
    )

    private fun bounds(w: Float, h: Float) = PlayerBounds(w, h, if (w < 500f) 20f else 32f)

    @Test fun sideBySideOnlyWhenTextPaneIsReadable() {
        assertEquals(listOf(0, 1, 2), bounds(1280f, 600f).stops)
        assertEquals(listOf(0, 1, 2), bounds(1066f, 600f).stops)
        assertEquals(listOf(0, 2), bounds(853f, 600f).stops)
        assertEquals(listOf(0, 2), bounds(640f, 600f).stops)
        assertEquals(listOf(0, 2), bounds(1280f, 400f).stops)
        windows.map { bounds(it.first, it.second) }.filter { it.split }.forEach { assertTrue(it.pane(1).width >= 460f) }
    }

    @Test fun dockAndTextNeverOverlapOrLeaveTheWindow() {
        windows.forEach { (w, h) ->
            val b = bounds(w, h)
            val window = Rect(-0.5f, -0.5f, w + 0.5f, h + 0.5f)
            val spots = listOf(Spot.Close, Spot.Cover, Spot.Back, Spot.Play, Spot.Forward).map { it to b.dockSpot(it) }
            (spots.map { it.second } + b.dock + b.focusPane + listOfNotNull(b.clock, b.title)).forEach {
                assertTrue("$w×$h 超出窗口 $it", window.contains(it.topLeft) && it.right <= window.right && it.bottom <= window.bottom)
            }
            assertFalse("$w×$h", b.dock.deflate(0.5f).overlaps(b.focusPane))
            val blocks = spots + listOfNotNull(b.clock?.let { Spot.Thumb to it })
            blocks.forEachIndexed { i, (s, r) ->
                blocks.drop(i + 1).forEach { (o, q) -> assertFalse("$w×$h $s 压住 $o", r.deflate(0.5f).overlaps(q)) }
            }
        }
    }

    @Test fun carWindowsKeepFullTouchSize() {
        listOf(1280f to 720f, 1280f to 600f, 640f to 600f, 420f to 600f, 640f to 720f).forEach { (w, h) ->
            val b = bounds(w, h)
            listOf(Spot.Close, Spot.Back, Spot.Play, Spot.Forward).forEach { assertTrue("$w×$h $it", b.dockSpot(it).width >= 72f) }
        }
    }

    @Test fun progressIsContinuousAcrossStops() {
        val b = bounds(1280f, 600f)
        assertEquals(b.pane(1), b.paneAt(1f))
        assertEquals(b.pane(2), b.paneAt(2f))
        assertEquals(1, b.nearest(1.4f))
        assertEquals(2, b.nearest(1.6f))
        assertEquals(2, bounds(640f, 600f).nearest(1.2f))
        assertTrue(b.pane(0).left >= 1280f)
    }

    @Test fun transcriptFillFollowsTheSentenceAndStopsAtSlowSpeech() {
        val lines = listOf(TranscriptLine(1_000, "一二三四五"), TranscriptLine(2_000, "后一句"), TranscriptLine(60_000, "最后"))
        assertEquals(0f, transcriptFill(lines, 0, 1_000), 0f)
        assertEquals(0.5f, transcriptFill(lines, 0, 1_500), 0.001f)
        assertEquals(1f, transcriptFill(lines, 0, 5_000), 0f)
        assertEquals("停顿不拖慢", 1f, transcriptFill(lines, 1, 3_200), 0f)
        assertEquals(0.5f, transcriptFill(lines, 2, 60_400), 0.001f)
        assertEquals(0f, transcriptFill(lines, -1, 0), 0f)
    }
}
