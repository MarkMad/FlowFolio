package com.flowfolio.core.voice

/** One speakable clause or sentence with the pause (in milliseconds) that should follow it. */
data class SpeechSegment(val text: String, val pauseMs: Int)

/**
 * A page's speech: its [segments], and, where its last sentence runs onto the next page, the place in them where the
 * next page's words begin ([overleaf]).
 */
data class PageSpeech(
    val segments: List<SpeechSegment>,
    val overleaf: Overleaf? = null,
    val handover: Handover = Handover.NONE
) {
    /** What of [segments] is said from the next page, for finding it there: the rest of the cut sentence. */
    fun overleafTexts(): List<String> {
        val at = overleaf ?: return emptyList()
        return listOf(segments[at.segment].text.substring(at.char)) + segments.drop(at.segment + 1).map { it.text }
    }
}

/** Where a page's last sentence goes on to the next page: segment [segment] of its speech, from character [char]. */
data class Overleaf(val segment: Int, val char: Int) {
    /** Whether the voice, at character [start] of segment [index], has reached the next page's words. */
    fun reached(index: Int, start: Int): Boolean = index > segment || (index == segment && start >= char)
}

/**
 * What a page's speech took from the top of the next page, so that page, read on, leaves it out: the end of a [word]
 * hyphenated across the break, and the rest of a [sentence] the break cut.
 */
data class Handover(val word: Boolean, val sentence: Boolean) {
    companion object {
        val NONE = Handover(word = false, sentence = false)
    }
}

internal enum class BlockKind {
    TITLE,
    SUBTITLE,
    PARAGRAPH
}

internal data class StructuredBlock(val text: String, val kind: BlockKind, val endsSentence: Boolean)

/**
 * Prepares reflowed and PDF book text for the phone's speech engine (ADR-0059): resolves curly quotes, PDFium
 * (`\u0002`), soft (`\u00AD`) and hard line-break hyphenation, strips running headers and folios, and splits the page
 * into whole sentences, with a pause after titles, subtitles and paragraphs.
 *
 * The words themselves are left alone: numbers, acronyms and words spelled alike but said differently ("live", "US")
 * are the engine's to read, and it reads them from the sentence around them. A sentence is never cut at a comma,
 * a semicolon or a colon (a cut there made the engine pause where a reader would not).
 */
@Suppress("TooManyFunctions")
object SpeechText {
    // Added to the engine's own pause at the end of every sentence: none between sentences, a little more between
    // paragraphs, and more after headings.
    const val TITLE_PAUSE_MS = 450
    const val SUBTITLE_PAUSE_MS = 320
    const val PARAGRAPH_PAUSE_MS = 180
    const val SENTENCE_PAUSE_MS = 0
    const val CLAUSE_PAUSE_MS = 0
    const val MID_SENTENCE_PAGE_PAUSE_MS = 0

    fun normalize(text: String): String = joinHyphenatedWords(cleanQuotesAndDashes(text))
        .replace('\n', ' ')
        .replace(WHITESPACE, " ")
        .trim()

    /**
     * Breaks [rawText] into speakable segments with structural pauses:
     * - [TITLE_PAUSE_MS] after a title/chapter heading
     * - [SUBTITLE_PAUSE_MS] after a subtitle/section heading
     * - [PARAGRAPH_PAUSE_MS] at the end of a paragraph before the next paragraph
     * - [SENTENCE_PAUSE_MS] between sentences within a paragraph
     * - [MID_SENTENCE_PAGE_PAUSE_MS] (`0 ms`) at the end of the page when the page ends mid-sentence.
     */
    fun segments(rawText: String): List<SpeechSegment> =
        speechOf(extractBlocks(rawText), cameIn = false, goesOn = null).segments

