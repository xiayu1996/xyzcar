package com.ryan.xyzcar

import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.NextPicker
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.PlaybackSync.Decision
import com.ryan.xyzcar.data.PlaybackSync.RemotePlayed
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.data.Updater
import com.ryan.xyzcar.data.lite
import com.ryan.xyzcar.data.withLiveProgress
import com.ryan.xyzcar.ui.PagedHolder
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.ShownotesParser.Chapter
import com.ryan.xyzcar.ui.ShownotesParser.ContentBlock.Image
import com.ryan.xyzcar.ui.autoDensityFor
import com.ryan.xyzcar.ui.components.currentLine
import com.ryan.xyzcar.ui.screens.XYZ_LINK
import com.ryan.xyzcar.ui.screens.episodeColumns
import java.io.IOException
import java.time.Instant
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegressionPropertiesTest {
    private val random = Random(0x1401)
    private val ep = Episode("a", "pod", "title", durationSec = 100)

    @Test fun timelinesAgreeWithLastEligibleEntry() {
        repeat(500) {
            val starts = List(random.nextInt(90)) { random.nextInt(30) }.sorted()
            val chapters = starts.map { Chapter(it, "chapter") }
            val lines = starts.map { TranscriptLine(it * 1000L, "line") }
            for (ms in listOf(Long.MIN_VALUE, -1L, 0L, random.nextLong(31_000), Long.MAX_VALUE)) {
                val expected = starts.indexOfLast { it * 1000L <= ms }
                assertEquals("ms=$ms starts=$starts", expected, ShownotesParser.currentChapter(chapters, ms))
                assertEquals(expected, currentLine(lines, ms))
            }
        }
    }

    @Test fun rssUsesFirstUsableImageRegardlessOfAttributeOrder() {
        val names = listOf("data-origin", "data-src", "src")
        for (a in names) for (b in names - a) for (mask in 0..7) {
            val order = listOf(a, b) + (names - a - b)
            val good = names.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val attrs = order.joinToString(" ") { key ->
                val url = if (key in good) "https://example.org/$key?a=1&amp;b=2" else " "
                "$key='$url'"
            }
            val expected = good.take(1).map { Image("https://example.org/$it?a=1&b=2") }
            assertEquals(attrs, expected, ShownotesParser.parseBlocks("<img $attrs>", omitChapters = true))
        }
    }

    @Test fun silentRefreshPreservesFirstOccurrenceAndOldTail() {
        repeat(150) {
            fun page() = List(random.nextInt(1, 20)) { ep.copy(eid = random.nextInt(8).toString(), title = "$it") }
            val initial = page()
            val fresh = page()
            var batch = initial
            val holder = PagedHolder<Episode>(CoroutineScope(Dispatchers.Unconfined), {}, { it.eid }) { Page(batch, null) }
            holder.refresh()
            batch = fresh
            repeat(2) {
                holder.refreshSilent()
                assertEquals((fresh + initial).distinctBy { it.eid }, holder.items.toList())
            }
        }
    }

    @Test fun failedPaginationStaysIdleUntilManualRetry() {
        for (signals in 0..40) {
            var calls = 0
            val h = PagedHolder<Int>(CoroutineScope(Dispatchers.Unconfined), {}, { it.toString() }) { key ->
                if (++calls == 2) throw IOException("offline")
                Page(listOf(1, 1, calls), if (key == null) JsonPrimitive(1) else null)
            }
            h.refresh()
            h.loadMore()
            repeat(signals) { h.loadMore() }
            assertEquals(2, calls)
            h.retry()
            repeat(signals) { h.loadMore() }
            assertEquals(listOf(1, 3), h.items.toList())
            assertEquals(3, calls)
        }
    }

    @Test fun latestAndListeningMatchStableReferenceWithTiesAndMissingTimes() {
        repeat(300) {
            val history = List(random.nextInt(30)) { ep.copy(eid = random.nextInt(12).toString(), title = "$it", finished = random.nextBoolean()) }
            val times = history.filter { random.nextBoolean() }.associate {
                val time = random.nextLong(-2, 5)
                it.eid to (random.nextInt(105) to if (time == 0L) "?" else Instant.ofEpochMilli(time).toString())
            }
            fun time(e: Episode) = times[e.eid]?.second?.takeUnless { it == "?" }?.let { Instant.parse(it).toEpochMilli() }
            fun merge(e: Episode) = e.copy(progressSec = times[e.eid]?.first ?: e.progressSec)
            val latest = history.filter { time(it) != null }.sortedByDescending(::time).firstOrNull()
            val expected = latest?.let { RemotePlayed(merge(it), merge(it).progressSec, time(it)!!) }
                ?: history.firstOrNull()?.let { RemotePlayed(it, it.progressSec, 0) }
            assertEquals(expected, PlaybackSync.pickLatest(history, times))
            val listening = history.distinctBy { it.eid }.map(::merge).filter { !it.finished && it.progressSec in 1..69 }
                .sortedByDescending { time(it) ?: 0L }
            assertEquals(listening, PlaybackSync.filterListening(history, times))
        }
    }

    @Test fun syncRespectsTimestampsPendingToleranceAndEndBoundary() {
        for (sec in 0..101) for (ts in 9L..11L) for (pending in listOf(false, true)) {
            val items = if (pending) listOf(PendingProgress("a", "pod", 30, Instant.ofEpochMilli(10).toString())) else emptyList()
            val remote = RemotePlayed(ep, sec, ts)
            val local = LastPlayed(ep, 30_000L, savedAt = 10)
            val pos = if (sec >= 90) 0L else sec * 1000L
            val seek = ts > 10 && !pending && pos !in 25_000L..35_000L
            assertEquals(if (seek) Decision.SeekCurrent(ep.eid, pos, ts) else Decision.KeepLocal, PlaybackSync.decide(local, items, remote, null))
            val other = ep.copy(eid = "b")
            assertEquals(if (ts > 10) Decision.SwitchEpisode(other, pos, ts) else Decision.KeepLocal,
                PlaybackSync.decide(local, items, remote.copy(episode = other), null))
        }
    }

    @Test fun remoteProgressNeverProducesNegativeSeek() {
        for (sec in listOf(Int.MIN_VALUE, -10, -1, 0, 1, 99, Int.MAX_VALUE)) {
            val remote = RemotePlayed(ep, sec, 12)
            val first = PlaybackSync.decide(null, emptyList(), remote, null) as Decision.SwitchEpisode
            assertTrue("sec=$sec", first.positionMs >= 0)
            val same = PlaybackSync.decide(LastPlayed(ep, 20_000, savedAt = 10), emptyList(), remote, null)
            assertTrue(same !is Decision.SeekCurrent || same.positionMs >= 0)
        }
    }

    @Test fun listProjectionIsIdempotentAndLiveProgressIsEpisodeScoped() {
        repeat(300) {
            val source = ep.copy(description = "文".repeat(random.nextInt(700)), shownotes = "note", finished = random.nextBoolean())
            val lite = source.lite()
            assertEquals(source.copy(description = source.description.take(300), shownotes = ""), lite)
            assertTrue(lite.lite() === lite)
            val p = Repository.EpisodeProgress(random.nextInt(100), random.nextBoolean())
            assertTrue(lite.withLiveProgress(mapOf("b" to p)) === lite)
            assertEquals(lite.copy(progressSec = p.progressSec, finished = p.finished || lite.finished), lite.withLiveProgress(mapOf("a" to p)))
        }
    }

    @Test fun rotationPreservesDensityAndInvalidSizesUseFallback() {
        repeat(2000) {
            val w = random.nextInt(-100, 9000)
            val h = random.nextInt(-100, 9000)
            val d = autoDensityFor(w, h)
            assertEquals(d, autoDensityFor(h, w), 0f)
            assertTrue(d in 0.8f..4f)
            if (minOf(w, h) <= 0) assertEquals(1.5f, d, 0f)
        }
    }

    @Test fun privateRangesAreRedactedWithoutSwallowingReleaseNumbers() {
        for (i in 0..255) {
            val version = "0.1.$i"
            assertEquals("$version <ip> <ip> <ip> <email>", DebugLog.redact(
                "$version 192.168.$i.2 172.${16 + i % 16}.0.$i 10.$i.0.1 name$i@example.org",
            ))
            assertTrue(Updater.isNewer("v0.1.${i + 1}", version))
            assertEquals(0, Updater.compareVersions(version, "v$version.0"))
        }
    }

    @Test fun episodeColumnsSwitchOnlyAtWholeColumnBreakpoints() {
        for (px in 1..6000) {
            val width = px / 2f
            val count = episodeColumns(width)
            assertEquals(1 + listOf(880, 1760).count { width >= it }, count)
            val column = (width - 28f * (count - 1)) / count
            assertTrue(column > 0)
            assertEquals(width, column * count + 28f * (count - 1), 0.001f)
        }
    }

    @Test fun podcastAndEpisodeLinksPreserveKindAndId() {
        val link = XYZ_LINK
        for (host in listOf("notxiaoyuzhoufm.com", "example.org/xiaoyuzhoufm.com", "example.org/?q=xiaoyuzhoufm.com")) {
            assertTrue(link.find("https://$host/episode/abcd") == null)
        }
        for (kind in listOf("podcast", "episode")) for (host in listOf("", "www.")) {
            for (suffix in listOf("", "/", "?from=share", "#chapter")) repeat(16) {
                val id = random.nextBytes(12).joinToString("") { it.toUByte().toString(16).padStart(2, '0') }
                val match = link.find("https://${host}xiaoyuzhoufm.com/$kind/$id$suffix")
                assertEquals(listOf(kind, id), match?.groupValues?.drop(1))
            }
        }
    }

    @Test fun chapterExtractionIsOrderedUniqueAndPreservesNonChapterBlocks() {
        repeat(150) {
            val times = List(30) { random.nextInt(60) }
            val html = times.mapIndexed { i, sec -> "<p>00:${sec.toString().padStart(2, '0')} Part $i</p>" }.joinToString("")
            val expected = times.toSortedSet().map { Chapter(it, "Part ${times.indexOf(it)}") }
            assertEquals(expected, ShownotesParser.chapters(html))
            val intro = "<p>前言</p><img src='https://example.org/cover.jpg'>"
            assertEquals(intro, ShownotesParser.stripChapterBlocks(intro + html))
        }
    }

    @Test fun autoNextNeverSelectsRejectedPaidOrCompletedCandidates() {
        val now = 1_700_000_000_000L
        for (mask in 0..63) {
            val candidate = ep.copy(
                eid = if (mask and 1 == 0) "b" else ep.eid,
                paid = mask and 2 != 0, finished = mask and 4 != 0,
                durationSec = if (mask and 8 == 0) 300 else 299, progressSec = 120,
            )
            val played = NextPicker.Played(candidate, now)
            val pick = NextPicker.choose(
                ep, listOf(candidate, ep), listOf(played), listOf(candidate), now,
                if (mask and 16 != 0) setOf("b") else emptySet(),
                if (mask and 32 != 0) setOf("b") else emptySet(), true,
            )
            assertEquals("mask=$mask", if (mask == 0) candidate else null, pick?.episode)
        }
    }

    @Test fun successfulUploadNeverDiscardsChangesStagedInFlight() {
        for (size in 1..50) for (change in 0..size) {
            val sent = List(size) { PendingProgress("e$it", "p", 42, "old") }
            // 同一集可能向后拖动，也可能秒数相同但收听时间更新。
            val next = PendingProgress("e$change", "p", random.nextInt(43), "new")
            val queue = PlaybackSync.stage(sent, next)
            assertEquals(next, queue.last())
            assertEquals(minOf(50, size + if (change == size) 1 else 0), queue.size)
            assertEquals(queue.distinctBy { it.eid }, queue)
            val remaining = PlaybackSync.acknowledge(queue, sent)
            assertEquals(listOf(next), remaining)
            assertEquals(remaining, PlaybackSync.acknowledge(remaining, sent))
            assertTrue(PlaybackSync.acknowledge(remaining, remaining).isEmpty())
        }
    }
}
