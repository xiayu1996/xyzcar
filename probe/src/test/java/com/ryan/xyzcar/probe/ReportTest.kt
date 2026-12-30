package com.ryan.xyzcar.probe

import com.google.zxing.BarcodeFormat
import com.google.zxing.DecodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.Decoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.Inflater

class ReportTest {
    private val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

    private fun unpack(payload: String): String {
        val s = payload.removePrefix(Codec.PREFIX)
        val bytes = s.chunked(3).flatMap { c ->
            val v = c.foldIndexed(0) { i, acc, ch -> acc + alphabet.indexOf(ch) * listOf(1, 45, 2025)[i] }
            if (c.length == 3) listOf((v shr 8).toByte(), v.toByte()) else listOf(v.toByte())
        }.toByteArray()
        val inf = Inflater(true).apply { setInput(bytes) }
        val buf = ByteArray(8192)
        return String(buf, 0, inf.inflate(buf))
    }

    private fun decode(m: BitMatrix): String =
        Decoder().decode(m, mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))).text

    @Test fun base45MatchesRfcVectors() {
        assertEquals("BB8", Codec.base45("AB".toByteArray()))
        assertEquals("%69 VD92EX0", Codec.base45("Hello!!".toByteArray()))
        assertEquals("QED8WEX0", Codec.base45("ietf!".toByteArray()))
    }

    @Test fun qrRoundTripsToTheSameText() {
        val r = Report()
        r.put("os", "14/34"); r.put("model", "Di150"); r.put("note", "播放 条")
        val code = r.pages().single()
        assertEquals("os=14/34\nmodel=Di150\nnote=播放_条\n", code.text)
        assertEquals(code.text, unpack(decode(code.matrix)))
    }

    private fun big(n: Int) = Report().apply {
        put("low", "last", 3)
        put("keep", "yes", 0)
        val rnd = java.util.Random(1)
        repeat(n) { i -> put("k$i", (1..40).map { alphabet[10 + rnd.nextInt(26)].lowercaseChar() }.joinToString(""), 1 + i % 3) }
    }

    @Test fun bigReportIsSplitWithNothingLost() {
        val pages = big(60).pages()
        assertTrue(pages.size in 2..Report.MAX_PAGES)
        val all = pages.joinToString("") { p ->
            assertTrue(p.matrix.width <= Report.MAX_MODULES)
            assertEquals(p.text, unpack(decode(p.matrix)))
            p.text
        }
        assertTrue(pages[0].text.contains("page=1/${pages.size}\nkeep=yes\n"))
        assertEquals(1, Regex("(?m)^run=(.*)$").findAll(all).map { it.value }.distinct().count())
        assertEquals(60, Regex("(?m)^k\\d").findAll(all).count())
        assertTrue("low=last" in all && "dropped" !in all)
    }

    @Test fun oversizedReportDropsLeastImportantFirstAndSaysSo() {
        val pages = big(200).pages(Report.MIN_MODULES)
        assertEquals(Report.MAX_PAGES, pages.size)
        val all = pages.joinToString("") { it.text }
        assertTrue(pages.all { it.matrix.width <= Report.MIN_MODULES })
        assertTrue("keep=yes" in all && "low=last" !in all)
        val left = Regex("(?m)^(k\\d|keep|low)").findAll(all).count()
        assertTrue("dropped=${202 - left}\n" in pages.last().text)
    }

    @Test fun capacityMatchesTheEncoder() {
        for (m in listOf(69, 89, 101)) {
            val c = Codec.capacity(m)
            assertEquals(m, Codec.matrix("A".repeat(c))!!.width)
            assertTrue(Codec.matrix("A".repeat(c + 1))!!.width > m)
        }
    }

    @Test fun traceMergesRepeatsAndCapsLength() {
        var t = 1000L
        val trace = Trace(limit = 2) { t }
        assertEquals("none", trace.toString())
        t = 2250; trace.add("next"); trace.add("next")
        t = 4000; trace.add("focus:loss"); trace.add("x")
        assertEquals("next@1.2x2|focus:loss@3.0|+1", trace.toString())
        assertTrue(trace.has("focus"))
    }

    @Test fun audioNamesKeepsOnlyWholeAudioPackages() {
        val a = AudioNames()
        a.feed("\u0013com.luna.music.car\u0000com.byd.mediacenter\u0000com.demo.mapapp\u0000Lcom/x/Music;\u0000com.demo.musicPlayer\u0000cn.kuwo.kwmusiccar\u0000com.demo.fm")
        assertEquals(setOf("com.luna.music.car", "cn.kuwo.kwmusiccar"), a.found)
    }

    @Test fun settingsKeepOnlyPackageNames() {
        assertEquals(listOf("com.a.music", "com.b.radio.car"), BydSettings.packages("""[{"name":"张三","p":"com.a.music"},{"p":"com.b.radio.car","v":"1.2.3"},"com.a.music"]"""))
    }

    @Test fun qrIsOnlyShownWhenModulesAreBigEnough() {
        assertEquals(101, Report.modulesFor(654))
        assertEquals(101, Report.modulesFor(2000))
        assertEquals(89, Report.modulesFor(582))
        assertNull(Report.modulesFor(400))
    }

    @Test fun redactsIdentifiersButKeepsVersions() {
        assertEquals("fw_<num>", Redact.clean("fw_13800138000"))
        assertEquals("<id>", Redact.clean("LGXCE4CC1S0123456"))
        assertEquals("<mac>", Redact.clean("a4:5e:60:c1:22:0f"))
        assertEquals("ip=<ip>", Redact.clean("ip=192.168.1.20"))
        assertEquals("Di150_V1.3.0_20261216", Redact.clean("Di150_V1.3.0_20261216"))
        assertEquals("searchMusic.com.byd.autovoice", Redact.clean("searchMusic.com.byd.autovoice"))
        val r = Report().apply { put("a", "sn 123456789012") }
        assertEquals("sn_<num>", r["a"])
    }

    @Test fun brandFallsBackToSystemApps() {
        assertEquals(Brand.BYD, Brand.detect(listOf("BYD", "Di150")) { false })
        assertEquals(Brand.LYNKCO, Brand.detect(listOf("ECARX", "Lynk & Co 05")) { false })
        assertEquals(Brand.BYD, Brand.detect(listOf("qti")) { it == Known.BYD_VOICE })
        assertEquals(Brand.ZEEKR, Brand.detect(listOf("qti")) { it == "com.zeekr.mediacenter" })
        assertEquals(Brand.OTHER, Brand.detect(listOf("Allwinner")) { false })
        assertNotNull(Known.MUSIC[Known.COSMOS])
    }

    @Test fun nameFinderMatchesWholeNamesAcrossReads() {
        val names = mapOf("com.netease.cloudmusic" to "wy", "com.netease.cloudmusic.iot" to "wy_car", Known.COSMOS to "cosmos")
        fun find(s: String, chunk: Int = 7): List<String> {
            val src = s.toByteArray().inputStream()
            val slow = object : java.io.InputStream() {
                override fun read() = src.read()
                override fun read(b: ByteArray, off: Int, len: Int) = src.read(b, off, minOf(len, chunk))
            }
            return NameFinder(names).apply { feed(slow) }.found()
        }
        assertEquals(listOf("wy_car"), find("xx\u0000com.netease.cloudmusic.iot\u0000yy"))
        assertEquals(listOf("wy", "cosmos"), find("com.netease.cloudmusic\u0000 ... app.podcast.cosmos"))
        assertEquals(emptyList<String>(), find("app.podcast.cosmosx com.netease.cloudmusi"))
        val far = "a".repeat(600_000) + "\u0000app.podcast.cosmos\u0000" + "b".repeat(300_000)
        assertEquals(listOf("cosmos"), find(far, 100_000))
    }
}
