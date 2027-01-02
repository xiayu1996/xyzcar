package com.ryan.xyzcar.probe

import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.ryan.xyzcar.mapbar.MapBarProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** 在真机上确认组件能代为登记播放信息并转回操作；要先装好同签名的组件，见 docs/development.md */
class MapBarTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private val bar = MapBar(ctx)
    private val events = CopyOnWriteArrayList<String>()

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 8000
        while (!ok()) {
            assertTrue("timeout: $what, events=$events, sessions=${sessions().map { it.packageName to it.playbackState?.state }}", SystemClock.elapsedRealtime() < end)
            SystemClock.sleep(100)
        }
    }

    private fun sessions(): List<MediaController> = ctx.getSystemService(MediaSessionManager::class.java).getActiveSessions(null)
    private fun component() = sessions().firstOrNull { it.packageName == MapBarProtocol.PKG }
    private fun state() = component()?.playbackState?.state

    @After fun tearDown() {
        bar.close()
        ToneService.stop(ctx)
    }

    @Test fun componentShowsAndForwards() {
        ins.uiAutomation.adoptShellPermissionIdentity("android.permission.MEDIA_CONTENT_CONTROL")
        ins.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertEquals(Identity.State.COMPONENT, Identity.COSMOS.state(ctx))
        assertTrue(!MapBar.outdated(ctx))
        ins.runOnMainSync { Probe.listener = { events += "${it.channel}.${it.action}" } }
        ToneService.start(ctx, play = true)
        waitFor("tone") { ToneService.current?.playing == true }
        assertEquals("ok", bar.open(6000))
        for (m in MapBar.Mode.entries) {
            bar.use(m)
            waitFor("$m shows") { state() == PlaybackState.STATE_PLAYING && component()?.metadata?.getString("android.media.metadata.TITLE") == MapBar.TITLE }
            waitFor("$m host session") { sessions().any { it.packageName == ctx.packageName } == m.host }

            component()!!.transportControls.skipToNext()
            waitFor("$m next") { "comp.next" in events }
            component()!!.transportControls.pause()
            waitFor("$m pause") { ToneService.current?.playing == false && state() == PlaybackState.STATE_PAUSED }
            component()!!.transportControls.play()
            waitFor("$m play") { ToneService.current?.playing == true && state() == PlaybackState.STATE_PLAYING }
            events.clear()
        }
        // 系统自己的暂停（等同方向盘）改变了状态，组件也要跟着变
        ins.runOnMainSync { ToneService.current?.setPlaying(false) }
        waitFor("host pause mirrored") { state() == PlaybackState.STATE_PAUSED }
        bar.close()
        waitFor("removed after disconnect") { component() == null }
    }
}
