package com.ryan.xyzcar

import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.NextPicker
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.player.AutoNext
import com.ryan.xyzcar.player.PlayerUi
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.components.AutoNextBanner
import com.ryan.xyzcar.ui.components.FullPlayer
import com.ryan.xyzcar.ui.components.MiniPlayer
import com.ryan.xyzcar.ui.components.PlayerActions
import com.ryan.xyzcar.ui.components.PlayerControls
import com.ryan.xyzcar.ui.components.PlayerPane
import com.ryan.xyzcar.ui.components.TranscriptLines
import com.ryan.xyzcar.ui.components.TranscriptUi
import com.ryan.xyzcar.ui.components.currentLine
import com.ryan.xyzcar.ui.screens.EpisodeShownotesSection
import com.ryan.xyzcar.ui.screens.RetainedEpisodeProgress
import com.ryan.xyzcar.ui.screens.RetainedProgress
import com.ryan.xyzcar.ui.screens.Shownotes
import com.ryan.xyzcar.ui.screens.rememberEpisodeProgress
import com.ryan.xyzcar.ui.screens.rememberRelevantProgress
import com.ryan.xyzcar.ui.theme.ThemeMode
import com.ryan.xyzcar.ui.theme.XyzCarTheme
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Verifies that 500ms positionMs ticks during playback do not recompose parent player layouts,
 * TranscriptLines (within the same line), or EpisodeScreen Shownotes.
 */
