package com.ryan.xyzcar.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedTest {
    private val state = Saved.State(
        "fp|1|2", Brand.BYD, listOf(Row(Mark.OK, "分屏", "支持")),
        mapOf(HandsOn.VOICE to Outcome(Mark.OK, "收到 5/5 句")), listOf(Report.Saved("s1.of.saw", "silent", 0)),
    )

    @Test fun roundTrips() = assertEquals(state, Saved.decode(Saved.encode(state)))

    @Test fun onlyTheChangedTestIsDropped() {
        val text = Saved.encode(state.copy(outcomes = state.outcomes + (HandsOn.SPLIT to Outcome(Mark.OK, "正常"))))
        val s = Saved.decode(text.replace("test\tvoice\t${HandsOn.VOICE.rev}", "test\tvoice\t99"))!!
        assertEquals(setOf(HandsOn.SPLIT), s.outcomes.keys)
        assertEquals(state.rows, s.rows)
    }

    @Test fun brokenLinesAreSkipped() {
        assertEquals(state, Saved.decode("junk\nrow\tx\n" + Saved.encode(state) + "put\t\ntest\tgone\t1\tOK\tx\n"))
        assertNull(Saved.decode(""))
    }

    @Test fun testedCarOnlyHasNewTestsLeft() {
        val s = Saved.known("Di150VCP", "15.3.208.13.261016", "4.5.1.0.156abd1")!!
        assertEquals(listOf(HandsOn.SEARCH, HandsOn.COMPONENT), HandsOn.available(Brand.BYD, "") - s.outcomes.keys)
        assertNull(Saved.known("Di150VCP", "15.4.0", "4.5.1.0.156abd1"))
        assertNull(Saved.known("Di100", "15.3.208.13.261016", "4.5.1.0.156abd1"))
    }

    @Test fun newResultsComeFirstWithoutExtraPhotos() {
        val rnd = java.util.Random(2)
        fun noise() = (1..60).map { 'a' + rnd.nextInt(26) }.joinToString("")
        val r = Report().apply { restore(List(60) { Report.Saved("old$it", noise(), 0) }); put("tool", "x", 0); put("open", "y", 1) }
        val before = r.pages().size
        assertTrue(before > 1)
        r.put("s1.song.got", "artist:A", 3)
        val after = r.pages()
        assertEquals(1, after.size)
        assertTrue("\ns1.song.got=artist:A\n" in after[0].text && "\n~old0=" in after[0].text && "dropped=" in after[0].text)
    }
}
