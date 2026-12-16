package com.flowfolio.core.reflow

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flowfolio.core.epub.EpubArchive
import com.flowfolio.core.epub.EpubParser
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-0061: a big book parses its chapters as they are needed and keeps only the ones near the reader laid out; an
 * ordinary book is parsed whole as before. "Big" is lowered to a byte here, so a few small chapters make a big book.
 */
@RunWith(AndroidJUnit4::class)
class BigBookTest {
    private val made = ArrayList<File>()
    private val archives = ArrayList<EpubArchive>()

    @After
    fun tearDown() {
        archives.forEach { it.close() }
        made.forEach { it.delete() }
    }

    @Test
    fun anOrdinaryBookIsParsedWholeWhenItOpens() {
        val book = book(big = false)
        assertFalse(book.big)
        assertEquals(CHAPTERS, book.parsedChapters().size)
    }

    @Test
    fun aBigBookParsesNothingUntilAChapterIsAskedFor() {
        val book = book()
        assertTrue(book.big)
        assertTrue(book.parsedChapters().isEmpty())
        book.chapters[3]
        assertEquals(setOf(3), book.parsedChapters().keys)
    }

    @Test
    fun lengthsAreEstimatedFromSizeUntilParsed() {
        val book = book()
        val estimate = book.lengthOf(2)
        assertTrue(estimate > 0)
        val exact = book.chapters[2].length
        assertEquals(exact, book.lengthOf(2))
        // Once one chapter is parsed, the others are estimated at its text per byte; the chapters are alike.
        assertEquals(exact.toDouble(), book.lengthOf(4).toDouble(), exact * 0.1)
    }

    @Test
    fun islandIdsDoNotDependOnWhichChapterWasParsedFirst() {
        val forward = book()
        val backward = book()
        val a = (0 until CHAPTERS).map { forward.islands(it).map { (id, _) -> id } }
        val b = (CHAPTERS - 1 downTo 0).map { backward.islands(it).map { (id, _) -> id } }.reversed()
        assertEquals(a, b)
        assertEquals(a.flatten().size, a.flatten().toSet().size)
        assertTrue(a[1].all { it >= ISLANDS_PER_CHAPTER })
    }

    @Test
    fun aBigBookLaysOutOnlyTheReadersChapterAndTheRestWhenReached() {
        val book = book()
        val paginator = book.paginate(SPEC, DENSITY, first = 2)
        assertEquals(setOf(2), book.parsedChapters().keys)
        assertTrue(book.layOutRest(paginator).isEmpty())
        val inFive = book.pages.indexOfFirst { it.chapter == 5 }
        assertEquals(listOf(5), book.undrawnChapters(listOf(inFive)))
        assertTrue(book.undrawnChapters(listOf(book.pageOf(Locator(2, 0)))).isEmpty())

        book.applyNear(book.layOutChapters(listOf(5), paginator), 5)
        val now = book.pageOf(Locator(5, 0))
        assertTrue(book.pages[now].slices.isNotEmpty())
        assertTrue(book.undrawnChapters(listOf(now)).isEmpty())
        book.pages.indices.forEach { assertEquals(it, book.pageOf(book.locatorOf(it))) }
    }

    @Test
    fun aPlaceInAFarChapterIsFoundAgainAfterItsChapterIsLaidOut() {
        // A jump from the contents lands on an estimated page; laying its chapter out moves page numbers, and the
        // reader finds its place again by the locator of the page it jumped to.
        val book = book()
        val paginator = book.paginate(SPEC, DENSITY, first = 0)
        val jumped = book.locatorOf(book.pageOf(Locator(CHAPTERS - 2, 0)))
        book.applyNear(book.layOutChapters(listOf(CHAPTERS - 2), paginator), CHAPTERS - 2)
        val page = book.pageOf(jumped)
        assertEquals(CHAPTERS - 2, book.pages[page].chapter)
        assertTrue(book.pages[page].slices.isNotEmpty())
    }

    @Test
    fun chaptersFarFromTheReaderLetTheirLayoutsGoButKeepTheirPages() {
        val book = book()
        val paginator = book.paginate(SPEC, DENSITY, first = 0)
        val before = book.pages.size
        val firstPages = book.pages.count { it.chapter == 0 }

        book.applyNear(book.layOutChapters(listOf(CHAPTERS - 1), paginator), CHAPTERS - 1)
        assertEquals(firstPages, book.pages.count { it.chapter == 0 })
        assertTrue(book.pages.filter { it.chapter == 0 }.all { it.slices.isEmpty() })
        assertEquals(listOf(0), book.undrawnChapters(listOf(0)))
        assertNotEquals(0, before)
    }

    @Test
    fun chaptersLaidOutForTheReaderStayDrawnHoweverFarFromTheCenter() {
        // Pages planned ahead (a spread and the next two) can reach a chapter past NEAR_CHAPTERS from the reader's;
        // letting it go as it is put in would have the reader lay it out again for ever.
        val book = book()
        val paginator = book.paginate(SPEC, DENSITY, first = 0)
        book.applyNear(book.layOutChapters(listOf(CHAPTERS - 1), paginator), 0)
        assertTrue(book.undrawnChapters(listOf(book.pageOf(Locator(CHAPTERS - 1, 0)))).isEmpty())
    }

