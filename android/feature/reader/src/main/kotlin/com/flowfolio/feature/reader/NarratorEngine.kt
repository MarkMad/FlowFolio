package com.flowfolio.feature.reader

import android.content.Context
import android.provider.Settings

/**
 * The phone's choice of speech engine (ADR-0060): the one named in its text-to-speech settings, and whether a
 * narrator bound to another engine must be rebuilt on resume so the reader's new choice is used.
 */
internal object NarratorEngine {
    /** The engine the phone's settings name as preferred, or null when none is set. */
    fun preferred(context: Context): String? = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.TTS_DEFAULT_SYNTH)
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** True when the phone now names a different engine than the one [bound], so the narrator must be rebuilt. */
    fun changed(bound: String?, preferred: String?): Boolean = preferred != null && preferred != bound
}
