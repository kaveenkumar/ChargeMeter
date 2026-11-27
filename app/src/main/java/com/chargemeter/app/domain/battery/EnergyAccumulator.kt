package com.chargemeter.app.domain.battery

import kotlin.math.abs

/**
 * Integrates current and power over time to produce energy delivered during a charging session.
 *
 * We integrate rather than diffing the coulomb counter because CHARGE_COUNTER is absent or
 * frozen on many devices, and because integration also yields watt-hours (the counter alone
 * cannot, since it carries no voltage information). [ChargingSessionTracker] prefers the
 * counter delta when it is available and trustworthy, and falls back to these figures.
 *
 * The scheme is trapezoidal: each interval contributes the mean of its two endpoint readings
 * times its duration. That is exact for a linearly ramping current and far better than
 * rectangular sampling during the CV taper at the end of a charge, where current falls steeply
 * and left-edge sampling would overestimate delivered charge by a wide margin.
 *
 * ### Signed, so a discharge dip is not counted as charge delivered
 *
 * The energy totals integrate the *signed* current, not its magnitude. A charging session is fed
 * every sample while the cable is in, and a phone on a weak charger under load can draw net current
 * *out* of the cell -- the fuel gauge reports, say, -400 mA. Integrating the magnitude would add
 * that to "energy delivered", inflating the session total, the daily rollup, and the health estimate
 * that divides energy by the percentage span. Integrating the sign instead makes a discharge
 * interval subtract, so the total is net charge into the cell -- the same quantity the coulomb
 * counter's end-minus-start delta measures, which is why the two now agree. Peaks and averages stay
 * magnitude-based ([peakCurrentMa], [averageCurrentMa]): "how much current flowed" is a magnitude
 * question regardless of direction.
 *
 * Thread-safety: the sampler owns one instance and feeds it from a single coroutine, but the
 * dashboard reads a live view from another thread. Mutation and the [snapshot] read are therefore
 * synchronised, so a cross-thread read can never observe a torn 64-bit total mid-update. The
 * per-sample lock is uncontended on the hot path and effectively free.
 */
class EnergyAccumulator {

    private var lastTimestamp: Long? = null
    private var currentComplete = true
    private var powerComplete = true
    private var lastCurrentMa: Float? = null
    private var lastPowerW: Float? = null

    /**
     * Net charge delivered in milliamp-hours. Signed: a discharge interval subtracts, so a normal
     * charge is positive and a net-drain-while-plugged stretch pulls it back down, matching the
     * coulomb-counter delta. Callers that display "energy added" clamp at zero for the live view;
     * the persisted value is filtered on close.
     */
    var mahAccumulated: Double = 0.0
        private set

    /** Net energy delivered in watt-hours, signed on the same basis as [mahAccumulated]. */
    var whAccumulated: Double = 0.0
        private set

    /** Running mean of |current|, weighted by sample interval rather than sample count. */
    val averageCurrentMa: Float
        get() = if (weightedMillis <= 0.0) 0f else (weightedCurrentSum / weightedMillis).toFloat()

    /** Running mean of |power|, likewise time-weighted. */
    val averagePowerW: Float
        get() = if (weightedMillis <= 0.0) 0f else (weightedPowerSum / weightedMillis).toFloat()

    var peakCurrentMa: Float = 0f
        private set

    var peakPowerW: Float = 0f
        private set

    private var weightedCurrentSum = 0.0
    private var weightedPowerSum = 0.0
    private var weightedMillis = 0.0

