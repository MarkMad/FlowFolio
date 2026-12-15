package com.flowfolio.core.reflow

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The parsed-chapter cache of ADR-0061: bounded by characters, least recently used first, one parse at a time. */
class ChapterCacheTest {
    private fun chapter(index: Int, length: Int = 100) =
        Chapter("c$index.xhtml", emptyList(), emptyMap(), emptyMap(), length)

    @Test
    fun holdsChaptersWithinItsBudget() {
        val cache = ChapterCache(5, 250) { chapter(it) }
        (0..2).forEach { cache.get(it) }
        assertEquals(200, cache.heldChars)
        assertNull(cache.peek(0))
        assertEquals(setOf(1, 2), cache.parsed().keys)
    }

    @Test
    fun theChapterUsedLeastRecentlyGoesFirst() {
        val cache = ChapterCache(5, 250) { chapter(it) }
        cache.get(0)
        cache.get(1)
        cache.get(0)
        cache.get(2)
        assertNotNull(cache.peek(0))
        assertNull(cache.peek(1))
    }

    @Test
    fun peekingDoesNotCountAsUse() {
        val cache = ChapterCache(5, 250) { chapter(it) }
        cache.get(0)
        cache.get(1)
        cache.peek(0)
        cache.get(2)
        assertNull(cache.peek(0))
    }

    @Test
    fun aChapterOverTheBudgetIsStillKeptAlone() {
        val cache = ChapterCache(3, 250) { chapter(it, if (it == 2) 1_000 else 100) }
        cache.get(0)
        cache.get(1)
        val big = cache.get(2)
        assertSame(big, cache.peek(2))
        assertEquals(setOf(2), cache.parsed().keys)
    }

    @Test
    fun aChapterLetGoIsParsedAgain() {
        val loads = AtomicInteger()
        val cache = ChapterCache(3, 150) {
            loads.incrementAndGet()
            chapter(it)
        }
        cache.get(0)
        cache.get(1)
        cache.get(0)
        assertEquals(3, loads.get())
    }

    @Test
    fun manyThreadsAskingForOneChapterParseItOnce() {
        val loads = AtomicInteger()
        val start = CountDownLatch(1)
        val cache = ChapterCache(4, Long.MAX_VALUE) {
            loads.incrementAndGet()
            Thread.sleep(PARSE_MS)
            chapter(it)
        }
        val pool = Executors.newFixedThreadPool(THREADS)
        val results = (1..THREADS).map {
            pool.submit<Chapter> {
                start.await()
                cache.get(3)
            }
        }
        start.countDown()
        val chapters = results.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, loads.get())
        assertEquals(1, chapters.distinct().size)
    }

    private companion object {
        const val THREADS = 8
        const val PARSE_MS = 50L
    }
}
