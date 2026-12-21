package com.ryan.xyzcar

import com.ryan.xyzcar.data.AuthTokens
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.ResponseFormatException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.ui.ErrorMapper
import com.ryan.xyzcar.ui.UiErrorKind
import com.ryan.xyzcar.ui.errorText
import com.ryan.xyzcar.ui.screens.REPO_URL
import com.ryan.xyzcar.ui.screens.ShownotesLinkTarget
import com.ryan.xyzcar.ui.screens.classifyShownotesLink
import com.ryan.xyzcar.ui.screens.qrMatrix
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

class ErrorMapperTest {

    private val forbiddenTokens = listOf(
        "HTTP", "http", "401", "403", "404", "408", "429", "500", "502", "503",
        "Exception", "Throwable", "NullPointer", "IllegalState", "IOException",
        "SECRET_RAW_MESSAGE",
    )

    private fun assertCleanUiText(text: String) {
        assertTrue("Expected non-blank Chinese copy", text.isNotBlank())
        for (token in forbiddenTokens) {
            assertFalse("UI text must not contain '$token': $text", text.contains(token))
        }
    }

    @Test
    fun mapsAllExceptionTypesToPlainChineseWithoutHttpCodesOrClassNames() {
        val cases = listOf(
            AuthExpiredException() to UiErrorKind.AuthExpired,
            AccountSwitchedException() to UiErrorKind.AccountSwitched,
            ResponseFormatException("JSON failed: SECRET_RAW_MESSAGE", diagnostic = "json_parse_failed") to UiErrorKind.ResponseFormat,
            ResponseFormatException("oversized", diagnostic = "transcript_oversized", oversized = true) to UiErrorKind.ResponseFormat,
            ApiException(401, "HTTP 401 SECRET_RAW_MESSAGE", diagnostic = "endpoint_rejected_401") to UiErrorKind.PermissionDenied,
            ApiException(403, "HTTP 403 SECRET_RAW_MESSAGE") to UiErrorKind.PermissionDenied,
            ApiException(404, "HTTP 404 SECRET_RAW_MESSAGE") to UiErrorKind.NotFound,
            ApiException(408, "HTTP 408 SECRET_RAW_MESSAGE") to UiErrorKind.Network,
            ApiException(429, "HTTP 429 SECRET_RAW_MESSAGE") to UiErrorKind.RateLimited,
            ApiException(500, "HTTP 500 SECRET_RAW_MESSAGE") to UiErrorKind.ServerUnavailable,
            ApiException(503, "HTTP 503 SECRET_RAW_MESSAGE") to UiErrorKind.ServerUnavailable,
            ApiException(0, "节目不存在", diagnostic = "podcast_not_found") to UiErrorKind.NotFound,
            ApiException(0, "单集不存在", diagnostic = "episode_not_found") to UiErrorKind.NotFound,
            ApiException(400, "HTTP 400 SECRET_RAW_MESSAGE") to UiErrorKind.RequestFailed,
            SocketTimeoutException("Read timed out SECRET_RAW_MESSAGE") to UiErrorKind.Network,
            IOException("ECONNRESET SECRET_RAW_MESSAGE") to UiErrorKind.Network,
            IllegalStateException("SECRET_RAW_MESSAGE") to UiErrorKind.Unknown,
            NullPointerException("SECRET_RAW_MESSAGE") to UiErrorKind.Unknown,
        )

        for ((ex, expectedKind) in cases) {
            val mapped = ErrorMapper.map(ex)
            assertEquals("Wrong kind for ${ex.javaClass.simpleName}", expectedKind, mapped.kind)
            assertCleanUiText(mapped.title)
            assertCleanUiText(mapped.hint)
            assertCleanUiText(mapped.message)
            assertEquals(mapped.message, errorText(ex))
        }
    }