    /**
     * [pageRaw]'s speech for reading on from page to page, where a page break is no more than a line break: a
     * sentence the break cuts is said whole, as one utterance, by the page it starts on ([PageSpeech.overleaf] marks
     * where the next page's words begin in it), and the page it ends on starts after it. [from] is what the page
     * before took from this one ([PageSpeech.handover]) when narration reads on from it: that is left out here. Without
     * it narration starts here, and a word hyphenated across the break above is said whole ([startingOn]). A word
     * hyphenated across the break below is said whole on this page.
     */
    fun pageSpeech(pageRaw: String, previousPageRaw: String?, nextPageRaw: String?, from: Handover?): PageSpeech {
        val own = if (from?.word == true) {
            stitchWord(previousPageRaw.orEmpty(), pageRaw).second ?: pageRaw
        } else {
            startingOn(pageRaw, previousPageRaw)
        }
        val (text, next) = stitchWord(own, nextPageRaw)
        val cameIn = from?.sentence == true
        val goesOn = next?.let { crossing(text, it) }
        val speech = speechOf(extractBlocks(text, open = cameIn), cameIn, goesOn)
        val handover = Handover(word = next != nextPageRaw, sentence = goesOn != null)
        return speech.copy(handover = handover)
    }

    /**
     * Stitches a word hyphenated across the boundary between [currentPageRaw] and [nextPageRaw] so the word is
     * spoken whole on the current page and not repeated at the top of the next page.
     */
    @Suppress("ReturnCount")
    private fun stitchWord(currentPageRaw: String, nextPageRaw: String?): Pair<String, String?> {
        if (nextPageRaw.isNullOrBlank()) return currentPageRaw to nextPageRaw
        val curLines = stripEdgeFolios(cleanQuotesAndDashes(currentPageRaw).lines().map { it.trim() })
        val nextLines = stripEdgeFolios(cleanQuotesAndDashes(nextPageRaw).lines().map { it.trim() })
        val lastLine = curLines.lastOrNull { it.isNotEmpty() } ?: return currentPageRaw to nextPageRaw
        val firstNextLine = nextLines.firstOrNull { it.isNotEmpty() } ?: return currentPageRaw to nextPageRaw
        val match = TRAILING_HYPHEN_WORD.find(lastLine) ?: return currentPageRaw to nextPageRaw
        val contMatch = LEADING_CONTINUATION_WORD.find(firstNextLine) ?: return currentPageRaw to nextPageRaw
        val stem = match.groupValues[1]
        val suffix = contMatch.groupValues[1]
        val updatedCur = curLines.toMutableList()
        val lastIdx = updatedCur.indexOfLast { it.isNotEmpty() }
        updatedCur[lastIdx] = lastLine.substring(0, match.range.first) + stem + suffix
        val updatedNext = nextLines.toMutableList()
        val firstIdx = updatedNext.indexOfFirst { it.isNotEmpty() }
        updatedNext[firstIdx] = firstNextLine.substring(contMatch.range.last + 1).trimStart()
        return updatedCur.joinToString("\n") to updatedNext.joinToString("\n")
    }

    /**
     * [pageRaw] as it is read when narration *starts* on it: a word the previous page began ("informa-" / "tion")
     * is said whole at the top ("information"), not as a fragment.
     */
    fun startingOn(pageRaw: String, previousPageRaw: String?): String {
        val (previous, page) = stitchWord(previousPageRaw.orEmpty(), pageRaw)
        if (page == null || page == pageRaw) return pageRaw
        val word = previous.trimEnd().split(' ', '\n').last()
        return "$word $page"
    }

    /** The sentence a page break cuts, as the next page finishes it: [sentence] is that page's part of it. */
    private class Carry(val sentence: String, val endsParagraph: Boolean)

    /**
     * Where the page break between [before] and [after] cuts a sentence: [before] ends in a paragraph that has not
     * ended its sentence, and [after] goes on with it (a chapter title there starts something new). The sentence
     * must end on [after]: one running on past it is left cut at the breaks.
     */
    @Suppress("ReturnCount")
    private fun crossing(before: String, after: String): Carry? {
        val end = extractBlocks(before).lastOrNull() ?: return null
        if (end.kind != BlockKind.PARAGRAPH || end.endsSentence) return null
        val lines = speechLines(after).filter { it.isNotEmpty() }
        val opening = lines.firstOrNull() ?: return null
        // A title, a section heading or a list item ("b.", "iv)", "2.", a bullet) starts something new.
        val heading = headingKind(opening, isFirstBlock = false, BlockKind.PARAGRAPH, lines.getOrNull(1))
        if (heading != null || LIST_MARKER.containsMatchIn(opening)) return null
        val blocks = extractBlocks(after, open = true)
        val first = blocks.firstOrNull() ?: return null
        val sentences = splitSentences(expandAbbreviations(first.text))
        val ends = sentences.size > 1 || blocks.size > 1 || TERMINAL_SENTENCE_PUNCT.containsMatchIn(first.text)
        if (!ends || sentences.isEmpty()) return null
        return Carry(sentences.first(), endsParagraph = sentences.size == 1)
    }

