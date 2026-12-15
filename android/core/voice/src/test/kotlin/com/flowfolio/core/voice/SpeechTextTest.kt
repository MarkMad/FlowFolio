package com.flowfolio.core.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechTextTest {
    @Test
    fun `straightens curly apostrophes in contractions`() {
        assertEquals("She's fine", SpeechText.normalize("She\u2019s fine"))
    }

    @Test
    fun `strips quotes that are never spoken`() {
        assertEquals("smart and done", SpeechText.normalize("\u201Csmart\u201D and \u201Cdone\u201D"))
    }

    @Test
    fun `joins words hyphenated across line breaks including PDFium and soft hyphens`() {
        assertEquals("trying to keep up", SpeechText.normalize("try-\ning to keep up"))
        assertEquals("password security", SpeechText.normalize("pass-\r\n   word secu\u0002\r\nrity"))
        assertEquals("organization", SpeechText.normalize("organi\u00AD\nzation"))
        assertEquals("implementation", SpeechText.normalize("imple- mentation"))
    }

    @Test
    fun `turns newlines into spaces and collapses whitespace`() {
        assertEquals("one two three", SpeechText.normalize("one  two\n\n  three"))
    }

    @Test
    fun `replaces dashes and ellipsis with speakable forms`() {
        assertEquals("a, b, c...", SpeechText.normalize("a \u2014 b, c\u2026"))
    }

    @Test
    fun `leaves numbers and punctuation to the engine, taking out only what is never said`() {
        val cleaned = SpeechText.cleanForSpeech("● (by pass\uFFFDphrase 149 - cybercrime)")
        assertEquals("(by pass phrase 149 - cybercrime)", cleaned)
    }

    @Test
    fun `a sentence is never cut at a semicolon, colon or comma`() {
        val segments = SpeechText.segments("We tried three things: first, the lock; then the key. It opened.")
        assertEquals(
            listOf("We tried three things: first, the lock; then the key.", "It opened."),
            segments.map { it.text }
        )
    }

    @Test
    fun `assigns distinct pauses for title, subtitle, paragraph end, and mid-sentence page end`() {
        val page = """
            152 THE PHYSICAL SIDE OF CYBER SECURITY
            CHAPTER 4
            Protecting Personal Devices
            Security begins at the physical layer. Locks matter.

            Second paragraph starts here. And continues across the page without punctuation at the end
        """.trimIndent()
        val segments = SpeechText.segments(page)
        assertEquals(6, segments.size)
        assertEquals("CHAPTER 4", segments[0].text)
        assertEquals(SpeechText.TITLE_PAUSE_MS, segments[0].pauseMs)
        assertEquals("Protecting Personal Devices", segments[1].text)
        assertEquals(SpeechText.SUBTITLE_PAUSE_MS, segments[1].pauseMs)
        assertEquals("Security begins at the physical layer.", segments[2].text)
        assertEquals(SpeechText.SENTENCE_PAUSE_MS, segments[2].pauseMs)
        assertEquals("Locks matter.", segments[3].text)
        assertEquals(SpeechText.PARAGRAPH_PAUSE_MS, segments[3].pauseMs)
        assertEquals("Second paragraph starts here.", segments[4].text)
        assertEquals(SpeechText.SENTENCE_PAUSE_MS, segments[4].pauseMs)
        assertEquals("And continues across the page without punctuation at the end", segments[5].text)
        assertEquals(SpeechText.MID_SENTENCE_PAGE_PAUSE_MS, segments[5].pauseMs)
    }

    @Test
    fun `stitches hyphenated word across page boundary`() {
        val (cur, next) = SpeechText.stitchCrossPage(
            "152 HEADER\nThey bypassed the pass-\n152",
            "HEADER 153\nword protections easily."
        )
        // The word is said whole, and the sentence it is in is finished before the page turns.
        assertEquals("They bypassed the password protections easily.", cur.trim())
        assertEquals("", next?.trim())
    }

    @Test
    fun aSentenceCutByThePageBreakIsFinishedBeforeThePageTurns() {
        val (cur, next) = SpeechText.stitchCrossPage(
            "Voyager 2 used the gravity of Saturn, providing the",
            "first pictures ever\ntaken of these planets. The rover came later.\nIt is still there."
        )
        assertEquals(
            "Voyager 2 used the gravity of Saturn, providing the first pictures ever taken of these planets.",
            cur.trim()
        )
        assertEquals("The rover came later.\nIt is still there.", next)
        // One utterance for the whole sentence, so the voice does not stop in the middle of it.
        assertEquals(1, SpeechText.segments(cur).size)
    }

    @Test
    fun runningHeadsAndFoliosAreNotTakenForThePagesEdges() {
        val (cur, next) = SpeechText.stitchCrossPage(
            "The method goes on for a while and\n152",
            "Running Head 153\nends here. Then more."
        )
        assertEquals("The method goes on for a while and ends here.", SpeechText.normalize(cur).trim())
        assertEquals("Then more.", next?.trim())
    }

    @Test
    fun aPageIsLeftAsItIsWhereTheBreakCutsNoSentence() {
        // The page ends a sentence.
        assertEquals(
            "It ended." to "and then?",
            SpeechText.stitchCrossPage("It ended.", "and then?")
        )
        // The next page starts afresh (a capital: a heading, a name, a new sentence).
        assertEquals(
            "It goes on" to "Chapter Two\nText.",
            SpeechText.stitchCrossPage("It goes on", "Chapter Two\nText.")
        )
        // The sentence runs past the next page's first paragraph, or on for too long.
        assertEquals(
            "It goes on" to "and on\n\nNew paragraph.",
            SpeechText.stitchCrossPage("It goes on", "and on\n\nNew paragraph.")
        )
        // The next page starts with a list item, lettered or numbered in Roman numerals.
        assertEquals(
            "Access for free at openstax.org" to "b. The second answer.",
            SpeechText.stitchCrossPage("Access for free at openstax.org", "b. The second answer.")
        )
        assertEquals("It goes on" to "iv) The fourth.", SpeechText.stitchCrossPage("It goes on", "iv) The fourth."))
        val long = "and " + "on ".repeat(200) + "until here."
        assertEquals("It goes on" to long, SpeechText.stitchCrossPage("It goes on", long))
    }

    @Test
    fun aWordHyphenatedAcrossPagesIsSaidOnceWhole() {
        val first = "The system keeps the infor-"
        val second = "mation it needs.\nNext line here."
        // Reading on from the first page, which already said "information it needs.": no fragment at the top.
        assertEquals("Next line here.", SpeechText.normalize(SpeechText.continuingOnto(second, first)))
        // Starting on the second page: the word is said whole.
        assertEquals(
            "information it needs. Next line here.",
            SpeechText.normalize(SpeechText.startingOn(second, first))
        )
        // A page that does not continue a word is unchanged either way.
        assertEquals("Fresh start.", SpeechText.startingOn("Fresh start.", "The end."))
        assertEquals("Fresh start.", SpeechText.continuingOnto("Fresh start.", "The end."))
    }
}
