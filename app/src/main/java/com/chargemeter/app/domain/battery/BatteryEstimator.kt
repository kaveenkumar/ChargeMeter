package com.chargemeter.app.domain.battery

import com.chargemeter.app.domain.model.BatterySnapshot
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure functions for the predictions on the dashboard: time-to-full, time-to-empty and a
 * battery-health estimate. Kept free of Android types so the arithmetic is unit testable.
 */
object BatteryEstimator {

    /** Below this, current is treated as noise and no ETA is offered. */
    private const val MIN_MEANINGFUL_CURRENT_MA = 10f

    /**
     * Milliseconds until the battery reaches [targetPct], or null if not predictable.
     *
     * The model is deliberately simple -- remaining charge divided by present current -- and we
     * do not pretend otherwise in the UI. Two honest caveats:
     *
     *  - Li-ion charging is constant-current then constant-voltage. During the CV taper (very
     *    roughly the last 15-20%) current decays, so extrapolating the present current
     *    *underestimates* remaining time, often badly near 100%.
     *  - It needs a capacity figure. Without design capacity we fall back to reasoning in
     *    percentage points against the observed charge rate, which is less accurate but has no
     *    extra prerequisites.
     */
    fun timeToTargetMs(
        snapshot: BatterySnapshot,
        targetPct: Int,
        recentPctPerHour: Float? = null,
    ): Long? {
        if (!snapshot.isCharging) return null
        if (snapshot.levelPct >= targetPct) return null
        val remainingPct = targetPct - snapshot.levelPct

        val current = snapshot.currentMa
        val capacity = snapshot.designCapacityMah
        if (current != null && current > MIN_MEANINGFUL_CURRENT_MA && capacity != null && capacity > 0f) {
            // mAh still needed, then hours = mAh / mA.
            val neededMah = capacity * remainingPct / 100f
            val hours = neededMah / current
            return (hours * MILLIS_PER_HOUR).roundToLong()
        }

        // Capacity unknown: fall back to the observed rate of change of the percentage itself.
        if (recentPctPerHour != null && recentPctPerHour > 0.1f) {
            return ((remainingPct / recentPctPerHour) * MILLIS_PER_HOUR).roundToLong()
        }
        return null
    }

    /**
     * Milliseconds until empty while discharging, or null if not predictable. Same structure as
     * [timeToTargetMs] but against the drain rate, and it stops at 0% rather than a target.
     */
    fun timeToEmptyMs(
        snapshot: BatterySnapshot,
        recentPctPerHour: Float? = null,
    ): Long? {
        if (snapshot.isCharging || snapshot.isPlugged) return null
        if (snapshot.levelPct <= 0) return null

        val current = snapshot.currentMa
        val capacity = snapshot.designCapacityMah
        if (current != null && abs(current) > MIN_MEANINGFUL_CURRENT_MA && capacity != null && capacity > 0f) {
            val remainingMah = capacity * snapshot.levelPct / 100f
            val hours = remainingMah / abs(current)
            return (hours * MILLIS_PER_HOUR).roundToLong()
        }
        if (recentPctPerHour != null && recentPctPerHour < -0.1f) {
            return ((snapshot.levelPct / abs(recentPctPerHour)) * MILLIS_PER_HOUR).roundToLong()
        }
        return null
    }

    /**
     * Estimates full-charge capacity from a partial charge, by extrapolating the charge actually
     * delivered across the percentage span it covered.
     *
     * Example: 900 mAh delivered while going from 40% to 80% implies 900 / 0.40 = 2250 mAh full.
     *
     * This is only meaningful over a decent span. The integer level is quantised to whole percent, so
     * a narrow span carries a large relative error -- a reading that could be anywhere in its percent
     * band is ±1 point on a span of a handful of points -- and the reciprocal extrapolation magnifies
     * it. The default [minSpanPct] of 20 keeps that relative error small; shorter sessions return null
     * rather than a confident-looking capacity built from quantisation noise.
     */
    fun estimateFullChargeCapacityMah(
        energyDeliveredMah: Double,
        startPct: Int,
        endPct: Int,
        minSpanPct: Int = 20,
    ): Float? {
        val span = endPct - startPct
        if (span < minSpanPct) return null
        if (energyDeliveredMah <= 0.0) return null
        val fraction = span / 100.0
        return (energyDeliveredMah / fraction).toFloat()
    }

    /**
     * Health as measured-capacity over design-capacity, in percent, clamped to a sane band.
     *
     * The clamp is not cosmetic. Measured capacity above design is physically ordinary for a new
     * cell (manufacturers under-rate) but also what a bad extrapolation looks like, and neither
     * "115% health" nor "3% health" is information a user can act on. We cap at 100 and floor at
     * 1 so the number stays interpretable.
     */
    fun healthPct(measuredCapacityMah: Float, designCapacityMah: Float): Float? {
        if (designCapacityMah <= 0f || measuredCapacityMah <= 0f) return null
        val pct = measuredCapacityMah / designCapacityMah * 100f
        return pct.coerceIn(1f, 100f)
    }

    /**
     * Charging speed as percentage points per hour, from the delta between two level readings.
     * Requires a span of at least a minute so the figure is not dominated by the moment a
     * level boundary happens to tick over.
     */
    fun chargingSpeedPctPerHour(
        startPct: Int,
        endPct: Int,
        durationMs: Long,
    ): Float? {
        if (durationMs < MIN_RATE_WINDOW_MS) return null
        val hours = durationMs / MILLIS_PER_HOUR
        if (hours <= 0.0) return null
        return ((endPct - startPct) / hours).toFloat()
    }

    private const val MILLIS_PER_HOUR = 3_600_000.0
    private const val MIN_RATE_WINDOW_MS = 60_000L
}
