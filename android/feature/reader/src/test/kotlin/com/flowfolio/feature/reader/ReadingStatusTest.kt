package com.flowfolio.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingStatusTest {
    @Test
    fun chargeIsAPercentageOfTheScale() {
        assertEquals(84, percentOf(84, 100))
        assertEquals(50, percentOf(100, 200))
    }

    @Test
    fun missingReadingShowsNothing() {
        assertNull(percentOf(-1, 100))
        assertNull(percentOf(50, 0))
    }
}
