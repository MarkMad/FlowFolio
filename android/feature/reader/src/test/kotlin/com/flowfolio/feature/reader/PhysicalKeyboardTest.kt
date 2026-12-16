package com.flowfolio.feature.reader

import android.content.res.Configuration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Esc to close" shows only where there is an Esc key to press. */
class PhysicalKeyboardTest {
    @Test
    fun phoneWithoutKeysHasNone() {
        assertFalse(hasPhysicalKeyboard(Configuration.KEYBOARD_NOKEYS, Configuration.HARDKEYBOARDHIDDEN_YES))
        assertFalse(hasPhysicalKeyboard(Configuration.KEYBOARD_NOKEYS, Configuration.HARDKEYBOARDHIDDEN_NO))
    }

    @Test
    fun attachedKeyboardCountsUnlessFoldedAway() {
        assertTrue(hasPhysicalKeyboard(Configuration.KEYBOARD_QWERTY, Configuration.HARDKEYBOARDHIDDEN_NO))
        assertFalse(hasPhysicalKeyboard(Configuration.KEYBOARD_QWERTY, Configuration.HARDKEYBOARDHIDDEN_YES))
    }
}
