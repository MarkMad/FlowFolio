package com.flowfolio.feature.reader

import androidx.compose.runtime.snapshots.Snapshot
import com.flowfolio.feature.reader.riffle.AutoHide
import com.flowfolio.feature.reader.riffle.ChromePause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chrome clock's ticks redraw the countdown line, and with it the dock: a tick must write the time only when the
 * line would move, or a reader showing its chrome redraws the riffle strip for nothing.
 */
class ChromeClockTest {
    private var time = 1_000L

    private fun shownClock(autoHide: AutoHide) = ChromeClock(autoHide) { time }.apply { toggle() }

    /** How many state writes [block] makes: each one a drawn value Compose redraws. */
    private fun writesDuring(block: () -> Unit): Int {
        var writes = 0
        val handle = Snapshot.registerGlobalWriteObserver { writes++ }
        try {
            block()
        } finally {
            handle.dispose()
        }
        return writes
    }

    @Test
    fun withNoCountdownATickChangesNothingDrawn() {
        val clock = shownClock(AutoHide.NEVER)
        assertTrue(clock.shown)
        time += 250
        assertEquals(0, writesDuring { clock.tick() })
        assertEquals(1f, clock.remaining())
    }

    @Test
    fun whileAPanelHoldsTheChromeATickChangesNothingDrawn() {
        val clock = shownClock(AutoHide.S5)
        clock.pause(ChromePause.PANEL, held = true)
        time += 16
        assertEquals(0, writesDuring { clock.tick() })
    }

    @Test
    fun aCountdownMovesWithEachTick() {
        val clock = shownClock(AutoHide.S5)
        time += 2_500
        assertEquals(1, writesDuring { clock.tick() })
        assertEquals(0.5f, clock.remaining(), 0.001f)
    }
}
