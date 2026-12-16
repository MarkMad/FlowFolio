package com.flowfolio.feature.reader

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every panel sits just above the tools, the Aa panel included: an open panel puts the riffle strip away. */
class DockLayoutTest {
    @Test
    fun riffleShowsOnlyWithNoPanelOpen() {
        assertTrue(riffleShown(bottomBarVisible = true, Panel.NONE))
        Panel.entries.filter { it != Panel.NONE }.forEach {
            assertFalse("$it", riffleShown(bottomBarVisible = true, it))
        }
        assertFalse(riffleShown(bottomBarVisible = false, Panel.NONE))
    }

    @Test
    fun everyPanelClearsTheToolsAlone() {
        val riffle = 150.dp
        val tools = 56.dp
        val navBar = 24.dp
        Panel.entries.filter { it != Panel.NONE }.forEach {
            val clearance = dockClearance(riffleShown(true, it), controls = true, riffle, tools, navBar)
            assertEquals("$it", tools + navBar, clearance)
        }
    }
}
