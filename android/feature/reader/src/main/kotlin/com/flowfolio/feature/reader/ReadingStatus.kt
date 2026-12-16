package com.flowfolio.feature.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.format.DateFormat
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.util.Date

/**
 * The time and the battery's charge at the top right while reading, where the hidden status bar would have them
 * (owner, 2026-12-16). Opposite the running head, and left of a camera that sits on that side.
 */
@Composable
internal fun BoxScope.ReadingStatus(visible: Boolean) {
    if (!visible) return
    val context = LocalContext.current
    var time by remember { mutableStateOf(timeNow(context)) }
    var battery by remember { mutableStateOf<Int?>(null) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                    battery = batteryPercent(intent)
                } else {
                    time = timeNow(context)
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        // The battery's last reading is sticky: it comes back from registering.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            ?.let { battery = batteryPercent(it) }
        time = timeNow(context)
        onDispose { context.unregisterReceiver(receiver) }
    }
    Text(
        listOfNotNull(time, battery?.let { "$it%" }).joinToString(" · "),
        style = PrintStyle.copy(color = LocalTone.current.folioInk),
        maxLines = 1,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(end = endInset(), top = FOOTER_MARGIN)
            .testTag(ReaderTestTags.STATUS)
    )
}

/** The page margin, or enough to end before a camera in the top right corner (a foldable's inner screen). */
@Composable
private fun endInset(): Dp {
    val cutout = LocalView.current.rootWindowInsets?.displayCutout
    val width = LocalWindowInfo.current.containerSize.width
    val left = cutout?.boundingRects
        ?.filter { it.top == 0 && it.width() > 0 && it.left > width * RIGHT_SIDE }
        ?.minOfOrNull { it.left }
        ?: return PAGE_MARGIN
    return with(LocalDensity.current) { (width - left).toDp() } + CAMERA_GAP
}

private fun timeNow(context: Context): String = DateFormat.getTimeFormat(context).format(Date())

private fun batteryPercent(intent: Intent): Int? =
    percentOf(intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1))

/** [level] out of [scale] as a whole percentage, or null when the phone does not say. */
internal fun percentOf(level: Int, scale: Int): Int? = if (level < 0 || scale <= 0) null else level * PERCENT / scale

private const val PERCENT = 100
private const val RIGHT_SIDE = 0.66f
private val CAMERA_GAP = 8.dp
