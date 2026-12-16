package com.flowfolio.feature.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Lets the Aa panel step aside so the page it changes shows (owner, 2026-12-16): each [show] fades the panel nearly
 * away, and it comes back [PEEK_MS] after the last one. Controls whose change shows on the page call [show]; the panel
 * reads [changes].
 */
@Stable
internal class PanelPeek {
    var changes by mutableIntStateOf(0)
        private set

    fun show() {
        changes++
    }
}

/** The open panel's [PanelPeek], or null in a panel that does not step aside. */
internal val LocalPanelPeek = staticCompositionLocalOf<PanelPeek?> { null }

/** How long the panel stays faded after the last change. */
internal const val PEEK_MS = 1_200L

/** How much of the panel shows while it is faded: enough to find the control again. */
internal const val PEEK_ALPHA = 0.15f
