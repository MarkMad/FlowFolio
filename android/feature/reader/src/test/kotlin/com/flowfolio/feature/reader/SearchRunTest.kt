package com.flowfolio.feature.reader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchRunTest {
    private fun hit(n: Int) = SearchHit(n, null, 0, 1, "x", "x", null)

    /** A scope of its own: `advanceUntilIdle` leaves `backgroundScope`'s work alone. */
    private fun TestScope.run(): SearchRun {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return SearchRun(CoroutineScope(SupervisorJob() + dispatcher), dispatcher)
    }

    @Test
    fun `a search still reading says so and shows what it has found`() = runTest {
        val search = run()
        val gate = CompletableDeferred<Unit>()
        search.start { report ->
            report.found(listOf(hit(1)), 0.5f)
            gate.await()
            SearchResult(listOf(hit(1), hit(2)))
        }
        runCurrent()
        assertEquals(0.5f, search.progress.value)
        assertEquals(listOf(hit(1)), search.hits.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(search.progress.value)
        assertEquals(listOf(hit(1), hit(2)), search.hits.value)
    }

    @Test
    fun `nothing found yet is not no matches`() = runTest {
        val search = run()
        search.start { report ->
            report.found(emptyList(), 0.1f)
            CompletableDeferred<Unit>().await()
            SearchResult(emptyList())
        }
        runCurrent()
        assertTrue(search.hits.value.isEmpty())
        assertEquals(0.1f, search.progress.value)
    }

    @Test
    fun `closing the panel stops the search and opening it runs it again`() = runTest {
        val search = run()
        var runs = 0
        val gate = CompletableDeferred<Unit>()
        search.start { report ->
            runs++
            report.found(listOf(hit(1)), 0.5f)
            gate.await()
            SearchResult(listOf(hit(1), hit(2)))
        }
        runCurrent()
        search.pause()
        runCurrent()
        assertNull(search.progress.value)
        assertEquals("the matches so far stay", listOf(hit(1)), search.hits.value)

        gate.complete(Unit)
        search.resume()
        advanceUntilIdle()
        assertEquals(2, runs)
        assertNull(search.progress.value)
        assertEquals(listOf(hit(1), hit(2)), search.hits.value)

        search.pause()
        search.resume()
        advanceUntilIdle()
        assertEquals("a finished search is not run again", 2, runs)
    }

    @Test
    fun `a search run again keeps the matches shown until it has found more`() = runTest {
        val search = run()
        var runs = 0
        val more = CompletableDeferred<Unit>()
        search.start { report ->
            runs++
            if (runs == 1) {
                report.found(listOf(hit(1), hit(2)), 0.5f)
            } else {
                report.found(listOf(hit(1)), 0.3f)
                more.await()
                report.found(listOf(hit(1), hit(2), hit(3)), 0.7f)
            }
            CompletableDeferred<Unit>().await()
            SearchResult(emptyList())
        }
        runCurrent()
        search.pause()
        search.resume()
        runCurrent()
        assertEquals(0.3f, search.progress.value)
        assertEquals(listOf(hit(1), hit(2)), search.hits.value)

        more.complete(Unit)
        runCurrent()
        assertEquals(listOf(hit(1), hit(2), hit(3)), search.hits.value)
    }

    @Test
    fun `a search typed over never shows its matches`() = runTest {
        val search = run()
        val gate = CompletableDeferred<Unit>()
        search.start { report ->
            gate.await()
            report.found(listOf(hit(9)), 0.9f)
            SearchResult(listOf(hit(9)))
        }
        runCurrent()
        search.start { SearchResult(listOf(hit(1))) }
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(hit(1)), search.hits.value)
        assertNull(search.progress.value)
    }

    @Test
    fun `clearing stops the search and shows nothing`() = runTest {
        val search = run()
        search.start { report ->
            report.found(listOf(hit(1)), 0.2f)
            CompletableDeferred<Unit>().await()
            SearchResult(emptyList())
        }
        runCurrent()
        search.clear()
        search.resume()
        advanceUntilIdle()
        assertTrue(search.hits.value.isEmpty())
        assertNull(search.progress.value)
    }

    @Test
    fun `a search stopped at a batch offers more, and continuing keeps the batch and adds the next`() = runTest {
        val search = run()
        val gate = CompletableDeferred<Unit>()
        var continued = 0
        search.start {
            SearchResult(listOf(hit(1), hit(2))) { report ->
                continued++
                report.found(listOf(hit(1), hit(2)), 0.5f)
                gate.await()
                SearchResult(listOf(hit(1), hit(2), hit(3)))
            }
        }
        advanceUntilIdle()
        assertTrue(search.more.value)
        assertEquals(listOf(hit(1), hit(2)), search.hits.value)

        search.continueSearch()
        runCurrent()
        assertFalse("no offer while the next batch is read", search.more.value)
        assertEquals(0.5f, search.progress.value)
        assertEquals(listOf(hit(1), hit(2)), search.hits.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(hit(1), hit(2), hit(3)), search.hits.value)
        assertFalse("the book is read", search.more.value)
        search.continueSearch()
        advanceUntilIdle()
        assertEquals(1, continued)
    }

    @Test
    fun `a new search forgets the last one's next batch`() = runTest {
        val search = run()
        search.start { SearchResult(listOf(hit(1))) { SearchResult(listOf(hit(1), hit(9))) } }
        advanceUntilIdle()
        search.start { SearchResult(listOf(hit(2))) }
        advanceUntilIdle()
        assertFalse(search.more.value)
        search.continueSearch()
        advanceUntilIdle()
        assertEquals(listOf(hit(2)), search.hits.value)
    }

    @Test
    fun `a batch stops at the match after its last, and the next goes on from exactly there`() = runTest {
        // Three chapters: "ab ab" (matches at 0 and 3), nothing, then "ab" (at 0).
        val texts = listOf("ab ab", null, "ab")
        val quiet = SearchProgress(texts.size) { _, _ -> }
        suspend fun batch(from: SearchFrom, before: List<SearchHit>) = searchBatch(
            texts.size,
            from,
            cap = 2,
            quiet,
            before,
            textOf = { texts[it] },
            matches = { text -> findMatches(text, "ab") }
        ) { unit, _, range -> SearchHit(unit, null, range.first, range.last + 1, "ab", "ab", null) }

        val first = batch(SearchFrom(), emptyList())
        assertEquals(listOf(0 to 0, 0 to 3), first.hits.map { it.page to it.start })
        assertEquals(SearchFrom(2, 0), first.next)

        val second = batch(first.next!!, first.hits)
        assertEquals(listOf(2 to 0), second.hits.map { it.page to it.start })
        assertNull(second.next)

        val within = batch(SearchFrom(0, 3), emptyList())
        assertEquals(
            "a batch starting inside a chapter skips what came before",
            0 to 3,
            within.hits.first().let {
                it.page to
                    it.start
            }
        )
        assertEquals(
            "exactly a batch's worth is not offered more",
            null,
            searchBatch(1, SearchFrom(), 2, quiet, emptyList(), { "ab ab" }, { findMatches(it, "ab") }) { u, _, r ->
                SearchHit(u, null, r.first, r.last + 1, "ab", "ab", null)
            }.next
        )
    }

    @Test
    fun `progress is reported at each hundredth and at each new match, not at every chapter`() = runTest {
        val reports = ArrayList<Pair<Int, Float>>()
        val progress = SearchProgress(10_000) { hits, done -> reports += hits.size to done }
        val before = listOf(hit(0))
        val hits = ArrayList<SearchHit>()
        for (i in 0 until 10_000) {
            if (i == 5 || i == 6) hits += hit(i)
            progress.at(i, before, hits)
        }
        assertEquals(99 + 2, reports.size)
        assertEquals("an earlier batch's matches come first", listOf(2 to 5e-4f, 3 to 6e-4f), reports.take(2))
    }
}
