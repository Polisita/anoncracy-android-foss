package com.anoncracy.android

import kotlin.math.abs

// Distances are dp and velocities are dp/s. A null velocity denotes non-touch
// input. The caller has already rejected consumed and multi-pointer events.
internal fun dismissGalleryOnLift(
    tracking: Boolean, zoomed: Boolean,
    horizontal: Float, down: Float, priorDown: Float,
    height: Float, slop: Float, velocity: Float?,
    elapsedMillis: Long, sinceMoveMillis: Long,
): Boolean {
    if (zoomed) return false
    if (velocity == null) return tracking && down > minOf(height * .23f, 128f)

    // With few samples Android can report zero velocity or extrapolate the
    // last small deceleration. Accept the short stroke's average speed only if
    // it was clearly downward and the lift itself did not reverse direction.
    val quickDown = elapsedMillis in 1L..99L && sinceMoveMillis < 100L &&
        down > maxOf(slop, 32f) && down > abs(horizontal) * 1.4f &&
        down * 1000f > 750f * elapsedMillis && down >= priorDown && velocity >= 0f
    if (!tracking) return quickDown

    val speed = if (sinceMoveMillis >= 100L) 0f else velocity
    // A decisive upward lift vetoes dismissal even when the last movement
    // crossed the distance threshold and VelocityTracker missed the reversal.
    val retreat = priorDown - down
    val reversed = retreat > slop && retreat * 1000f >= 90f * sinceMoveMillis
    return !reversed && speed > -90f &&
        (quickDown || down >= minOf(height * .22f, 135f) || (down > 32f && speed > 750f))
}