class PositionMsRecompositionTest {
    private val noopHandler = object : SnapshotHandler {
        override fun close() = Unit
        override fun newFrameHandler(snapshot: Snapshot, frameCount: Int, fps: Int): SnapshotHandler.FrameHandler {
            val type = SnapshotHandler.FrameHandler::class.java
            return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, _ -> null } as SnapshotHandler.FrameHandler
        }
    }

    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_C.copy(
            screenWidth = 1280,
            screenHeight = 720,
            density = Density.MEDIUM,
            orientation = ScreenOrientation.LANDSCAPE,
            softButtons = false,
        ),
        snapshotHandler = noopHandler,
    )

    private val sampleEpisode = Episode(
        eid = "ep-recomp-1",
        pid = "pod-1",
        title = "Recomposition Isolation Episode",
        podcastTitle = "Tech Podcast",
        durationSec = 3600,
        shownotes = "<p>00:00 Intro</p><p>01:00 Deep Dive</p><p>10:00 Wrap Up</p>",
        color = ThemeColor(original = "#3A7BD5", light = "#6CA8F1", dark = "#1E3A5F"),
    )

    private val sampleNextEpisode = Episode(
        eid = "ep-recomp-2",
        pid = "pod-1",
        title = "Next Episode",
        podcastTitle = "Tech Podcast",
        durationSec = 1800,
    )

    private val sampleChapters = ShownotesParser.chapters(sampleEpisode.shownotes)

    private val sampleLines = listOf(
        TranscriptLine(startMs = 0L, text = "First transcript line"),
        TranscriptLine(startMs = 20_000L, text = "Second transcript line"),
        TranscriptLine(startMs = 40_000L, text = "Third transcript line"),
    )

    private val noopActions = PlayerActions({}, {}, {}, {}, {}, {}, {})

    @Test fun positionTicksDoNotRecomposeParentsOrShownotes() {
        val initialUi = PlayerUi(
            episode = sampleEpisode,
            isPlaying = true,
            positionMs = 10_000L,
            durationMs = 3_600_000L,
            speed = 1f,
            connected = true,
        )
        val playerFlow = MutableStateFlow(initialUi)
        val currentEidFlow = MutableStateFlow<String?>(sampleEpisode.eid)

        var miniPlayerRecompositions = 0
        var autoNextRecompositions = 0
        var fullPlayerRecompositions = 0
        var playerControlsRecompositions = 0
        var transcriptLinesRecompositions = 0
        var shownotesRecompositions = 0
        var leafPositionReads = 0
        var ticksEmitted = 0

        val prevPlan = AutoNext.plan.value
        val prevCancelled = AutoNext.cancelledAfter.value
        val prevStarted = AutoNext.started.value
        AutoNext.plan.value = AutoNext.Plan(
            afterEid = sampleEpisode.eid,
            next = sampleNextEpisode,
            reason = NextPicker.Reason.Continue,
        )
        AutoNext.cancelledAfter.value = null
        AutoNext.started.value = null

        try {
            val view = ComposeView(paparazzi.context)
            view.setContent {
                val player = playerFlow.collectAsState()
                val discretePlayer = remember { derivedStateOf { player.value.copy(positionMs = 0L) } }
                val positionMsState = remember { derivedStateOf { player.value.positionMs } }
                val countingProvider = remember {
                    {
                        leafPositionReads++
                        positionMsState.value
                    }
                }
                val transcriptUi = remember { TranscriptUi.Ready(sampleLines) }
                val onSeek = remember { { _: Long -> } }
                val onOpen = remember { { _: String -> } }

                LaunchedEffect(Unit) {
                    repeat(2) { withFrameNanos { } }
                    for (tick in 1..10) {
                        playerFlow.value = initialUi.copy(positionMs = 10_000L + tick * 500L)
                        ticksEmitted++
                        repeat(2) { withFrameNanos { } }
                    }
                }

                XyzCarTheme(ThemeMode.Light) {
                    Column(Modifier.fillMaxSize()) {
                        CountedScope(onRecompose = { autoNextRecompositions++ }) {
                            AutoNextBanner(
                                state = discretePlayer.value,
                                queueSize = 0,
                                onCancel = {},
                                onSwap = {},
                                positionMsProvider = countingProvider,
                            )
                        }
                        CountedScope(onRecompose = { miniPlayerRecompositions++ }) {
                            MiniPlayer(
                                state = discretePlayer.value,
                                queueSize = 0,
                                a = noopActions,
                                positionMsProvider = countingProvider,
                            )
                        }
                        CountedScope(onRecompose = { playerControlsRecompositions++ }) {
                            PlayerControls(
                                state = discretePlayer.value,
                                accent = Color(0xFF56BBE8),
                                chapters = sampleChapters,
                                a = noopActions,
                                modifier = Modifier.fillMaxWidth(),
                                positionMs = positionMsState,
                            )
                        }
                        CountedScope(onRecompose = { transcriptLinesRecompositions++ }) {
                            TranscriptLines(
                                lines = sampleLines,
                                positionMs = positionMsState,
                                accent = Color(0xFF56BBE8),
                                sizeLevel = 1,
                                onSeek = {},
                                onCycleSize = {},
                            )
                        }
                        CountedScope(onRecompose = { shownotesRecompositions++ }) {
                            Shownotes(
                                ep = sampleEpisode,
                                currentEidFlow = currentEidFlow,
                                playerStateFlow = playerFlow,
                                onSeek = onSeek,
                                onOpenPodcast = onOpen,
                                onOpenEpisode = onOpen,
                            )
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            CountedScope(onRecompose = { fullPlayerRecompositions++ }) {
                                FullPlayer(
                                    state = discretePlayer.value,
                                    a = noopActions,
                                    pane = PlayerPane.Transcript,
                                    transcript = transcriptUi,
                                    positionMs = positionMsState,
                                )
                            }
                        }
                    }
                }
            }

            paparazzi.gif(view, "recomp_ticks", 0, 1500, 20)

            assertEquals("Expected all 10 position ticks to be emitted", 10, ticksEmitted)
            assertEquals("AutoNextBanner should have 0 extra recompositions", 1, autoNextRecompositions)
            assertEquals("MiniPlayer should have 0 extra recompositions", 1, miniPlayerRecompositions)
            assertEquals("FullPlayer should have 0 extra recompositions", 1, fullPlayerRecompositions)
            assertEquals("PlayerControls should have 0 extra recompositions", 1, playerControlsRecompositions)
            assertEquals("TranscriptLines should have 0 extra recompositions within same line", 1, transcriptLinesRecompositions)
            assertEquals("EpisodeScreen Shownotes should have 0 extra recompositions", 1, shownotesRecompositions)
            assertTrue("Leaf scopes should read advancing positionMs across ticks (reads=$leafPositionReads)", leafPositionReads >= 10)
        } finally {
            AutoNext.plan.value = prevPlan
            AutoNext.cancelledAfter.value = prevCancelled
            AutoNext.started.value = prevStarted
        }
    }

    @Test fun transcriptLinesRecomposesOnceOnLineBoundaryAndUpdatesActiveRow() {
        val posState = mutableLongStateOf(10_000L)
        var derivedLineRecompositions = 0
        var transcriptWrapperRecompositions = 0
        val observedActiveIndices = mutableListOf<Int>()

        val view = ComposeView(paparazzi.context)
        view.setContent {
            LaunchedEffect(Unit) {
                repeat(2) { withFrameNanos { } }
                // 10 ticks within line 0 (startMs = 0L..20_000L)
                for (tick in 1..10) {
                    posState.longValue = 10_000L + tick * 500L
                    repeat(2) { withFrameNanos { } }
                }
                // Cross into line 1 (startMs = 20_000L)
                posState.longValue = 25_000L
                repeat(2) { withFrameNanos { } }
                // Additional ticks within line 1
                posState.longValue = 25_500L
                repeat(2) { withFrameNanos { } }
                posState.longValue = 26_000L
                repeat(2) { withFrameNanos { } }
            }

            XyzCarTheme(ThemeMode.Light) {
                Column {
                    ActiveLineObserver(
                        lines = sampleLines,
                        positionMs = posState,
                        onObserve = { idx ->
                            derivedLineRecompositions++
                            observedActiveIndices += idx
                        },
                    )
                    CountedScope(onRecompose = { transcriptWrapperRecompositions++ }) {
                        TranscriptLines(
                            lines = sampleLines,
                            positionMs = posState,
                            accent = Color(0xFF56BBE8),
                            sizeLevel = 1,
                            onSeek = {},
                            onCycleSize = {},
                        )
                    }
                }
            }
        }

        paparazzi.gif(view, "transcript_line_change", 0, 1800, 20)

        // Initial composition (line 0) + exactly 1 recomposition when crossing into line 1
        assertEquals("Expected exactly 1 recomposition on line boundary", 2, derivedLineRecompositions)
        assertEquals("Active transcript row should advance from 0 to 1", listOf(0, 1), observedActiveIndices)
        assertEquals("Parent wrapper passing State<Long> should not recompose on ticks", 1, transcriptWrapperRecompositions)
    }

    @Test fun regressionGuardUnfilteredPlayerUiAndByValuePositionMsRecomposeTenTimes() {
        val initialUi = PlayerUi(
            episode = sampleEpisode,
            isPlaying = true,
            positionMs = 10_000L,
            durationMs = 3_600_000L,
            speed = 1f,
            connected = true,
        )
        val playerFlow = MutableStateFlow(initialUi)
        var unfilteredPlayerRecompositions = 0
        var byValuePositionRecompositions = 0

        val view = ComposeView(paparazzi.context)
        view.setContent {
            val player = playerFlow.collectAsState()
            LaunchedEffect(Unit) {
                repeat(2) { withFrameNanos { } }
                for (tick in 1..10) {
                    playerFlow.value = initialUi.copy(positionMs = 10_000L + tick * 500L)
                    repeat(2) { withFrameNanos { } }
                }
            }
            XyzCarTheme(ThemeMode.Light) {
                Column {
                    UnfilteredPlayerConsumer(player.value) { unfilteredPlayerRecompositions++ }
                    ByValuePositionConsumer(player.value.positionMs) { byValuePositionRecompositions++ }
                }
            }
        }

        paparazzi.gif(view, "recomp_regression_guard", 0, 1500, 20)

        assertEquals("Unfiltered PlayerUi must recompose on initial + 10 ticks", 11, unfilteredPlayerRecompositions)
        assertEquals("By-value positionMs must recompose on initial + 10 ticks", 11, byValuePositionRecompositions)
    }

    @Test fun shownotesChapterHighlightTransitionsFromStaticToLivePlayback() {
        val currentEidFlow = MutableStateFlow<String?>(null)
        val playerFlow = MutableStateFlow(
            PlayerUi(
                episode = sampleNextEpisode,
                isPlaying = false,
                positionMs = 0L,
                durationMs = 1_800_000L,
                connected = true,
            ),
        )
        val snapshots = mutableListOf<Set<String>>()

        val view = ComposeView(paparazzi.context)
        view.setContent {
            val onSeek = remember { { _: Long -> } }
            val onOpen = remember { { _: String -> } }

            LaunchedEffect(Unit) {
                // Phase 1: Static progress (ep is NOT currently playing, progressSec = 0 -> chapter 0 active)
                repeat(3) { withFrameNanos { } }
                snapshots += view.collectSelectedSemanticsTexts()

                // Phase 2: User starts playing this episode; positionMs State<Long> instance is replaced
                playerFlow.value = PlayerUi(
                    episode = sampleEpisode,
                    isPlaying = true,
                    positionMs = 5_000L,
                    durationMs = 3_600_000L,
                    connected = true,
                )
                currentEidFlow.value = sampleEpisode.eid
                repeat(3) { withFrameNanos { } }
                snapshots += view.collectSelectedSemanticsTexts()

                // Phase 3: Advance across chapter 1 boundary (01:00 = 60_000ms)
                playerFlow.value = playerFlow.value.copy(positionMs = 65_000L)
                repeat(3) { withFrameNanos { } }
                snapshots += view.collectSelectedSemanticsTexts()

                // Phase 4: Advance across chapter 2 boundary (10:00 = 600_000ms)
                playerFlow.value = playerFlow.value.copy(positionMs = 605_000L)
                repeat(3) { withFrameNanos { } }
                snapshots += view.collectSelectedSemanticsTexts()
            }

            XyzCarTheme(ThemeMode.Light) {
                Shownotes(
                    ep = sampleEpisode,
                    currentEidFlow = currentEidFlow,
                    playerStateFlow = playerFlow,
                    onSeek = onSeek,
                    onOpenPodcast = onOpen,
                    onOpenEpisode = onOpen,
                )
            }
        }

        paparazzi.gif(view, "shownotes_static_to_live", 0, 1500, 20)

        assertEquals("Expected 4 chapter highlight snapshots", 4, snapshots.size)

        // Active chapter row exposes SemanticsProperties.Selected = true
        // Phase 1 (static, 00:00): chapter 0 active
        assertTrue("Static: chapter 0 should be active", "Intro" in snapshots[0])
        assertFalse("Static: chapter 1 should be inactive", "Deep Dive" in snapshots[0])
        assertFalse("Static: chapter 2 should be inactive", "Wrap Up" in snapshots[0])

        // Phase 2 (live, 00:05): chapter 0 still active
        assertTrue("Live 00:05: chapter 0 should be active", "Intro" in snapshots[1])
        assertFalse("Live 00:05: chapter 1 should be inactive", "Deep Dive" in snapshots[1])

        // Phase 3 (live, 01:05): chapter 1 must become active
        assertFalse("Live 01:05: chapter 0 should become inactive", "Intro" in snapshots[2])
        assertTrue("Live 01:05: chapter 1 should become active", "Deep Dive" in snapshots[2])
        assertFalse("Live 01:05: chapter 2 should be inactive", "Wrap Up" in snapshots[2])

        // Phase 4 (live, 10:05): chapter 2 must become active
        assertFalse("Live 10:05: chapter 0 should be inactive", "Intro" in snapshots[3])
        assertFalse("Live 10:05: chapter 1 should become inactive", "Deep Dive" in snapshots[3])
        assertTrue("Live 10:05: chapter 2 should become active", "Wrap Up" in snapshots[3])
    }

    @Test fun miniPlayerUsesLivePositionProviderWhenNotInErrorAndShowsErrorWhenSet() {
        val playerFlow = MutableStateFlow(
            PlayerUi(
                episode = sampleEpisode,
                isPlaying = true,
                positionMs = 65_000L,
                durationMs = 3_600_000L,
                connected = true,
            ),
        )
        val snapshots = mutableListOf<Set<String>>()

        val view = ComposeView(paparazzi.context)
        view.setContent {
            val player = playerFlow.collectAsState()
            val discretePlayer = remember { derivedStateOf { player.value.copy(positionMs = 0L) } }
            val positionMsState = remember { derivedStateOf { player.value.positionMs } }
            val positionMsProvider = remember { { positionMsState.value } }

            LaunchedEffect(Unit) {
                repeat(3) { withFrameNanos { } }
                snapshots += view.collectSemanticsTexts()

                playerFlow.value = playerFlow.value.copy(errorMessage = "网络异常，点击重试")
                repeat(5) { withFrameNanos { } }
                snapshots += view.collectSemanticsTexts()
            }

            XyzCarTheme(ThemeMode.Light) {
                MiniPlayer(
                    state = discretePlayer.value,
                    queueSize = 0,
                    a = noopActions,
                    positionMsProvider = positionMsProvider,
                )
            }
        }

        paparazzi.gif(view, "mini_player_subtitle_error", 0, 1200, 20)

        assertEquals("Expected 2 MiniPlayer snapshots", 2, snapshots.size)
        assertTrue(
            "Non-error MiniPlayer subtitle should use live positionMsProvider (01:05), not zeroed state.positionMs (00:00): ${snapshots[0]}",
            snapshots[0].any { it.startsWith("01:05 / 1:00:00") },
        )
        assertTrue(
            "Error MiniPlayer subtitle should display errorMessage: ${snapshots[1]}",
            "网络异常，点击重试" in snapshots[1],
        )
    }

    @Test fun rememberRelevantProgressContinuesReceivingUpdatesAfterRefreshVersionIncrement() {
        val progressFlow = MutableStateFlow(
            mapOf("e1" to Repository.EpisodeProgress(120, false)),
        )
        val itemsState = mutableStateOf(listOf(sampleEpisode.copy(eid = "e1", progressSec = 0, finished = false)))
        val refreshVersionState = mutableLongStateOf(1L)
        val retained = RetainedProgress()
        var observed: Map<String, Repository.EpisodeProgress> = emptyMap()
        var observedBeforeRefresh: Repository.EpisodeProgress? = null
        var observedAfterRefresh: Repository.EpisodeProgress? = null
        var scenarioCompleted = false

        val view = ComposeView(paparazzi.context)
        view.setContent {
            observed = rememberRelevantProgress(
                progressFlow = progressFlow,
                items = itemsState.value,
                retained = retained,
                refreshVersion = refreshVersionState.longValue,
            )
            LaunchedEffect(Unit) {
                repeat(2) { withFrameNanos { } }
                observedBeforeRefresh = observed["e1"]

                // Silent refresh: same eid set & same initial progress (120s), only refreshVersion increments.
                // scopedFlow is reused while state is recreated; LaunchedEffect must restart for the new state.
                refreshVersionState.longValue = 2L
                repeat(2) { withFrameNanos { } }
                observedAfterRefresh = observed["e1"]

                // Subsequent playback progress update must reach the active state (must not freeze at 120s)
                progressFlow.value = mapOf("e1" to Repository.EpisodeProgress(240, false))
                repeat(3) { withFrameNanos { } }
                scenarioCompleted = true
            }
            Box(Modifier.fillMaxSize())
        }

        paparazzi.gif(view, "relevant_progress_refresh", 0, 1200, 20)

        assertTrue("Scenario coroutine should finish within frame budget", scenarioCompleted)
        assertEquals(Repository.EpisodeProgress(120, false), observedBeforeRefresh)
        assertEquals(Repository.EpisodeProgress(120, false), observedAfterRefresh)
        assertEquals(Repository.EpisodeProgress(240, false), observed["e1"])
    }

    @Test fun rememberEpisodeProgressContinuesReceivingUpdatesAfterEpisodeChange() {
        val progressFlow = MutableStateFlow(
            mapOf("e1" to Repository.EpisodeProgress(120, false)),
        )
        val episodeState = mutableStateOf<Episode?>(
            sampleEpisode.copy(eid = "e1", progressSec = 0, finished = false, podcastTitle = "Show v1"),
        )
        val retained = RetainedEpisodeProgress()
        var observed: Repository.EpisodeProgress? = null
        var observedBeforeChange: Repository.EpisodeProgress? = null
        var observedAfterChange: Repository.EpisodeProgress? = null
        var scenarioCompleted = false

        val view = ComposeView(paparazzi.context)
        view.setContent {
            observed = rememberEpisodeProgress(
                progressFlow = progressFlow,
                eid = "e1",
                retained = retained,
                episode = episodeState.value,
            )
            LaunchedEffect(Unit) {
                repeat(2) { withFrameNanos { } }
                observedBeforeChange = observed

                // Episode object changes while eid and initial progress (120s) stay identical.
                // scopedFlow is reused while state is recreated; LaunchedEffect must restart for the new state.
                episodeState.value = sampleEpisode.copy(eid = "e1", progressSec = 0, finished = false, podcastTitle = "Show v2")
                repeat(2) { withFrameNanos { } }
                observedAfterChange = observed

                // Subsequent playback progress update must reach the active state (must not freeze at 120s)
                progressFlow.value = mapOf("e1" to Repository.EpisodeProgress(360, false))
                repeat(3) { withFrameNanos { } }
                scenarioCompleted = true
            }
            Box(Modifier.fillMaxSize())
        }

        paparazzi.gif(view, "episode_progress_change", 0, 1200, 20)

        assertTrue("Scenario coroutine should finish within frame budget", scenarioCompleted)
        assertEquals(Repository.EpisodeProgress(120, false), observedBeforeChange)
        assertEquals(Repository.EpisodeProgress(120, false), observedAfterChange)
        assertEquals(Repository.EpisodeProgress(360, false), observed)
    }

    // Shared ComposeView/Paparazzi harness in -PpureUnitTests avoids cross-class AndroidUiDispatcher/Choreographer drift.
    @Test fun shownotesPaidTransitionWithSameRichTextBlockBlocksStaleTimestampSpan() {
        val currentEidFlow = MutableStateFlow<String?>(null)
        val playerFlow = MutableStateFlow(PlayerUi())
        val seekCalls = mutableListOf<Long>()
        val richTextEpisode = sampleEpisode.copy(
            shownotes = "<p>本期节目介绍<br>精彩回顾见 01:30 讨论</p>",
            paid = false,
        )

        var initialSpanCount = -1
        var paidSpanCount = -1
        var seekCallsBeforePaid = emptyList<Long>()
        var seekCallsAfterPaid = emptyList<Long>()

        val view = ComposeView(paparazzi.context)
        view.setContent {
            var ep by remember { mutableStateOf(richTextEpisode) }

            LaunchedEffect(Unit) {
                repeat(3) { withFrameNanos { } }

                val tv = view.findFirstTextView()
                assertNotNull("Expected TextView for rich-text shownotes block", tv)
                val initialSpanned = tv!!.text as? Spanned
                assertNotNull("Expected Spanned text in rich-text block", initialSpanned)
                val initialSpans = initialSpanned!!.getSpans(0, initialSpanned.length, ClickableSpan::class.java)
                initialSpanCount = initialSpans.size
                initialSpans.first().onClick(tv)
                seekCallsBeforePaid = seekCalls.toList()

                // Same eid and identical shownotes text; only paid changes false -> true.
                ep = ep.copy(paid = true)
                repeat(4) { withFrameNanos { } }

                // Invoking the stale ClickableSpan captured before paid=true must still be blocked.
                initialSpans.first().onClick(tv)

                val updatedSpanned = tv.text as? Spanned
                paidSpanCount = updatedSpanned?.getSpans(0, updatedSpanned.length, ClickableSpan::class.java)?.size ?: 0
                seekCallsAfterPaid = seekCalls.toList()
            }

            XyzCarTheme(ThemeMode.Light) {
                Shownotes(
                    ep = ep,
                    currentEidFlow = currentEidFlow,
                    playerStateFlow = playerFlow,
                    onSeek = { seekCalls += it },
                    onOpenPodcast = {},
                    onOpenEpisode = {},
                )
            }
        }

        paparazzi.gif(view, "shownotes_paid_same_block", 0, 1200, 20)

        assertEquals("Unpaid rich-text block should have 1 timestamp ClickableSpan", 1, initialSpanCount)
        assertEquals("Unpaid timestamp tap should trigger seek", listOf(90_000L), seekCallsBeforePaid)
        assertEquals("Paid transition must block stale timestamp span", seekCallsBeforePaid, seekCallsAfterPaid)
        assertEquals("Paid rich-text block should remove timestamp ClickableSpans", 0, paidSpanCount)
    }

    @Test fun shownotesPaidTransitionDisablesChapterRowClickAndPressFeedback() {
        val currentEidFlow = MutableStateFlow<String?>(null)
        val playerFlow = MutableStateFlow(PlayerUi())
        val seekCalls = mutableListOf<Long>()

        var unpaidChapterDisabled: Unit? = Unit
        var paidChapterDisabled: Unit? = null
        var seekCallsBeforePaid = emptyList<Long>()
        var seekCallsAfterPaid = emptyList<Long>()

        val view = ComposeView(paparazzi.context)
        view.setContent {
            var ep by remember { mutableStateOf(sampleEpisode.copy(paid = false)) }

            LaunchedEffect(Unit) {
                repeat(3) { withFrameNanos { } }

                val unpaidChapter = view.findClickableNodeContainingText("Intro")
                assertNotNull("Expected chapter row node when unpaid", unpaidChapter)
                unpaidChapterDisabled = unpaidChapter!!.config.getOrNull(SemanticsProperties.Disabled)
                unpaidChapter.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                seekCallsBeforePaid = seekCalls.toList()

                ep = ep.copy(paid = true)
                repeat(4) { withFrameNanos { } }

                val paidChapter = view.findClickableNodeContainingText("Intro")
                assertNotNull("Expected chapter row node when paid", paidChapter)
                paidChapterDisabled = paidChapter!!.config.getOrNull(SemanticsProperties.Disabled)
                seekCallsAfterPaid = seekCalls.toList()
            }

            XyzCarTheme(ThemeMode.Light) {
                Shownotes(
                    ep = ep,
                    currentEidFlow = currentEidFlow,
                    playerStateFlow = playerFlow,
                    onSeek = { seekCalls += it },
                    onOpenPodcast = {},
                    onOpenEpisode = {},
                )
            }
        }

        paparazzi.gif(view, "shownotes_paid_chapter_row", 0, 1200, 20)

        assertNull("Unpaid chapter row should be enabled", unpaidChapterDisabled)
        assertEquals("Unpaid chapter tap should trigger seek", listOf(0L), seekCallsBeforePaid)
        assertNotNull("Paid chapter row should disable click/press feedback", paidChapterDisabled)
        assertEquals("Paid chapter transition should not trigger extra seek", seekCallsBeforePaid, seekCallsAfterPaid)
    }

    @Test fun episodeShownotesInlineRetryBannerAppearsForTruncatedErrorAndTriggersRetry() {
        var retryCount = 0
        var textsDuringError = emptySet<String>()
        var textsAfterClear = emptySet<String>()

        val view = ComposeView(paparazzi.context)
        view.setContent {
            var loading by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<String?>("网络超时") }

            LaunchedEffect(Unit) {
                repeat(3) { withFrameNanos { } }
                textsDuringError = view.collectSemanticsTexts()

                val retryNode = view.findClickableNodeContainingText("重试")
                assertNotNull("Expected inline retry button when truncated text has error", retryNode)
                retryNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()

                loading = true
                error = null
                repeat(12) { withFrameNanos { } }
                textsAfterClear = view.collectSemanticsTexts()
            }

            XyzCarTheme(ThemeMode.Light) {
                EpisodeShownotesSection(
                    hasText = true,
                    loading = loading,
                    error = error,
                    onRetry = { retryCount++ },
                ) {
                    Text("截断简介预览")
                }
            }
        }

        paparazzi.gif(view, "episode_inline_retry_banner", 0, 1400, 20)

        assertTrue("Truncated shownotes should remain visible: $textsDuringError", "截断简介预览" in textsDuringError)
        assertTrue("Inline error message should be shown: $textsDuringError", "完整详情加载失败" in textsDuringError && "网络超时" in textsDuringError)
        assertTrue("Inline retry button should be shown: $textsDuringError", "重试" in textsDuringError)
        assertEquals("Clicking inline retry button should invoke onRetry", 1, retryCount)
        assertTrue("Truncated shownotes should stay visible after retry starts: $textsAfterClear", "截断简介预览" in textsAfterClear)
        assertFalse("Inline retry button should hide once error clears: $textsAfterClear", "重试" in textsAfterClear)
    }
}

