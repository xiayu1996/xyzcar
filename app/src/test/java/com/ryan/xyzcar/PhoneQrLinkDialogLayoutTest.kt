package com.ryan.xyzcar

import androidx.compose.ui.unit.dp
import com.ryan.xyzcar.ui.screens.computePhoneQrLayout
import com.ryan.xyzcar.ui.theme.Dims
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneQrLinkDialogLayoutTest {

    @Test
    fun shortSplitScreenUsesSideBySideAndFitsFullQrWith72dpCloseButton() {
        val m = computePhoneQrLayout(viewportWidth = 640.dp, viewportHeight = 300.dp)
        assertTrue("640×300dp 矮分屏应优先使用左右双栏", m.sideBySide)
        assertTrue("二维码应完整容纳于可视高度内: qr=${m.qrSize}, viewport=${m.qrViewportHeight}", m.qrSize <= m.qrViewportHeight)
        assertTrue("640×300dp 二维码应清晰可扫 (≥180dp): ${m.qrSize}", m.qrSize >= 180.dp)

        val innerWidth = 640.dp - m.outerPadding * 2 - m.cardPadding * 2
        assertTrue(
            "左右双栏内容总宽不得超出卡片内宽: infoMax=${m.infoMaxWidth}, gap=${m.columnGap}, qr=${m.qrSize}, inner=$innerWidth",
            m.infoMaxWidth + m.columnGap + m.qrSize <= innerWidth,
        )
        // 左侧说明区在固定 72dp 关闭按钮之上仍有正的可滚动高度
        assertTrue(m.qrViewportHeight - Dims.touch - m.infoSpacing > 0.dp)
    }

    @Test
    fun minimumShortLandscapeBoundaryUsesSideBySideWithoutOverflow() {
        val m = computePhoneQrLayout(viewportWidth = 520.dp, viewportHeight = 300.dp)
        assertTrue("520×300dp 矮横屏应使用左右双栏", m.sideBySide)
        assertTrue(m.qrSize <= m.qrViewportHeight)
        assertTrue("520×300dp 二维码应保持可扫尺寸: ${m.qrSize}", m.qrSize >= 160.dp)

        val innerWidth = 520.dp - m.outerPadding * 2 - m.cardPadding * 2
        assertTrue(m.infoMaxWidth + m.columnGap + m.qrSize <= innerWidth)
        assertTrue(m.infoMinWidth <= m.infoMaxWidth)
    }

    @Test
    fun shortNarrowSplitScreenShrinksQrToFitAbove72dpCloseButton() {
        val m = computePhoneQrLayout(viewportWidth = 480.dp, viewportHeight = 300.dp)
        assertFalse("窄于 520dp 走上下布局", m.sideBySide)
        val innerHeight = m.cardMaxHeight - m.cardPadding * 2
        val availableAboveClose = innerHeight - Dims.touch - m.stackedSpacing
        assertEquals(availableAboveClose, m.qrViewportHeight)
        assertTrue(
            "上下布局二维码不得大于滚动视口高度: qr=${m.qrSize}, viewport=${m.qrViewportHeight}",
            m.qrSize <= m.qrViewportHeight,
        )
        assertTrue("480×300dp 二维码应保持合理可扫尺寸: ${m.qrSize}", m.qrSize >= 120.dp)
    }

    @Test
    fun standardWideLandscapePreservesFull320dpQr() {
        val m = computePhoneQrLayout(viewportWidth = 1280.dp, viewportHeight = 720.dp)
        assertTrue(m.sideBySide)
        assertEquals(320.dp, m.qrSize)
        assertEquals(380.dp, m.infoMaxWidth)
        assertEquals(260.dp, m.infoMinWidth)
        assertTrue(m.qrSize <= m.qrViewportHeight)
    }

    @Test
    fun portraitSplitScreenUsesStacked260dpQr() {
        val m = computePhoneQrLayout(viewportWidth = 420.dp, viewportHeight = 720.dp)
        assertFalse(m.sideBySide)
        assertEquals(260.dp, m.qrSize)
        assertTrue(m.qrSize <= m.qrViewportHeight)
    }
}
