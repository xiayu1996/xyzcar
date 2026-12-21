package com.ryan.xyzcar

import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.ui.screens.episodePlayButtonLabel
import com.ryan.xyzcar.ui.screens.episodeShownotesPhase
import com.ryan.xyzcar.ui.screens.guardEpisodeSeek
import com.ryan.xyzcar.ui.screens.showInlineShownotesRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeScreenTest {

    private val baseEpisode = Episode(
        eid = "ep-1",
        pid = "pod-1",
        title = "测试单集",
        podcastTitle = "测试节目",
        durationSec = 3600,
        shownotes = "<p>00:00 开场</p><p>02:00 主题讨论</p>",
        color = ThemeColor(original = "#3A7BD5", light = "#6CA8F1", dark = "#1E3A5F"),
    )

    @Test fun shownotesPhaseTransitionsCoverLoadingErrorEmptyAndContent() {
        assertEquals(0, episodeShownotesPhase(hasText = false, loading = true, hasError = false))
        assertEquals(0, episodeShownotesPhase(hasText = false, loading = true, hasError = true))
        assertEquals(1, episodeShownotesPhase(hasText = false, loading = false, hasError = true))
        assertEquals(2, episodeShownotesPhase(hasText = false, loading = false, hasError = false))
        assertEquals(2, episodeShownotesPhase(hasText = true, loading = true, hasError = false))
        assertEquals(2, episodeShownotesPhase(hasText = true, loading = false, hasError = true))
        assertEquals(2, episodeShownotesPhase(hasText = true, loading = false, hasError = false))
    }

    @Test fun showInlineShownotesRetryCoversHasTextLoadingAndError() {
        assertTrue(showInlineShownotesRetry(hasText = true, loading = false, hasError = true))
        assertFalse(showInlineShownotesRetry(hasText = true, loading = true, hasError = true))
        assertFalse(showInlineShownotesRetry(hasText = true, loading = false, hasError = false))
        assertFalse(showInlineShownotesRetry(hasText = false, loading = false, hasError = true))
        assertFalse(showInlineShownotesRetry(hasText = false, loading = true, hasError = false))
    }

    @Test fun playButtonLabelHandlesPaidPlayingContinueAndPlay() {
        val paid = baseEpisode.copy(paid = true, progressSec = 120)
        assertEquals("付费单集 · 暂不支持播放", episodePlayButtonLabel(paid, playingEid = paid.eid))
        assertEquals("付费单集 · 暂不支持播放", episodePlayButtonLabel(paid, playingEid = null))

        val fresh = baseEpisode.copy(progressSec = 0)
        assertEquals("播放", episodePlayButtonLabel(fresh, playingEid = null))
        assertEquals("播放", episodePlayButtonLabel(fresh, playingEid = "other-ep"))
        assertEquals("暂停", episodePlayButtonLabel(fresh, playingEid = fresh.eid))

        val inProgress = baseEpisode.copy(progressSec = 300)
        assertEquals("继续播放", episodePlayButtonLabel(inProgress, playingEid = null))
        assertEquals("暂停", episodePlayButtonLabel(inProgress, playingEid = inProgress.eid))
    }

    @Test fun guardEpisodeSeekBlocksPaidEpisodesAndForwardsUnpaid() {
        val seekCalls = mutableListOf<Long>()
        val paidSeek = guardEpisodeSeek(paid = true) { seekCalls += it }
        paidSeek(120_000L)
        paidSeek(0L)
        assertEquals(emptyList<Long>(), seekCalls)

        val unpaidSeek = guardEpisodeSeek(paid = false) { seekCalls += it }
        unpaidSeek(120_000L)
        assertEquals(listOf(120_000L), seekCalls)
    }
}
