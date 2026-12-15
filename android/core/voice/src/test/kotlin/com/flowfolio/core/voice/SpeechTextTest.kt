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

    private fun texts(speech: PageSpeech) = speech.segments.map { it.text }

    @Test
    fun `stitches hyphenated word across page boundary`() {
        val first = "152 HEADER\nThey bypassed the pass-\n152"
        val second = "HEADER 153\nword protections easily."
        // The word is said whole, and the sentence it is in is said as one, on the page it starts on.
        val speech = SpeechText.pageSpeech(first, null, second, continuing = false)
        assertEquals(listOf("They bypassed the password protections easily."), texts(speech))
        assertEquals(emptyList<String>(), texts(SpeechText.pageSpeech(second, first, null, continuing = true)))
    }

    @Test
    fun aSentenceCutByThePageBreakIsOneUtteranceThatKnowsWhereTheNextPageBegins() {
        val first = "The book begins here.\nVoyager 2 used the gravity of Saturn, providing the"
        val second = "first pictures ever\ntaken of these planets. The rover came later.\nIt is still there."
        val speech = SpeechText.pageSpeech(first, null, second, continuing = false)
        val sentence = "Voyager 2 used the gravity of Saturn, providing the first pictures ever taken of these planets."
        assertEquals(listOf("The book begins here.", sentence), texts(speech))
        assertEquals(Overleaf(1, sentence.indexOf("first")), speech.overleaf)
        assertEquals(listOf("first pictures ever taken of these planets."), speech.overleafTexts())
        // Reading on, the next page starts after the sentence; starting there, it is said from the top.
        assertEquals(
            listOf("The rover came later.", "It is still there."),
            texts(SpeechText.pageSpeech(second, first, null, continuing = true))
        )
        assertEquals(
            "first pictures ever taken of these planets.",
            texts(SpeechText.pageSpeech(second, first, null, continuing = false)).first()
        )
    }

    @Test
    fun aNameAtTheTopOfThePageStillFinishesTheSentence() {
        // Seen on a phone: the break fell inside a name, and the voice stopped there.
        val first = "Seeing Wu Chen, a thought suddenly surfaced in Zhang"
        val second = "Xuan's mind. He nodded.\n\nThe hall was quiet."
        val speech = SpeechText.pageSpeech(first, null, second, continuing = false)
        assertEquals(listOf("Seeing Wu Chen, a thought suddenly surfaced in Zhang Xuan's mind."), texts(speech))
        assertEquals(Overleaf(0, first.length + 1), speech.overleaf)
        assertEquals(SpeechText.SENTENCE_PAUSE_MS, speech.segments[0].pauseMs)
        assertEquals(
            listOf("He nodded.", "The hall was quiet."),
            texts(SpeechText.pageSpeech(second, first, null, continuing = true))
        )
        assertEquals(true, speech.overleaf!!.reached(0, first.length + 1))
        assertEquals(false, speech.overleaf!!.reached(0, first.length - 5))
    }

    @Test
    fun runningHeadsAndFoliosAreNotTakenForThePagesEdges() {
        val first = "The method goes on for a while and\n152"
        val second = "Running Head 153\nends here. Then more."
        assertEquals(
            listOf("The method goes on for a while and ends here."),
            texts(SpeechText.pageSpeech(first, null, second, continuing = false))
        )
        assertEquals(listOf("Then more."), texts(SpeechText.pageSpeech(second, first, null, continuing = true)))
    }

    @Test
    fun aPageIsLeftAsItIsWhereTheBreakCutsNoSentence() {
        fun check(first: String, second: String) {
            val speech = SpeechText.pageSpeech(first, null, second, continuing = false)
            assertEquals(SpeechText.segments(first), speech.segments)
            assertEquals(null, speech.overleaf)
            assertEquals(
                SpeechText.segments(second),
                SpeechText.pageSpeech(second, first, null, continuing = true).segments
            )
        }
        // The page ends a sentence.
        check("It ended.", "and then?")
        // A chapter title starts the next page.
        check("It goes on", "CHAPTER TWO\nText.")
        // The sentence runs on past the next page.
        check("It goes on", "and on and on")
        // The next page starts with a list item, lettered or numbered in Roman numerals.
        check("Access for free at openstax.org", "b. The second answer.")
        check("It goes on", "iv) The fourth.")
    }

    @Test
    fun aLongCutSentenceStillMarksTheNextPagesFirstWord() {
        val first = "It goes on " + "and on, ".repeat(150)
        val second = "until here. Done."
        val speech = SpeechText.pageSpeech(first, null, second, continuing = false)
        val at = speech.overleaf!!
        assertEquals("until here.", speech.segments[at.segment].text.substring(at.char))
        assertEquals(listOf("Done."), texts(SpeechText.pageSpeech(second, first, null, continuing = true)))
    }

    @Test
    fun aWordHyphenatedAcrossPagesIsSaidOnceWhole() {
        val first = "The system keeps the infor-"
        val second = "mation it needs.\nNext line here."
        // Reading on from the first page, which already said "information it needs.": no fragment at the top.
        assertEquals(listOf("Next line here."), texts(SpeechText.pageSpeech(second, first, null, continuing = true)))
        // Starting on the second page: the word is said whole.
        assertEquals(
            "information it needs. Next line here.",
            SpeechText.normalize(SpeechText.startingOn(second, first))
        )
        // A page that does not continue a word is unchanged either way.
        assertEquals("Fresh start.", SpeechText.startingOn("Fresh start.", "The end."))
        assertEquals(
            listOf("Fresh start."),
            texts(SpeechText.pageSpeech("Fresh start.", "The end.", null, continuing = true))
        )
    }
}
