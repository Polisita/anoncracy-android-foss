package com.anoncracy.android

import kotlin.math.abs

// Positions and velocity are in pixels, positive along the initial drag.
internal fun commitReaderSwipe(
    travel: Float, peakTravel: Float, vertical: Float, speed: Float,
    threshold: Float, slop: Float, density: Float,
): Boolean {
    if (travel <= 1.5f * abs(vertical)) return false
    // A stationary lift can make the velocity fit extrapolate backwards.
    // Require real backtracking beyond touch jitter before cancelling.
    // Android can resample a fast move slightly beyond the lift coordinate.
    if (peakTravel - travel > 2f * slop && speed <= -350f * density) return false
    return travel >= threshold || (travel > 36f * density && speed > 750f * density)
}
