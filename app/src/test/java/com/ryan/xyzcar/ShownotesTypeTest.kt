package com.ryan.xyzcar

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.TextView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.ryan.xyzcar.ui.screens.setReadingSize
import com.ryan.xyzcar.ui.screens.spaceParagraphs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShownotesTypeTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_C)

    @Test fun mixedScriptsShareOneLineHeight() {
        for (size in listOf(20f, 23f, 33f)) {
            val tv = TextView(paparazzi.context).apply {
                setReadingSize(size)
                text = "聊到 OpenAI 和 Anthropic\nEnglish only gpqy\n只有中文的一行\n12:30 混排\nlast line"
                measure(View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
            }
            val gaps = (0 until tv.layout.lineCount).map(tv.layout::getLineBaseline).zipWithNext { a, b -> b - a }
            assertEquals(4, gaps.size)
            assertTrue("$size: $gaps", gaps.max() - gaps.min() <= 1)
            assertEquals(size * 1.6f, gaps.average().toFloat(), 1.5f)
        }
    }

    @Test fun headingSitsCloserToTheTextBelow() {
        val s = SpannableStringBuilder("正文一\n \n\n小标题\n\n正文二\n\n正文三")
        s.setSpan(RelativeSizeSpan(1.5f), s.indexOf("小标题"), s.indexOf("小标题") + 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        spaceParagraphs(s)
        assertEquals("正文一\n\n小标题\n\n正文二\n\n正文三", s.toString())
        val tv = TextView(paparazzi.context).apply {
            setReadingSize(23f)
            text = s
            measure(View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        }
        val blank = listOf(1, 3, 5).map { tv.layout.getLineBottom(it) - tv.layout.getLineTop(it) }
        assertTrue("above=${blank[0]} below=${blank[1]} between=${blank[2]}", blank[0] > blank[2] && blank[2] > blank[1])
    }
}
