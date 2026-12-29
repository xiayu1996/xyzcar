package com.ryan.xyzcar

import com.ryan.xyzcar.data.BydBridge.musicRestoreTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicRestoreTest {
    private val self = "com.ryan.xyzcar"

    @Test fun restoresWhatWasThereBefore() = assertEquals("com.netease.cloudmusic", musicRestoreTarget(self, self, "com.netease.cloudmusic"))

    @Test fun fallsBackToMediaCenter() {
        assertEquals("com.byd.mediacenter", musicRestoreTarget(self, self, ""))
        assertEquals("com.byd.mediacenter", musicRestoreTarget(self, self, self))
    }

    @Test fun keepsLaterUserChoice() {
        assertNull(musicRestoreTarget("com.netease.cloudmusic", self, "com.byd.mediacenter"))
        assertNull(musicRestoreTarget("", self, "com.byd.mediacenter"))
    }
}
