package com.ryan.xyzcar

import com.ryan.xyzcar.data.ExitLog
import com.ryan.xyzcar.ui.ShownotesParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExitLogTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test fun mainThreadKeepsOnlyMainStack() {
        val trace = "----- pid 1 -----\n\"Signal Catcher\" daemon\n  at a\n\n\"main\" prio=5\n  at com.ryan.A\n  at com.ryan.B\n\n\"OkHttp\" x\n  at c"
        assertEquals("\"main\" prio=5\n  at com.ryan.A\n  at com.ryan.B", ExitLog.mainThread(trace.lineSequence()))
        assertEquals("", ExitLog.mainThread(sequenceOf("no threads")))
    }

    @Test fun crashesListsNewestThree() {
        assertEquals("none\n", ExitLog.crashes(tmp.root))
        (1..5).forEach { tmp.newFile("crash-2026122$it-100000.txt").writeText("stack$it") }
        val out = ExitLog.crashes(tmp.root)
        assertTrue(out.indexOf("stack5") in 0 until out.indexOf("stack4"))
        assertTrue(out.contains("stack3"))
        assertFalse(out.contains("stack2"))
    }

    @Test fun reasonNamesCoverSilentExits() {
        assertEquals("low_memory", ExitLog.reasonName(3))
        assertEquals("anr", ExitLog.reasonName(6))
        assertEquals("unknown_99", ExitLog.reasonName(99))
    }

    @Test fun switchingTheCarOffIsNotAbnormal() {
        val playing = "v0.1.9 up=45m bg player=playing"
        assertFalse(ExitLog.isAbnormal(10, 125, playing, "[FORCE STOP] stop com.ryan.xyzcar due to quickboot 11"))
        assertTrue(ExitLog.isAbnormal(10, 125, playing, "[FORCE STOP] stop com.ryan.xyzcar due to from pid 1"))
    }

    @Test fun shownotesFoldOnlyWhenLongOrWithImages() {
        fun preview(html: String) = ShownotesParser.foldPreview(ShownotesParser.parseBlocks(html))
        assertNull(preview("<p>很短的简介</p>"))
        assertNotNull(preview("<p>${"长".repeat(200)}</p>"))
        assertEquals("短文", preview("<p>短文</p><img src=\"https://a.b/c.jpg\">"))
        assertEquals("1 张图片", preview("<img src=\"https://a.b/c.jpg\">"))
    }
}
