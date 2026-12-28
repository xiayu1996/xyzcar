package com.ryan.xyzcar

import com.ryan.xyzcar.data.Category
import com.ryan.xyzcar.data.CategoryEntry
import com.ryan.xyzcar.data.CategoryFeed
import com.ryan.xyzcar.data.CategoryFeedLoader
import com.ryan.xyzcar.data.CategoryItem
import com.ryan.xyzcar.data.DailyCategory
import com.ryan.xyzcar.data.DailyPicks
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.api.ResponseFormatException
import com.ryan.xyzcar.data.api.XyzParser
import com.ryan.xyzcar.ui.screens.categoryTitleColor
import com.ryan.xyzcar.ui.theme.DarkColors
import com.ryan.xyzcar.ui.theme.LightColors
import com.ryan.xyzcar.ui.theme.contrastRatio
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryFeedTest {
    private fun ep(id: String) = Episode(eid = id, pid = "p", title = id)
    private fun eps(ids: String) = ids.map { ep(it.toString()) }
    private fun Page<CategoryItem>.keys() = items.map { it.key }
    private fun json(s: String) = Json.parseToJsonElement(s) as JsonObject
    private val more = JsonPrimitive("more")

    @Test fun dailyCategoriesComeFirstAndUnmatchedFeedsFollow() {
        val all = listOf("商业", "自我成长", "影视娱乐", "艺术", "阅读").map { Category("id-$it", it) }
        val daily = listOf("商业科技", "自我成长", "艺术娱乐", "亲密关系").map { DailyCategory("d-$it", it) }
        val r = CategoryFeed.entries(daily, all)
        assertEquals(listOf("商业科技", "自我成长", "艺术娱乐", "亲密关系", "阅读"), r.map { it.name })
        assertEquals(listOf("id-商业"), r[0].feedIds)
        assertEquals(listOf("id-影视娱乐", "id-艺术"), r[2].feedIds)
        assertEquals(emptyList<String>(), r[3].feedIds)
        assertNull(r[4].dailyId)
        assertEquals(r.size, r.map { it.key }.toSet().size)
    }

    @Test fun withoutDailyEveryCategoryStillWorks() {
        val all = listOf(Category("a", "商业"), Category("b", "阅读"))
        assertEquals(listOf(listOf("a"), listOf("b")), CategoryFeed.entries(emptyList(), all).map { it.feedIds })
    }

    @Test fun dayChangesAtSixInChina() {
        val sixAm = 1_798_408_800_000L // 2026-12-28 06:00 +08:00
        assertEquals("2026-12-27", CategoryFeed.day(sixAm - 1))
        assertEquals("2026-12-28", CategoryFeed.day(sixAm))
        assertEquals(CategoryItem.Header("12.28", "今天"), CategoryFeed.header("2026-12-28", sixAm))
        assertEquals(CategoryItem.Header("12.27", "昨天"), CategoryFeed.header("2026-12-27", sixAm))
        assertEquals(CategoryItem.Header("12.25"), CategoryFeed.header("2026-12-25", sixAm))
    }

    @Test fun daysThenFeedWithoutRepeats() = runBlocking {
        val asked = mutableListOf<String?>()
        val pages = ArrayDeque(listOf(eps("bef"), eps("gh")))
        val loader = CategoryFeedLoader(
            CategoryEntry("故事", dailyId = "d", feedIds = listOf("f")),
            daily = { listOf(DailyPicks("2020-01-02", eps("ab")), DailyPicks("2020-01-01", eps("bcd"))) },
            feed = { _, key -> asked += key?.toString(); Page(pages.removeFirst(), more) },
        )
        val first = loader.load(null)
        assertEquals(listOf("header:1.2", "a", "b", "header:1.1", "c", "d"), first.keys())
        val second = loader.load(first.loadMoreKey)
        assertEquals(listOf("header:更多故事", "e", "f"), second.keys())
        assertEquals(listOf("g", "h"), loader.load(second.loadMoreKey).keys())
        assertEquals(listOf(null, "\"more\""), asked)
    }

    @Test fun feedStartFailureCanBeRetriedWithTheSameKey() = runBlocking {
        var fail = true
        val loader = CategoryFeedLoader(
            CategoryEntry("故事", dailyId = "d", feedIds = listOf("f")),
            daily = { listOf(DailyPicks("2020-01-02", eps("a"))) },
            feed = { _, _ -> if (fail) throw IOException("offline") else Page(eps("b"), more) },
        )
        val key = loader.load(null).loadMoreKey
        assertThrows(IOException::class.java) { runBlocking { loader.load(key) } }
        fail = false
        assertEquals(listOf("header:更多故事", "b"), loader.load(key).keys())
    }

    @Test fun repeatedPagesStopInsteadOfLoopingForever() = runBlocking {
        var calls = 0
        val loader = CategoryFeedLoader(CategoryEntry("阅读", feedIds = listOf("f")), { emptyList() }, { _, _ -> calls++; Page(eps("ab"), more) })
        val first = loader.load(null)
        assertEquals(listOf("a", "b"), first.keys())
        val next = loader.load(first.loadMoreKey)
        assertTrue(next.items.isEmpty())
        assertNull(next.loadMoreKey)
        assertEquals(4, calls)
    }

    @Test fun twoFeedsTakeTurnsAndEndTogether() = runBlocking {
        val data = mapOf("x" to ArrayDeque(listOf("ab", "cd")), "y" to ArrayDeque(listOf("12")))
        val loader = CategoryFeedLoader(CategoryEntry("艺术", feedIds = listOf("x", "y")), { emptyList() }, { id, _ ->
            val q = data.getValue(id)
            Page(eps(q.removeFirst()), more.takeIf { q.isNotEmpty() })
        })
        val got = mutableListOf<String>()
        var key: JsonElement? = null
        do { val p = loader.load(key); got += p.keys(); key = p.loadMoreKey } while (key != null)
        assertEquals("ab12cd".map { it.toString() }, got)
    }

    @Test fun dailyOnlyCategoryEndsAfterDays() = runBlocking {
        val loader = CategoryFeedLoader(CategoryEntry("亲密关系", dailyId = "d"), { listOf(DailyPicks("2020-01-02", eps("a"))) }, { _, _ -> error("不应请求") })
        assertNull(loader.load(null).loadMoreKey)
    }

    @Test fun parsesRealShapes() {
        val cats = XyzParser.parseDailyCategories(
            json("""{"data":[{"type":"EPISODE_CATEGORY_BLOCKS","data":[{"type":"CATEGORY","data":{"id":"d1","name":"商业科技","description":"说明","color":"#3B81DE",
              "icon":{"smallPicUrl":"i"},"episodes":[{"eid":"e1","podcast":{"image":{"middlePicUrl":"c1"}}},{"eid":"e2","image":{"middlePicUrl":"c2"}}]}},{"type":"CATEGORY","data":{"name":"缺 ID"}}]}]}"""),
        )
        assertEquals(DailyCategory("d1", "商业科技", "说明", ThemeColor("#3B81DE"), "i", listOf("c1", "c2")), cats.single())
        val days = XyzParser.parseCategoryDaily(json("""{"data":{"tips":"t","items":[{"date":"2026-12-28","episodes":[{"eid":"e1","title":"t","duration":60}]}]}}"""))
        assertEquals("2026-12-28" to listOf("e1"), days.single().let { it.date to it.episodes.map(Episode::eid) })
        assertThrows(ResponseFormatException::class.java) { XyzParser.parseCategoryDaily(json("""{"data":{}}""")) }
        val feed = XyzParser.parseCategoryFeed(json("""{"data":[{"type":"EPISODE","data":{"eid":"e3","title":"t"}},{"type":"AD","data":{"eid":"x"}}]}"""))
        assertEquals(listOf("e3"), feed.map { it.eid })
    }

    @Test fun titleColorIsAlwaysReadable() {
        for (x in listOf(LightColors, DarkColors)) for (c in listOf("#66D0F3", "#195FB9", "#F38B23", "#eb7fcb", "")) {
            assertTrue(c, contrastRatio(categoryTitleColor(ThemeColor(c), x), x.bg) >= 4.5f)
        }
    }
}
