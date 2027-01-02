package com.ryan.xyzcar

import com.ryan.xyzcar.data.PublicFiles
import com.ryan.xyzcar.data.Updater
import com.ryan.xyzcar.ui.FallbackInstallCopier
import com.ryan.xyzcar.ui.UpdateState
import com.ryan.xyzcar.ui.fileManagerFallbackMessage
import com.ryan.xyzcar.ui.hasBadge
import com.ryan.xyzcar.ui.screens.formatDownloadProgress
import com.ryan.xyzcar.ui.skippableRelease
import com.ryan.xyzcar.ui.updateErrorText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class UpdaterTest {
    private val apk = ByteArray(200_000) { (it % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private val release = """{"tag_name":"v0.0.3","body":"## What's Changed\n- feat(ui): add update by @a in https://x/1\n\n**Full Changelog**: https://x"}"""

    private lateinit var gitee: MockWebServer
    private lateinit var github: MockWebServer
    private lateinit var dir: File

    @Before fun setUp() {
        gitee = MockWebServer().apply { start() }
        github = MockWebServer().apply { start() }
        dir = Files.createTempDirectory("upd").toFile()
    }

    @After fun tearDown() {
        gitee.shutdown(); github.shutdown(); dir.deleteRecursively()
    }

    private fun updater() = Updater(
        OkHttpClient(),
        dir,
        listOf(
            Updater.Source("Gitee", gitee.url("/latest").toString(), gitee.url("/dl").toString().trimEnd('/')),
            Updater.Source("GitHub", github.url("/latest").toString(), github.url("/dl").toString().trimEnd('/')),
        ),
    )

    private fun serve(server: MockWebServer, latest: Int = 200, shaText: String = "$sha  xyzcar-0.0.3.apk\n", body: ByteArray = apk) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/latest" -> MockResponse().setResponseCode(latest).setBody(release)
                "/dl/v0.0.3/xyzcar-0.0.3.apk.sha256" -> MockResponse().setBody(shaText)
                "/dl/v0.0.3/xyzcar-0.0.3.apk" -> MockResponse().setBody(Buffer().write(body))
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    @Test fun latestFallsBackToSecondSource() {
        serve(gitee, latest = 503)
        serve(github)
        val r = updater().check("0.0.2")
        assertEquals("v0.0.3", r.tag)
        assertEquals("• 新增：add update", r.notes)
    }

    @Test fun latestUsesEtagAnd304() {
        var calls = 0
        gitee.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/latest" -> {
                    calls++
                    if (request.getHeader("If-None-Match") == "\"abc\"") MockResponse().setResponseCode(304)
                    else MockResponse().setHeader("ETag", "\"abc\"").setBody(release)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        serve(github, latest = 503)
        assertEquals("v0.0.3", updater().check("0.0.2").tag)
        assertEquals("v0.0.3", updater().check("0.0.2").tag)
        assertEquals(2, calls)
        val latestRequests = List(gitee.requestCount) { gitee.takeRequest() }.filter { it.path == "/latest" }
        assertEquals(2, latestRequests.size)
        assertEquals(null, latestRequests[0].getHeader("If-None-Match"))
        assertEquals("\"abc\"", latestRequests[1].getHeader("If-None-Match"))
    }

    @Test fun downloadKeepsEtagCache() {
        gitee.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/latest" -> MockResponse().setHeader("ETag", "\"e1\"").setBody(release)
                "/dl/v0.0.3/xyzcar-0.0.3.apk.sha256" -> MockResponse().setBody("$sha  xyzcar-0.0.3.apk\n")
                "/dl/v0.0.3/xyzcar-0.0.3.apk" -> MockResponse().setBody(Buffer().write(apk))
                else -> MockResponse().setResponseCode(404)
            }
        }
        val u = updater()
        val r = u.check("0.0.2")
        u.download(r) {}
        assertTrue(File(dir, "meta/gitee_latest.etag").exists())
    }

    @Test fun latestFailsWithBothReasons() {
        serve(gitee, latest = 503)
        serve(github, latest = 404)
        try {
            updater().check("0.0.2"); fail()
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Gitee：HTTP 503"))
            assertTrue(e.message!!.contains("GitHub：HTTP 404"))
        }
    }

    @Test fun downloadRejectsTamperedFileAndUsesNextSource() {
        serve(gitee, body = apk.copyOf().also { it[0] = 99 })
        serve(github)
        var last = 0f
        val f = updater().download(Updater.Release("v0.0.3", "")) { last = it }
        assertEquals(sha, Updater.sha256(f))
        assertEquals(1f, last)
        assertEquals(listOf("xyzcar-0.0.3.apk"), dir.list()!!.toList())
    }

    @Test fun downloadFailsWhenNoSourceMatches() {
        serve(gitee, shaText = "not-a-hash")
        serve(github, body = ByteArray(10))
        try {
            updater().download(Updater.Release("v0.0.3", "")) {}; fail()
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("校验"))
        }
        assertFalse(File(dir, "xyzcar-0.0.3.apk").exists())
    }

    /** 实车：Gitee 下载页返回 429，GitHub 连不上 */
    private fun giteeWithApi(pageLimited: Int = Int.MAX_VALUE, apiCode: Int = 200, retryAfter: String? = null): MutableList<String> {
        val paths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val limited = AtomicInteger(0)
        gitee.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                paths += p
                fun file(name: String) = if (name.endsWith(".sha256")) MockResponse().setBody("$sha  xyzcar-0.0.3.apk\n") else MockResponse().setBody(Buffer().write(apk))
                return when {
                    p.startsWith("/dl/") -> if (limited.getAndIncrement() < pageLimited) MockResponse().setResponseCode(429).apply { retryAfter?.let { setHeader("Retry-After", it) } } else file(p)
                    apiCode != 200 -> MockResponse().setResponseCode(apiCode)
                    p == "/releases/tags/v0.0.3" -> MockResponse().setBody("""{"id":77,"tag_name":"v0.0.3","body":""}""")
                    p.startsWith("/releases/77/attach_files?") -> MockResponse().setBody("""[{"id":1,"name":"xyzcar-0.0.3.apk"},{"id":2,"name":"xyzcar-0.0.3.apk.sha256"}]""")
                    p == "/releases/77/attach_files/1/download" -> file("x.apk")
                    p == "/releases/77/attach_files/2/download" -> file("x.sha256")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        return paths
    }

    private fun updaterWithApi(waits: MutableList<Long> = mutableListOf()) = Updater(
        OkHttpClient(),
        dir,
        listOf(
            Updater.Source("Gitee", gitee.url("/releases/latest").toString(), gitee.url("/dl").toString().trimEnd('/'), apiDownload = true),
            Updater.Source("GitHub", github.url("/latest").toString(), github.url("/dl").toString().trimEnd('/')),
        ),
        pause = { waits += it },
    )

    @Test fun rateLimitedPageFallsBackToGiteeApi() {
        giteeWithApi()
        val waits = mutableListOf<Long>()
        val u = updaterWithApi(waits)
        assertEquals(sha, Updater.sha256(u.download(Updater.Release("v0.0.3", "")) {}))
        assertEquals("Gitee:HTTP 429 > Gitee 接口", u.lastRoute)
        assertEquals(0, github.requestCount)
        assertTrue(waits.isEmpty())
    }

    @Test fun waitsOnceThenRetriesOnlyGitee() {
        giteeWithApi(pageLimited = 1, apiCode = 429, retryAfter = "9")
        github.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
        }
        val waits = mutableListOf<Long>()
        assertEquals(sha, Updater.sha256(updaterWithApi(waits).download(Updater.Release("v0.0.3", "")) {}))
        assertEquals(listOf(9_000L), waits)
        assertEquals(1, github.requestCount)
    }

    @Test fun stillRateLimitedGivesClearMessageAfterOneRetry() {
        val paths = giteeWithApi(apiCode = 429, retryAfter = "3600")
        github.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
        }
        val waits = mutableListOf<Long>()
        try {
            updaterWithApi(waits).download(Updater.Release("v0.0.3", "")) {}; fail()
        } catch (e: Updater.UpdateException) {
            assertEquals(Updater.ErrorKind.RateLimited, e.kind)
            assertEquals("下载服务器繁忙，请过几分钟再试", updateErrorText(e, isDownload = true))
        }
        assertEquals("最多等 20 秒", listOf(20_000L), waits)
        assertEquals(4, paths.size)
    }

    @Test fun versionCompare() {
        assertTrue(Updater.isNewer("v0.0.3", "0.0.2"))
        assertTrue(Updater.isNewer("0.0.10", "0.0.9"))
        assertTrue(Updater.isNewer("0.1", "0.0.9"))
        assertFalse(Updater.isNewer("v0.0.2", "0.0.2"))
        assertFalse(Updater.isNewer("0.0.1", "0.0.2"))
    }

    @Test fun parsing() {
        assertNull(Updater.parseLatest("""{"message":"404 Not Found"}"""))
        assertNull(Updater.parseSha("abc"))
        assertEquals(sha, Updater.parseSha("${sha.uppercase()}  file.apk"))
    }

    @Test fun checkAggregatesChineseChangelogAcrossVersions() {
        val listBody = """[
            {"tag_name":"v0.1.4","body":"### 新功能\n- 多端播放进度与正在听无缝同步\n- 节目简介支持图文混排与动效时间轴"},
            {"tag_name":"v0.1.3","body":"- fix(compat): lower minSdk to 24"},
            {"tag_name":"v0.1.2","body":"- feat(ui): normalize display density"},
            {"tag_name":"v0.1.1","body":"- feat(ui): add queue panel"}
        ]"""
        gitee.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/releases?per_page=20" -> MockResponse().setBody(listBody)
                else -> MockResponse().setResponseCode(404)
            }
        }
        val u = Updater(
            OkHttpClient(),
            dir,
            listOf(Updater.Source("Gitee", gitee.url("/releases/latest").toString(), gitee.url("/dl").toString().trimEnd('/'))),
        )
        val r = u.check("0.1.2")
        assertEquals("v0.1.4", r.tag)
        assertEquals(listOf("v0.1.4", "v0.1.3"), r.changelog.map { it.tag })
        assertTrue(r.changelog[0].notes.contains("【新功能】"))
        assertTrue(r.changelog[0].notes.contains("多端播放进度与正在听无缝同步"))
        assertTrue("历史英文发布自动转中文摘要", r.changelog[1].notes.contains("Android 7.0+"))
    }

    @Test fun checkFallsBackToSecondSource() {
        serve(gitee, latest = 503)
        serve(github)
        val r = updater().check("0.0.2")
        assertEquals("v0.0.3", r.tag)
        assertEquals(listOf("v0.0.3"), r.changelog.map { it.tag })
        assertEquals("• 新增：add update", r.changelog[0].notes)
    }

    @Test fun checkFailsWithBothReasons() {
        serve(gitee, latest = 503)
        serve(github, latest = 404)
        try {
            updater().check("0.0.2"); fail()
        } catch (e: IOException) {
            assertEquals("Gitee：HTTP 503；GitHub：HTTP 404", e.message)
        }
    }

    @Test fun emptySourcesThrowsEmptyIOException() {
        val u = Updater(OkHttpClient(), dir, emptyList())
        try {
            u.check("0.0.2"); fail()
        } catch (e: IOException) {
            assertEquals("", e.message)
        }
        try {
            u.download(Updater.Release("v0.0.3", "")) {}; fail()
        } catch (e: IOException) {
            assertEquals("", e.message)
        }
    }

    @Test fun parseRejectsTraversalAndNonSemverTags() {
        val badTags = listOf(
            "v999.0.0\\..\\..\\..\\..\\..\\..\\..\\TEST_OWNER\\TEST_REPO\\releases\\download\\v1\\marker",
            "v999.0.0/../../TEST_ESCAPE",
            "v1.2.3/../evil",
            "v1.2.3\\..\\evil",
            "v1.2.3/extra",
            "v1.2.3\\extra",
            "v1.2.3?foo=bar",
            "v1.2.3#frag",
            "v1.2.3 ",
            "v1.2.3\n",
            "v1.2",
            "1.2.3",
            "v",
            "",
        )
        for (tag in badTags) {
            assertFalse("tag should be rejected: $tag", Updater.isValidTag(tag))
            val escaped = tag.replace("\\", "\\\\").replace("\n", "\\n")
            assertNull("parseLatest should reject: $tag", Updater.parseLatest("""{"tag_name":"$escaped","body":"test"}"""))
            assertTrue("parseReleases should reject: $tag", Updater.parseReleases("""[{"tag_name":"$escaped","body":"test"}]""").isEmpty())
        }

        // Exact proof case from security verification
        val slashRel = Updater.parseLatest("""{"tag_name":"v999.0.0/../../TEST_ESCAPE","body":"test"}""")
        assertNull(slashRel)

        // Valid tags continue to be accepted
        val valid = Updater.parseLatest("""{"tag_name":"v0.1.4","body":"### 新功能\n- 测试"}""")
        assertEquals("v0.1.4", valid?.tag)
        val validList = Updater.parseReleases("""[{"tag_name":"v999.0.0/../../TEST_ESCAPE","body":"bad"},{"tag_name":"v0.1.4","body":"ok"}]""")
        assertEquals(listOf("v0.1.4"), validList.map { it.tag })
    }

    /** 适配检测和正式版共用 GitHub 仓库，它的发行版不能被当成正式版更新 */
    @Test fun probeReleasesAreIgnored() {
        assertNull(Updater.parseLatest("""{"tag_name":"probe-v9.9.9","body":"x"}"""))
        val list = Updater.parseReleases("""[{"tag_name":"probe-v9.9.9","prerelease":false,"body":"x"},{"tag_name":"v0.1.9","body":"ok"}]""")
        assertEquals(listOf("v0.1.9"), list.map { it.tag })
    }

    @Test fun checkRejectsBackslashTraversalTagFromProof() {
        val traversalTag = "v999.0.0\\..\\..\\..\\..\\..\\..\\..\\TEST_OWNER\\TEST_REPO\\releases\\download\\v1\\marker"
        val escaped = traversalTag.replace("\\", "\\\\")
        val maliciousLatest = """{"tag_name":"$escaped","body":"test"}"""
        val maliciousList = """[$maliciousLatest]"""
        var downloadedOtherRepo = false
        gitee.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/releases?per_page=20" -> MockResponse().setBody(maliciousList)
                request.path == "/releases/latest" -> MockResponse().setBody(maliciousLatest)
                request.path?.contains("TEST_OWNER") == true -> {
                    downloadedOtherRepo = true
                    MockResponse().setBody(sha)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val u = Updater(
            OkHttpClient(),
            dir,
            listOf(Updater.Source("Gitee", gitee.url("/releases/latest").toString(), gitee.url("/dl").toString().trimEnd('/'))),
        )
        try {
            u.check("0.1.4")
            fail("Expected check() to reject traversal tag")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("返回内容不对"))
        }
        assertFalse(downloadedOtherRepo)
    }

    @Test fun downloadRejectsInvalidTagsWithoutNetworkOrFileAccess() {
        serve(gitee)
        serve(github)
        val u = updater()
        val badTags = listOf(
            "v999.0.0\\..\\..\\..\\..\\..\\..\\..\\TEST_OWNER\\TEST_REPO\\releases\\download\\v1\\marker",
            "v999.0.0/../../TEST_ESCAPE",
            "v0.0.3?x=1",
            "v0.0.3#frag",
            "v0.0.3\n",
        )
        for (tag in badTags) {
            try {
                u.download(Updater.Release(tag, "")) {}
                fail("Expected download() to reject tag: $tag")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("版本号格式不对"))
            }
        }
        assertEquals(0, gitee.requestCount)
        assertEquals(0, github.requestCount)
        assertEquals(emptyList<String>(), dir.list()?.toList().orEmpty())
    }

    @Test fun publicFilesRejectsPathSeparatorsAndTraversal() {
        assertTrue(PublicFiles.isSafeFileName("xyzcar-0.1.4.apk"))
        assertTrue(PublicFiles.isSafeFileName("xyzcar-report-1221-002347.txt"))
        val resolved = PublicFiles.resolveConfinedFile(dir, "xyzcar-0.1.4.apk")
        assertEquals(File(dir, "xyzcar-0.1.4.apk").canonicalFile, resolved.canonicalFile)

        val badNames = listOf("", " ", ".", "..", "../escape.apk", "..\\escape.apk", "sub/file.apk", "sub\\file.apk", "a..b.apk")
        for (name in badNames) {
            assertFalse("name should be rejected: $name", PublicFiles.isSafeFileName(name))
            try {
                PublicFiles.resolveConfinedFile(dir, name)
                fail("Expected resolveConfinedFile to reject: $name")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    private fun assertNoRawExceptionNames(msg: String) {
        val forbidden = listOf("Exception", "Timeout", "OkHttp", "HTTP", "Socket", "UnknownHost", "Connect")
        for (token in forbidden) {
            assertFalse("UI message should not expose raw token '$token': $msg", msg.contains(token, ignoreCase = true))
        }
    }

    @Test fun checkClassifiesServerErrorAndMapsToChineseMessage() {
        serve(gitee, latest = 503)
        serve(github, latest = 503)
        try {
            updater().check("0.0.2")
            fail("Expected UpdateException")
        } catch (e: Updater.UpdateException) {
            assertEquals(Updater.ErrorKind.ServerError, e.kind)
            assertEquals(2, e.sourceErrors.size)
            assertTrue(e.diagnostics.contains("Gitee：HTTP 503"))
            assertTrue(e.diagnostics.contains("GitHub：HTTP 503"))
            val uiMsg = updateErrorText(e, isDownload = false)
            assertTrue(uiMsg.contains("更新服务"))
            assertNoRawExceptionNames(uiMsg)
        }
    }

    @Test fun checkClassifiesTimeoutAndMapsToChineseMessage() {
        gitee.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }
        github.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }
        val fastTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(200, TimeUnit.MILLISECONDS)
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .build()
        val u = Updater(
            fastTimeoutClient,
            dir,
            listOf(
                Updater.Source("Gitee", gitee.url("/latest").toString(), gitee.url("/dl").toString().trimEnd('/')),
                Updater.Source("GitHub", github.url("/latest").toString(), github.url("/dl").toString().trimEnd('/')),
            ),
        )
        try {
            u.check("0.0.2")
            fail("Expected timeout UpdateException")
        } catch (e: Updater.UpdateException) {
            assertEquals(Updater.ErrorKind.Timeout, e.kind)
            val checkMsg = updateErrorText(e, isDownload = false)
            val dlMsg = updateErrorText(e, isDownload = true)
            assertTrue(checkMsg.contains("超时"))
            assertTrue(dlMsg.contains("超时"))
            assertNoRawExceptionNames(checkMsg)
            assertNoRawExceptionNames(dlMsg)
        }
    }

    @Test fun checkClassifiesNetworkUnreachableAndMapsToChineseMessage() {
        val deadServer = MockWebServer().apply { start() }
        val deadUrl = deadServer.url("/latest").toString()
        val deadDl = deadServer.url("/dl").toString().trimEnd('/')
        deadServer.shutdown()
        val u = Updater(
            OkHttpClient(),
            dir,
            listOf(Updater.Source("Gitee", deadUrl, deadDl)),
        )
        try {
            u.check("0.0.2")
            fail("Expected network unreachable UpdateException")
        } catch (e: Updater.UpdateException) {
            assertEquals(Updater.ErrorKind.NetworkUnreachable, e.kind)
            val uiMsg = updateErrorText(e, isDownload = false)
            assertTrue(uiMsg.contains("网络不可用"))
            assertNoRawExceptionNames(uiMsg)
        }
    }

    @Test fun downloadClassifiesChecksumMismatchAndMapsToChineseMessage() {
        serve(gitee, body = apk.copyOf().also { it[0] = (it[0] + 1).toByte() })
        serve(github, body = ByteArray(32))
        try {
            updater().download(Updater.Release("v0.0.3", "")) {}
            fail("Expected checksum mismatch UpdateException")
        } catch (e: Updater.UpdateException) {
            assertEquals(Updater.ErrorKind.ChecksumMismatch, e.kind)
            val uiMsg = updateErrorText(e, isDownload = true)
            assertTrue(uiMsg.contains("校验"))
            assertNoRawExceptionNames(uiMsg)
        }
    }

    @Test fun downloadClassifiesStorageFailureWhenTargetIsNotDirectory() {
        serve(gitee)
        val blockingFile = File(dir, "not-a-dir").apply { writeText("occupied") }
        val u = Updater(
            OkHttpClient(),
            blockingFile,
            listOf(Updater.Source("Gitee", gitee.url("/latest").toString(), gitee.url("/dl").toString().trimEnd('/'))),
        )
        try {
            u.download(Updater.Release("v0.0.3", "")) {}
            fail("Expected storage failure UpdateException")
        } catch (e: Updater.UpdateException) {
            assertEquals(Updater.ErrorKind.StorageFailure, e.kind)
            val uiMsg = updateErrorText(e, isDownload = true)
            assertTrue(uiMsg.contains("存储空间"))
            assertNoRawExceptionNames(uiMsg)
        }
    }

    @Test fun downloadWithoutContentLengthReportsIndeterminateProgressAndMegabytes() {
        gitee.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/dl/v0.0.3/xyzcar-0.0.3.apk.sha256" -> MockResponse().setBody("$sha  xyzcar-0.0.3.apk\n")
                "/dl/v0.0.3/xyzcar-0.0.3.apk" -> MockResponse().setChunkedBody(Buffer().write(apk), 32 * 1024)
                else -> MockResponse().setResponseCode(404)
            }
        }
        val updates = mutableListOf<Updater.DownloadProgress>()
        val f = updater().downloadWithProgress(Updater.Release("v0.0.3", "")) { updates += it }
        assertEquals(sha, Updater.sha256(f))
        assertTrue("Expected multiple indeterminate progress callbacks", updates.size >= 2)
        assertTrue("All chunked callbacks should report null fraction", updates.all { it.fraction == null })
        assertEquals(0L, updates.first().downloadedBytes)
        assertEquals(apk.size.toLong(), updates.last().downloadedBytes)

        val label = formatDownloadProgress(updates.last().fraction, updates.last().downloadedBytes)
        assertTrue("Expected MB label, got: $label", label.contains("MB"))
        assertFalse("Should not stall at 0%: $label", label.contains("0%"))
        assertEquals("45%", formatDownloadProgress(0.45f, 100L))
        assertEquals("正在连接…", formatDownloadProgress(null, 0L))
        assertEquals("已下载 2.0 MB", formatDownloadProgress(null, 2L * 1024 * 1024))
    }

    @Test fun updateStateSkipAndBadgeRules() {
        val rel = Updater.Release("v0.2.0", "notes")
        val fakeApk = File(dir, "xyzcar-0.2.0.apk")

        assertNull(UpdateState.Idle.skippableRelease())
        assertNull(UpdateState.Checking.skippableRelease())
        assertNull(UpdateState.Latest.skippableRelease())
        assertNull(UpdateState.Downloading(rel, null, 0L).skippableRelease())
        assertNull(UpdateState.Failed("检查失败", null).skippableRelease())

        assertEquals(rel, UpdateState.Available(rel).skippableRelease())
        assertEquals(rel, UpdateState.Ready(rel, fakeApk).skippableRelease())
        assertEquals(rel, UpdateState.Failed("下载超时", rel).skippableRelease())

        assertFalse(UpdateState.Idle.hasBadge)
        assertFalse(UpdateState.Checking.hasBadge)
        assertFalse(UpdateState.Latest.hasBadge)
        assertFalse(UpdateState.Downloading(rel, 0.5f, 1024L).hasBadge)
        assertFalse(UpdateState.Failed("下载超时", rel).hasBadge)
        assertTrue(UpdateState.Available(rel).hasBadge)
        assertTrue(UpdateState.Ready(rel, fakeApk).hasBadge)
    }

    @Test fun fileManagerFallbackMessageCoversSavedCopiesAndUsbHint() {
        val withCopy = fileManagerFallbackMessage(listOf("下载/xyzcar/xyzcar-0.2.0.apk"))
        assertTrue(withCopy.contains("无法打开文件管理"))
        assertTrue(withCopy.contains("下载/xyzcar/xyzcar-0.2.0.apk"))
        assertTrue(withCopy.contains("U 盘"))

        val withoutCopy = fileManagerFallbackMessage(emptyList())
        assertNotNull(withoutCopy)
        assertTrue(withoutCopy.contains("无法打开文件管理"))
        assertTrue(withoutCopy.contains("U 盘"))
    }

    @Test fun skipDuringAsyncFallbackCopyDoesNotReviveReadyStateOrBadge() = runBlocking {
        val rel = Updater.Release("v0.2.0", "notes")
        val fakeApk = File(dir, "xyzcar-0.2.0.apk")
        val ready = UpdateState.Ready(rel, fakeApk)
        var state: UpdateState = ready
        val messages = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val started = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)

        try {
            val copier = FallbackInstallCopier(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                getState = { state },
                setState = { state = it },
                onMessage = { messages += it },
            )
            val job = copier.startCopy(ready) {
                started.countDown()
                allowFinish.await(5, TimeUnit.SECONDS)
                listOf("下载/xyzcar/xyzcar-0.2.0.apk")
            }
            assertNotNull(job)
            assertTrue("Fallback copy should start", started.await(5, TimeUnit.SECONDS))
            assertTrue(copier.isCopying)

            // 用户在后台复制期间点击「跳过此版本」
            copier.invalidate()
            state = UpdateState.Idle
            assertFalse(copier.isCopying)

            // 放行阻塞 I/O，等待协程彻底收尾
            allowFinish.countDown()
            job!!.join()

            assertEquals(UpdateState.Idle, state)
            assertFalse(state.hasBadge)
            assertTrue("Skipped update should not emit stale fallback snackbar: $messages", messages.isEmpty())
        } finally {
            allowFinish.countDown()
            scope.cancel()
        }
    }

    @Test fun repeatedInstallTapsDuringFallbackCopyDoNotRunConcurrentCopies() = runBlocking {
        val rel = Updater.Release("v0.2.0", "notes")
        val fakeApk = File(dir, "xyzcar-0.2.0.apk")
        val ready = UpdateState.Ready(rel, fakeApk)
        var state: UpdateState = ready
        val messages = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val started = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val copyCalls = AtomicInteger(0)

        try {
            val copier = FallbackInstallCopier(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                getState = { state },
                setState = { state = it },
                onMessage = { messages += it },
            )
            val first = copier.startCopy(ready) {
                copyCalls.incrementAndGet()
                started.countDown()
                allowFinish.await(5, TimeUnit.SECONDS)
                listOf("下载/xyzcar/xyzcar-0.2.0.apk")
            }
            assertNotNull(first)
            assertTrue(started.await(5, TimeUnit.SECONDS))

            // 重复点击安装不应启动第二个并发复制任务
            val second = copier.startCopy(ready) {
                copyCalls.incrementAndGet()
                listOf("下载/xyzcar/duplicate.apk")
            }
            assertNull(second)

            allowFinish.countDown()
            first!!.join()

            assertEquals(1, copyCalls.get())
            assertFalse(copier.isCopying)
            assertEquals(ready.copy(copies = listOf("下载/xyzcar/xyzcar-0.2.0.apk"), directFailed = true), state)
            assertEquals(1, messages.size)
            assertTrue(messages.first().contains("已保存到下载目录"))
        } finally {
            allowFinish.countDown()
            scope.cancel()
        }
    }
}
