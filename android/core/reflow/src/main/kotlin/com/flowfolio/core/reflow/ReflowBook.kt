package com.flowfolio.core.reflow

import android.graphics.BitmapFactory
import com.flowfolio.core.epub.EpubArchive
import com.flowfolio.core.epub.EpubPackage
import com.flowfolio.core.epub.NavPoint
import java.util.Locale

/**
 * An EPUB ready to paginate: its chapters parsed, then laid out into pages for a [PageSpec] (pane size and text
 * size). Locators (chapter and character offset) map to pages after any re-layout.
 *
 * ADR-0061: a book of ordinary size is parsed whole when it opens and behaves as it always has. A [big] one (web-novel
 * compilations of thousands of chapters) is parsed a chapter at a time as it is needed, in a cache bounded by
 * [cacheChars], and only the chapters near the reader keep their laid-out pages. [bigBytes] is the XHTML size over
 * which a book is big.
 */
@Suppress("TooManyFunctions") // laying out, mapping locators and pages, and the book's contents, notes and islands
class ReflowBook(
    val archive: EpubArchive,
    val pkg: EpubPackage,
    cacheChars: Long = defaultCacheChars(),
    bigBytes: Long = BIG_BYTES
) {
    val locale: Locale = pkg.metadata.language?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()

    /** Reading order (linear spine items): their paths. */
    private val spine: List<String> =
        pkg.spine.filter { it.linear && it.mediaType.contains("html") }.ifEmpty { pkg.spine }.map { it.path }

    /** Each chapter's size in the zip, for estimating its text before it is parsed (0 when unknown). */
    private val bytes = LongArray(spine.size) { i -> archive.sizeOf(spine[i])?.takeIf { it >= 0 } ?: 0L }

    /** Each chapter's text length once it has been parsed; -1 before. */
    private val lengths = IntArray(spine.size) { -1 }
    private val parsedChars = java.util.concurrent.atomic.AtomicLong()
    private val parsedBytes = java.util.concurrent.atomic.AtomicLong()

    /** Too big to parse whole or lay out whole in the background (ADR-0061). */
    val big: Boolean = bytes.sum() > bigBytes

    /** Only a big book lets parsed chapters go: an ordinary one is held whole, however small the heap. */
    private val cache = ChapterCache(spine.size, if (big) cacheChars else Long.MAX_VALUE, ::parse)

    /**
     * Reading order, parsed: a chapter is parsed when first asked for, and a big book's least recently used ones are
     * let go and parsed again when asked for again.
     */
    val chapters: List<Chapter> = object : AbstractList<Chapter>() {
        override val size get() = spine.size

        override fun get(index: Int): Chapter {
            if (index !in spine.indices) throw IndexOutOfBoundsException("chapter $index of ${spine.size}")
            return cache.get(index)
        }
    }

    private val chapterByPath: Map<String, Int> = spine.withIndex().associate { (i, path) -> path to i }

    /** Called with each chapter as it is parsed (also again, after a big book let it go); for island indexes. */
    @Volatile var onParsed: ((Int, Chapter) -> Unit)? = null

    /** Island markup is packed as chapters are parsed, once [packIslands] has run. */
    @Volatile private var packing = false

    init {
        if (!big) spine.indices.forEach(cache::get)
    }

    /** Book-internal path of chapter [index]. */
    fun chapterPath(index: Int): String = spine[index]

    /** [index] if it is parsed now, without parsing it. */
    fun parsedChapter(index: Int): Chapter? = cache.peek(index)

    /** The chapters parsed now, by index. */
    fun parsedChapters(): Map<Int, Chapter> = cache.parsed()

    /**
     * Chapter [index] for reading through once (search, carrying highlights over, placing an anchor): the parsed one
     * when it is held, else in a big book a parse of its own that the cache does not keep and the island index never
     * sees, so the chapters near the reader stay as they are (ADR-0061). The last one read aside is kept, so lookups
     * one after another in the same chapter (carrying highlights over) parse it once.
     */
    fun chapterAside(index: Int): Chapter = cache.peek(index) ?: when {
        !big -> chapters[index]

        else -> lastAside?.takeIf { it.first == index }?.second
            ?: (read(index) ?: missing(index)).also { lastAside = index to it }
    }

    @Volatile private var lastAside: Pair<Int, Chapter>? = null

    /** Parses chapter [index], with no side effects; null when the book lacks its file. */
    private fun read(index: Int): Chapter? {
        val data = archive.read(spine[index]) ?: return null
        // Island ids by chapter (ADR-0061): the same whichever chapters were parsed first, which IslandStore needs.
        var local = 0
        val base = index.coerceAtMost(MAX_ID_CHAPTER) * ISLANDS_PER_CHAPTER
        return ChapterParser(spine[index]) { base + local++ }.parse(data)
    }

    private fun missing(index: Int) = Chapter(spine[index], emptyList(), emptyMap(), emptyMap(), 0)

    private fun parse(index: Int): Chapter {
        val read = read(index)
        val chapter = read ?: missing(index)
        if (lengths[index] < 0 && read != null) {
            parsedChars.addAndGet(chapter.length.toLong())
            parsedBytes.addAndGet(bytes[index])
        }
        lengths[index] = chapter.length
        if (packing) chapter.blocks.flatMap(::markupOf).forEach(PackedText::pack)
        onParsed?.invoke(index, chapter)
        return chapter
    }

    /** Chapter [index]'s text length: exact once it has been parsed, else estimated from its size. */
    fun lengthOf(index: Int): Int {
        lengths[index].takeIf { it >= 0 }?.let { return it }
        val chars = parsedChars.get()
        val size = parsedBytes.get()
        val ratio = if (chars > 0 && size > 0) chars.toDouble() / size else DEFAULT_CHARS_PER_BYTE
        return (bytes[index] * ratio).toInt().coerceAtLeast(0)
    }

    /** The current layout; [paginate] replaces it. */
    lateinit var spec: PageSpec
        private set
    var pages: List<Page> = emptyList()
        private set

    /** First page of each chapter in [pages] (its blank page, when it has one). */
    private var chapterStart = IntArray(0)

    /** Each chapter's own pages, laid out or estimated; [join] puts them together, with blanks, as [pages]. */
    private var byChapter: Array<List<Page>> = emptyArray()

    /**
     * Spread pairing to keep, as `Spreads` counts it (1 with the cover on its own, else 0), or null in single-page
     * layout. In a spread every chapter after the first starts on a left page (ADR-0041).
     */
    private var spreadShift: Int? = null

    /** The blank page before each chapter that needs one, made once per layout so cached images can follow it. */
    private var blanks: Array<Page?> = emptyArray()

    /** Image sizes by path, read once; [NO_SIZE] for images that can't be read. Chapters are laid out in parallel. */
    private val imageSizes = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()

    /** Which chapters are laid out exactly; the others hold estimated pages until [applyRest]. */
    private var exact = BooleanArray(0)

    /**
     * Which chapters hold their pages' text layouts. Always the same as [exact] in an ordinary book; in a big one
     * ([trimAround]) a chapter laid out once can keep only its pages' places, to be laid out again when shown.
     */
    private var drawable = BooleanArray(0)

    /** Raised by every [paginate]; work for an older layout is dropped. */
    var generation = 0
        private set

    /** Every chapter is laid out exactly (no estimates left). */
    val complete: Boolean get() = exact.all { it }

    /**
     * Lays the book out for [spec]. [density] turns CSS pixels (images) into screen pixels; [islandSize] gives
     * measured islands (null: placeholder size). [spreadShift] keeps chapters on their own spreads (see the property).
     * With a [first] chapter, only that chapter is laid out now (ADR-0041: the reader's page shows within 300 ms
     * wherever it is in the book); every other chapter gets pages estimated from its text per page, until [layOutRest]
     * and [applyRest] replace them. In a spread the first chapter still starts on a left page, so the spread shown
     * never re-pairs; only page numbers settle.
     */
    fun paginate(
        spec: PageSpec,
        density: Float,
        first: Int = -1,
        islandSize: (Int) -> Pair<Int, Int>? = { null },
        spreadShift: Int? = null
    ): Paginator {
        this.spec = spec
        this.spreadShift = spreadShift
        generation++
        // The old layout's text layouts go now, not after the new ones are built: holding both made the collector work
        // through the layout (270 ms on a fresh open, 450 ms or more on a re-layout).
        pages = emptyList()
        byChapter = emptyArray()
        blanks = arrayOfNulls(chapters.size)
        val paginator = Paginator(spec) { block ->
            when (block) {
                is Block.Image -> imageSize(block.path)?.let { (w, h) ->
                    (w * density).toInt() to (h * density).toInt()
                }

                is Block.Island -> islandSize(block.id)

                is Block.Text -> null
            }
        }
        // A big book is never laid out whole (ADR-0061): its reader's chapter, or its first.
        val now = when {
            first in chapters.indices -> listOf(first)
            big -> listOf(0)
            else -> chapters.indices.toList()
        }
        exact = BooleanArray(chapters.size) { it in now }
        drawable = exact.copyOf()
        val laidOut = layOutAll(paginator, now)
        perPage = charsPerPage(laidOut, spec)
        byChapter = Array(chapters.size) { i -> laidOut[i] ?: estimate(i, perPage) }
        join()
        return paginator
    }

    /** Text per page in the current layout, for estimating the chapters not laid out. */
    private var perPage = 1f

    /**
     * Text per page for estimates: from the chapters laid out, or, when they hold too little text to tell (a title
     * page), from the page's size in lines and characters.
     */
    private fun charsPerPage(laidOut: Map<Int, List<Page>>, spec: PageSpec): Float {
        val chars = laidOut.keys.sumOf { lengthOf(it) }
        val count = laidOut.values.sumOf { it.size }
        if (chars >= MIN_SAMPLE_CHARS && count > 0) return chars.toFloat() / count
        val perLine = spec.width / (spec.bodyPx * AVERAGE_CHAR_EMS)
        val lines = spec.height / (spec.bodyPx * spec.lineSpacing)
        return perLine * lines
    }

    /**
     * Pages standing in for [chapter] until it is laid out: empty, evenly over its text, so locators still map. A big
     * book's chapters not parsed yet are estimated from their size (ADR-0061).
     */
    private fun estimate(chapter: Int, charsPerPage: Float): List<Page> {
        val length = lengthOf(chapter)
        val count = (length / charsPerPage.coerceAtLeast(1f)).toInt().coerceAtLeast(1)
        return List(count) { k -> Page(chapter, emptyList(), length * k / count, length * (k + 1) / count) }
    }

    /**
     * [pages] from each chapter's pages: in a spread, a blank page before every chapter after the first that would
     * otherwise start on a right page (ADR-0041).
     */
    private fun join() {
        val all = ArrayList<Page>()
        val starts = IntArray(chapters.size)
        val shift = spreadShift
        for (i in chapters.indices) {
            starts[i] = all.size
            if (shift != null && i > 0 && (all.size + shift) % 2 == 1) {
                all += blanks[i] ?: Page(i, emptyList(), 0, 0).also { blanks[i] = it }
            }
            all += byChapter[i]
        }
        pages = all
        chapterStart = starts
    }

    /**
     * The chapters still estimated, laid out with [paginator]. Reads only the parsed chapters, so it can run while
     * pages are drawn; the result goes to [applyRest].
     */
    fun layOutRest(paginator: Paginator): Map<Int, List<Page>> =
        if (big) emptyMap() else layOutAll(paginator, exact.indices.filter { !exact[it] })

    /**
     * [indices]' chapters laid out at once on the device's cores: chapters are independent (each builds its own text
     * layouts and paints; image sizes are a concurrent map).
     */
    private fun layOutAll(paginator: Paginator, indices: List<Int>): Map<Int, List<Page>> = indices.parallelStream()
        .map { it to paginator.paginate(it, chapters[it]) }
        .collect(java.util.stream.Collectors.toMap({ it.first }, { it.second }))

    /**
     * Puts [rest] in place of the estimates. Chapters laid out exactly in the meantime ([repaginate]) keep their pages;
     * pages already laid out keep their objects, so whoever holds one can find its new number.
     */
    fun applyRest(rest: Map<Int, List<Page>>) {
        for ((i, laidOut) in rest) {
            if (exact[i]) continue
            byChapter[i] = laidOut
            exact[i] = true
            drawable[i] = true
        }
        join()
    }

    /**
     * Lays out one chapter again with [paginator] (from the last [paginate]), for example once its islands have their
     * sizes. Other chapters keep their pages; only page numbers after it move.
     */
    fun repaginate(chapter: Int, paginator: Paginator) {
        byChapter[chapter] = paginator.paginate(chapter, chapters[chapter])
        exact[chapter] = true
        drawable[chapter] = true
        join()
    }

    /**
     * The chapters of [pages] whose pages are not ready to draw (estimated, or let go by [trimAround]); empty in an
     * ordinary book, whose background layout does them all.
     */
    fun undrawnChapters(pages: List<Int>): List<Int> {
        if (!big) return emptyList()
        return pages.mapNotNull { this.pages.getOrNull(it)?.chapter }.distinct().filter {
            it in drawable.indices &&
                !drawable[it]
        }
    }

    /**
     * [chapters] laid out with [paginator], for [applyNear]. Reads only the chapters, so it can run off the thread that
     * reads pages (ADR-0061).
     */
    fun layOutChapters(chapters: List<Int>, paginator: Paginator): Map<Int, List<Page>> =
        chapters.associateWith { paginator.paginate(it, this.chapters[it]) }

    /**
     * Puts in chapters laid out by [layOutChapters], then, in a big book, keeps text layouts only for those and the
     * chapters within [NEAR_CHAPTERS] of [center] (ADR-0061). The others keep their pages' places. The chapters just
     * laid out are the ones about to be shown, so letting any go would have the reader ask for it again at once.
     */
    fun applyNear(laidOut: Map<Int, List<Page>>, center: Int) {
        for ((c, pages) in laidOut) {
            byChapter[c] = pages
            exact[c] = true
            drawable[c] = true
        }
        if (big) trimAround(center, laidOut.keys)
        join()
    }

    /** A big book's chapters far from [center], but for [keep], keep their pages' places but let their layouts go. */
    private fun trimAround(center: Int, keep: Set<Int>) {
        for (c in drawable.indices) {
            if (!drawable[c] || c in keep || kotlin.math.abs(c - center) <= NEAR_CHAPTERS) continue
            byChapter[c] = byChapter[c].map { Page(c, emptyList(), it.start, it.end) }
            drawable[c] = false
        }
    }

    fun imageSize(path: String): Pair<Int, Int>? = imageSizes.getOrPut(path) {
        archive.read(path)?.let { bytes ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth > 0) o.outWidth to o.outHeight else null
        } ?: NO_SIZE
    }.takeIf { it !== NO_SIZE }

    /** Where [page] starts. */
    fun locatorOf(page: Int): Locator = pages.getOrNull(page)?.let { Locator(it.chapter, it.start) } ?: Locator(0, 0)

    /** The page showing [locator]: the last page of its chapter starting at or before it. */
    fun pageOf(locator: Locator): Int {
        if (pages.isEmpty()) return 0
        val chapter = locator.chapter.coerceIn(0, chapters.size - 1)
        val first = chapterStart[chapter]
        val last = if (chapter + 1 < chapters.size) chapterStart[chapter + 1] - 1 else pages.size - 1
        var page = first
        for (p in first..last) if (pages[p].start <= locator.offset) page = p else break
        return page
    }

    /** A book-internal href (`OEBPS/ch02.xhtml#sec`) as a locator, or null when it is not in the reading order. */
    fun locatorOf(href: String): Locator? = placeOf(href, read = true)

    /**
     * [href] as a locator. With [read] false, a big book does not parse a chapter just to place one of its contents
     * entries or printed page numbers, which are listed for the whole book at once (ADR-0061): until the chapter is
     * parsed, its anchors stand at its start.
     */
    private fun placeOf(href: String, read: Boolean): Locator? {
        val chapter = chapterByPath[href.substringBefore('#')] ?: return null
        val anchor = href.substringAfter('#', "").takeIf { it.isNotEmpty() }
        return Locator(chapter, anchor?.let { anchorOf(chapter, it, read) } ?: 0)
    }

    private fun anchorOf(chapter: Int, anchor: String, read: Boolean): Int? {
        val c = if (read || !big) chapterAside(chapter) else cache.peek(chapter)
        return c?.anchors?.get(anchor)
    }

    /** The book's contents with the page each entry starts on, flattened with depth. */
    fun contents(): List<Triple<Int, String, Int>> {
        val out = ArrayList<Triple<Int, String, Int>>()
        fun walk(points: List<NavPoint>, depth: Int) {
            for (p in points) {
                placeOf(p.href, read = false)?.let { out += Triple(depth, p.label, pageOf(it)) }
                walk(p.children, depth + 1)
            }
        }
        walk(pkg.toc, 0)
        return out
    }

    /**
     * The printed page number each screen page starts in, from the book's page list (null before the first listed
     * page, or when the book has no page list).
     */
    fun printedPages(): List<String?> {
        val marks = pageMarks().sortedBy { it.first }
        if (marks.isEmpty()) return List(pages.size) { null }
        var m = -1
        return pages.map { page ->
            val at = Locator(page.chapter, page.start)
            while (m + 1 < marks.size && marks[m + 1].first <= at) m++
            marks.getOrNull(m)?.second
        }
    }

    /**
     * The page list's places and labels. A big book does not parse a chapter for this (ADR-0061): the markers of a
     * chapter not parsed now are spread evenly over its estimated length, in their order. A converted book marks every
     * printed page, so they fall about where those pages do, and exactly once the reader comes near.
     */
    private fun pageMarks(): List<Pair<Locator, String>> {
        val listed = pkg.pageList.mapNotNull { p ->
            val chapter = chapterByPath[p.href.substringBefore('#')] ?: return@mapNotNull null
            Triple(chapter, p.href.substringAfter('#', "").takeIf { it.isNotEmpty() }, p.label)
        }
        return listed.groupBy { it.first }.flatMap { (chapter, inChapter) ->
            val held = if (big) cache.peek(chapter) else chapters[chapter]
            val length = lengthOf(chapter).toLong()
            inChapter.mapIndexed { k, (_, anchor, label) ->
                val offset = when {
                    anchor == null -> 0
                    held != null -> held.anchors[anchor] ?: 0
                    else -> (length * k / inChapter.size).toInt()
                }
                Locator(chapter, offset) to label
            }
        }
    }

    /**
     * A converted PDF's pages (ADR-0045): the converter's page markers (`#page-N`) by chapter, in reading order;
     * empty for any other EPUB. Their places in a chapter are read when asked for, since a big book has not parsed
     * most of its chapters (ADR-0061).
     */
    private val sourceMarks: List<SourceMark> by lazy {
        pkg.pageList.mapNotNull { p ->
            val n = p.href.substringAfter(SOURCE_PAGE, "").toIntOrNull() ?: return@mapNotNull null
            val chapter = chapterByPath[p.href.substringBefore('#')] ?: return@mapNotNull null
            SourceMark(chapter, p.href.substringAfter('#', "").takeIf { it.isNotEmpty() }, n - 1)
        }.sortedBy { it.chapter }
    }

    /** Where PDF page [page] (0-based) starts in this book, or the nearest page before it; null without markers. */
    fun locatorOfSourcePage(page: Int): Locator? {
        val mark = sourceMarks.firstOrNull { it.page == page }
            ?: sourceMarks.lastOrNull { it.page < page }
            ?: return null
        return Locator(mark.chapter, mark.anchor?.let { anchorOf(mark.chapter, it, read = true) } ?: 0)
    }

    /** The PDF page (0-based) [locator] is in; null without markers. */
    fun sourcePageOf(locator: Locator): Int? {
        val inChapter = sourceMarks.filter { it.chapter == locator.chapter }
        if (inChapter.isNotEmpty()) {
            // The chapter is read once for all its markers.
            val anchors = chapterAside(locator.chapter).anchors
            val here = inChapter.map { (it.anchor?.let(anchors::get) ?: 0) to it.page }
                .sortedBy { it.first }.lastOrNull { it.first <= locator.offset }
            if (here != null) return here.second
        }
        return (sourceMarks.lastOrNull { it.chapter < locator.chapter } ?: sourceMarks.firstOrNull())?.page
    }

    /** A footnote's text for a link [href] that points at one, else null. */
    fun footnote(href: String): CharSequence? {
        val chapter = chapterByPath[href.substringBefore('#')] ?: return null
        return chapters[chapter].footnotes[href.substringAfter('#', "")]
    }

    /**
     * [chapter]'s text for searching: its blocks in reading order with each character's chapter offset (images and
     * islands stand as a single newline at their place, so offsets stay aligned). A newline also parts two text blocks,
     * whose offsets may run straight on, so a heading and the paragraph after it are not one word to search or to show
     * ("Purnesse FamilyAs Ves"); it takes the next block's offset. Used by in-book search (Phase 6 M1);
     * a big book's chapters are read aside, so searching it keeps the chapters near the reader (ADR-0061).
     */
    fun chapterText(chapter: Int): Pair<String, IntArray> {
        if (chapter !in spine.indices) return "" to IntArray(0)
        val c = chapterAside(chapter)
        val text = StringBuilder(c.length)
        val offsets = ArrayList<Int>(c.length)
        for (block in c.blocks) {
            when (block) {
                is Block.Text -> {
                    val s = block.text
                    if (text.isNotEmpty() && text.last() != SEARCH_BREAK) {
                        text.append(SEARCH_BREAK)
                        offsets.add(block.start)
                    }
                    for (i in 0 until s.length) {
                        text.append(s[i])
                        offsets.add(block.start + i)
                    }
                }

                is Block.Image, is Block.Island -> {
                    text.append(SEARCH_BREAK)
                    offsets.add(block.start)
                }
            }
        }
        return text.toString() to offsets.toIntArray()
    }

    /**
     * Packs every island's markup (M3 EPUB memory): run in the background once the book is open, so opening is not
     * slowed; markup is read as it is until then.
     */
    fun packIslands() {
        packing = true
        cache.parsed().values.asSequence().flatMap { it.blocks }.flatMap(::markupOf).forEach(PackedText::pack)
    }

    /** The ids of [chapter]'s equations (`math` islands), without unpacking their markup. */
    fun mathIds(chapter: Int): List<Int> = chapters[chapter].blocks.flatMap { b ->
        when (b) {
            is Block.Island -> listOfNotNull(b.id.takeIf { b.kind == "math" })

            is Block.Text -> b.text.getSpans(0, b.text.length, IslandSpan::class.java)
                .filter { it.kind == "math" }.map { it.id }

            is Block.Image -> emptyList()
        }
    }

    /** Every island in reading order, with its chapter (block islands and inline ones). */
    fun islands(chapter: Int): List<Pair<Int, String>> = chapters[chapter].blocks.flatMap { b ->
        when (b) {
            is Block.Island -> listOf(b.id to b.xml)
            is Block.Text -> b.text.getSpans(0, b.text.length, IslandSpan::class.java).map { it.id to it.xml }
            is Block.Image -> emptyList()
        }
    }
}

