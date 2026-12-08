package com.ryan.xyzcar

import com.ryan.xyzcar.data.CHROME_SCALES
import com.ryan.xyzcar.data.SIZE_DEFAULT
import com.ryan.xyzcar.data.SIZE_LABELS
import com.ryan.xyzcar.data.SIZE_SCALES
import com.ryan.xyzcar.ui.autoDensityFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayScaleTest {

    @Test
    fun seal08BaselineMatchesSystemDensity() {
        assertEquals(1.5f, autoDensityFor(1920, 1080), 0.001f)
        // 旋转屏宽高互换，密度必须恒定
        assertEquals(1.5f, autoDensityFor(1080, 1920), 0.001f)
    }

    @Test
    fun xpengP7EnlargedFrom160DpiAndProtectsShortEdge() {
        // 小鹏 P7：2400×1200 (2:1)，受短边 720dp 约束，避免纵向被压扁
        val d = autoDensityFor(2400, 1200)
        assertEquals(1200f / 720f, d, 0.001f)
        assertEquals(1440f, 2400f / d, 0.5f)
        assertEquals(720f, 1200f / d, 0.5f)
    }

    @Test
    fun car25kAnd3kScreensNormalizeToReferenceDp() {
        // 启源 A07 / 极氪 001 / 比亚迪 2.5K：2560×1600
        assertEquals(2.0f, autoDensityFor(2560, 1600), 0.001f)
        // 理想等 3K 16:9：2880×1620
        assertEquals(2.25f, autoDensityFor(2880, 1620), 0.001f)
        // 小米 SU7 / 3K 16:10：3072×1920
        assertEquals(2.4f, autoDensityFor(3072, 1920), 0.001f)
    }

    @Test
    fun ultrawideAndSmallScreensStayWithinSafeBounds() {
        // 超宽带鱼屏 3840×1080：按短边保住 720dp 高度，不被压扁
        val ultra = autoDensityFor(3840, 1080)
        assertEquals(1.5f, ultra, 0.001f)
        assertEquals(720f, 1080f / ultra, 0.5f)

        // 720P 低分屏：1280×720 → 1.0，不会被 240dpi 撑爆
        assertEquals(1.0f, autoDensityFor(1280, 720), 0.001f)

        // 极小屏与异常输入有安全上下限
        assertEquals(0.80f, autoDensityFor(800, 480), 0.001f)
        assertEquals(4.0f, autoDensityFor(7680, 4320), 0.001f)
        assertEquals(1.5f, autoDensityFor(0, 0), 0.001f)
    }

    @Test
    fun displaySizeTablesAreConsistentAndMonotonic() {
        assertEquals(SIZE_LABELS.size, CHROME_SCALES.size)
        assertEquals(SIZE_LABELS.size, SIZE_SCALES.size)
        // 标准档（默认）与海豹 08 历史观感完全一致：外框 1.0，内容区 0.8
        assertEquals(1.0f, CHROME_SCALES[SIZE_DEFAULT], 0.001f)
        assertEquals(0.8f, SIZE_SCALES[SIZE_DEFAULT], 0.001f)
        // 支持向上放大
        assertTrue(CHROME_SCALES.last() > 1.15f)
        assertTrue(SIZE_SCALES.last() > 1.0f)
        for (i in 1 until SIZE_SCALES.size) {
            assertTrue(CHROME_SCALES[i] > CHROME_SCALES[i - 1])
            assertTrue(SIZE_SCALES[i] > SIZE_SCALES[i - 1])
        }
    }
}
