package com.flowfolio.core.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateOfferTest {
    private fun release(code: Long) = Release("0.7.0", code, "flowfolio-0.7.0-$code.apk", "", 0, "")

    @Test
    fun aDevBuildIsNeverOfferedAReleaseItCannotUpdateTo() {
        // The dev app is another package to Android: a release would install beside it, not over it.
        assertTrue(Updates.isDevBuild("com.flowfolio.dev"))
        assertFalse(Updates.isDevBuild("com.flowfolio"))
    }

    @Test
    fun aSkippedBuildAndOlderOnesAreNotOfferedButANewerOneIs() {
        assertTrue(release(700009).skippedBy(700009))
        assertTrue(release(700008).skippedBy(700009))
        assertFalse(release(700010).skippedBy(700009))
        assertFalse(release(700009).skippedBy(0))
    }
}