    @Test
    fun aBigBookHoldsOnlyWhatItsCacheAllows() {
        val book = book(cacheChars = 1)
        (0 until CHAPTERS).forEach { book.chapters[it] }
        assertEquals(setOf(CHAPTERS - 1), book.parsedChapters().keys)
        // A chapter let go is parsed again with the same islands.
        assertEquals(book.islands(0).map { it.first }, book.islands(0).map { it.first })
    }

    @Test
    fun anOrdinaryBookKeepsEveryChapterWhateverItsCache() {
        val book = book(big = false, cacheChars = 1)
        assertEquals(CHAPTERS, book.parsedChapters().size)
        val first = book.chapters[0]
        (0 until CHAPTERS).forEach { book.chapters[it] }
        assertSame(first, book.chapters[0])
    }

    @Test
    fun searchingABigBookKeepsTheChaptersNearTheReader() {
        val book = book(cacheChars = 1)
        val reading = book.chapters[2]
        val told = ArrayList<Int>()
        book.onParsed = { index, _ -> told += index }
        val found = (0 until CHAPTERS).count { "word400" in book.chapterText(it).first }
        assertEquals(CHAPTERS, found)
        assertEquals(setOf(2), book.parsedChapters().keys)
        assertSame(reading, book.chapters[2])
        assertTrue(told.isEmpty())
    }

    @Test
    fun aBigBooksPdfPagesArePlacedInChaptersItHasNotParsed() {
        val book = book(pdfPages = true)
        val parsed = book(pdfPages = true)
        book.chapters[0]
        // PDF page 13 (0-based) is chapter 6's second marker, after its first paragraph: not the chapter's start.
        val at = book.locatorOfSourcePage(13)!!
        assertEquals(6, at.chapter)
        assertTrue(at.offset > 0)
        assertEquals(parsed.chapters[6].anchors.getValue("page-14"), at.offset)
        assertEquals(13, book.sourcePageOf(at))
        assertEquals(12, book.sourcePageOf(Locator(6, at.offset - 1)))
        // A link's anchor is placed in a chapter not parsed yet.
        assertEquals(parsed.chapters[5].anchors.getValue("page-12"), book.locatorOf("OEBPS/c5.xhtml#page-12")!!.offset)
        // Placing them kept no chapter.
        assertEquals(setOf(0), book.parsedChapters().keys)
    }

    @Test
    fun printedPagesInAChapterNotParsedAreSpreadOverIt() {
        // Chapter 6 holds printed pages 13 and 14. Unparsed, both markers used to stand at its start, so its first
        // page read as 14; spread over the chapter, 14 falls after its first page's start.
        val book = book(pdfPages = true)
        book.paginate(SPEC, DENSITY, first = 0)
        assertTrue(6 !in book.parsedChapters())
        val labels = book.printedPages()
        assertEquals("13", labels[book.pageOf(Locator(6, 0))])
    }

    private fun book(big: Boolean = true, cacheChars: Long = Long.MAX_VALUE, pdfPages: Boolean = false): ReflowBook {
        val words = (1..400).joinToString(" ") { "word$it" }
        val math = """<math xmlns="http://www.w3.org/1998/Math/MathML"><mi>x</mi></math>"""

        // With pdfPages, the converter's markers: chapter i holds PDF pages 2i + 1 and 2i + 2 (ADR-0045).
        fun mark(n: Int) = if (pdfPages) """<span id="page-$n"></span>""" else ""
        val chapters = (0 until CHAPTERS).associate { i ->
            "OEBPS/c$i.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body>${mark(2 * i + 1)}
                <h1>Chapter $i</h1><p>$words</p>${mark(2 * i + 2)}<p>Inline $math and $math.</p><p>$words</p>
                </body></html>"""
        }
        val pageList = if (!pdfPages) {
            ""
        } else {
            (1..2 * CHAPTERS).joinToString("", """<nav epub:type="page-list"><ol>""", "</ol></nav>") {
                """<li><a href="c${(it - 1) / 2}.xhtml#page-$it">$it</a></li>"""
            }
        }
        val nav = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
            $pageList</body></html>"""
        val items = (0 until CHAPTERS).joinToString(
            "",
            """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
        ) {
            """<item id="s$it" href="c$it.xhtml" media-type="application/xhtml+xml"/>"""
        }
        val refs = (0 until CHAPTERS).joinToString("") { """<itemref idref="s$it"/>""" }
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata
            xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Big</dc:title><dc:language>en</dc:language>
            </metadata><manifest>$items</manifest><spine>$refs</spine></package>"""
        val container = """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
            <rootfiles><rootfile full-path="OEBPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val file = File.createTempFile("bigbook", ".epub").also(made::add)
        ZipOutputStream(file.outputStream()).use { z ->
            (
                mapOf(
                    "mimetype" to "application/epub+zip",
                    "META-INF/container.xml" to container,
                    "OEBPS/book.opf" to opf,
                    "OEBPS/nav.xhtml" to nav
                ) +
                    chapters
                )
                .forEach { (name, text) ->
                    z.putNextEntry(ZipEntry(name))
                    z.write(text.toByteArray())
                }
        }
        val archive = EpubArchive.open(file).also(archives::add)
        return ReflowBook(archive, EpubParser.parse(archive), cacheChars, bigBytes = if (big) 1 else Long.MAX_VALUE)
    }

    private companion object {
        const val CHAPTERS = 8
        const val ISLANDS_PER_CHAPTER = 65_536
        val SPEC = PageSpec(600, 900, 30f, Locale.ENGLISH)
        const val DENSITY = 2f
    }
}
