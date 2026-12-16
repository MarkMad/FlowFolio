package com.flowfolio.core.reflow

/**
 * Parsed chapters, kept while their text fits [budget] characters, the least recently used going first (ADR-0061).
 * A chapter is parsed once at a time however many threads ask for it (the layout runs on all cores); others wait for
 * it. The chapter just parsed always stays, even when it alone is over the budget.
 */
internal class ChapterCache(size: Int, private val budget: Long, private val load: (Int) -> Chapter) {
    private val locks = Array(size) { Any() }

    /** Least recently used first: [hit] moves a chapter asked for again to the end (so [peek] can look without). */
    private val held = LinkedHashMap<Int, Chapter>()
    private var chars = 0L

    /** Characters held now. */
    val heldChars: Long get() = synchronized(this) { chars }

    fun get(index: Int): Chapter = hit(index) ?: synchronized(locks[index]) { hit(index) ?: loaded(index) }

    /** Parses [index] (under its lock) and lets the least recently used chapters go while over the budget. */
    private fun loaded(index: Int): Chapter {
        val chapter = load(index)
        synchronized(this) {
            held[index] = chapter
            chars += chapter.length
            val oldest = held.entries.iterator()
            while (chars > budget && oldest.hasNext()) {
                val e = oldest.next()
                if (e.key == index) continue
                chars -= e.value.length
                oldest.remove()
            }
        }
        return chapter
    }

    private fun hit(index: Int): Chapter? = synchronized(this) { held.remove(index)?.also { held[index] = it } }

    /** The chapter at [index] if it is parsed now, without parsing it or counting it as used. */
    fun peek(index: Int): Chapter? = synchronized(this) { held[index] }

    /** The chapters parsed now, by index. */
    fun parsed(): Map<Int, Chapter> = synchronized(this) { LinkedHashMap(held) }
}
