package com.chargemeter.app.domain.battery

/**
 * Turns Android's integer battery percentage into a sub-percent figure that still agrees with it.
 *
 * ### The problem
 *
 * There is no framework API for a fractional battery percentage. `EXTRA_LEVEL` / `EXTRA_SCALE` and
 * `BATTERY_PROPERTY_CAPACITY` are all integers, so the only sensor that moves faster than 1% is the
 * coulomb counter -- `CHARGE_COUNTER`, the charge actually in the cell.
 *
 * The obvious use of it is `CHARGE_COUNTER / designCapacity`, and that number is *physically*
 * correct but it is the wrong number to show next to the OS percentage. The fuel gauge reports
 * state-of-charge against the capacity it has **learned** the cell can currently hold, while design
 * capacity is what the cell held when it left the factory. On an aged battery those disagree by
 * however much the cell has degraded, so a phone whose status bar says 80% would show 75% here.
 * Both figures are right; putting them on the same screen makes the app look broken, and the user is
 * correct to read it as a bug.
 *
 * ### What this does instead
 *
 * It takes the OS percentage as the integer truth and uses the coulomb counter only to interpolate
 * *within* that integer. The result is always in `[levelPct, levelPct + 1)`, so it can never
 * contradict the status bar, and the digits after the point are measured charge movement rather than
 * decoration.
 *
 * Each time the OS percentage changes, the counter is anchored and the band's starting position is
 * set from the direction of flow: entering a band while charging means starting at the bottom of it,
 * entering while discharging means starting at the top. From there the fraction tracks the counter.
 *
 * ### Why design capacity is good enough here
 *
 * Only the *slope* is used -- how many mAh make up one percent -- not the absolute ratio. Design and
 * learned capacity differ by at most a few percent on any battery worth keeping, so the error is a
 * few percent of one percent: below the resolution being displayed. Getting the divisor slightly
 * wrong makes the fraction advance slightly too fast or slow within the band; it cannot move the
 * integer, because the integer is not computed here.
 *
 * ### Known limitation
 *
 * Stateful by necessity: the anchor is the previous reading. That means a fresh process starts from
 * whatever band it finds itself in, and the fraction is only as smooth as the fuel gauge's own
 * refresh rate -- many gauges update `CHARGE_COUNTER` every 10-30 s, so the decimals step rather
 * than glide, and no amount of polling changes that.
 *
 * Not thread-safe by construction, so [preciseLevel] synchronises. Snapshots are built both from the
 * battery broadcast (a main-thread callback) and from the polling coroutine, and two interleaved
 * calls would corrupt the anchor.
 */
class LevelInterpolator {

    private var anchorLevelPct: Int? = null
    private var anchorCounterMah: Float = 0f
    private var anchorCharging: Boolean = false

    /** Where in the current band the anchor sat, 0 at its bottom and 1 at its top. */
    private var bandOrigin: Float = 0f

    /** Last value returned, so a mid-band direction change can resume from it rather than jump. */
    private var lastFraction: Float = 0f

    /**
     * @param levelPct the OS percentage. Treated as the floor of the true state of charge, which is
     *   how the platform derives it.
     * @param chargeCounterMah `CHARGE_COUNTER` in mAh, or null on a device that does not report it.
     * @param capacityMah the cell's capacity in mAh, used only for its slope. See the class notes.
     * @param charging whether charge is currently flowing in, which decides which end of a newly
     *   entered band the reading starts from.
     * @return the level to sub-percent resolution, or null if this device cannot support the claim.
     *   Callers must fall back to the integer rather than padding it with `.00`.
     */
    fun preciseLevel(
        levelPct: Int,
        chargeCounterMah: Float?,
        capacityMah: Float?,
        charging: Boolean,
    ): Float? = synchronized(this) {
        val counter = chargeCounterMah ?: return@synchronized reset()
        val capacity = capacityMah ?: return@synchronized reset()
        if (!counter.isFinite() || !capacity.isFinite()) return@synchronized reset()
        if (counter < 0f || capacity <= 0f) return@synchronized reset()

        val mahPerPct = capacity / 100f
        if (mahPerPct <= 0f) return@synchronized reset()

        val level = levelPct.coerceIn(0, 100)

        if (level != anchorLevelPct) {
            anchorLevelPct = level
            anchorCounterMah = counter
            // A band entered while charging is entered at its bottom; one entered while discharging
            // is entered at its top. Getting this backwards would run the decimals the wrong way for
            // a whole percent at a time.
            bandOrigin = if (charging) 0f else 1f
            lastFraction = bandOrigin
        } else if (charging != anchorCharging) {
            // Direction reversed part-way through a band. Re-anchor *at the current position* rather
            // than at either end: we already know where in the band we are, and snapping to an end
            // would either freeze the reading for the rest of the band or jump it by a full percent.
            anchorCounterMah = counter
            bandOrigin = lastFraction
        }
        anchorCharging = charging

        // 100% has no band above it to interpolate into.
        if (level >= 100) {
            lastFraction = 0f
            return@synchronized 100f
        }

        val advance = (counter - anchorCounterMah) / mahPerPct
        val fraction = (bandOrigin + advance).coerceIn(0f, MAX_FRACTION)
        lastFraction = fraction
        return@synchronized level + fraction
    }

    /**
     * Forgets the anchor and reports no precision.
     *
     * Called whenever the inputs stop being usable, so that a device which loses `CHARGE_COUNTER`
     * mid-session cannot later resume interpolating from an anchor taken minutes and several percent
     * ago.
     */
    private fun reset(): Float? {
        anchorLevelPct = null
        lastFraction = 0f
        bandOrigin = 0f
        return null
    }

    private companion object {
        /**
         * Ceiling on the fractional part. Deliberately below 0.995: at two decimal places anything
         * above that formats as the *next* integer, which is the one thing this class exists to
         * prevent -- a ring reading "81.00%" while the status bar reads 80%.
         */
        const val MAX_FRACTION = 0.99f
    }
}
