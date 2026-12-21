package com.ryan.xyzcar

import com.ryan.xyzcar.data.PublicFiles
import com.ryan.xyzcar.data.Updater
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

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
}
