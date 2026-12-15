package com.flowfolio.core.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flowfolio.core.model.AppStyle
import com.flowfolio.core.model.ThemePreference
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** [FlowFolioSegmented] when its options do not fit at their natural padding (the narrator's speeds on a phone). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-480dpi")
class SegmentedTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aCrowdedControlShowsEveryLabelWhole() {
        val speeds = listOf("0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×")
        compose.setContent {
            FlowFolioTheme(ThemePreference.LIGHT, style = AppStyle.FLOWFOLIO) {
                Box(Modifier.width(240.dp).testTag("box")) { FlowFolioSegmented(speeds, 2, {}) }
            }
        }
        val box = compose.onNodeWithTag("box").getBoundsInRoot()
        for (label in speeds) {
            val node = compose.onNodeWithText(label)
            val layout = mutableListOf<TextLayoutResult>()
            node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layout)
            val text = layout.single()
            assertEquals("$label breaks", label.length, text.getLineEnd(0))
            assertTrue("$label is cut short", text.size.width >= ceil(text.multiParagraph.intrinsics.maxIntrinsicWidth))
            assertTrue("$label is outside the control", node.getBoundsInRoot().right <= box.right)
        }
    }

    @Test
    fun paddingIsNaturalWhereTheLabelsFitAndShrinksEvenlyWhereNot() {
        assertEquals(12, segmentPadding(labels = 100, count = 4, maxWidth = 500, natural = 12))
        assertEquals(12, segmentPadding(labels = 100, count = 4, maxWidth = Constraints.Infinity, natural = 12))
        assertEquals(5, segmentPadding(labels = 100, count = 4, maxWidth = 140, natural = 12))
        assertEquals(0, segmentPadding(labels = 200, count = 4, maxWidth = 140, natural = 12))
    }
}
