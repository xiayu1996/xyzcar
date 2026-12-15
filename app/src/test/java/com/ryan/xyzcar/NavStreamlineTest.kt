package com.ryan.xyzcar

import com.ryan.xyzcar.data.CHROME_SCALES
import com.ryan.xyzcar.data.SIZE_SCALES
import com.ryan.xyzcar.ui.DiscoverMode
import com.ryan.xyzcar.ui.NavDir
import com.ryan.xyzcar.ui.SUBS_COMPACT_BAR_DP
import com.ryan.xyzcar.ui.SubsFeedFilter
import com.ryan.xyzcar.ui.SubsView
import com.ryan.xyzcar.ui.Tab
import com.ryan.xyzcar.ui.isCompactSubsBar
import com.ryan.xyzcar.ui.tabTransitionDir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavStreamlineTest {

    @Test
    fun fourTabsPlaceSubscriptionsFirst() {
        assertEquals(
            listOf(Tab.Subscriptions, Tab.Discover, Tab.Search, Tab.Me),
            Tab.entries,
        )
        assertEquals(listOf("订阅", "发现", "搜索", "我的"), Tab.entries.map { it.label })
    }

    @Test
    fun subsFeedFilterExcludesListeningNow() {
        assertEquals(listOf(SubsFeedFilter.Todo, SubsFeedFilter.All), SubsFeedFilter.entries)
        assertEquals("未听 + 在听", SubsFeedFilter.Todo.label)
        assertEquals("全部", SubsFeedFilter.All.label)
        assertEquals(SubsView.Feed, SubsView.entries.first())
    }

    @Test
    fun discoverModesDefaultToForYou() {
        assertEquals(
            listOf(DiscoverMode.ForYou, DiscoverMode.Square, DiscoverMode.Categories),
            DiscoverMode.entries,
        )
        assertEquals("为你推荐", DiscoverMode.ForYou.label)
        assertEquals("热门榜单", DiscoverMode.Square.label)
        assertEquals("分类", DiscoverMode.Categories.label)
    }

    @Test
    fun compactSubsBarThresholdAdaptsAcrossCarViewportsAndScales() {
        assertTrue(isCompactSubsBar(SUBS_COMPACT_BAR_DP - 0.1f))
        assertFalse(isCompactSubsBar(SUBS_COMPACT_BAR_DP))

        // 海豹 08 基准横屏（1280dp）：即使「特大」档也能直接展开单行工具栏
        for (level in SIZE_SCALES.indices) {
            val chrome = CHROME_SCALES[level]
            val uiRel = SIZE_SCALES[level] / chrome
            val logicalW = 1280f / chrome
            val contentW = (logicalW - 112f - 24f - 8f) / uiRel
            assertFalse("海豹08 level=$level contentW=$contentW 应直接展开单行", isCompactSubsBar(contentW))
        }

        // 1/3 窄分屏（420dp）：标准与特大档均应折叠为紧凑大触控筛选胶囊，杜绝溢出
        for (level in listOf(2, 3, 4)) {
            val chrome = CHROME_SCALES[level]
            val uiRel = SIZE_SCALES[level] / chrome
            val logicalW = 420f / chrome
            val contentW = (logicalW - 32f) / uiRel
            assertTrue("1/3 分屏 level=$level contentW=$contentW 应折叠为紧凑胶囊", isCompactSubsBar(contentW))
        }
    }

    @Test
    fun tabTransitionDirectionFollowsOrdinal() {
        val tabs = Tab.entries
        assertEquals(NavDir.TabDown, tabTransitionDir(tabs.first(), tabs.last()))
        assertEquals(NavDir.TabUp, tabTransitionDir(tabs.last(), tabs.first()))
        assertEquals(NavDir.TabDown, tabTransitionDir(tabs.first(), tabs.first()))
    }
}
