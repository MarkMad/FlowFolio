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
            listOf(hit(1), hit(2))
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
            emptyList()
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
            listOf(hit(1), hit(2))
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
            emptyList()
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
            listOf(hit(9))
        }
        runCurrent()
        search.start { listOf(hit(1)) }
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
            emptyList()
        }
        runCurrent()
        search.clear()
        search.resume()
        advanceUntilIdle()
        assertTrue(search.hits.value.isEmpty())
        assertNull(search.progress.value)
    }

    @Test
    fun `progress is reported at each hundredth and at each new match, not at every chapter`() = runTest {
        val reports = ArrayList<Pair<Int, Float>>()
        val progress = SearchProgress(10_000, { hits, done -> reports += hits.size to done }, cap = 2)
        val hits = ArrayList<SearchHit>()
        for (i in 0 until 10_000) {
            if (i == 5 || i == 6 || i == 7) hits += hit(i)
            progress.at(i, hits)
        }
        assertEquals(99 + 2, reports.size)
        assertEquals(listOf(1 to 5e-4f, 2 to 6e-4f), reports.take(2))
        assertTrue("never more than the cap", reports.all { it.first <= 2 })
    }
}