    /**
     * The speech of [blocks]: without the sentence the page before finished when [cameIn], and with its last sentence
     * finished from the next page when [goesOn] is given.
     */
    private fun speechOf(blocks: List<StructuredBlock>, cameIn: Boolean, goesOn: Carry?): PageSpeech {
        val out = ArrayList<SpeechSegment>(blocks.size * 2)
        val carriedHere = goesOn != null && blocks.lastOrNull()?.kind == BlockKind.PARAGRAPH
        for ((blockIndex, block) in blocks.withIndex()) {
            val isLastBlock = blockIndex == blocks.lastIndex
            val carry = goesOn.takeIf { carriedHere && isLastBlock }
            appendBlockSegments(block, isLastBlock, out, skipFirst = cameIn && blockIndex == 0, carry = carry)
        }
        // A page whose last line was taken for a heading still says the rest of the sentence after it.
        if (goesOn != null && !carriedHere) appendSentenceSegments(OVERLEAF + goesOn.sentence, goesOn.pause, out)
        val at = out.indexOfFirst { OVERLEAF in it.text }
        if (at < 0) return PageSpeech(out)
        val segment = out[at]
        val char = segment.text.indexOf(OVERLEAF)
        out[at] = segment.copy(text = segment.text.removeRange(char, char + 1))
        return PageSpeech(out, Overleaf(at, char))
    }

    private val Carry.pause get() = if (endsParagraph) PARAGRAPH_PAUSE_MS else SENTENCE_PAUSE_MS

    private fun cleanQuotesAndDashes(text: String): String = text
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace('\u2018', '\'')
        .replace('\u2019', '\'')
        .replace("\u201C", "")
        .replace("\u201D", "")
        .replace("\"", "")
        .replace(SPACED_EM_DASH, ", ")
        .replace('\u2014', ' ')
        .replace('\u00A0', ' ')
        .replace("\u2026", "...")

    private fun joinHyphenatedWords(text: String): String = text
        .replace(SOFT_OR_PDF_HYPHEN_BREAK, "$1$2")
        .replace("\u0002", "")
        .replace("\u00AD", "")
        .replace(LINE_BREAK_HYPHEN, "$1$2")
        .replace('\u2013', '-')
        .replace('\u2010', '-')
        .replace('\u2011', '-')
        .replace('\u2012', '-')
        .replace(SPACED_HYPHEN_WORD, "$1$2")

    /** [rawText]'s lines as speech reads them: dashes and hyphenation resolved, running heads and folios blanked. */
    private fun speechLines(rawText: String): List<String> {
        val joined = joinHyphenatedWords(cleanQuotesAndDashes(rawText))
        return stripEdgeFolios(joined.split('\n').map { it.replace(INLINE_SPACES, " ").trim() })
    }

