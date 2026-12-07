package com.hippo.ehviewer.ui.main

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconToggleButtonShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.ui.LocalPageBackdrop
import com.hippo.ehviewer.ui.checkedGlass
import com.hippo.ehviewer.ui.glassOnSelectedColor

/**
 * Fork: a round toggle on a bar ("汉", hiding/showing favorited, comment translation). Checked over liquid glass, a lens
 * of glass sits behind it ([checkedGlass]) with its text or icon in the primary color; without liquid glass, the solid
 * Material container (or tertiary container when [inverted], for long-press inverted filters).
 */
@Composable
fun GlassToggleButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    inverted: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val glass = LocalPageBackdrop.current != null
    val activeLongClick = onLongClick.takeIf { enabled }
    // The lens behind the button, the size of the button: on the button itself it took the larger touch target
    Box(modifier = modifier.toggleLongPressFirst(activeLongClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).checkedGlass(checked && enabled))
        IconToggleButton(
            checked = checked && enabled,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            shapes = if (glass) IconToggleButtonShapes(CircleShape, CircleShape, CircleShape) else IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContainerColor = when {
                    glass -> Color.Transparent
                    inverted -> MaterialTheme.colorScheme.tertiaryContainer
                    else -> MaterialTheme.colorScheme.primaryContainer
                },
                checkedContentColor = when {
                    glass -> glassOnSelectedColor()
                    inverted -> MaterialTheme.colorScheme.onTertiaryContainer
                    else -> MaterialTheme.colorScheme.onPrimaryContainer
                },
            ),
            content = content,
        )
    }
}

/**
 * Fork: intercepts a long press before [IconToggleButton]'s own click, with haptic feedback, consuming the rest of the
 * gesture so releasing does not also trigger [IconToggleButton]'s tap toggle.
 */
@Composable
private fun Modifier.toggleLongPressFirst(onLongClick: (() -> Unit)?): Modifier {
    if (onLongClick == null) return this
    val haptic = LocalHapticFeedback.current
    val current by rememberUpdatedState(onLongClick)
    return semantics { onLongClick { current(); true } }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var ended = false
            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed || change.isConsumed) break
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    val final = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id }
                    if (final == null || final.isConsumed) break
                }
                ended = true
            }
            if (ended) return@awaitEachGesture
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            current()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}
