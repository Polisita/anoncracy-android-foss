package com.anoncracy.android

import kotlin.math.abs

// Distances are dp and velocities are dp/s. A null velocity denotes non-touch
// input. The caller has already rejected consumed and multi-pointer events.
internal fun dismissGalleryOnLift(
    tracking: Boolean, zoomed: Boolean,
    horizontal: Float, down: Float, priorDown: Float,
    height: Float, slop: Float, velocity: Float?,
    elapsedMillis: Long, sinceMoveMillis: Long, peakDown: Float = priorDown,
): Boolean {
    if (zoomed) return false
    if (velocity == null) return tracking && down > minOf(height * .23f, 128f)

    // A short gap before UP can clear the velocity tracker. Use the moving
    // portion only when the last sample already covered most of the flick.
    // Allow one resampled frame of overshoot, but never a deliberate retreat.
    val movingMillis = elapsedMillis - sinceMoveMillis
    val delayedLift = sinceMoveMillis in 40L..99L && movingMillis in 1L..125L &&
        velocity == 0f && priorDown >= down * .8f && peakDown - priorDown <= slop &&
        peakDown - down <= 2f * slop &&
        minOf(priorDown, down) * 1000f > 750f * movingMillis
    val backtracked = peakDown - down > slop
    val fastStroke = !backtracked && elapsedMillis in 1L..125L && sinceMoveMillis < 100L &&
        down * 1000f > 750f * elapsedMillis
    val quickDown = (fastStroke || delayedLift) && down > maxOf(slop, 32f) &&
        down > abs(horizontal) * 1.4f
    if (!tracking) return quickDown

    val speed = if (sinceMoveMillis >= 100L) 0f else velocity
    // A decisive upward lift vetoes dismissal even when the last movement
    // crossed the distance threshold and VelocityTracker missed the reversal.
    val retreat = priorDown - down
    val reversed = !delayedLift && retreat > slop && retreat * 1000f >= 90f * sinceMoveMillis
    return !reversed && (!backtracked || speed > -90f) &&
        (quickDown || down >= minOf(height * .22f, 135f) || (down > 32f && speed > 750f))
}