/** The island markup in [b]: a block island's, or the inline ones in its text. */
private fun markupOf(b: Block): List<PackedText> = when (b) {
    is Block.Island -> listOf(b.packed)
    is Block.Text -> b.text.getSpans(0, b.text.length, IslandSpan::class.java).map { it.packed }
    is Block.Image -> emptyList()
}

/** The converter's page marker id (docs/conversion-spec.md, section 2). */
private const val SOURCE_PAGE = "#page-"

/** A converted PDF's page marker: the chapter it is in, its anchor there and the 0-based PDF page. */
private class SourceMark(val chapter: Int, val anchor: String?, val page: Int)

/** XHTML bytes over which a book is big (ADR-0061): about 4 M characters at half a character per byte. */
private const val BIG_BYTES = 8_000_000L

/** Text per byte of XHTML before any chapter has been parsed: prose is near 0.95, equation-heavy books near 0.5. */
private const val DEFAULT_CHARS_PER_BYTE = 0.75

/** Room in each chapter's range of island ids; ids stay below Int.MAX_VALUE up to [MAX_ID_CHAPTER] chapters. */
private const val ISLANDS_PER_CHAPTER = 65_536
private const val MAX_ID_CHAPTER = Int.MAX_VALUE / ISLANDS_PER_CHAPTER - 1

/** Chapters each side of the reader's that keep their text layouts in a big book. */
private const val NEAR_CHAPTERS = 2

/** The parsed-chapter cache: characters per byte of heap (ADR-0061, about 8 M characters on a 256 MB heap). */
private const val HEAP_PER_CACHED_CHAR = 32

/** The parsed-chapter cache's budget for this process. */
fun defaultCacheChars(): Long = Runtime.getRuntime().maxMemory() / HEAP_PER_CACHED_CHAR

/** A chapter with less text than this is too small to estimate the others' pages from. */
private const val MIN_SAMPLE_CHARS = 2_000

/** The average character's width in ems, for estimating pages from the page's size alone. */
private const val AVERAGE_CHAR_EMS = 0.5f

/** Marks an image whose size couldn't be read (a concurrent map holds no nulls). */
private val NO_SIZE = -1 to -1

/** Stands for an image or island in [chapterText]'s searchable text. */
private const val SEARCH_BREAK = '\n'
