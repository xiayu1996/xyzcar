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
}