    /**
     * Adds one sample. Call with monotonically increasing timestamps.
     *
     * @param timestamp elapsed-realtime millis; must not go backwards. Zero is valid.
     *   Missing readings or gaps over two minutes permanently invalidate the corresponding total
     *   until reset; observed partial integrals are retained only for diagnostics.
     * @param currentMa signed, normalised current, or null when the device cannot report it.
     * @param powerW signed derived power, or null.
     */
    @Synchronized
    fun addSample(timestamp: Long, currentMa: Float?, powerW: Float?) {
        val prevTs = lastTimestamp
        val prevCurrent = lastCurrentMa
        val prevPower = lastPowerW

        // Track peaks from the raw stream so a brief spike is never averaged away.
        currentMa?.let { peakCurrentMa = maxOf(peakCurrentMa, abs(it)) }
        powerW?.let { peakPowerW = maxOf(peakPowerW, abs(it)) }

        if (prevTs != null && timestamp > prevTs) {
            val deltaMs = (timestamp - prevTs).toDouble()
            // Guard against integrating across a gap: if the service was killed, or the device
            // slept between samples, the interval says nothing about what the current did in
            // between. Attributing the whole gap to the endpoint readings would invent energy.
            if (deltaMs <= MAX_INTEGRATION_GAP_MS) {
                if (prevCurrent != null && currentMa != null) {
                    // Signed mean for the energy total (net charge), magnitude mean for the average
                    // (how much current flowed). They diverge only across a discharge interval,
                    // which is exactly the case the split exists to handle correctly.
                    val netMeanMa = (prevCurrent + currentMa) / 2.0
                    val magMeanMa = (abs(prevCurrent) + abs(currentMa)) / 2.0
                    mahAccumulated += netMeanMa * deltaMs / MILLIS_PER_HOUR
                    weightedCurrentSum += magMeanMa * deltaMs
                }
                if (prevPower != null && powerW != null) {
                    val netMeanW = (prevPower + powerW) / 2.0
                    val magMeanW = (abs(prevPower) + abs(powerW)) / 2.0
                    whAccumulated += netMeanW * deltaMs / MILLIS_PER_HOUR
                    weightedPowerSum += magMeanW * deltaMs
                }
                if (prevCurrent != null && currentMa != null) weightedMillis += deltaMs
            }
        }

        currentComplete = currentComplete && currentMa != null
        powerComplete = powerComplete && powerW != null
        if (prevTs != null) {
            val validGap = timestamp >= prevTs && timestamp - prevTs <= MAX_INTEGRATION_GAP_MS
            currentComplete = currentComplete && validGap && prevCurrent != null && currentMa != null
            powerComplete = powerComplete && validGap && prevPower != null && powerW != null
        }
        lastTimestamp = timestamp
        lastCurrentMa = currentMa
        lastPowerW = powerW
    }

    /**
     * A consistent read of every accumulated figure, taken under the same lock as [addSample].
     *
     * The dashboard's live-session card reads this from the main thread while the sampler mutates
     * from another; taking each field individually could otherwise return a total from one update
     * spliced with a weight from the next. One allocation per read, off the hot path.
     */
    @Synchronized
    fun snapshot(): EnergyReadout = EnergyReadout(
        mahAccumulated = mahAccumulated,
        whAccumulated = whAccumulated,
        averageCurrentMa = averageCurrentMa,
        peakCurrentMa = peakCurrentMa,
        averagePowerW = averagePowerW,
        peakPowerW = peakPowerW,
        currentComplete = currentComplete,
        powerComplete = powerComplete,
    )

    @Synchronized
    fun reset() {
        lastTimestamp = null
        currentComplete = true
        powerComplete = true
        lastCurrentMa = null
        lastPowerW = null
        mahAccumulated = 0.0
        whAccumulated = 0.0
        weightedCurrentSum = 0.0
        weightedPowerSum = 0.0
        weightedMillis = 0.0
        peakCurrentMa = 0f
        peakPowerW = 0f
    }

    private companion object {
        const val MILLIS_PER_HOUR = 3_600_000.0

        /**
         * Two minutes. Slower user-selected sampling deliberately leaves totals unavailable; short enough
         * that a doze window or a service restart does not get integrated as real throughput.
         */
        const val MAX_INTEGRATION_GAP_MS = 120_000.0
    }
}

/** Immutable, consistent view of an [EnergyAccumulator], safe to hand across threads. */
data class EnergyReadout(
    val mahAccumulated: Double,
    val whAccumulated: Double,
    val averageCurrentMa: Float,
    val peakCurrentMa: Float,
    val averagePowerW: Float,
    val peakPowerW: Float,
    val currentComplete: Boolean,
    val powerComplete: Boolean,
)
