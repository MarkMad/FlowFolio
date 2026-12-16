package com.flowfolio.feature.reader

import com.flowfolio.core.model.OutlineEntry

/** What the reader knows for moving around a book: its outline and printed page labels (null where none). */
data class BookNavigation(val outline: List<OutlineEntry> = emptyList(), val labels: List<String?> = emptyList())

/** Pure helpers behind Go to page, the contents list and the scrubber. */
internal object PageLookup {
    /**
     * The page (0-based) the reader typed: a printed label first ("xiv", "214"), as books are cited by their printed
     * numbers; otherwise a plain number counted from the first page (1-based). Null when nothing matches.
     */
    fun resolve(input: String, labels: List<String?>, pageCount: Int): Int? {
        val text = input.trim()
        val byLabel = labels.indexOfFirst { it != null && it.equals(text, ignoreCase = true) }
        return when {
            text.isEmpty() -> null
            byLabel in 0 until pageCount -> byLabel
            else -> text.toIntOrNull()?.takeIf { it in 1..pageCount }?.minus(1)
        }
    }

    /**
     * Index of the contents entry for chapter [input] (digits, as typed in the contents' chapter search), or null. An
     * entry whose title's first number is it wins ("Chapter 1000 Ships" over "Chapter 12 - 1000 Ships" for 1000);
     * otherwise the first title with it as a number of its own (not inside 10600), as some titles number further in.
     */
    fun chapterNumbered(outline: List<OutlineEntry>, input: String): Int? {
        val number = input.trim().trimStart('0').ifEmpty { input.trim() }
        if (number.isEmpty() || !number.all(Char::isDigit)) return null
        val own = Regex("(?<!\\d)0*$number(?!\\d)")
        return outline.indexOfFirst { NUMBER.find(it.title)?.value?.trimStart('0')?.ifEmpty { "0" } == number }
            .takeIf { it >= 0 }
            ?: outline.indexOfFirst { own.containsMatchIn(it.title) }.takeIf { it >= 0 }
    }

    private val NUMBER = Regex("\\d+")

    /**
     * Index of the outline entry the page belongs to: the one starting closest before or on it (the later entry on a
     * tie, so a section beats its chapter), or -1. Going by page rather than list order matters because outlines are
     * not always sorted (OpenStax ends with a bookmark to page 1 named after the file).
     */
    fun chapterAt(outline: List<OutlineEntry>, page: Int): Int {
        var best = -1
        outline.forEachIndexed { i, entry ->
            if (entry.pageIndex in 0..page && (best < 0 || entry.pageIndex >= outline[best].pageIndex)) best = i
        }
        return best
    }

    /**
     * The top-level (depth 0) outline entry [page] falls under, or null when the book has no such chapter: the one
     * starting closest before or on it, going by page rather than list order (an OpenStax outline's last entry points
     * back to page 1 under the book's own name, which list order made every page's chapter). On a tie the earlier
     * entry wins, for the same reason.
     */
    fun chapterTitleAt(outline: List<OutlineEntry>, page: Int): String? {
        var best: OutlineEntry? = null
        for (entry in outline) {
            val later = best == null || entry.pageIndex > best.pageIndex
            if (entry.depth == 0 && entry.pageIndex in 0..page && later) best = entry
        }
        return best?.title
    }

    /** The section (depth >= 1) [page] is in, or null when the page sits in no section. */
    fun subtitleAt(outline: List<OutlineEntry>, page: Int): String? {
        val i = chapterAt(outline, page)
        if (i < 0) return null
        val entry = outline[i]
        return entry.title.takeIf { entry.depth > 0 }
    }

    /** The page's printed label, or its 1-based number when the PDF has none. */
    fun labelOf(page: Int, labels: List<String?>): String = labels.getOrNull(page) ?: (page + 1).toString()
}
