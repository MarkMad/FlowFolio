package com.flowfolio.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-book search snippets (ADR-0052): blocks keep a space between them, and one letter finds nothing. */
class SearchSnippetTest {
    @Test
    fun blocksPartedByABreakReadWithASpace() {
        val text = "Brief Contents\nTitle Page"
        val range = text.indexOf("Title")..(text.indexOf("Title") + 4)
        assertEquals("Brief Contents Title Page", snippet(text, range))
    }

    @Test
    fun aLongTextIsCutWithEllipses() {
        val text = "a".repeat(100) + "whale" + "b".repeat(100)
        val at = text.indexOf("whale")
        assertEquals("…" + "a".repeat(10) + "whale" + "b".repeat(10) + "…", snippet(text, at..at + 4, radius = 10))
    }

    @Test
    fun matchesAreCaseBlindAndBlankFindsNothing() {
        assertEquals(2, findMatches("Whale whale", "whale").size)
        assertTrue(findMatches("anything", "  ").isEmpty())
    }
}
