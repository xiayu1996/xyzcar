package com.ryan.xyzcar

import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.SearchResult
import com.ryan.xyzcar.ui.SubsFeedFilter
import com.ryan.xyzcar.ui.screens.HistoryState
import com.ryan.xyzcar.ui.screens.SearchState
import com.ryan.xyzcar.ui.screens.shouldShowHistoryListeningEmpty
import com.ryan.xyzcar.ui.screens.shouldShowSubsTodoEmpty
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmptyStateAndSearchGuardsTest {

    @Test
    fun subsTodoEmptyShowsAfterAutoPageCapEvenWhenNotEnd() {
        assertTrue(
            shouldShowSubsTodoEmpty(
                filter = SubsFeedFilter.Todo,
                loadedOnce = true,
                totalItems = 100,
                shownCount = 0,
                loading = false,
                end = false,
                hasError = false,
            ),
        )
    }

    @Test
    fun subsTodoEmptyWaitsWhileAutoPagingBelowCap() {
        assertFalse(
            shouldShowSubsTodoEmpty(
                filter = SubsFeedFilter.Todo,
                loadedOnce = true,
                totalItems = 40,
                shownCount = 0,
                loading = false,
                end = false,
                hasError = false,
            ),
        )
        assertTrue(
            shouldShowSubsTodoEmpty(
                filter = SubsFeedFilter.Todo,
                loadedOnce = true,
                totalItems = 40,
                shownCount = 0,
                loading = false,
                end = true,
                hasError = false,
            ),
        )
    }

    @Test
    fun subsTodoEmptyHiddenWhenLoadingErrorAllFilterOrNonEmpty() {
        assertFalse(shouldShowSubsTodoEmpty(SubsFeedFilter.Todo, true, 100, 0, loading = true, end = false, hasError = false))
        assertFalse(shouldShowSubsTodoEmpty(SubsFeedFilter.Todo, true, 100, 0, loading = false, end = false, hasError = true))
        assertFalse(shouldShowSubsTodoEmpty(SubsFeedFilter.All, true, 100, 0, loading = false, end = true, hasError = false))
        assertFalse(shouldShowSubsTodoEmpty(SubsFeedFilter.Todo, true, 100, 1, loading = false, end = false, hasError = false))
        assertFalse(shouldShowSubsTodoEmpty(SubsFeedFilter.Todo, true, 0, 0, loading = false, end = true, hasError = false))
    }

    @Test
    fun historyListeningEmptyShowsAfterAutoPageCapEvenWhenNotEnd() {
        assertTrue(
            shouldShowHistoryListeningEmpty(
                listeningOnly = true,
                loadedOnce = true,
                totalItems = 80,
                shownCount = 0,
                loading = false,
                end = false,
                hasError = false,
            ),
        )
    }

    @Test
    fun historyListeningEmptyWaitsWhileAutoPagingBelowCap() {
        assertFalse(
            shouldShowHistoryListeningEmpty(
                listeningOnly = true,
                loadedOnce = true,
                totalItems = 40,
                shownCount = 0,
                loading = false,
                end = false,
                hasError = false,
            ),
        )
        assertTrue(
            shouldShowHistoryListeningEmpty(
                listeningOnly = true,
                loadedOnce = true,
                totalItems = 40,
                shownCount = 0,
                loading = false,
                end = true,
                hasError = false,
            ),
        )
    }

    @Test
    fun historyListeningEmptyHiddenWhenLoadingErrorAllFilterOrNonEmpty() {
        assertFalse(shouldShowHistoryListeningEmpty(true, true, 80, 0, loading = true, end = false, hasError = false))
        assertFalse(shouldShowHistoryListeningEmpty(true, true, 80, 0, loading = false, end = false, hasError = true))
        assertFalse(shouldShowHistoryListeningEmpty(false, true, 80, 0, loading = false, end = true, hasError = false))
        assertFalse(shouldShowHistoryListeningEmpty(true, true, 80, 2, loading = false, end = false, hasError = false))
        assertFalse(shouldShowHistoryListeningEmpty(true, true, 0, 0, loading = false, end = true, hasError = false))
    }

    @Test
    fun searchBackspacingToEmptyClearsStaleResultAndState() {
        val st = SearchState()
        st.query = "播客"
        st.submitted = "播客"
        st.result = SearchResult(
            podcasts = listOf(Podcast(pid = "p1", title = "播客节目")),
            episodes = emptyList(),
            highlight = listOf("播客"),
        )
        st.error = "网络错误"
        st.loading = true

        st.onQueryChange("播")
        assertEquals("播", st.query)
        assertEquals("播客", st.submitted)
        assertNotNull(st.result)

        st.onQueryChange("")
        assertEquals("", st.query)
        assertEquals("", st.submitted)
        assertNull(st.result)
        assertNull(st.error)
        assertFalse(st.loading)
    }

    @Test
    fun searchWhitespaceOnlyInputClearsStaleResultErrorAndJob() {
        val st = SearchState()
        val inFlight = Job()
        st.job = inFlight
        st.query = "播客"
        st.submitted = "播客"
        st.result = SearchResult(
            podcasts = listOf(Podcast(pid = "p1", title = "播客节目")),
            episodes = emptyList(),
            highlight = listOf("播客"),
        )
        st.error = "网络错误"
        st.loading = true

        st.onQueryChange("   \t ")
        assertTrue(inFlight.isCancelled)
        assertEquals("", st.query)
        assertEquals("", st.submitted)
        assertNull(st.result)
        assertNull(st.error)
        assertFalse(st.loading)
    }

    @Test
    fun historyStatePersistsListeningOnlyToggle() {
        val st = HistoryState()
        assertFalse(st.listeningOnly)
        st.listeningOnly = true
        assertTrue(st.listeningOnly)
    }
}
