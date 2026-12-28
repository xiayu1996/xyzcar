package com.ryan.xyzcar

import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.ExitLog
import com.ryan.xyzcar.data.RunState
import com.ryan.xyzcar.data.StackText
import com.ryan.xyzcar.data.Tombstone
import com.ryan.xyzcar.data.api.XyzParser
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val original = Thread.getDefaultUncaughtExceptionHandler()

    @After fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original)
        DebugLog.initForTest(null)
    }

    private val deep = buildString {
        append("thread=main\nstate=v1 fg\njava.lang.RuntimeException: outer\n")
        repeat(150) { append("\tat androidx.compose.Foo$it(Foo.kt:$it)\n") }
        append("\tat com.ryan.xyzcar.ui.MainLayoutKt.MainLayout(MainLayout.kt:88)\n")
        append("Caused by: java.lang.IllegalStateException: root cause\n")
        repeat(30) { append("\tat java.util.Bar$it(Bar.java:$it)\n") }
        append("\tat com.ryan.xyzcar.data.LocalStore.read(LocalStore.kt:42)\n\t... 9 more\n")
    }

    @Test fun trimKeepsEveryCauseAndOwnFrames() {
        val out = StackText.trim(deep.lineSequence())
        assertTrue(out, out.contains("Caused by: java.lang.IllegalStateException: root cause"))
        assertTrue(out.contains("MainLayout.kt:88"))
        assertTrue(out.contains("LocalStore.kt:42"))
        assertTrue("too long: ${out.lines().size}", out.lines().size < 40)
    }

    @Test fun headlinePointsAtRootCauseInOwnCode() {
        assertEquals("IllegalStateException: root cause @ LocalStore.kt:42", StackText.headline(deep))
        assertEquals("IllegalStateException @ LocalStore.kt:42", StackText.headline(deep, withMessage = false))
        assertNull(StackText.headline("no stack here"))
    }

    @Test fun summaryFitsSystemLimit() {
        val s = RunState.format("v0.1.9", 5000, true, "buffering", "player:Transcript" + "x".repeat(80), "heap=180/256 native=120 free=4000")
        assertTrue(s.length <= 128)
        assertTrue(s.startsWith("v0.1.9 up=5000m fg player=buffering"))
        assertEquals("播放中 · 在后台", ExitLog.stateLabel(RunState.format("v1", 1, false, "playing", "queue", "heap=1/2")))
    }

    @Test fun onlyRealProblemsCountAsAbnormal() {
        val bgPlaying = "v1 up=3m bg player=playing page=queue"
        assertTrue(ExitLog.isAbnormal(4, 400, ""))
        assertTrue(ExitLog.isAbnormal(3, 125, bgPlaying))
        assertFalse("idle background reclaim is normal", ExitLog.isAbnormal(3, 400, ""))
        assertTrue(ExitLog.isAbnormal(10, 125, bgPlaying))
        assertFalse(ExitLog.isAbnormal(10, 400, "v1 up=3m bg player=paused page=queue"))
        assertFalse(ExitLog.isAbnormal(16, 100, bgPlaying))
    }

    private class Proto {
        val out = ByteArrayOutputStream()
        fun varint(v: Long): Proto = apply {
            var x = v
            while (x and 0x7fL.inv() != 0L) { out.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }
            out.write(x.toInt())
        }
        fun num(no: Int, v: Long) = varint((no shl 3).toLong()).varint(v)
        fun bytes(no: Int, b: ByteArray) = varint(((no shl 3) or 2).toLong()).varint(b.size.toLong()).apply { out.write(b) }
        fun str(no: Int, s: String) = bytes(no, s.toByteArray())
        fun msg(no: Int, f: Proto.() -> Unit) = bytes(no, Proto().apply(f).out.toByteArray())
    }

    @Test fun tombstoneShowsSignalAndCrashingThreadOnly() {
        val raw = Proto().apply {
            num(5, 1000); num(6, 1234)
            msg(10) { num(1, 11); str(2, "SIGSEGV"); num(3, 1); str(4, "SEGV_MAPERR"); num(9, 0x7fffffffff) }
            str(14, "abort here")
            msg(16) { num(1, 1000); msg(2) { num(1, 1000); str(2, "main") } }
            msg(16) {
                num(1, 1234)
                msg(2) {
                    num(1, 1234); str(2, "RenderThread")
                    msg(4) { num(1, 0xabc); str(4, "Canvas::draw"); str(6, "/system/lib64/libhwui.so") }
                }
            }
            str(18, "log buffer noise")
        }.out.toByteArray()
        assertEquals(
            "signal=SIGSEGV SEGV_MAPERR thread=RenderThread abort=\"abort here\"\n  #0 libhwui.so pc=abc Canvas::draw",
            Tombstone.summarize(raw),
        )
    }

    @Test fun guardLogsExceptionsButLetsErrorsCrash() = runBlocking {
        val log = tmp.newFile("debug.log")
        DebugLog.initForTest(log)
        var crashed: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashed = e }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CrashLog.guard("test"))
        joinAll(scope.launch { throw IllegalStateException("token=SECRET123 boom") })
        assertNull(crashed)
        val text = DebugLog.read()
        assertTrue(text, text.contains("where=test") && text.contains("IllegalStateException"))
        assertFalse(text, text.contains("SECRET123"))
        joinAll(scope.launch { throw OutOfMemoryError("full") })
        assertTrue(crashed is OutOfMemoryError)
    }

    @Test fun repeatedServerItemsAreDropped() {
        val r = Json.parseToJsonElement(
            """{"data":[
              {"type":"PODCAST","pid":"p1","title":"a"},{"type":"PODCAST","pid":"p1","title":"a"},
              {"type":"EPISODE","eid":"e1","title":"x","podcast":{"pid":"p1","title":"a"}},
              {"type":"EPISODE","eid":"e1","title":"x","podcast":{"pid":"p1","title":"a"}}]}""",
        ).jsonObject
        val s = XyzParser.parseSearch(r)
        assertEquals(listOf("p1"), s.podcasts.map { it.pid })
        assertEquals(listOf("e1"), s.episodes.map { it.eid })
        val m = Json.parseToJsonElement("""{"title":"t","target":[{"podcast":{"pid":"p1"}},{"podcast":{"pid":"p1"}}]}""").jsonObject
        assertEquals(1, XyzParser.parseModule(m)?.podcasts?.size)
    }
}