private fun View.findFirstTextView(): TextView? {
    if (this is TextView) return this
    if (this is ViewGroup) {
        for (i in 0 until childCount) {
            getChildAt(i).findFirstTextView()?.let { return it }
        }
    }
    return null
}

private fun ComposeView.findClickableNodeContainingText(target: String): SemanticsNode? {
    val root = (0 until childCount)
        .map { getChildAt(it) }
        .filterIsInstance<RootForTest>()
        .firstOrNull()?.semanticsOwner?.unmergedRootSemanticsNode ?: return null
    fun containsText(node: SemanticsNode): Boolean {
        if (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == target } == true) return true
        return node.children.any(::containsText)
    }
    fun find(node: SemanticsNode): SemanticsNode? {
        for (child in node.children) {
            find(child)?.let { return it }
        }
        val hasClick = node.config.getOrNull(SemanticsActions.OnClick) != null
        return if (hasClick && containsText(node)) node else null
    }
    return find(root)
}

private fun ComposeView.collectSelectedSemanticsTexts(): Set<String> {
    val root = (0 until childCount)
        .map { getChildAt(it) }
        .filterIsInstance<RootForTest>()
        .firstOrNull() ?: return emptySet()
    val out = mutableSetOf<String>()
    fun collectAll(node: SemanticsNode) {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
        node.children.forEach(::collectAll)
    }
    fun visit(node: SemanticsNode) {
        if (node.config.getOrNull(SemanticsProperties.Selected) == true) {
            collectAll(node)
        } else {
            node.children.forEach(::visit)
        }
    }
    visit(root.semanticsOwner.unmergedRootSemanticsNode)
    return out
}

