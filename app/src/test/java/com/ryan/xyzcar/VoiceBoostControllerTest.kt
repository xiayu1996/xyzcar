package com.ryan.xyzcar

import androidx.media3.common.C
import com.ryan.xyzcar.player.PlaybackService
import com.ryan.xyzcar.player.VoiceBoostController
import com.ryan.xyzcar.player.VoiceBoostHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceBoostControllerTest {

    private class FakeHandle(
        val sessionId: Int,
        private val failOnSetGain: Boolean = false,
        private val failOnEnable: Boolean = false,
    ) : VoiceBoostHandle {
        var gainMb: Int? = null
        var active: Boolean = false
        var released: Boolean = false
        val enabledHistory = mutableListOf<Boolean>()

        override fun setTargetGain(gainMb: Int) {
            if (failOnSetGain) throw RuntimeException("HAL setTargetGain unsupported")
            this.gainMb = gainMb
        }

        override fun setEnabled(enabled: Boolean) {
            if (failOnEnable && enabled) throw RuntimeException("HAL enable unsupported")
            this.active = enabled
            enabledHistory += enabled
        }

        override fun release() {
            released = true
        }
    }

    @Test
    fun attachReattachDisableAndReleaseLifecycle() {
        val created = mutableListOf<FakeHandle>()
        val controller = VoiceBoostController { sid ->
            FakeHandle(sid).also { created += it }
        }

        // Unset or non-positive session IDs are safe no-ops
        controller.update(enabled = true, sessionId = C.AUDIO_SESSION_ID_UNSET)
        controller.update(enabled = true, sessionId = -1)
        assertTrue(created.isEmpty())
        assertFalse(controller.isAttached)

        // Enabling on a valid session attaches with default 600 mB gain
        controller.update(enabled = true, sessionId = 42)
        assertEquals(1, created.size)
        assertTrue(controller.isAttached)
        assertEquals(42, controller.sessionId)
        assertEquals(PlaybackService.VOICE_BOOST_GAIN_MB, created[0].gainMb)
        assertTrue(created[0].active)
        assertFalse(created[0].released)

        // Updating with the same session does not recreate the effect
        controller.update(enabled = true, sessionId = 42)
        assertEquals(1, created.size)

        // Changing session ID releases the old handle and attaches to the new session
        controller.update(enabled = true, sessionId = 99)
        assertEquals(2, created.size)
        assertTrue(created[0].released)
        assertFalse(created[0].active)
        assertEquals(99, controller.sessionId)
        assertTrue(created[1].active)
        assertFalse(created[1].released)

        // Disabling releases the active handle cleanly
        controller.update(enabled = false, sessionId = 99)
        assertFalse(controller.isAttached)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, controller.sessionId)
        assertTrue(created[1].released)
        assertFalse(created[1].active)

        // Idempotent release on destroy
        controller.release()
        assertFalse(controller.isAttached)
    }

    @Test
    fun unsupportedHalDegradesSafelyWithoutLeakingHandle() {
        // Constructor failure
        val ctorFail = VoiceBoostController { throw UnsupportedOperationException("No LoudnessEnhancer") }
        ctorFail.update(enabled = true, sessionId = 7)
        assertFalse(ctorFail.isAttached)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, ctorFail.sessionId)

        // setTargetGain failure releases partially created handle
        var partialGainHandle: FakeHandle? = null
        val gainFail = VoiceBoostController { sid ->
            FakeHandle(sid, failOnSetGain = true).also { partialGainHandle = it }
        }
        gainFail.update(enabled = true, sessionId = 8)
        assertFalse(gainFail.isAttached)
        assertTrue(partialGainHandle!!.released)

        // setEnabled failure releases partially created handle
        var partialEnableHandle: FakeHandle? = null
        val enableFail = VoiceBoostController { sid ->
            FakeHandle(sid, failOnEnable = true).also { partialEnableHandle = it }
        }
        enableFail.update(enabled = true, sessionId = 9)
        assertFalse(enableFail.isAttached)
        assertTrue(partialEnableHandle!!.released)
    }
}
