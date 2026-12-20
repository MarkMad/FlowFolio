package com.flowfolio.feature.reader

import com.flowfolio.core.model.PaperStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class PageToneTest {
    @Test
    fun aLoadingBookTakesTheSettingsPaperNotWhite() {
        // Dark mode, Auto paper: the opening animation floods Night, so the loading page must be Night too.
        assertEquals(PageTone.NIGHT, toneOf(ReaderState.Loading, PaperStyle.AUTO, appDark = true, rustic = false))
        assertEquals(PageTone.RUSTIC, toneOf(ReaderState.Loading, PaperStyle.AUTO, appDark = true, rustic = true))
        assertEquals(PageTone.SEPIA, toneOf(ReaderState.Loading, PaperStyle.SEPIA, appDark = true, rustic = false))
        assertEquals(PageTone.PRINTED, toneOf(ReaderState.Loading, PaperStyle.AUTO, appDark = false, rustic = false))
    }

    @Test
    fun aBookThatCannotOpenKeepsTheSettingsPaper() {
        val failed = ReaderState.Failed(missingFile = true)
        assertEquals(PageTone.BLACK, toneOf(failed, PaperStyle.BLACK, appDark = false, rustic = false))
        val locked = ReaderState.NeedsPassword(wrongPassword = false)
        assertEquals(PageTone.NIGHT, toneOf(locked, PaperStyle.AUTO, appDark = true, rustic = false))
    }
}
