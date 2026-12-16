package com.flowfolio.feature.reader

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.flowfolio.core.designsystem.FlowFolio
import com.flowfolio.core.designsystem.FlowFolioGlyph
import com.flowfolio.core.designsystem.Glyph
import kotlin.math.roundToInt

/**
 * A pulsing magnifier at the bottom-right of each picture, so a reader sees that a picture opens when tapped
 * (Phase 4 M3 item 4). It sits on a rounded, semi-opaque square for contrast. The tap is the picture's own link;
 * this is only the affordance, drawn over the pages.
 */
@Composable
internal fun BoxScope.PictureHints(links: Map<Int, List<ReaderLink>>, framesFor: (IntSize) -> List<PageFrames.Frame>) {
    val size = LocalWindowInfo.current.containerSize
    val hints = framesFor(size).flatMap { frame ->
        links[frame.page].orEmpty().filter { it.target is LinkTarget.Picture }.map { frame to it }
    }
    // No pictures, no pulse: an infinite transition asks for every frame while it exists, even unread.
    if (hints.isEmpty()) return
    val pulse = rememberInfiniteTransition(label = "pictureHint").animateFloat(
        initialValue = HINT_ALPHA_LO,
        targetValue = HINT_ALPHA_HI,
        animationSpec = infiniteRepeatable(tween(HINT_PULSE_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pictureHintAlpha"
    )
    for ((frame, link) in hints) {
        val x = frame.x + link.right * frame.w
        val y = frame.y + link.bottom * frame.h
        Box(
            Modifier
                .offset { IntOffset((x - HINT_BOX.toPx()).roundToInt(), (y - HINT_BOX.toPx()).roundToInt()) }
                .size(HINT_BOX)
                .background(
                    FlowFolio.palette.backgroundDeep.copy(alpha = HINT_BG_ALPHA),
                    RoundedCornerShape(topStart = HINT_RADIUS, topEnd = 0.dp, bottomEnd = 0.dp, bottomStart = 0.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            // The pulse is read while drawing, so it redraws the glyph without recomposing the hints.
            FlowFolioGlyph(
                Glyph.Search,
                stringResource(R.string.reader_picture_hint),
                Modifier.graphicsLayer { alpha = pulse.value },
                color = FlowFolio.palette.ink,
                size = HINT_GLYPH,
                glow = false
            )
        }
    }
}

private val HINT_GLYPH = 24.dp
private val HINT_BOX = 38.dp
private val HINT_RADIUS = 11.dp
private const val HINT_PULSE_MS = 900
private const val HINT_ALPHA_LO = 0.4f
private const val HINT_ALPHA_HI = 1f
private const val HINT_BG_ALPHA = 0.72f
