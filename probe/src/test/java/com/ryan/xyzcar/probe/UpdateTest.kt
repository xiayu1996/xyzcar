package com.ryan.xyzcar.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTest {
    @Test fun picksNewestProbeTagAndIgnoresMainApp() {
        val list = """[{"tag_name":"v9.9.9"},{"tag_name": "probe-v0.1.9","body":"\"tag_name\":\"probe-v8.0.0\""},{"tag_name":"probe-v0.1.10"},{"tag_name":"probe-v0.2.0-rc1"}]"""
        assertEquals("0.1.10", Update.newest(list))
        assertNull(Update.newest("""[{"tag_name":"v0.1.9"}]"""))
        assertNull(Update.newest("""{"message":"404"}"""))
    }

    /** Gitee 接口的真实返回格式 */
    @Test fun findsGiteeAttachments() {
        assertEquals("1530996", Update.releaseId("""{"id":1530996,"tag_name":"probe-v0.1.3","author":{"id":1}}"""))
        assertNull(Update.releaseId("""{"message":"404"}"""))
        val list = """[{"id":11,"name":"xyzcar-probe-0.1.3.apk","size":1,"uploader":{"id":5,"login":"x","name":"y"}},{"id":12,"name":"xyzcar-probe-0.1.3.apk.sha256"},{"id":13,"name":"xyzcar-probe-cosmos-0.1.3.apk"}]"""
        assertEquals("11", Update.attachmentId(list, "xyzcar-probe-0.1.3.apk"))
        assertEquals("12", Update.attachmentId(list, "xyzcar-probe-0.1.3.apk.sha256"))
        assertEquals("13", Update.attachmentId(list, Identity.COSMOS.fileName("0.1.3")))
        assertNull(Update.attachmentId(list, "other.apk"))
    }

    @Test fun identitiesMatchTheBuildScript() {
        val gradle = java.io.File("build.gradle.kts").readText()
        val built = Regex("\"(\\w+)\" to \\(\"([\\w.]+)\"").findAll(gradle).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals(Identity.entries.map { it.key to it.pkg }, built)
    }

    @Test fun identityTestIsOnlyOfferedByTheMainToolOnByd() {
        assertTrue(HandsOn.IDENTITY in HandsOn.available(Brand.BYD, ""))
        assertTrue(HandsOn.IDENTITY !in HandsOn.available(Brand.BYD, "luna"))
        assertTrue(HandsOn.IDENTITY !in HandsOn.available(Brand.OTHER, ""))
    }

    @Test fun commandShapeTellsWhereTheNameWentWithoutTheWords() {
        val v = mapOf("artist" to BydVoice.SAMPLE, "song" to "听谈公园", "tag" to "别的字", "album" to "", "isLocal" to "false", "source" to "12")
        assertEquals("artist=+song~+tag?+isLocal:false+source:12", BydVoice.shape(v.keys.toList()) { v.getValue(it) })
        assertEquals("empty", BydVoice.shape(listOf("song")) { "" })
    }

    @Test fun cardIsJudgedByTitleOnly() {
        assertEquals("self", BydMedia.judge(listOf("", "测试声音")))
        assertEquals("other", BydMedia.judge(listOf("别的歌")))
        assertEquals("blank", BydMedia.judge(listOf("", " ")))
        assertEquals("blank", BydMedia.judge(emptyList()))
    }

    @Test fun comparesByNumber() {
        assertTrue(Update.compare("0.1.10", "0.1.9") > 0)
        assertTrue(Update.compare("1.0.0", "0.9.9") > 0)
        assertEquals(0, Update.compare("0.1.1", "0.1.1"))
    }

    @Test fun readsChecksum() {
        val h = Update.sha256("a".toByteArray())
        assertEquals("ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb", h)
        assertEquals(h, Update.parseSha("${h.uppercase()}  xyzcar-probe-0.1.1.apk\n"))
        assertNull(Update.parseSha("<html>404</html>"))
    }

    @Test fun componentMatchesItsBuildFile() {
        val f = listOf("../mapbar/build.gradle.kts", "mapbar/build.gradle.kts").map { java.io.File(it) }.first { it.isFile }.readText()
        assertEquals(com.ryan.xyzcar.mapbar.MapBarProtocol.VERSION.toString(), Regex("versionCode = (\\d+)").find(f)?.groupValues?.get(1))
        assertEquals(com.ryan.xyzcar.mapbar.MapBarProtocol.PKG, Regex("applicationId = \"(.+)\"").find(f)?.groupValues?.get(1))
        assertEquals(Identity.COSMOS.pkg, com.ryan.xyzcar.mapbar.MapBarProtocol.PKG)
    }
}
