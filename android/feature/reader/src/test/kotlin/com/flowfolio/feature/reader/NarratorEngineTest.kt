package com.flowfolio.feature.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the phone's default speech engine changes, the narrator is rebuilt on the new one (ADR-0060). */
class NarratorEngineTest {
    @Test
    fun sameEngineNeedsNoRebuild() {
        assertFalse(NarratorEngine.changed("com.google.android.tts", "com.google.android.tts"))
    }

    @Test
    fun anotherEngineRebuilds() {
        assertTrue(NarratorEngine.changed("com.google.android.tts", "app.marmalade.tts"))
    }

    @Test
    fun unknownBoundEngineRebuildsOnThePhoneChoice() {
        assertTrue(NarratorEngine.changed(null, "app.marmalade.tts"))
    }

    @Test
    fun unsetPhoneSettingKeepsTheBoundEngine() {
        assertFalse(NarratorEngine.changed("com.google.android.tts", null))
    }
}
