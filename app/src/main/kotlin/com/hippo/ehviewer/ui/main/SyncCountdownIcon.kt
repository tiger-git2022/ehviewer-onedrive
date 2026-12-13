package com.hippo.ehviewer.ui.main

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.sync.OneDriveSync
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.delay

// Share of the way to the new value per refill frame: a change fills the ring up again smoothly, a minute fades out smoothly
private const val REFILL_STEP = 0.28f
private const val REFILL_EPSILON = 0.005f
internal const val REFILL_FRAME_MILLIS = 33L

// Fork: steady countdown ticks once per second instead of every vsync (60–120 Hz) so the icon does not keep the
// Liquid Glass search bar redrawing its blur/refraction shader for 1–5 minutes straight
internal const val COUNTDOWN_TICK_MILLIS = 1_000L

// The five minutes in steps of a minute
private const val BATCH_STEPS = 5

internal data class CountdownFrame(
    val minute: Float,
    val batch: Float,
    val animating: Boolean,
)

/** Advances [shownMinute]/[shownBatch] toward the countdown values at [now], reporting whether easing is still active. */
internal fun stepCountdown(
    shownMinute: Float,
    shownBatch: Float,
    targetMinute: Float,
    targetBatch: Float,
): CountdownFrame {
    val targetSteps = ceil(targetBatch * BATCH_STEPS) / BATCH_STEPS
    val nextMinute = follow(shownMinute, targetMinute)
    val nextBatch = when {
        shownBatch < 0f -> targetSteps
        abs(targetSteps - shownBatch) <= REFILL_EPSILON -> targetSteps
        else -> {
            val stepped = shownBatch + (targetSteps - shownBatch) * REFILL_STEP
            if (abs(targetSteps - stepped) <= REFILL_EPSILON) targetSteps else stepped
        }
    }
    val animating = abs(targetMinute - nextMinute) > REFILL_EPSILON || abs(targetSteps - nextBatch) > REFILL_EPSILON
    return CountdownFrame(minute = nextMinute, batch = nextBatch, animating = animating)
}

/**
 * Fork: the clock of changes waiting for a sync, with how long they still wait. The outer ring is the minute after the
 * last change, filled up again by every change. The circle of the clock itself is the five minutes the changes wait at
 * most: one piece in one, a fifth shorter every minute, its lost part left faint. Near the five minutes a new change
 * no longer fills the ring.
 */
@Composable
fun SyncCountdownIcon(countdown: OneDriveSync.ChangeSyncCountdown, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val content = LocalContentColor.current
    // -1 before the first sample: shown at once, not filled up from nothing
    var minute by remember { mutableFloatStateOf(-1f) }
    var batch by remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(countdown) {
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val targetMinute = countdown.minuteLeft(now)
            val targetBatch = countdown.batchLeft(now)
            val frame = stepCountdown(minute, batch, targetMinute, targetBatch)
            minute = frame.minute
            batch = frame.batch
            if (!frame.animating && targetMinute <= 0f && targetBatch <= 0f) break
            delay(if (frame.animating) REFILL_FRAME_MILLIS else COUNTDOWN_TICK_MILLIS)
        }
    }
    Canvas(modifier = modifier.size(24.dp).graphicsLayer {}) {
        // The minute, outside
        val ring = 2.dp.toPx()
        val ringRadius = size.minDimension / 2 - ring / 2
        arc(content.copy(alpha = 0.18f), 1f, ringRadius, ring)
        if (minute > 0f) arc(accent, minute, ringRadius, ring)
        // The clock: its circle is the five minutes, then its hands
        val line = 1.6.dp.toPx()
        val clockRadius = 7.5.dp.toPx()
        arc(content.copy(alpha = 0.25f), 1f, clockRadius, line)
        if (batch > 0f) arc(content, batch, clockRadius, line)
        drawLine(content, center, center + Offset(0f, -4.5.dp.toPx()), line, StrokeCap.Round)
        drawLine(content, center, center + Offset(3.dp.toPx(), 1.8.dp.toPx()), line, StrokeCap.Round)
    }
}

/** An arc from the top, clockwise, [fraction] of a circle. */
private fun DrawScope.arc(color: Color, fraction: Float, radius: Float, width: Float) {
    drawArc(
        color = color,
        startAngle = -90f,
        sweepAngle = 360f * fraction,
        useCenter = false,
        topLeft = Offset(center.x - radius, center.y - radius),
        size = Size(radius * 2, radius * 2),
        style = Stroke(width, cap = StrokeCap.Round),
    )
}

/** Down with the time at once, up again (a new change) smoothly in a few frames. */
private fun follow(shown: Float, target: Float) = when {
    shown < 0f || target <= shown -> target
    target - shown <= REFILL_EPSILON -> target
    else -> {
        val stepped = shown + (target - shown) * REFILL_STEP
        if (target - stepped <= REFILL_EPSILON) target else stepped
    }
}