    @Test
    fun xyzApiThrowsStructuredDiagnosticsWithoutRawHttpStringsInMessages() = runBlocking {
        val tokens = object : AuthTokens {
            override var accessToken: String? = "tok1"
            override var refreshToken: String? = "ref1"
            override var uid: String? = "u1"
            override val deviceId: String = "DEV-ERR-TEST"
            override fun save(access: String, refresh: String) {
                accessToken = access
                refreshToken = refresh
            }
            override fun clear() {
                accessToken = null
                refreshToken = null
            }
        }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/profile/get" -> MockResponse().setResponseCode(500).setBody("""{"message":"internal"}""")
                "/v1/subscription-star/list" -> MockResponse().setResponseCode(401).setBody("{}")
                "/app_auth_tokens.refresh" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("x-jike-access-token", "tok2")
                    .setHeader("x-jike-refresh-token", "ref2")
                    .setBody("{}")
                "/v1/episode-transcript/get" -> MockResponse()
                    .setBody("""{"data":{"transcriptUrl":"${server.url("/cdn/t.json")}"}}""")
                "/cdn/t.json" -> MockResponse().setResponseCode(502).setBody("bad gateway")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(tokens, base = base, webBase = base)

            val err500 = runCatching { api.profile() }.exceptionOrNull() as ApiException
            assertEquals(500, err500.status)
            assertEquals("http_500", err500.diagnostic)
            assertFalse(err500.message.orEmpty().contains("HTTP"))

            val err401 = runCatching { api.starredSubscriptions() }.exceptionOrNull() as ApiException
            assertEquals(401, err401.status)
            assertEquals("endpoint_rejected_401", err401.diagnostic)
            assertFalse(err401.message.orEmpty().contains("HTTP"))

            val errTranscript = runCatching { api.transcript("e1", "m1") }.exceptionOrNull() as ApiException
            assertEquals(502, errTranscript.status)
            assertEquals("transcript_http_502", errTranscript.diagnostic)
            assertFalse(errTranscript.message.orEmpty().contains("HTTP"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun logDiagnosticRecordsStructuredFieldsWithoutRawMessages() {
        val logFile = File.createTempFile("err_mapper_diag", ".log")
        DebugLog.initForTest(logFile)
        try {
            ErrorMapper.logDiagnostic(
                "ui",
                "page_load_failed",
                ApiException(503, "SECRET_RAW_MESSAGE", diagnostic = "http_503"),
                "reset" to true,
            )
            DebugLog.flush()
            val text = logFile.readText()
            assertTrue("Expected error_type in log: $text", text.contains("error_type=ApiException"))
            assertTrue("Expected http=503 in log: $text", text.contains("http=503"))
            assertTrue("Expected diag=http_503 in log: $text", text.contains("diag=http_503"))
            assertFalse("Raw message must not be logged: $text", text.contains("SECRET_RAW_MESSAGE"))
        } finally {
            logFile.delete()
        }
    }

    @Test
    fun shownotesLinkClassificationRoutesXiaoyuzhouInAppAndExternalLinksToQr() {
        assertEquals(
            ShownotesLinkTarget.Podcast("abc123"),
            classifyShownotesLink("https://www.xiaoyuzhoufm.com/podcast/abc123?utm=1"),
        )
        assertEquals(
            ShownotesLinkTarget.Episode("ep999"),
            classifyShownotesLink("https://xiaoyuzhoufm.com/episode/ep999"),
        )
        assertEquals(
            ShownotesLinkTarget.ExternalQr("https://example.com/sponsor?ref=car"),
            classifyShownotesLink("  https://example.com/sponsor?ref=car  "),
        )
        assertNull(classifyShownotesLink("javascript:alert(1)"))
        assertNull(classifyShownotesLink("tel:10086"))
        assertNull(classifyShownotesLink(""))

        val repoMatrix = qrMatrix(REPO_URL)
        assertTrue(repoMatrix.width > 0 && repoMatrix.height > 0)
        val extMatrix = qrMatrix("https://example.com/sponsor?ref=car")
        assertTrue(extMatrix.width > 0 && extMatrix.height > 0)
    }
}
