package com.ryan.xyzcar

import com.ryan.xyzcar.data.AuthTokens
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.XyzApi
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class AuthFlowTest {
    private class MemTokens : AuthTokens {
        override var accessToken: String? = "old-access"
        override var refreshToken: String? = "old-refresh"
        override var uid: String? = null
        override val deviceId = "TEST-DEVICE"
        override var savedAt: Long = 0L
        override fun save(access: String, refresh: String) { accessToken = access; refreshToken = refresh; savedAt = System.currentTimeMillis() }
        override fun clear() { accessToken = null; refreshToken = null }
    }

    private lateinit var server: MockWebServer
    private val refreshCalls = AtomicInteger()
    private var refreshResponse: () -> MockResponse = {
        MockResponse().setHeader("x-jike-access-token", "new-access").setHeader("x-jike-refresh-token", "new-refresh").setBody("{}")
    }
    private var qrResponses = ArrayDeque<MockResponse>()
    private var qrCreateResponses = ArrayDeque<MockResponse>()

    private val recordedBodies = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val recordedUrls = java.util.concurrent.ConcurrentHashMap<String, HttpUrl>()

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val encodedPath = request.requestUrl?.encodedPath ?: path
                recordedBodies[path] = request.body.readUtf8()
                request.requestUrl?.let { recordedUrls[encodedPath] = it }
                return when (encodedPath) {
                    "/v1/subscription/list" ->
                        if (request.getHeader("x-jike-access-token") == "new-access") MockResponse().setBody("""{"data":[]}""")
                        else MockResponse().setResponseCode(401).setBody("{}")
                    "/app_auth_tokens.refresh" -> {
                        refreshCalls.incrementAndGet()
                        Thread.sleep(100) // 让并发请求真的撞在一起
                        refreshResponse()
                    }
                    "/v1/auth/qrcode/create" -> qrCreateResponses.removeFirstOrNull()
                        ?: MockResponse().setBody("""{"id":"q1","url":"https://h5.example/oauth?qrcode_id=q1"}""")
                    "/v1/auth/qrcode/login" -> qrResponses.removeFirstOrNull() ?: MockResponse().setBody("""{"status":"WAITTING"}""")
                    "/v1/playback-progress/update" -> MockResponse().setBody("{}")
                    "/v1/episode-played/create" -> MockResponse().setBody("""{"data":{}}""")
                    "/v1/category/podcast/list-by-tab" -> MockResponse().setBody(
                        """{"data":[{"podcast":{"pid":"p1","title":"播客1"},"episode":{"eid":"e1","title":"单集1","duration":900}}],"loadMoreKey":10}""",
                    )
                    "/v1/podcast/get" -> {
                        val pid = request.requestUrl?.queryParameter("pid").orEmpty()
                        MockResponse().setBody(buildJsonObject {
                            put("data", buildJsonObject { put("pid", pid); put("title", "播客") })
                        }.toString())
                    }
                    "/v1/episode/get" -> {
                        val eid = request.requestUrl?.queryParameter("eid").orEmpty()
                        MockResponse().setBody(buildJsonObject {
                            put("data", buildJsonObject { put("eid", eid); put("title", "单集"); put("duration", 60) })
                        }.toString())
                    }
                    "/v1/top-list/get" -> MockResponse().setBody("""{"data":{"title":"热播榜","items":[]}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After fun tearDown() = server.shutdown()

    private fun api(tokens: AuthTokens) = server.url("").toString().trimEnd('/').let { XyzApi(tokens, base = it, webBase = it) }

    @Test fun expiredAccessIsRefreshedAndRetried() = runBlocking {
        val t = MemTokens()
        api(t).subscriptions(null)
        assertEquals("new-access", t.accessToken)
        assertEquals("新的 refresh token 要保存下来（滑动续期）", "new-refresh", t.refreshToken)
        assertEquals(1, refreshCalls.get())
    }

    @Test fun noRefreshWithout401() = runBlocking {
        val t = MemTokens().apply { accessToken = "new-access"; savedAt = System.currentTimeMillis() - 10 * 60 * 60_000 }
        api(t).subscriptions(null)
        assertEquals(0, refreshCalls.get())
    }

    /** 防止某个接口一直 401 时每个请求都去刷新 */
    @Test fun refreshRateLimited() = runBlocking {
        var now = 1_000_000_000L
        val t = MemTokens()
        val base = server.url("").toString().trimEnd('/')
        val a = XyzApi(t, base = base, webBase = base, clock = { now })
        a.subscriptions(null)
        t.accessToken = "old-access" // 模拟新 token 马上又被拒
        repeat(5) { runCatching { a.subscriptions(null) } }
        assertEquals("60 秒内只刷新一次", 1, refreshCalls.get())
        now += 61_000_000_000L
        t.accessToken = "old-access"
        a.subscriptions(null)
        assertEquals("过了 60 秒可以再刷新", 2, refreshCalls.get())
        assertTrue(t.isLoggedIn)
    }

    @Test fun failingRefreshIsNotHammered() = runBlocking {
        refreshResponse = { MockResponse().setResponseCode(503) }
        val t = MemTokens()
        val a = api(t)
        repeat(10) { runCatching { a.subscriptions(null) } }
        assertEquals(1, refreshCalls.get())
        assertTrue(t.isLoggedIn)
    }

    @Test fun concurrent401sRefreshOnce() = runBlocking {
        val t = MemTokens()
        val a = api(t)
        (1..5).map { async(kotlinx.coroutines.Dispatchers.IO) { a.subscriptions(null) } }.awaitAll()
        assertEquals(1, refreshCalls.get())
    }

    @Test fun serverErrorDuringRefreshKeepsLogin() = runBlocking {
        refreshResponse = { MockResponse().setResponseCode(503) }
        val t = MemTokens()
        try { api(t).subscriptions(null); fail() } catch (e: AuthExpiredException) { fail("503 不应该当成登录过期") } catch (e: ApiException) {}
        assertEquals("old-refresh", t.refreshToken)
        assertTrue(t.isLoggedIn)
    }

    @Test fun networkErrorDuringRefreshKeepsLogin() = runBlocking {
        refreshResponse = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START) }
        val t = MemTokens()
        try { api(t).subscriptions(null); fail() } catch (e: AuthExpiredException) { fail("断网不应该当成登录过期") } catch (e: IOException) {}
        assertTrue(t.isLoggedIn)
    }

    @Test fun refresh401MeansExpired() = runBlocking {
        refreshResponse = { MockResponse().setResponseCode(401) }
        try { api(MemTokens()).subscriptions(null); fail() } catch (e: AuthExpiredException) {}
    }

    @Test fun qrUsedWithCookieTokensLogsIn() = runBlocking {
        val t = MemTokens().apply { clear() }
        qrResponses.addAll(listOf(
            MockResponse().setBody("""{"status":"WAITTING"}"""),
            MockResponse().setBody("""{"status":"USED"}""")
                .addHeader("Set-Cookie", "x-jike-access-token=qr-access; Path=/; Domain=.example")
                .addHeader("Set-Cookie", "x-jike-refresh-token=qr-refresh; Path=/; HttpOnly"),
        ))
        val a = api(t)
        val qr = a.createLoginQr()
        assertEquals(XyzApi.QrState.WAITING, a.pollLoginQr(qr.id))
        assertEquals(XyzApi.QrState.CONFIRMED, a.pollLoginQr(qr.id))
        assertEquals("qr-access", t.accessToken)
        assertEquals("qr-refresh", t.refreshToken)
    }

    @Test fun createLoginQrMalformedPayloadUsesFixedChineseMessage() = runBlocking {
        val t = MemTokens().apply { clear() }
        qrCreateResponses.addAll(listOf(
            MockResponse().setBody("<html><body>SECRET_GATEWAY_HTML</body></html>"),
            MockResponse().setBody("""["SECRET_ARRAY_SNIPPET"]"""),
            MockResponse().setBody("""{"id":"","url":""}"""),
        ))
        val a = api(t)
        repeat(3) {
            val err = runCatching { a.createLoginQr() }.exceptionOrNull() as ApiException
            assertEquals("登录二维码格式异常，请稍后重试", err.message)
            assertTrue(!err.message.orEmpty().contains("SECRET_GATEWAY_HTML"))
            assertTrue(!err.message.orEmpty().contains("SECRET_ARRAY_SNIPPET"))
        }
    }

    @Test fun qrExpiredOnlyOnCode21() = runBlocking {
        val t = MemTokens().apply { clear() }
        qrResponses.addAll(listOf(
            MockResponse().setResponseCode(500).setBody("""{"code":1,"toast":"服务繁忙"}"""),
            MockResponse().setResponseCode(401).setBody("""{"code":21,"toast":"二维码已失效，请重新扫码登录","message":"qrcode expired"}"""),
        ))
        val a = api(t)
        try {
            a.pollLoginQr("q1")
            fail()
        } catch (e: ApiException) {
            assertEquals(500, e.status)
            assertEquals("服务暂时不可用，请稍后重试", e.message)
        }
        assertEquals(XyzApi.QrState.EXPIRED, a.pollLoginQr("q1"))
    }

    @Test fun qrPollErrorsAreDriverSafeAndPreserveLastQrDiag() = runBlocking {
        val logFile = java.io.File.createTempFile("qr_poll_diag_test", ".log")
        com.ryan.xyzcar.data.DebugLog.initForTest(logFile)
        try {
            val t = MemTokens().apply { clear() }
            qrResponses.addAll(listOf(
                // Missing token on CONFIRMED
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("x-jike-test-header", "1")
                    .addHeader("Set-Cookie", "sid=abc; Path=/")
                    .setBody("""{"status":"CONFIRMED","extraField":"value","toast":"SECRET_TOAST_1","message":"SECRET_MSG_1"}"""),
                // Unknown status
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"status":"MYSTERY_SECRET_STATE","debugKey":123,"toast":"SECRET_TOAST_2"}"""),
                // Non-2xx with raw server toast & message
                MockResponse()
                    .setResponseCode(502)
                    .setBody("""{"code":99,"toast":"SECRET_SERVER_TOAST_502","message":"SECRET_SERVER_MSG_502"}"""),
            ))
            val a = api(t)

            val missingErr = runCatching { a.pollLoginQr("q1") }.exceptionOrNull() as ApiException
            assertTrue(a.lastQrDiag.contains("HTTP 200"))
            assertTrue(a.lastQrDiag.contains("headers=[x-jike-test-header]"))
            assertTrue(a.lastQrDiag.contains("cookies=[sid]"))
            assertTrue(a.lastQrDiag.contains("bodyKeys=[extraField]"))
            assertEquals("手机已确认登录，但未收到登录凭证，请刷新二维码重试", missingErr.message)

            val unknownErr = runCatching { a.pollLoginQr("q1") }.exceptionOrNull() as ApiException
            assertTrue(a.lastQrDiag.contains("status=MYSTERY_SECRET_STATE"))
            assertTrue(a.lastQrDiag.contains("bodyKeys=[debugKey]"))
            assertEquals("扫码状态异常，请刷新二维码重试", unknownErr.message)

            val httpErr = runCatching { a.pollLoginQr("q1") }.exceptionOrNull() as ApiException
            assertTrue(a.lastQrDiag.contains("HTTP 502"))
            assertEquals("服务暂时不可用，请稍后重试", httpErr.message)

            com.ryan.xyzcar.data.DebugLog.flush()
            val logs = logFile.readText()
            assertTrue("Expected allowlisted missing_token log, got: $logs", logs.contains("reason=missing_token http=200 status=CONFIRMED"))
            assertTrue("Expected allowlisted unknown_status log, got: $logs", logs.contains("reason=unknown_status http=200 status=unknown"))
            assertTrue("Expected allowlisted http_error log, got: $logs", logs.contains("reason=http_error http=502"))
            for (forbidden in listOf(
                "diag=",
                "SECRET_TOAST_1",
                "SECRET_MSG_1",
                "SECRET_TOAST_2",
                "MYSTERY_SECRET_STATE",
                "SECRET_SERVER_TOAST_502",
                "SECRET_SERVER_MSG_502",
                "x-jike-test-header",
                "extraField",
                "debugKey",
            )) {
                assertTrue("DebugLog must not contain raw server string '$forbidden': $logs", !logs.contains(forbidden))
            }
        } finally {
            com.ryan.xyzcar.data.DebugLog.initForTest(null)
            logFile.delete()
        }
    }

    @Test fun cancelledOrRejectedQrPollDoesNotCommitTokens() = runBlocking {
        val t = MemTokens().apply { clear() }
        val a = api(t)

        // 1. Atomic commit guard rejects stale session even if response already arrived
        qrResponses.add(
            MockResponse().setBody("""{"status":"CONFIRMED"}""")
                .addHeader("x-jike-access-token", "stale-access")
                .addHeader("x-jike-refresh-token", "stale-refresh"),
        )
        val state = a.pollLoginQr("q-stale") { false }
        assertEquals(XyzApi.QrState.EXPIRED, state)
        assertEquals(null, t.accessToken)
        assertEquals(null, t.refreshToken)

        // 2. Cancelling coroutine cancels underlying OkHttp call promptly and never commits tokens
        qrResponses.add(
            MockResponse()
                .setHeadersDelay(5, java.util.concurrent.TimeUnit.SECONDS)
                .setBody("""{"status":"CONFIRMED"}""")
                .addHeader("x-jike-access-token", "late-access")
                .addHeader("x-jike-refresh-token", "late-refresh"),
        )
        val job = async(kotlinx.coroutines.Dispatchers.IO) { a.pollLoginQr("q-slow") }
        kotlinx.coroutines.delay(100)
        val cancelStart = System.nanoTime()
        job.cancel()
        job.join()
        val cancelElapsedMs = (System.nanoTime() - cancelStart) / 1_000_000
        assertTrue("Cancelling QR poll should abort OkHttp promptly, took ${cancelElapsedMs}ms", cancelElapsedMs < 2_000)
        assertEquals(null, t.accessToken)
        assertEquals(null, t.refreshToken)
    }

    @Test fun syncProgressAndPlayedHistoryPayloads() = runBlocking {
        val t = MemTokens().apply { accessToken = "new-access" }
        val a = api(t)
        a.updateProgress(listOf(PendingProgress("e42", "p9", 615, "2026-12-07T05:00:00.000Z")))
        a.markEpisodePlayed("e42")
        val progBody = recordedBodies["/v1/playback-progress/update"].orEmpty()
        assertTrue(progBody.contains("\"eid\":\"e42\""))
        assertTrue(progBody.contains("\"pid\":\"p9\""))
        assertTrue(progBody.contains("\"progress\":615"))
        assertTrue(progBody.contains("\"playedAt\":\"2026-12-07T05:00:00.000Z\""))
        val histBody = recordedBodies["/v1/episode-played/create"].orEmpty()
        assertTrue(histBody.contains("\"eid\":\"e42\""))
    }

    @Test fun categoryEpisodesSupportsPagination() = runBlocking {
        val t = MemTokens().apply { accessToken = "new-access" }
        val a = api(t)
        val page = a.categoryEpisodes("cat1", "ALL", JsonPrimitive(10))
        assertEquals(listOf("e1"), page.items.map { it.eid })
        assertEquals("10", page.loadMoreKey?.toString())
        val reqBody = recordedBodies["/v1/category/podcast/list-by-tab"].orEmpty()
        assertTrue(reqBody.contains("\"loadMoreKey\":10"))
        assertTrue(reqBody.contains("\"tab\":\"ALL\""))
    }

    @Test fun qrStatusAndFailureCodesHaveDistinctOutcomes() = runBlocking {
        val session = MemTokens()
        val a = api(session)
        for (status in listOf("WAITTING", "WAITING", "SCANNED", "CONFIRMED", "USED")) {
            qrResponses.add(MockResponse().setBody("""{"status":"$status"}"""))
            val expected = when (status) {
                "WAITTING", "WAITING" -> XyzApi.QrState.WAITING
                "SCANNED" -> XyzApi.QrState.SCANNED
                else -> XyzApi.QrState.CONFIRMED
            }
            assertEquals(expected, a.pollLoginQr("sample"))
        }
        for (http in listOf(400, 401, 429, 503)) for (code in 20..22) for (toast in listOf("无效二维码", "请重试")) {
            qrResponses.add(MockResponse().setResponseCode(http).setBody("""{"code":$code,"toast":"$toast"}"""))
            val result = runCatching { a.pollLoginQr("sample") }
            if ((http == 401 && code == 21) || (http == 400 && toast == "无效二维码")) {
                assertEquals(XyzApi.QrState.EXPIRED, result.getOrThrow())
            } else assertTrue(result.exceptionOrNull() is ApiException)
            assertTrue(session.isLoggedIn)
        }
        assertEquals(0, refreshCalls.get())
    }

    @Test fun progressBatchesPreserveEveryEpisodeTimestampAndOrder() = runBlocking {
        val a = api(MemTokens())
        for (size in listOf(0, 1, 2, 9, 49, 50)) {
            val batch = List(size) { i ->
                PendingProgress("e$i", "p${i % 3}", i * 257, java.time.Instant.ofEpochSecond(i.toLong()).toString())
            }
            val before = server.requestCount
            a.updateProgress(batch)
            a.markEpisodePlayed(batch.lastOrNull()?.eid.orEmpty())
            assertEquals(if (size == 0) 0 else 2, server.requestCount - before)
            if (size == 0) continue
            val body = Json.parseToJsonElement(recordedBodies.getValue("/v1/playback-progress/update"))
            val expected = JsonArray(batch.map { item ->
                buildJsonObject {
                    put("eid", item.eid)
                    put("pid", item.pid)
                    put("progress", item.progressSec)
                    put("playedAt", item.playedAt)
                }
            })
            assertEquals(expected, body.jsonObject["data"])
            assertEquals("""{"eid":"${batch.last().eid}"}""", recordedBodies["/v1/episode-played/create"])
        }
    }

    @Test fun getEndpointsEncodeQueryParametersSafely() = runBlocking {
        val a = api(MemTokens().apply { accessToken = "new-access" })

        a.podcast("123&injected=TEST_MARKER")
        val podcastUrl = recordedUrls.getValue("/v1/podcast/get")
        assertEquals("pid=123%26injected%3DTEST_MARKER", podcastUrl.encodedQuery)
        assertEquals("123&injected=TEST_MARKER", podcastUrl.queryParameter("pid"))
        assertNull(podcastUrl.queryParameter("injected"))

        a.episode("456&injected=TEST_MARKER")
        val episodeUrl = recordedUrls.getValue("/v1/episode/get")
        assertEquals("eid=456%26injected%3DTEST_MARKER", episodeUrl.encodedQuery)
        assertEquals("456&injected=TEST_MARKER", episodeUrl.queryParameter("eid"))
        assertNull(episodeUrl.queryParameter("injected"))

        a.topList("HOT&injected=TEST_MARKER")
        val topListUrl = recordedUrls.getValue("/v1/top-list/get")
        assertEquals("category=HOT%26injected%3DTEST_MARKER", topListUrl.encodedQuery)
        assertEquals("HOT&injected=TEST_MARKER", topListUrl.queryParameter("category"))
        assertNull(topListUrl.queryParameter("injected"))

        a.podcast("123#fragment&extra=1")
        val fragmentUrl = recordedUrls.getValue("/v1/podcast/get")
        assertEquals("123#fragment&extra=1", fragmentUrl.queryParameter("pid"))
        assertNull(fragmentUrl.queryParameter("extra"))
        assertNull(fragmentUrl.fragment)
    }

    @Test fun rawForProbePreservesExistingQueryParameters() = runBlocking {
        val a = api(MemTokens().apply { accessToken = "new-access" })
        a.rawForProbe("GET", "/v1/podcast/get?pid=abc", null)
        val probeUrl = recordedUrls.getValue("/v1/podcast/get")
        assertEquals("pid=abc", probeUrl.encodedQuery)
        assertEquals("abc", probeUrl.queryParameter("pid"))
    }
}