    /** [rawText]'s titles, subtitles and paragraphs; [open] when its first line goes on with a paragraph before it. */
    internal fun extractBlocks(rawText: String, open: Boolean = false): List<StructuredBlock> {
        val rawLines = speechLines(rawText)
        var continuing = open
        val maxLineLen = rawLines.maxOfOrNull { it.length } ?: 0
        val blocks = ArrayList<StructuredBlock>()
        val paragraph = StringBuilder()

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                val pText = paragraph.toString().trim()
                val ends = TERMINAL_PUNCT.containsMatchIn(pText)
                blocks += StructuredBlock(pText, BlockKind.PARAGRAPH, endsSentence = ends)
                paragraph.setLength(0)
                continuing = false
            }
        }

        for (i in rawLines.indices) {
            val line = rawLines[i]
            if (line.isEmpty()) {
                flushParagraph()
                continue
            }
            val nextNonEmpty = rawLines.subList(i + 1, rawLines.size).firstOrNull { it.isNotEmpty() }
            val heading = if (paragraph.isEmpty() && !continuing) {
                headingKind(line, blocks.isEmpty(), blocks.lastOrNull()?.kind, nextNonEmpty)
            } else {
                null
            }
            if (heading != null) {
                blocks += StructuredBlock(line, heading, endsSentence = true)
            } else {
                if (paragraph.isNotEmpty()) paragraph.append(' ')
                paragraph.append(line)
                if (endsParagraphLine(line, nextNonEmpty, maxLineLen)) flushParagraph()
            }
        }
        flushParagraph()
        return blocks
    }

    private fun headingKind(line: String, isFirstBlock: Boolean, prevKind: BlockKind?, nextLine: String?): BlockKind? =
        when {
            isTitleLine(line, isFirstBlock, nextLine) ->
                if (prevKind == BlockKind.TITLE) BlockKind.SUBTITLE else BlockKind.TITLE

            isSubtitleLine(line, prevKind, nextLine) -> BlockKind.SUBTITLE

            else -> null
        }

    private fun stripEdgeFolios(lines: List<String>): List<String> {
        val nonBlankCount = lines.count { it.isNotEmpty() }
        if (nonBlankCount <= 1) return lines
        val out = lines.toMutableList()
        val firstIdx = out.indexOfFirst { it.isNotEmpty() }
        if (firstIdx >= 0 && isRunningHeaderOrFolio(out[firstIdx])) {
            out[firstIdx] = ""
        }
        val secondIdx = out.indexOfFirst { it.isNotEmpty() }
        if (secondIdx > firstIdx && out.count { it.isNotEmpty() } > 1 && isBareFolio(out[secondIdx])) {
            out[secondIdx] = ""
        }
        val lastIdx = out.indexOfLast { it.isNotEmpty() }
        if (lastIdx > secondIdx && isRunningHeaderOrFolio(out[lastIdx])) {
            out[lastIdx] = ""
        }
        return out
    }

    private fun isBareFolio(line: String): Boolean = BARE_FOLIO.matches(line)

    private fun isRunningHeaderOrFolio(line: String): Boolean {
        val eligibleHeader = line.length <= MAX_HEADER_CHARS &&
            !TERMINAL_SENTENCE_PUNCT.containsMatchIn(line) &&
            !TITLE_PREFIX.containsMatchIn(line)
        return BARE_FOLIO.matches(line) ||
            (eligibleHeader && (LEADING_FOLIO_HEADER.matches(line) || TRAILING_FOLIO_HEADER.matches(line)))
    }

    private fun isHeadingCandidate(line: String): Boolean = line.length in MIN_HEADING_CHARS..MAX_HEADING_CHARS &&
        line.any { it.isLetter() } &&
        !CONTINUATION_END.containsMatchIn(line) &&
        !endsWithFunctionWord(line)

    private fun isTitleLine(line: String, isFirstBlock: Boolean, nextLine: String?): Boolean {
        if (!isHeadingCandidate(line)) return false
        val prefixed = TITLE_PREFIX.containsMatchIn(line) && !line.endsWith('.')
        val letters = line.filter { it.isLetter() }
        val allCaps = letters.length >= MIN_CAPS_LETTERS && letters.all { it.isUpperCase() }
        val shortFirst = isFirstBlock && !TERMINAL_PUNCT.containsMatchIn(line) && line[0].isUpperCase() &&
            line.length <= MAX_SHORT_TITLE_CHARS && contrastsWithNext(line, nextLine, HEADING_CONTRAST_CHARS)
        return prefixed || allCaps || shortFirst
    }

    private fun isSubtitleLine(line: String, prevKind: BlockKind?, nextLine: String?): Boolean {
        if (!isHeadingCandidate(line) || TERMINAL_PUNCT.containsMatchIn(line)) return false
        val numberedSection = SECTION_NUMBER_PREFIX.containsMatchIn(line)
        val startsHeading = line[0].isUpperCase() || numberedSection
        val precedesLong = line.length <= MAX_SHORT_TITLE_CHARS &&
            contrastsWithNext(line, nextLine, SUBTITLE_CONTRAST_CHARS)
        return startsHeading && (prevKind == BlockKind.TITLE || numberedSection || precedesLong)
    }

    private fun contrastsWithNext(line: String, nextLine: String?, minExtraChars: Int): Boolean =
        nextLine != null && nextLine[0].isUpperCase() && nextLine.length >= line.length + minExtraChars

    private fun endsParagraphLine(line: String, nextLine: String?, maxLineLen: Int): Boolean {
        val nextOpens = nextLine?.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true
        if (!TERMINAL_PUNCT.containsMatchIn(line) || nextLine == null || !nextOpens) return false
        val epubBlockStyle = line.length > EPUB_PARAGRAPH_MIN_CHARS || nextLine.length > EPUB_PARAGRAPH_MIN_CHARS
        val shortPdfTail = maxLineLen >= MIN_PDF_LINE_CHARS &&
            line.length <= (maxLineLen * SHORT_TAIL_RATIO).toInt()
        return epubBlockStyle || shortPdfTail
    }

    private fun endsWithFunctionWord(line: String): Boolean {
        val lastWord = line.substringAfterLast(' ').lowercase().trim('.', ',', ';', ':', '-', '\'')
        return lastWord in TRAILING_FUNCTION_WORDS
    }

    private fun appendBlockSegments(
        block: StructuredBlock,
        isLastBlock: Boolean,
        out: MutableList<SpeechSegment>,
        skipFirst: Boolean = false,
        carry: Carry? = null
    ) {
        if (block.kind != BlockKind.PARAGRAPH) {
            appendHeading(block, out)
            return
        }
        val rawSentences = splitSentences(expandAbbreviations(block.text))
        // The page before already said the sentence it carried over the break.
        val from = if (skipFirst) 1 else 0
        for (sIdx in from until rawSentences.size) {
            val sentence = rawSentences[sIdx]
            val isLastSentenceInBlock = sIdx == rawSentences.lastIndex
            when {
                isLastSentenceInBlock && carry != null ->
                    appendSentenceSegments("$sentence $OVERLEAF${carry.sentence}", carry.pause, out)

                isLastSentenceInBlock -> {
                    val pause = if (isLastBlock &&
                        !block.endsSentence
                    ) {
                        MID_SENTENCE_PAGE_PAUSE_MS
                    } else {
                        PARAGRAPH_PAUSE_MS
                    }
                    appendSentenceSegments(sentence, pause, out)
                }

                else -> appendSentenceSegments(sentence, SENTENCE_PAUSE_MS, out)
            }
        }
    }

    private fun appendHeading(block: StructuredBlock, out: MutableList<SpeechSegment>) {
        val cleaned = cleanForSpeech(block.text)
        if (cleaned.any { it.isLetterOrDigit() }) {
            val pause = if (block.kind == BlockKind.TITLE) TITLE_PAUSE_MS else SUBTITLE_PAUSE_MS
            out += SpeechSegment(cleaned, pause)
        }
    }

    private fun appendSentenceSegments(sentence: String, sentenceEndPause: Int, out: MutableList<SpeechSegment>) {
        val clauses = if (sentence.length > MAX_SEGMENT_CHARS) {
            splitClauses(sentence, MAX_SEGMENT_CHARS)
        } else {
            listOf(sentence)
        }
        for ((clauseIdx, clause) in clauses.withIndex()) {
            val clauseEndPause = if (clauseIdx == clauses.lastIndex) sentenceEndPause else CLAUSE_PAUSE_MS
            appendClausePhrases(clause, clauseEndPause, out)
        }
    }

    private fun appendClausePhrases(clause: String, clauseEndPause: Int, out: MutableList<SpeechSegment>) {
        val phrases = if (clause.length > MAX_SEGMENT_CHARS) {
            splitLongClause(clause, MAX_SEGMENT_CHARS)
        } else {
            listOf(clause)
        }
        for ((phraseIdx, phrase) in phrases.withIndex()) {
            val cleaned = cleanForSpeech(phrase)
            if (cleaned.any { it.isLetterOrDigit() }) {
                val pause = if (phraseIdx < phrases.lastIndex) CLAUSE_PAUSE_MS else clauseEndPause
                out += SpeechSegment(cleaned, pause)
            }
        }
    }

    /** "e.g." is "for example", "Dr." is "Doctor": said in full, and never taken for the end of a sentence. */
    internal fun expandAbbreviations(text: String): String =
        ABBREVIATIONS.fold(text) { acc, (pattern, words) -> pattern.replace(acc, words) }

    private fun splitSentences(text: String): List<String> =
        SENTENCE_SPLIT.split(text).map { it.trim() }.filter { it.isNotEmpty() }

    private fun splitClauses(sentence: String, maxChars: Int): List<String> {
        val rawParts = CLAUSE_SPLIT.split(sentence).map { it.trim() }.filter { it.isNotEmpty() }
        if (rawParts.size <= 1) return listOf(sentence)
        val merged = ArrayList<String>(rawParts.size)
        var current = ""
        for (part in rawParts) {
            current = when {
                current.isEmpty() -> part

                current.length + 2 + part.length <= maxChars -> "$current, $part"

                else -> {
                    merged += current
                    part
                }
            }
        }
        if (current.isNotEmpty()) merged += current
        return merged
    }

    private fun splitLongClause(clause: String, maxChars: Int): List<String> {
        val words = clause.split(' ').filter { it.isNotEmpty() }
        val result = ArrayList<String>()
        var current = StringBuilder()
        for (word in words) {
            val candidateLen = if (current.isEmpty()) word.length else current.length + 1 + word.length
            val isNaturalBreak = word.lowercase() in PHRASE_BREAK_WORDS && current.length >= TARGET_PHRASE_CHARS
            val shouldBreak = current.length >= MIN_PHRASE_CHARS && (candidateLen > maxChars || isNaturalBreak)
            if (shouldBreak) {
                result += current.toString()
                current = StringBuilder(word)
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(word)
            }
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }

    /** [text] as the engine should get it: a PDF's replacement characters and list bullets out, spaces collapsed. */
    internal fun cleanForSpeech(text: String): String = text
        .replace(REPLACEMENT_BETWEEN_LETTERS, "$1 $2")
        .replace(UNSPOKEN, " ")
        .replace(WHITESPACE, " ")
        .trim()

    /** Far under the engines' input limit (4,000 characters): only a run-on sentence is ever cut. */
    private const val MAX_SEGMENT_CHARS = 1_000

    /** Marks where the next page's words begin while a cut sentence is put together; never in a book's text. */
    private const val OVERLEAF = '\uFDD0'
    private const val TARGET_PHRASE_CHARS = 95
    private const val MIN_PHRASE_CHARS = 60
    private const val MIN_HEADING_CHARS = 2
    private const val MAX_HEADING_CHARS = 85
    private const val MAX_SHORT_TITLE_CHARS = 65
    private const val MIN_CAPS_LETTERS = 3
    private const val HEADING_CONTRAST_CHARS = 15
    private const val SUBTITLE_CONTRAST_CHARS = 25
    private const val MAX_HEADER_CHARS = 85
    private const val EPUB_PARAGRAPH_MIN_CHARS = 95
    private const val MIN_PDF_LINE_CHARS = 48
    private const val SHORT_TAIL_RATIO = 0.84

    private val PHRASE_BREAK_WORDS = setOf(
        "and", "or", "but", "because", "which", "that", "while", "when", "where",
        "whether", "although", "however", "therefore"
    )

    private val TRAILING_FUNCTION_WORDS = setOf(
        "the", "a", "an", "to", "of", "in", "on", "for", "with", "and", "or", "but",
        "that", "by", "from", "as", "at", "into", "is", "was", "are", "were", "be",
        "been", "have", "has", "had", "can", "will", "would", "should", "could", "not"
    )

    private val SOFT_OR_PDF_HYPHEN_BREAK = Regex("(\\p{L})\\s*[\\u0002\\u00AD]\\s*(?:\\n\\s*)?(\\p{L})")
    private val LINE_BREAK_HYPHEN = Regex("(\\p{L})\\s*[-\\u2010\\u2011\\u2012\\u2013]\\s*\\n\\s*(\\p{L})")
    private val SPACED_HYPHEN_WORD = Regex("(\\p{L}{2,})[-\\u2010\\u2011]\\s+(?!(?:and|or|to|nor)\\b)(\\p{Ll}+)")
    private val TRAILING_HYPHEN_WORD = Regex("(\\p{L}{2,})[-\\u2010\\u2011\\u00AD\\u0002]$")
    private val LEADING_CONTINUATION_WORD = Regex("^(\\p{Ll}+)\\b")
    private val BARE_FOLIO = Regex("^([0-9]{1,4}|[ivxlcdm]{1,7})$", RegexOption.IGNORE_CASE)
    private val LEADING_FOLIO_HEADER = Regex("^\\d{1,4}\\s+\\p{Lu}.*$")
    private val TRAILING_FOLIO_HEADER = Regex("^.*\\p{L}\\S*\\s+\\d{1,4}$")
    private val TITLE_PREFIX = Regex(
        "^(?:chapter|part|book|section|appendix|prologue|epilogue|preface|foreword)\\b",
        RegexOption.IGNORE_CASE
    )
    private val SECTION_NUMBER_PREFIX = Regex("^\\d+(?:\\.\\d+)+\\s+\\p{Lu}")
    private val TERMINAL_PUNCT = Regex("[.!?:][\"'”’)]?$")
    private val TERMINAL_SENTENCE_PUNCT = Regex("[.!?][\"'”’)]?$")
    private val CONTINUATION_END = Regex("[,;:\\-]$")
    private val LIST_MARKER =
        Regex("^(?:(?:\\p{L}|[ivx]{1,4}|\\d{1,3})[.)](?:\\s|$)|[\u2022\u25AA\u25A0\u25E6\u2023\u2043\u25CF*-]\\s)")
    private val INLINE_SPACES = Regex("[ \\t]+")
    private val WHITESPACE = Regex("\\s+")
    private val SENTENCE_SPLIT = Regex("(?<=[.!?])(?<!(?:^|\\s)\\p{Lu}\\.)\\s+")

    private val ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
        Regex("\\be\\.\\s?g\\.", RegexOption.IGNORE_CASE) to "for example",
        Regex("\\bi\\.\\s?e\\.", RegexOption.IGNORE_CASE) to "that is",
        Regex("\\betc\\.(?=\\s+\\p{Lu}|\\s*$)") to "et cetera.",
        Regex("\\betc\\.") to "et cetera",
        Regex("\\bvs\\.") to "versus",
        Regex("\\bDr\\.(?=\\s)") to "Doctor",
        Regex("\\bMrs\\.(?=\\s)") to "Missus",
        Regex("\\bMr\\.(?=\\s)") to "Mister",
        Regex("\\bMs\\.(?=\\s)") to "Miz",
        Regex("\\bProf\\.(?=\\s)") to "Professor",
        Regex("\\bJr\\.") to "Junior",
        Regex("\\bapprox\\.", RegexOption.IGNORE_CASE) to "approximately",
        Regex("\\bcf\\.") to "compare",
        Regex("\\bFig\\.(?=\\s*\\d)") to "Figure",
        Regex("\\bNo\\.(?=\\s*\\d)") to "Number",
        Regex("\\bpp\\.(?=\\s*\\d)") to "pages",
        Regex("\\bp\\.(?=\\s*\\d)") to "page",
        Regex("\\bch\\.(?=\\s*\\d)", RegexOption.IGNORE_CASE) to "chapter",
        Regex("\\bvol\\.(?=\\s*\\d)", RegexOption.IGNORE_CASE) to "volume"
    )
    private val CLAUSE_SPLIT = Regex(",\\s+")
    private val REPLACEMENT_BETWEEN_LETTERS = Regex("(\\p{L})\uFFFD(\\p{L})")
    private val UNSPOKEN = Regex("[\uFFFD\u25CF\u2022\u25AA\u25A0\u25E6\u2023\u2043]")
    private val SPACED_EM_DASH = Regex("\\s*\u2014\\s*(?=\\p{L})")
}
