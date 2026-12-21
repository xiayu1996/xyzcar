package com.ryan.xyzcar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.ryan.xyzcar.ui.components.cachedHighlightRegex
import com.ryan.xyzcar.ui.components.clearHighlightRegexCacheForTest
import com.ryan.xyzcar.ui.components.highlight
import com.ryan.xyzcar.ui.components.highlightRegexCompileCountForTest
import com.ryan.xyzcar.ui.screens.sanitizeDescription
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ListTextFormattingTest {

    private val accent = Color(0xFF1A73E8)

    @Before
    fun setUp() {
        clearHighlightRegexCacheForTest()
    }

    @Test
    fun sanitizeDescriptionRemovesImageTagsAndCollapsesWhitespace() {
        val raw = "  [cover.PNG]  Hello\n\t  world  [photo_1.jpeg]   podcast  [anim.gif] [pic.webp]  "
        assertEquals("Hello world podcast", sanitizeDescription(raw))
    }

    @Test
    fun sanitizeDescriptionHandlesEmptyAndImageOnlyInput() {
        assertEquals("", sanitizeDescription("   \n\t  "))
        assertEquals("", sanitizeDescription("[banner.jpg]"))
        assertEquals("Plain text", sanitizeDescription("Plain text"))
    }

    @Test
    fun highlightAppliesBoldColorSpansForMultipleKeywordsCaseInsensitively() {
        val result = highlight("AI and Podcasting with ai tools", listOf("ai", "podcast"), accent)
        assertEquals("AI and Podcasting with ai tools", result.text)
        assertEquals(3, result.spanStyles.size)

        val matchedSubstrings = result.spanStyles.map { result.text.substring(it.start, it.end) }
        assertEquals(listOf("AI", "Podcast", "ai"), matchedSubstrings)
        result.spanStyles.forEach { span ->
            assertEquals(accent, span.item.color)
            assertEquals(FontWeight.Bold, span.item.fontWeight)
        }
    }

    @Test
    fun highlightEscapesSpecialRegexCharacters() {
        val text = "Learn C++ (2026) & [AI]* $100?"
        val words = listOf("C++", "(2026)", "[AI]*", "$100?")
        val result = highlight(text, words, accent)
        assertEquals(text, result.text)
        val matched = result.spanStyles.map { result.text.substring(it.start, it.end) }
        assertEquals(words, matched)
    }

    @Test
    fun highlightReturnsPlainTextForEmptyOrBlankKeywordLists() {
        val emptyResult = highlight("Episode Title", emptyList(), accent)
        assertEquals("Episode Title", emptyResult.text)
        assertTrue(emptyResult.spanStyles.isEmpty())

        val blankResult = highlight("Episode Title", listOf("", "   ", "\t\n"), accent)
        assertEquals("Episode Title", blankResult.text)
        assertTrue(blankResult.spanStyles.isEmpty())
        assertEquals(0, highlightRegexCompileCountForTest)
        assertNull(cachedHighlightRegex(listOf("", "   ")))
    }

    @Test
    fun highlightIgnoresBlankEntriesAmongValidKeywords() {
        val result = highlight("Hello Kotlin World", listOf(" ", "kotlin", ""), accent)
        assertEquals(1, result.spanStyles.size)
        val span = result.spanStyles.single()
        assertEquals("Kotlin", result.text.substring(span.start, span.end))
    }

    @Test
    fun highlightReusesCompiledRegexAcrossRepeatedRows() {
        val words = listOf("AI", "播客", "科技")
        repeat(50) { index ->
            val annotated = highlight("第${index}期 AI 与科技播客深度对谈", words.toList(), accent)
            assertEquals(3, annotated.spanStyles.size)
        }
        assertEquals(1, highlightRegexCompileCountForTest)
        val first = cachedHighlightRegex(words)
        val second = cachedHighlightRegex(listOf("AI", "", "播客", "科技"))
        assertNotNull(first)
        assertSame(first, second)
        assertEquals(1, highlightRegexCompileCountForTest)
    }

    @Test
    fun highlightRegexCacheEvictsLeastRecentlyUsedBeyondBound() {
        val firstWords = listOf("kw-0")
        val firstRegex = cachedHighlightRegex(firstWords)
        assertNotNull(firstRegex)

        for (i in 1..16) {
            cachedHighlightRegex(listOf("kw-$i"))
        }
        assertEquals(17, highlightRegexCompileCountForTest)

        // kw-0 was evicted once 17 distinct entries were inserted into the 16-entry LRU cache.
        val recompiledFirst = cachedHighlightRegex(firstWords)
        assertNotNull(recompiledFirst)
        assertNotSame(firstRegex, recompiledFirst)
        assertEquals(18, highlightRegexCompileCountForTest)
    }

    @Test
    fun highlightCacheIsSafeUnderConcurrentCalls() {
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)

        try {
            repeat(threads) { t ->
                pool.execute {
                    ready.countDown()
                    start.await(5, TimeUnit.SECONDS)
                    try {
                        repeat(100) { i ->
                            val words = listOf("term-${(t + i) % 24}", "shared")
                            val out = highlight("shared term-${(t + i) % 24} title", words, accent)
                            assertEquals(2, out.spanStyles.size)
                        }
                    } catch (e: Throwable) {
                        failure.compareAndSet(null, e)
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
        } finally {
            pool.shutdownNow()
        }
    }
}
