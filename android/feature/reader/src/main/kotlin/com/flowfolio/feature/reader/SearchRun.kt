package com.flowfolio.feature.reader

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a search says as it goes: the matches so far and how much of the book it has read, 0 to 1. */
internal fun interface SearchReport {
    suspend fun found(hits: List<SearchHit>, done: Float)
}

/**
 * The reader's in-book search, one at a time. A big book takes many seconds to search (ADR-0061), so the matches
 * show as they are found and [progress] says the search is still going, rather than "No matches" before it has read
 * the book. A search stopped by [pause] (its panel closed) runs again from the start on [resume].
 *
 * Every change to [hits] and [progress] is made in [scope]'s own context, which a stopped search never gets back
 * into, so a stopped search cannot leave its matches or a "Searching" behind. The reading itself runs in [worker].
 */
internal class SearchRun(
    private val scope: CoroutineScope,
    private val worker: CoroutineContext = Dispatchers.Default,
    private val debounceMs: Long = 0
) {
    private val _hits = MutableStateFlow<List<SearchHit>>(emptyList())
    val hits: StateFlow<List<SearchHit>> = _hits.asStateFlow()

    /** How much of the book the running search has read, 0 to 1; null when none is running. */
    private val _progress = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    private var job: Job? = null

    /** The search running now, and the one [pause] stopped before it finished, run again by [resume]. */
    private var running: SearchWork? = null
    private var stopped: SearchWork? = null

    /** Starts [work], stopping the search before it; [work] reports through the [SearchReport] it is given. */
    fun start(work: SearchWork) = launch(work, keep = 0)

    /** Stops any search and shows no matches. */
    fun clear() {
        job?.cancel()
        running = null
        stopped = null
        _hits.value = emptyList()
        _progress.value = null
    }

    /** Stops a running search, to be run again by [resume]; its matches so far stay. */
    fun pause() {
        if (_progress.value == null) return
        job?.cancel()
        _progress.value = null
        stopped = running
        running = null
    }

    /** Runs again a search [pause] stopped, keeping its matches on show until the new run has found more. */
    fun resume() {
        val work = stopped ?: return
        launch(work, keep = _hits.value.size)
    }

    private fun launch(work: SearchWork, keep: Int) {
        job?.cancel()
        stopped = null
        running = work
        _progress.value = 0f
        job = scope.launch {
            delay(debounceMs)
            if (keep == 0) _hits.value = emptyList()
            // The scope's dispatcher, without this job: the report runs as part of the work, and so is stopped with it.
            val here = coroutineContext.minusKey(Job)
            val report = SearchReport { found, done ->
                withContext(here) {
                    if (found.size > keep) _hits.value = found
                    _progress.value = done
                }
            }
            val all = withContext(worker) { work(report) }
            _hits.value = all
            _progress.value = null
            running = null
        }
    }
}

/** A search: it reads the book, reporting as it goes, and returns every match it found. */
internal typealias SearchWork = suspend (SearchReport) -> List<SearchHit>

/**
 * A search's reports as it reads [count] chapters or pages: whenever it has found another match worth showing (the
 * first [cap]), and at each hundredth of the way, not at every chapter. Also where a search typed over stops.
 */
internal class SearchProgress(private val count: Int, private val report: SearchReport, private val cap: Int) {
    private var shownHits = 0
    private var shownStep = 0

    /** The search is about to read item [index], having found [hits]. */
    suspend fun at(index: Int, hits: List<SearchHit>) {
        currentCoroutineContext().ensureActive()
        val found = minOf(hits.size, cap)
        val step = (index.toLong() * STEPS / count.coerceAtLeast(1)).toInt()
        if (found == shownHits && step == shownStep) return
        shownHits = found
        shownStep = step
        report.found(hits.take(cap), index.toFloat() / count)
    }

    private companion object {
        const val STEPS = 100
    }
}
