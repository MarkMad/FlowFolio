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

/** A search: it reads the book, reporting as it goes, and returns the matches so far and how to find more. */
internal typealias SearchWork = suspend (SearchReport) -> SearchResult

/** Every match found so far, and the search that goes on from the last one ([next]), null once the book is read. */
internal data class SearchResult(val hits: List<SearchHit>, val next: SearchWork? = null)

/**
 * The reader's in-book search, one at a time. A big book takes many seconds to search (ADR-0061), so the matches
 * show as they are found and [progress] says the search is still going, rather than "No matches" before it has read
 * the book. A search stops at a batch of matches with [more] true, and [continueSearch] finds the next batch from
 * where it stopped. A search stopped by [pause] (its panel closed) runs again on [resume].
 *
 * Every change to [hits], [progress] and [more] is made in [scope]'s own context, which a stopped search never gets
 * back into, so a stopped search cannot leave its matches or a "Searching" behind. The reading runs in [worker].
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

    /** True when the last search stopped at a batch of matches with more of the book to read. */
    private val _more = MutableStateFlow(false)
    val more: StateFlow<Boolean> = _more.asStateFlow()

    private var job: Job? = null

    /** The search running now, the one [pause] stopped before it finished, and the one finding the next batch. */
    private var running: SearchWork? = null
    private var stopped: SearchWork? = null
    private var next: SearchWork? = null

    /** Starts [work], stopping the search before it; [work] reports through the [SearchReport] it is given. */
    fun start(work: SearchWork) = launch(work, keep = 0)

    /** Finds the next batch of matches after the last search's, keeping those on show. */
    fun continueSearch() {
        val work = next ?: return
        launch(work, keep = _hits.value.size)
    }

    /** Stops any search and shows no matches. */
    fun clear() {
        job?.cancel()
        running = null
        stopped = null
        next = null
        _hits.value = emptyList()
        _progress.value = null
        _more.value = false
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
        next = null
        running = work
        _progress.value = 0f
        _more.value = false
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
            val result = withContext(worker) { work(report) }
            _hits.value = result.hits
            _progress.value = null
            running = null
            next = result.next
            _more.value = result.next != null
        }
    }
}

/**
 * A search's reports as it reads [count] chapters or pages: whenever it has found another match, and at each
 * hundredth of the way, not at every chapter. Also where a search typed over stops.
 */
internal class SearchProgress(private val count: Int, private val report: SearchReport) {
    private var shownHits = 0
    private var shownStep = 0

    /** The search is about to read item [index], having found [hits] after the earlier batches' [before]. */
    suspend fun at(index: Int, before: List<SearchHit>, hits: List<SearchHit>) {
        currentCoroutineContext().ensureActive()
        val step = (index.toLong() * STEPS / count.coerceAtLeast(1)).toInt()
        if (hits.size == shownHits && step == shownStep) return
        shownHits = hits.size
        shownStep = step
        report.found(before + hits, index.toFloat() / count)
    }

    private companion object {
        const val STEPS = 100
    }
}

/** Where a search goes on from: a chapter (or a PDF's page) and the first character in it not yet searched. */
internal data class SearchFrom(val unit: Int = 0, val char: Int = 0)

/** One batch's matches, and where the next match is ([next]), null when the book holds no more. */
internal data class SearchBatch(val hits: List<SearchHit>, val next: SearchFrom?)

/**
 * Up to [cap] matches over [count] chapters or pages from [from], after the earlier batches' [before]. The batch stops
 * at the match after its last and says where it is, so "Continue searching" is offered only when there is more to
 * find and goes on from exactly there. [textOf] gives an item's text (null to pass it by), [matches] the matches in
 * it, and [hitOf] makes a result of one.
 */
@Suppress("LongParameterList") // the walk and the three steps that are the book's own
internal suspend fun <T> searchBatch(
    count: Int,
    from: SearchFrom,
    cap: Int,
    progress: SearchProgress,
    before: List<SearchHit>,
    textOf: suspend (Int) -> T?,
    matches: (T) -> List<IntRange>,
    hitOf: (Int, T, IntRange) -> SearchHit
): SearchBatch {
    val hits = ArrayList<SearchHit>()
    for (unit in from.unit until count) {
        progress.at(unit, before, hits)
        val text = textOf(unit) ?: continue
        val skip = if (unit == from.unit) from.char else 0
        for (range in matches(text)) {
            if (range.first < skip) continue
            if (hits.size == cap) return SearchBatch(hits, SearchFrom(unit, range.first))
            hits += hitOf(unit, text, range)
        }
    }
    return SearchBatch(hits, null)
}
