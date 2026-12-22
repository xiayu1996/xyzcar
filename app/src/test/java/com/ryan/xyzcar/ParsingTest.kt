package com.ryan.xyzcar

import android.content.ActivityNotFoundException
import com.ryan.xyzcar.data.AuthTokens
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.ResponseFormatException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.data.api.XyzParser
import com.ryan.xyzcar.player.PlayerConnection
import com.ryan.xyzcar.ui.Fmt
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.screens.launchExternalActivitySafely
import com.ryan.xyzcar.ui.screens.normalizeSafeExternalUrl
import com.ryan.xyzcar.ui.components.TranscriptUi
import com.ryan.xyzcar.ui.errorText
import com.ryan.xyzcar.ui.transcriptErrorUi
import com.ryan.xyzcar.data.isTodo
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ParsingTest {
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json { isLenient = true; allowTrailingComma = true; allowComments = true; ignoreUnknownKeys = true }

    private val api = XyzParser

    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    /** 结构照 2026-11 实测，内容是编的 */
    @Test
    fun parseDiscovery2026() {
        fun ep(id: String) = """{"type":"EPISODE","eid":"$id","pid":"p1","title":"单集$id","duration":600,
            "enclosure":{"url":"https://a.example/$id.m4a"},"podcast":{"pid":"p1","title":"节目"}}"""
        val r = json.parseToJsonElement("""{"data":[
            {"type":"DISCOVERY_HEADER","data":[{"id":"1","url":"x","leftImage":{},"rightContent":{}}]},
            {"type":"DISCOVERY_EPISODE_RECOMMEND","data":{"title":"为你推荐","moduleType":"x","targetType":"EPISODE",
              "target":[{"recommendation":"r","relatedUsers":[],"hasNegativeFeedback":false,"episode":${ep("e1")}},
                        {"recommendation":"r","relatedUsers":[],"hasNegativeFeedback":false,"episode":${ep("e2")}}]}},
            {"type":"EDITOR_PICK","data":{"date":"2026-11-05","dateIsoStr":"x","picks":[{"episode":${ep("e3")},"recentAudiences":[],"comment":{}}]}},
            {"type":"TOP_LIST","data":[{"type":"TOP_LIST","id":"t","title":"最热榜","category":"HOT_EPISODES_IN_24_HOURS","items":[{"item":${ep("e4")}}]}]},
            {"type":"CATEGORY_ENTRANCE","data":{"categories":[{"id":"c","name":"文化"}],"dismiss":{"id":"d","type":"CATEGORY_ENTRANCE"}}}
        ],"loadMoreKey":"k"}""").jsonObject
        val sections = api.parseDiscovery(r)
        assertEquals(listOf("为你推荐", "编辑精选", "最热榜"), sections.map { it.title })
        assertEquals(listOf("e4"), sections[2].episodes.map { it.eid })
        assertEquals(listOf("e1", "e2"), sections[0].episodes.map { it.eid })
        assertEquals(listOf("e3"), sections[1].episodes.map { it.eid })
        // 发现页据 category 换成完整榜单
        assertEquals("HOT_EPISODES_IN_24_HOURS", sections[2].topCategory)
        assertEquals("", sections[0].topCategory)
    }

    /** 文字稿是 gzip 压缩的 [{text, startMs}] */
    @Test
    fun transcriptParsing() {
        val raw = """[{"text":"第二句","startMs":5000},{"text":"  ","startMs":7000},{"text":"第一句","startMs":1000.0}]"""
        val gz = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(raw.toByteArray()) } }.toByteArray()
        val lines = api.parseTranscript(api.gunzipIfNeeded(gz).decodeToString())
        assertEquals(listOf("第一句" to 1000L, "第二句" to 5000L), lines.map { it.text to it.startMs })
        assertEquals(raw, api.gunzipIfNeeded(raw.toByteArray()).decodeToString())
        assertEquals(-1, com.ryan.xyzcar.ui.components.currentLine(lines, 500))
        assertEquals(0, com.ryan.xyzcar.ui.components.currentLine(lines, 4999))
        assertEquals(1, com.ryan.xyzcar.ui.components.currentLine(lines, 5000))
        assertEquals(1, com.ryan.xyzcar.ui.components.currentLine(lines, 99_000))
        assertTrue(api.parseTranscript("not json").isEmpty())
    }

    private fun gzipBytes(data: ByteArray): ByteArray =
        java.io.ByteArrayOutputStream().also { o ->
            java.util.zip.GZIPOutputStream(o).use { it.write(data) }
        }.toByteArray()

    @Test
    fun gunzipIfNeededHandlesShortAndExactLimitInputs() {
        assertArrayEquals(ByteArray(0), api.gunzipIfNeeded(ByteArray(0)))
        assertArrayEquals(byteArrayOf(0x1f), api.gunzipIfNeeded(byteArrayOf(0x1f)))
        assertArrayEquals(byteArrayOf(0x1f, 0x8b.toByte()), api.gunzipIfNeeded(byteArrayOf(0x1f, 0x8b.toByte())))

        val exact = ByteArray(1024) { 'a'.code.toByte() }
        assertArrayEquals(exact, api.gunzipIfNeeded(gzipBytes(exact), maxBytes = 1024))
        assertArrayEquals(exact, api.gunzipIfNeeded(exact, maxBytes = 1024))
        assertArrayEquals(exact, api.gunzipIfNeeded(gzipBytes(exact).inputStream(), maxBytes = 1024))
        assertArrayEquals(byteArrayOf(0x1f, 0x8b.toByte()), api.gunzipIfNeeded(byteArrayOf(0x1f, 0x8b.toByte()).inputStream(), maxBytes = 1024))
    }

    @Test
    fun gunzipIfNeededRejectsOversizedGzipExpansionAndPlainPayload() {
        // 20 MiB inert JSON transcript padded with spaces compresses to ~20 KiB
        val padded = ByteArray(20 * 1024 * 1024) { ' '.code.toByte() }.also {
            it[0] = '['.code.toByte()
            it[it.lastIndex] = ']'.code.toByte()
        }
        val gzBomb = gzipBytes(padded)
        assertTrue("compressed bomb should be small", gzBomb.size < 64 * 1024)

        try {
            api.gunzipIfNeeded(gzBomb)
            fail("expected ResponseFormatException for oversized GZIP expansion")
        } catch (_: ResponseFormatException) {
            // expected
        }

        val overPlain = ByteArray(1025) { 'x'.code.toByte() }
        try {
            api.gunzipIfNeeded(overPlain, maxBytes = 1024)
            fail("expected ResponseFormatException for oversized plain input")
        } catch (_: ResponseFormatException) {
            // expected
        }
    }

    @Test
    fun transcriptDownloadEnforcesCompressedAndDecompressedLimits() = runBlocking {
        val tokens = object : AuthTokens {
            override var accessToken: String? = "test-access"
            override var refreshToken: String? = "test-refresh"
            override var uid: String? = "u1"
            override val deviceId = "TEST-DEVICE"
            override var savedAt: Long = 0L
            override fun save(access: String, refresh: String) {}
            override fun clear() {}
        }

        val normalRaw = """[{"text":"你好","startMs":1000}]"""
        val normalGz = gzipBytes(normalRaw.toByteArray())
        val padded = ByteArray(20 * 1024 * 1024) { ' '.code.toByte() }.also {
            it[0] = '['.code.toByte()
            it[it.lastIndex] = ']'.code.toByte()
        }
        val gzBomb = gzipBytes(padded)
        val oversizedPlain = ByteArray(XyzParser.MAX_TRANSCRIPT_BYTES + 1) { ' '.code.toByte() }.also {
            it[0] = '['.code.toByte()
            it[it.lastIndex] = ']'.code.toByte()
        }
        // Valid RFC 1952 GZIP stream whose compressed size exceeds MAX_TRANSCRIPT_BYTES via FCOMMENT,
        // while its decompressed payload is only normalRaw (~31 bytes). If OkHttp transparently
        // decompressed Content-Encoding: gzip, this would bypass the compressed download cap.
        val oversizedCompressedGzip = java.io.ByteArrayOutputStream(XyzParser.MAX_TRANSCRIPT_BYTES + 256).apply {
            val header = normalGz.copyOfRange(0, 10)
            header[3] = (header[3].toInt() or 0x10).toByte() // FCOMMENT flag
            write(header)
            write(ByteArray(XyzParser.MAX_TRANSCRIPT_BYTES) { 'c'.code.toByte() })
            write(0) // NUL terminator for FCOMMENT
            write(normalGz, 10, normalGz.size - 10)
        }.toByteArray()
        assertTrue("compressed gzip should exceed cap", oversizedCompressedGzip.size > XyzParser.MAX_TRANSCRIPT_BYTES)

        val server = MockWebServer()
        try {
            var cdnPath = "/cdn/normal"
            var lastCdnAcceptEncoding: String? = null
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path?.startsWith("/cdn/") == true) {
                        lastCdnAcceptEncoding = request.getHeader("Accept-Encoding")
                    }
                    return when (request.path) {
                        "/v1/episode-transcript/get" -> {
                            val cdnUrl = server.url(cdnPath).toString()
                            MockResponse().setBody("""{"data":{"transcriptUrl":"$cdnUrl"}}""")
                        }
                        "/cdn/normal" -> MockResponse().setBody(Buffer().write(normalGz))
                        "/cdn/normal-content-encoding-gzip" -> MockResponse()
                            .addHeader("Content-Encoding", "gzip")
                            .setBody(Buffer().write(normalGz))
                        "/cdn/gzip-bomb" -> MockResponse().setBody(Buffer().write(gzBomb))
                        "/cdn/gzip-bomb-content-encoding-gzip" -> MockResponse()
                            .addHeader("Content-Encoding", "gzip")
                            .setBody(Buffer().write(gzBomb))
                        "/cdn/oversized-compressed-gzip" -> MockResponse()
                            .addHeader("Content-Encoding", "gzip")
                            .setBody(Buffer().write(oversizedCompressedGzip))
                        "/cdn/oversized-compressed-gzip-chunked" -> MockResponse()
                            .addHeader("Content-Encoding", "gzip")
                            .setChunkedBody(Buffer().write(oversizedCompressedGzip), 64 * 1024)
                        "/cdn/oversized-content-length" -> MockResponse().setBody(Buffer().write(oversizedPlain))
                        "/cdn/oversized-chunked" -> MockResponse().setChunkedBody(Buffer().write(oversizedPlain), 64 * 1024)
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val baseUrl = server.url("").toString().trimEnd('/')
            val xyzApi = XyzApi(tokens, base = baseUrl, webBase = baseUrl)

            // Normal gzipped transcript succeeds and requests identity encoding
            cdnPath = "/cdn/normal"
            val lines = xyzApi.transcript("ep-1", "media-1")
            assertEquals(listOf("你好" to 1000L), lines.map { it.text to it.startMs })
            assertEquals("identity", lastCdnAcceptEncoding)

            // Normal gzipped transcript with Content-Encoding: gzip succeeds
            cdnPath = "/cdn/normal-content-encoding-gzip"
            val gzipHeaderLines = xyzApi.transcript("ep-2", "media-2")
            assertEquals(listOf("你好" to 1000L), gzipHeaderLines.map { it.text to it.startMs })
            assertEquals("identity", lastCdnAcceptEncoding)

            // GZIP bomb (20 KiB -> 20 MiB) is rejected (both without and with Content-Encoding: gzip)
            for (bombPath in listOf("/cdn/gzip-bomb", "/cdn/gzip-bomb-content-encoding-gzip")) {
                cdnPath = bombPath
                try {
                    xyzApi.transcript("ep-test", "media-test")
                    fail("expected ResponseFormatException for $bombPath")
                } catch (_: ResponseFormatException) {
                    // expected
                }
            }

            // Oversized compressed GZIP with Content-Encoding: gzip (tiny decompressed body) is rejected
            for (oversizedGzPath in listOf("/cdn/oversized-compressed-gzip", "/cdn/oversized-compressed-gzip-chunked")) {
                cdnPath = oversizedGzPath
                try {
                    xyzApi.transcript("ep-test", "media-test")
                    fail("expected ResponseFormatException for $oversizedGzPath")
                } catch (_: ResponseFormatException) {
                    // expected
                }
            }

            // Oversized response with Content-Length header is rejected
            cdnPath = "/cdn/oversized-content-length"
            try {
                xyzApi.transcript("ep-test", "media-test")
                fail("expected ResponseFormatException for oversized Content-Length")
            } catch (_: ResponseFormatException) {
                // expected
            }

            // Oversized chunked response (unknown Content-Length = -1) is rejected while streaming
            cdnPath = "/cdn/oversized-chunked"
            try {
                xyzApi.transcript("ep-test", "media-test")
                fail("expected ResponseFormatException for oversized chunked response")
            } catch (_: ResponseFormatException) {
                // expected
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun transcriptErrorUiMapsOversizedAndFormatErrorsNonRetryable() {
        val oversized = ResponseFormatException("文字稿体积超过上限（${XyzParser.MAX_TRANSCRIPT_BYTES} 字节）", oversized = true)
        assertEquals(TranscriptUi.None("文字稿体积过大，暂不支持加载", retryable = false), transcriptErrorUi(oversized))
        assertEquals("内容体积过大，暂不支持加载", errorText(oversized))

        val badFormat = ResponseFormatException("返回内容无法解析")
        assertEquals(TranscriptUi.None("文字稿格式异常，暂不支持加载", retryable = false), transcriptErrorUi(badFormat))
        assertEquals("返回内容格式异常，请稍后重试", errorText(badFormat))

        val apiErr = ApiException(404, "not found")
        assertEquals(TranscriptUi.None("这一集暂时没有文字稿", retryable = false), transcriptErrorUi(apiErr))

        val netErr = IOException("timeout")
        assertEquals(TranscriptUi.None("网络不可用，请检查车机网络", retryable = true), transcriptErrorUi(netErr))
    }

    /** 列表接口的单集不带 shownotes、简介截短 */
    @Test
    fun listEpisodesAreLite() {
        val root = json.parseToJsonElement(res("episode_detail.json")).jsonObject
        val upstream = root["data"]!!.jsonObject["data"]!!.jsonObject
        val full = api.parseEpisode(upstream)
        val lite = api.parseListEpisode(upstream)
        assertTrue(full.shownotes.isNotEmpty())
        assertEquals("", lite.shownotes)
        assertTrue(lite.description.length <= 300)
        assertEquals(full.description.take(300), lite.description)
        assertEquals(full.copy(shownotes = "", description = lite.description), lite)
    }

    @Test
    fun parseEpisodeDetail() {
        val root = json.parseToJsonElement(res("episode_detail.json")).jsonObject
        val upstream = root["data"]!!.jsonObject["data"]!!.jsonObject
        val ep = api.parseEpisode(upstream)
        assertTrue(ep.eid.isNotEmpty())
        assertTrue(ep.pid.isNotEmpty())
        assertTrue("audio url: ${ep.audioUrl}", ep.audioUrl.startsWith("http"))
        assertTrue(ep.durationSec > 60)
        assertTrue(ep.podcastTitle.isNotEmpty())
        assertTrue(ep.coverUrl.startsWith("http"))
        assertTrue(ep.shownotes.contains("<"))
        assertEquals("#1A1A1A", ep.color?.original)
    }

    @Test
    fun accentPicksReadableVariant() {
        val c = com.ryan.xyzcar.data.ThemeColor("#1A1A1A", "#ACACAC", "#0B0B0B")
        val dark = androidx.compose.material3.darkColorScheme(background = androidx.compose.ui.graphics.Color(0xFF0B0B0C), surface = androidx.compose.ui.graphics.Color(0xFF161618))
        val light = androidx.compose.material3.lightColorScheme(background = androidx.compose.ui.graphics.Color(0xFFF7F6F5), surface = androidx.compose.ui.graphics.Color.White)
        // 深色底上原色太暗，退到浅色变体
        assertEquals(com.ryan.xyzcar.ui.theme.parseHex("#ACACAC"), com.ryan.xyzcar.ui.theme.pickAccent(c, dark))
        assertEquals(com.ryan.xyzcar.ui.theme.parseHex("#1A1A1A"), com.ryan.xyzcar.ui.theme.pickAccent(c, light))
        assertEquals(null, com.ryan.xyzcar.ui.theme.pickAccent(null, light))
    }

    @Test
    fun parseEpisodeList() {
        val root = json.parseToJsonElement(res("episode_list.json")).jsonObject
        val upstream = root["data"]!!.jsonObject
        val items = (upstream["data"] as JsonArray).map { api.parseEpisode(it as JsonObject) }
        assertTrue(items.isNotEmpty())
        items.forEach { assertTrue(it.eid.isNotEmpty()); assertTrue(it.title.isNotEmpty()) }
        assertTrue(upstream["loadMoreKey"] is JsonObject)
    }

    @Test
    fun speedCycle() {
        assertEquals(listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f), PlayerConnection.SPEEDS)
        var s = 1.0f
        val seen = mutableListOf<Float>()
        repeat(PlayerConnection.SPEEDS.size) {
            s = PlayerConnection.nextSpeed(s)
            seen += s
        }
        assertEquals(listOf(1.25f, 1.5f, 2.0f, 0.8f, 1.0f), seen)
        // Non-preset saved speed advances cleanly to the next preset
        assertEquals(1.25f, PlayerConnection.nextSpeed(1.1f))
        assertEquals(2.0f, PlayerConnection.nextSpeed(1.75f))
    }

    @Test
    fun format() {
        assertEquals("01:05", Fmt.clock(65_000))
        assertEquals("1:01:05", Fmt.clock(3_665_000))
    }

    @Test
    fun shownotesTimestamps() {
        val ts = ShownotesParser.timestamps("<p>00:30 开场</p><p>12:05 正题</p><p>1:02:03 结尾</p><p>2024 年</p>")
        assertEquals(listOf(30, 725, 3723), ts.map { it.seconds })
    }

    @Test
    fun shownotesChaptersAndCurrent() {
        val html = "<p>本期聊聊车机体验</p><p>00:30 - 开场引入</p><p>12:05：核心设计</p><p>1:02:03 结尾总结</p><p>12:05 重复时间戳忽略</p>"
        val chs = ShownotesParser.chapters(html)
        assertEquals(listOf(30 to "开场引入", 725 to "核心设计", 3723 to "结尾总结"), chs.map { it.seconds to it.label })
        assertEquals(-1, ShownotesParser.currentChapter(chs, 10_000))
        assertEquals(0, ShownotesParser.currentChapter(chs, 30_000))
        assertEquals(1, ShownotesParser.currentChapter(chs, 800_000))
        assertEquals(2, ShownotesParser.currentChapter(chs, 4_000_000))
    }

    @Test
    fun shownotesBlocksPreserveImagesInOrder() {
        val html = """<p>第一段</p><img src="https://image.xyzcdn.net/a.png?w=600&amp;q=80"><p>中间段落</p><img src="http://imagev2.xmcdn.com/bad!op_type=4&amp;x=1" data-origin="http://imagev2.xmcdn.com/good.jpeg?op_type=0&amp;a=1" /><p>结尾</p>"""
        val blocks = ShownotesParser.parseBlocks(html)
        assertEquals(5, blocks.size)
        assertTrue(blocks[0] is ShownotesParser.ContentBlock.RichText)
        assertEquals("https://image.xyzcdn.net/a.png?w=600&q=80", (blocks[1] as ShownotesParser.ContentBlock.Image).url)
        assertTrue(blocks[2] is ShownotesParser.ContentBlock.RichText)
        assertEquals("http://imagev2.xmcdn.com/good.jpeg?op_type=0&a=1", (blocks[3] as ShownotesParser.ContentBlock.Image).url)
        assertTrue(blocks[4] is ShownotesParser.ContentBlock.RichText)
    }

    @Test
    fun shownotesBlocksOmitDuplicateChaptersWhenRequested() {
        val html = """
            <p>本期聊聊车机体验</p>
            <img src="https://image.xyzcdn.net/cover.jpg" />
            <p>00:00 开场引入</p>
            <p>12:05 核心设计</p>
            <p>感谢收听</p>
        """.trimIndent()
        val full = ShownotesParser.parseBlocks(html, omitChapters = false)
        val deduped = ShownotesParser.parseBlocks(html, omitChapters = true)
        assertEquals(3, full.size)
        assertEquals(3, deduped.size)
        val afterImg = (deduped[2] as ShownotesParser.ContentBlock.RichText).html
        assertTrue("应保留非章节正文", "感谢收听" in afterImg)
        assertTrue("应剔除重复章节行", "00:00" !in afterImg && "12:05" !in afterImg)
        // 纯章节简介剔除后无残留块
        val onlyChapters = "<p>00:00 开场</p><p>10:00 正题</p>"
        assertTrue(ShownotesParser.parseBlocks(onlyChapters, omitChapters = true).isEmpty())
    }

    @Test
    fun shownotesExternalUrlAllowlistOnlyPermitsHttpAndHttps() {
        val allowed = listOf(
            "http://example.com" to "http://example.com/",
            "https://example.com" to "https://example.com/",
            "https://example.com/path/to/page?a=1&b=2#section" to "https://example.com/path/to/page?a=1&b=2#section",
            "HTTP://EXAMPLE.COM/UPPER" to "http://example.com/UPPER",
            "HtTpS://Example.Com:8443/mixed" to "https://example.com:8443/mixed",
            "  https://example.com/trimmed  " to "https://example.com/trimmed",
            "\thttp://example.com/中文?q=播客\n" to "http://example.com/%E4%B8%AD%E6%96%87?q=%E6%92%AD%E5%AE%A2",
            "http://[::1]:8080/ipv6" to "http://[::1]:8080/ipv6",
        )
        for ((input, expected) in allowed) {
            assertEquals("expected normalized safe external URL: $input", expected, normalizeSafeExternalUrl(input))
        }

        val rejected = listOf(
            null,
            "",
            "   ",
            "tel:10086",
            "Tel:10086",
            "  tel:10086  ",
            "sms:10086",
            "geo:37.7749,-122.4194",
            "file:///etc/passwd",
            "content://com.ryan.xyzcar/private",
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "custom-ivi://TEST_TARGET",
            "intent://scan/#Intent;scheme=zxing;end",
            "mailto:test@example.com",
            "/relative/path",
            "example.com/no-scheme",
            "//example.com/protocol-relative",
            "http:example.com",
            "http://",
            "https:///",
            "https:///example.com/path",
            "https:////example.com/path",
            "https://\\example.com/path",
            "http:///example.com/path",
            "https://@example.com/path",
            "https://?query=only",
            "https://#fragment",
            // empty host
            "https://:443/path",
            "http://user@/x",
            "http://user:pass@/x",
            // embedded whitespace & control characters
            "https://foo bar/",
            "https://example.com/has space",
            "http://host\nmore",
            "https://example.com/line\rbreak",
            "https://example.com/tab\tchar",
            "https://example.com/nul\u0000byte",
            // invalid IPv6 & invalid ports
            "https://[bad",
            "https://[::1",
            "https://[2001:db8:::1]/",
            "https://x:65536",
            "https://x:0",
            "https://x:abc",
        )
        for (url in rejected) {
            assertNull("expected rejected URL: $url", normalizeSafeExternalUrl(url))
        }
    }

    @Test
    fun launchExternalActivitySafelyCatchesNotFoundAndSecurityExceptions() {
        assertTrue(launchExternalActivitySafely { /* ok */ })
        assertFalse(launchExternalActivitySafely { throw ActivityNotFoundException("no browser") })
        assertFalse(launchExternalActivitySafely { throw SecurityException("blocked by head unit") })

        try {
            launchExternalActivitySafely { throw IllegalStateException("unexpected") }
            fail("expected unexpected exception to propagate")
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    // 以下样例结构照 2026-11 实测，内容是编的

    @Test
    fun parseCategoryEpisodesFillsPodcast() {
        val r = json.parseToJsonElement("""{"data":[
            {"podcast":{"pid":"p9","title":"声音节目","image":{"middlePicUrl":"https://i.example/p9.jpg"},"color":{"original":"#112233","light":"#AABBCC","dark":"#001122"}},
             "episode":{"eid":"e9","title":"一集","duration":1800,"payType":"FREE"},"readTrackInfo":{}},
            {"podcast":{"pid":"p8","title":"付费节目"},"episode":{"eid":"e8","title":"付费一集","payType":"PAY_EPISODE"}},
            {"podcast":{"pid":"p7","title":"没有单集"}}
        ]}""").jsonObject
        val eps = api.parseCategoryEpisodes(r)
        assertEquals(listOf("e9", "e8"), eps.map { it.eid })
        assertEquals("p9", eps[0].pid)
        assertEquals("声音节目", eps[0].podcastTitle)
        assertEquals("https://i.example/p9.jpg", eps[0].coverUrl)
        assertEquals("#112233", eps[0].color?.original)
        assertEquals(false, eps[0].paid)
        assertEquals(true, eps[1].paid)
    }

    @Test
    fun parseCategoriesWithIcons() {
        val r = json.parseToJsonElement("""{"data":[
            {"id":"c1","name":"商业","emoji":"🏷️","icon":{"picUrl":"https://i.example/c1.png","smallPicUrl":"https://i.example/c1.png@small"}},
            {"id":"","name":"坏数据"}
        ]}""").jsonObject
        val cats = api.parseCategories(r)
        assertEquals(1, cats.size)
        assertEquals("商业", cats[0].name)
        assertEquals("https://i.example/c1.png@small", cats[0].iconUrl)
    }

    @Test
    fun parseUserIgnoresPrivateFields() {
        val r = json.parseToJsonElement("""{"data":{"uid":"u1","nickname":"昵称","phoneNumber":{"mobilePhoneNumber":"10000000000","areaCode":"+86"},
            "avatar":{"picture":{"picUrl":"https://i.example/a.jpg","middlePicUrl":"https://i.example/a.jpg@middle"}}}}""").jsonObject
        val u = api.parseUser(r["data"] as JsonObject)
        assertEquals("u1", u.uid)
        assertEquals("昵称", u.nickname)
        assertEquals("https://i.example/a.jpg@middle", u.avatarUrl)
        assertTrue("10000000000" !in u.toString())
    }

    @Test
    fun parseSearchSkipsHeadersAndKeepsHighlight() {
        val r = json.parseToJsonElement("""{"data":[
            {"type":"HEADER","title":"节目"},
            {"type":"PODCAST","pid":"p1","title":"辩论小会","payType":"FREE"},
            {"type":"HEADER","title":"单集"},
            {"type":"EPISODE","eid":"e1","title":"辩论？","payType":"FREE","isFinished":true,"podcast":{"pid":"p2","title":"无聊斋"}}
        ],"highlightWord":{"words":["辩论"],"singleMaxHighlightTime":3}}""").jsonObject
        val s = api.parseSearch(r)
        assertEquals(listOf("p1"), s.podcasts.map { it.pid })
        assertEquals(listOf("e1"), s.episodes.map { it.eid })
        assertEquals(listOf("辩论"), s.highlight)
        assertEquals(true, s.episodes[0].finished)
        assertEquals("无聊斋", s.episodes[0].podcastTitle)
    }

    /** 服务端标记听完或只剩最后 30 秒都算听完 */
    @Test
    fun todoFilter() {
        val base = com.ryan.xyzcar.data.Episode("e", "p", "t", durationSec = 600)
        assertTrue(base.isTodo())
        assertTrue(base.copy(progressSec = 300).isTodo())
        assertTrue(!base.copy(progressSec = 580).isTodo())
        assertTrue(!base.copy(finished = true).isTodo())
    }

    @Test
    fun recommendRefreshModule() {
        val m = json.parseToJsonElement("""{"title":"为你推荐","target":[{"episode":{"eid":"e1","title":"a"}},{"episode":{"eid":"e2","title":"b"}}]}""").jsonObject
        assertEquals(listOf("e1", "e2"), api.parseModule(m)?.episodes?.map { it.eid })
    }
}