private fun ComposeView.collectSemanticsTexts(): Set<String> {
    val root = (0 until childCount)
        .map { getChildAt(it) }
        .filterIsInstance<RootForTest>()
        .firstOrNull() ?: return emptySet()
    val out = mutableSetOf<String>()
    fun visit(node: SemanticsNode) {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
        node.children.forEach(::visit)
    }
    visit(root.semanticsOwner.unmergedRootSemanticsNode)
    return out
}

@Composable
private fun ActiveLineObserver(
    lines: List<TranscriptLine>,
    positionMs: State<Long>,
    onObserve: (Int) -> Unit,
) {
    val activeIdx by remember(lines, positionMs) { derivedStateOf { currentLine(lines, positionMs.value) } }
    val cur = activeIdx
    SideEffect { onObserve(cur) }
}

@Composable
private fun CountedScope(onRecompose: () -> Unit, content: @Composable () -> Unit) {
    SideEffect(onRecompose)
    content()
}

@Composable
private fun UnfilteredPlayerConsumer(state: PlayerUi, onRecompose: () -> Unit) {
    SideEffect(onRecompose)
    if (state.positionMs < 0L) Unit
}

@Composable
private fun ByValuePositionConsumer(positionMs: Long, onRecompose: () -> Unit) {
    SideEffect(onRecompose)
    if (positionMs < 0L) Unit
}
