package com.anoncracy.android

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

// A horizontalScroll can consume the reader swipe even when every action fits.
// Keep measuring at full width so rotation, text size and folding can enable it.
@Composable
internal fun Modifier.readerActionScroll(): Modifier {
    val state = rememberScrollState()
    return horizontalScroll(state, enabled = state.maxValue > 0)
}

internal fun Modifier.feedPager(
    current: FeedTarget,
    previous: FeedTarget?,
    next: FeedTarget?,
    open: (FeedTarget) -> Unit,
): Modifier {
    if (previous == null && next == null) return this
    return readerSwipe(current, forward = next != null, backward = previous != null) { back ->
        (if (back) previous else next)?.let(open)
    }.semantics {
        customActions = listOfNotNull(
            previous?.let { CustomAccessibilityAction("Previous post") { open(it); true } },
            next?.let { CustomAccessibilityAction("Next post") { open(it); true } },
        )
    }
}

// Children see movement first. A gallery, text selection or a scrolling action row
// that owns the drag cancels this recognizer. Android's system edges remain free.
internal fun Modifier.readerSwipe(
    route: Any?,
    forward: Boolean = false,
    backward: Boolean = true,
    dismiss: Boolean = false,
    onSwipe: (back: Boolean) -> Unit,
): Modifier = composed {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val exit = remember(route) { Animatable(0f) }
    var leaving by remember(route) { mutableStateOf(false) }
    val action by rememberUpdatedState(onSwipe)
    var offset by remember(route) { mutableFloatStateOf(0f) }
    var dragging by remember(route) { mutableStateOf(false) }
    val resting by animateFloatAsState(offset, spring(stiffness = 550f), label = "Reader return")
    this.pointerInput(route, direction, forward, backward) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (leaving) return@awaitEachGesture
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                val delta = change.position - down.position
                val allowed = if (delta.x * direction > 0) backward else forward
                if (allowed && abs(delta.x) > 1.6f * abs(delta.y)) change.consume()
            } ?: return@awaitEachGesture
            val initial = first.position - down.position
            if (abs(initial.x) <= 1.6f * abs(initial.y)) return@awaitEachGesture
            val polarity = sign(initial.x)
            tracker.addPosition(first.uptimeMillis, first.position)
            var lastMove = first.uptimeMillis
            var peakTravel = abs(initial.x)
            var multi = first.id != down.id || currentEvent.changes.size > 1
            val threshold = (size.width * .24f).coerceIn(64.dp.toPx(), 124.dp.toPx())
            dragging = true
            try {
                val ended = horizontalDrag(first.id) { change ->
                    if (currentEvent.changes.size > 1 || change.id != down.id) multi = true
                    val delta = change.position - down.position
                    peakTravel = maxOf(peakTravel, delta.x * polarity)
                    lastMove = change.uptimeMillis
                    tracker.addPosition(change.uptimeMillis, change.position)
                    offset = if (dismiss) polarity * (delta.x * polarity).coerceIn(0f, size.width.toFloat())
                        else polarity * (delta.x * polarity).coerceIn(0f, threshold * 1.4f) * .48f
                    change.consume()
                }
                // horizontalDrag reports moves, but the lift can carry the final
                // distance or a reversal. Never commit from a stale move sample.
                if (!ended || multi) return@awaitEachGesture
                val up = currentEvent.changes.singleOrNull() ?: return@awaitEachGesture
                if (up.id != down.id || up.pressed) return@awaitEachGesture
                val delta = up.position - down.position
                if (up.uptimeMillis > lastMove) tracker.addPosition(up.uptimeMillis, up.position)
                val speed = if (up.uptimeMillis - lastMove >= 100L) 0f
                    else tracker.calculateVelocity().x * polarity
                val travel = delta.x * polarity
                if (commitReaderSwipe(travel, peakTravel, delta.y, speed, threshold,
                        viewConfiguration.touchSlop, density)) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val back = polarity * direction > 0
                    if (!dismiss) action(back) else {
                        val destination = size.width * polarity
                        val start = offset
                        val duration = (1000 * abs(destination - start) /
                            maxOf(speed, size.width * 4f)).toInt().coerceIn(75, 220)
                        leaving = true
                        scope.launch {
                            try {
                                exit.snapTo(start)
                                exit.animateTo(destination, tween(duration))
                                action(back)
                            } finally { leaving = false }
                        }
                    }
                }
            } finally {
                offset = 0f
                dragging = false
            }
        }
    }.graphicsLayer { translationX = if (leaving) exit.value else if (dragging) offset else resting }
}
