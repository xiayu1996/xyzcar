package com.ryan.xyzcar

import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.player.EpisodeReader
import com.ryan.xyzcar.ui.ShownotesParser
import com.ryan.xyzcar.ui.ShownotesParser.Chapter
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.random.Random
import kotlin.system.measureNanoTime

class HotPathTiming {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    @Volatile var sink = 0
    private fun compare(name: String, count: Int, old: (Int) -> Int, new: (Int) -> Int) {
        fun measure(op: (Int) -> Int): Double {
            var total = 0
            val ns = measureNanoTime { repeat(count) { total += op(it) } }
            sink = total
            return ns.toDouble() / count
        }
        val a = mutableListOf<Double>()
        val b = mutableListOf<Double>()
        repeat(17) { i ->
            if (i % 2 == 0) { a += measure(old); b += measure(new) }
            else { b += measure(new); a += measure(old) }
        }
        val x = a.drop(8).sorted()[4]
        val y = b.drop(8).sorted()[4]
        println("timing $name ns/op before=$x after=$y ratio=${x/y}")
    }
    @Test fun timings() {
        for (size in listOf(32, 256, 4096, 16384)) {
            val items = List(size) { Chapter(it * 5, "") }
            val r = Random(42)
            val inputs = LongArray(32768) { r.nextLong(size * 5000L) }
            val before = { i: Int ->
                val sec = (inputs[i] / 1000L).toInt()
                var ans = -1
                for (j in items.indices) if (items[j].seconds <= sec) ans = j else break
                ans
            }
            val after = { i: Int -> ShownotesParser.currentChapter(items, inputs[i]) }
            for(i in inputs.indices) check(before(i)==after(i))
            compare("chapters-$size", inputs.size, before, after)
        }
        for (size in listOf(0, 4096)) {
            val samples = List(4) { i -> json.encodeToString(Episode.serializer(), Episode("e$i", "p", "title", shownotes = "a".repeat(size), durationSec=1200+i)) }
            for (period in listOf(1,120)) {
                val cache = EpisodeReader()
                val before = { i: Int -> json.decodeFromString(Episode.serializer(), samples[i/period%4]).durationSec }
                val after = { i: Int -> cache.decode(samples[i/period%4])!!.durationSec }
                repeat(1000) { check(before(it)==after(it)) }
                compare("json-$size-every-$period", 24000, before, after)
            }
        }
    }
}
