package com.chargemeter.app.domain.battery

import kotlin.math.abs
import kotlin.math.exp

/**
 * Fills in the gaps between fuel-gauge refreshes, by dead reckoning where a sensor supports it and
 * by a learned-rate glide where nothing does.
 *
 * ### The problem this solves
 *
 * [LevelInterpolator] gives a sub-percent level, but it can only be as fresh as `CHARGE_COUNTER`,
 * and a great many fuel gauges refresh that register only every 10-30 s -- some only when the
 * integer changes. Polling faster does not help: the same number comes back. So the decimals sit
 * frozen for half a minute and then jump, which reads as a broken readout no matter how correct
 * each individual value was.
 *
 * ### The two signals, in order of preference
 *
 *  1. **Current integration.** Charge is the integral of current over time, and current *is*
 *     reported continuously on most devices. Between gauge refreshes the charge that has moved
 *     since the last real reading is `I x dt` -- the same physics the gauge itself is measuring,
 *     computed from a different sensor. Bounded on purpose: at most [MAX_ADVANCE_PCT] and at most
 *     [MAX_EXTRAPOLATION_MS] past a reading, because an unbounded integral of a possibly-broken
 *     sensor invents fiction.
 *  2. **The band-rate glide.** Where the integral runs out -- a stale anchor, a device with no
 *     usable current sensor, no coulomb counter at all -- the level keeps moving at the rate the
 *     *previous* integer step was observed to take, braked asymptotically below the band ceiling.
 *     This is how the readout with the reputation for being "super smooth" (AmpereFlow's charging
 *     screen) does the whole job: it never reads a coulomb counter, it times the gap between OS
 *     integer changes and walks hundredths at that rate. Here it is the fallback rather than the
 *     whole story, so a working sensor still beats a stopwatch -- but the stopwatch means the
 *     decimals never freeze mid-band on hardware where the sensors stall.
 *
 * The two candidates are computed independently and the reading follows whichever is further
 * along; the monotonic hold below then guarantees the switchover can never show as a step
 * backwards.
 *
 * ### The rules that keep it honest
 *
 *  - **Never crosses the integer.** The result stays inside `[levelPct, levelPct + 1)`, exactly like
 *    [LevelInterpolator]. The OS percentage remains the authority; this only moves the decimals.
 *    The glide approaches the ceiling asymptotically ([BRAKE_START], [BRAKE_TAU]) rather than
 *    parking on it, so a long-stalled gauge shows a slow creep instead of a frozen `.99`.
 *  - **Never runs backwards.** While charging the output is monotonically non-decreasing within a
 *    band, and non-increasing while discharging. This is the reason a naive implementation looks
 *    broken: when a stalled gauge finally refreshes, its true value can be *behind* what dead
 *    reckoning had projected, and a charging percentage that ticks downward reads as a bug even when
 *    it is more accurate. The projection is held instead until reality catches up with it.
 *  - **Direction comes from the charge state, not the current's sign.** A minority of devices report
 *    the sign inverted; [CurrentNormalizer] resolves that by majority vote, but a wrong guess here
 *    would send the percentage confidently the wrong way, so the magnitude is taken from the sensor
 *    and the direction from `charging`.
 *  - **The glide is a charging feature.** Its rate is learned from *rising* integer steps and the
 *    reference behaviour on battery is a plain integer, so with no fractional anchor while
 *    discharging this returns null rather than inventing downward motion.
 *
 * Stateful, so one instance per readout. Not thread-safe: it is driven by a single UI ticker, and
 * synchronising it would only hide a call-site mistake.
 */
class LevelExtrapolator {

    private var bandLevelPct: Int? = null
    private var bandCharging: Boolean = false
    private var lastEmitted: Float = 0f

    /** Wall-clock time this (level, direction) band was first seen, driving the glide. */
    private var bandSeenAtMs: Long = 0L

    /** Where in the band the anchor sat when the band was entered, so the glide adds to it. */
    private var bandStartFraction: Float = 0f

    /**
     * The learned pace of the charger, in milliseconds per percentage point. Starts at the same
     * bootstrap the reference implementation uses (one percent per minute) and is re-learned from
     * every observed integer step, so it adapts through the taper the same way the charger does.
     */
    private var msPerPercent: Float = DEFAULT_MS_PER_PERCENT

    /**
     * @param levelPct the OS integer percentage. A change resets the projection: the new band is
     *   ground truth and nothing carries over into it except the learned rate.
     * @param baseLevelPct the interpolated level for that reading, i.e.
     *   [com.chargemeter.app.domain.model.BatterySnapshot.preciseLevelPct]. Null means the device
     *   cannot support *measured* sub-percent claims; while charging the glide covers for it from
     *   the bottom of the band, and while discharging this returns null rather than inventing
     *   downward motion.
     * @param currentMa signed current from the sensor; only its magnitude is used.
     * @param capacityMah battery capacity, used for the mAh-per-percent slope only, so the usual
     *   design-versus-learned discrepancy is a few percent of one percent here.
     * @param charging whether charge is flowing in, which decides the direction of travel.
     * @param elapsedMs age of the reading. Clamped, and negative values (a clock adjustment, or a
     *   snapshot stamped slightly in the future) are treated as zero rather than run in reverse.
     * @param nowMs the wall clock, passed in rather than read so the glide is testable. Callers
     *   should derive [elapsedMs] from the same instant.
     */
    fun project(
        levelPct: Int,
        baseLevelPct: Float?,
        currentMa: Float?,
        capacityMah: Float?,
        charging: Boolean,
        elapsedMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Float? {
        val level = levelPct.coerceIn(0, 100)
        val floor = level.toFloat()
        // 100% has no band above it to project into, the same conclusion [LevelInterpolator]
        // reaches: a phone still trickling at a reported 100% must read 100%, not 100.99%.
        val ceiling = if (level >= 100) FULL_PCT else level + MAX_FRACTION

        // No measured fraction: the glide carries the charging case, discharging gets the integer.
        val measuredBase = baseLevelPct?.takeIf { it.isFinite() }
        if (measuredBase == null && !charging) return reset()
        val base = (measuredBase ?: floor).coerceIn(floor, ceiling)

        // A new band, or a reversal, invalidates everything remembered except the learned rate:
        // the monotonicity guarantee only makes sense within one band travelling one way, but the
        // charger's pace is a property of the charger and survives the step.
        if (level != bandLevelPct || charging != bandCharging) {
            learnBandRate(level, charging, nowMs)
            bandLevelPct = level
            bandCharging = charging
            bandSeenAtMs = nowMs
            bandStartFraction = base - floor
            lastEmitted = base
        }

        val physics = advance(base, currentMa, capacityMah, charging, elapsedMs)
        // The glide only ever runs upward, because its rate is learned from rising steps; a
        // discharge readout moves on measured current alone, as before.
        val projected = if (charging) {
            maxOf(physics, glide(floor, nowMs))
        } else {
            physics
        }.coerceIn(floor, ceiling)

        // Hold rather than regress. Reality catching up is not a reason to show the user a
        // percentage that moved the wrong way.
        val emitted = if (charging) {
            maxOf(projected, lastEmitted)
        } else {
            minOf(projected, lastEmitted)
        }
        lastEmitted = emitted
        return emitted
    }

    /** Drops the projection, so a device that stops reporting cannot resume from a stale anchor. */
    fun forget() {
        reset()
    }

    /**
     * Times the band that just ended and adopts its pace, clamped to plausibility.
     *
     * Only a *rising* step while charging teaches anything: it is the one event whose duration is
     * the quantity being estimated. The clamp floor matters more than it looks -- a gauge hiccup
     * that jumps the integer after 100 ms would otherwise teach a rate that sprints the next band
     * in a blink, which is exactly the invented motion this class must not produce.
     */
    private fun learnBandRate(newLevel: Int, charging: Boolean, nowMs: Long) {
        val previous = bandLevelPct ?: return
        if (!charging || !bandCharging || bandSeenAtMs <= 0L || newLevel <= previous) return
        val observed = (nowMs - bandSeenAtMs).toFloat() / (newLevel - previous)
        if (observed.isFinite() && observed > 0f) {
            msPerPercent = observed.coerceIn(MIN_MS_PER_PERCENT, MAX_MS_PER_PERCENT)
        }
    }

    /**
     * Where time-based motion says the level is: the fraction the band started at plus elapsed
     * band time at the learned rate, braked so the approach to the ceiling is asymptotic.
     */
    private fun glide(floor: Float, nowMs: Long): Float {
        if (bandSeenAtMs <= 0L) return floor + bandStartFraction
        val elapsedInBand = (nowMs - bandSeenAtMs).coerceAtLeast(0L)
        val raw = bandStartFraction + elapsedInBand / msPerPercent
        return floor + brake(raw)
    }

    /**
     * Linear up to [BRAKE_START], then an exponential approach to [MAX_FRACTION].
     *
     * The reference implementation does the same job with a `fraction^50` term added to its tick
     * delay; the exponential form is the continuous equivalent and has the property that matters:
     * the value keeps creeping however stale the gauge gets, but can never reach the ceiling, so a
     * band that takes far longer than estimated shows a slowing crawl instead of a hard freeze at
     * `.99` -- and can never roll into the next integer, which only the OS may do.
     */
    private fun brake(fraction: Float): Float =
        if (fraction <= BRAKE_START) {
            fraction
        } else {
            BRAKE_START + (MAX_FRACTION - BRAKE_START) * (1f - exp(-(fraction - BRAKE_START) / BRAKE_TAU))
        }

    private fun advance(
        base: Float,
        currentMa: Float?,
        capacityMah: Float?,
        charging: Boolean,
        elapsedMs: Long,
    ): Float {
        val ma = currentMa ?: return base
        if (!ma.isFinite() || abs(ma) < MIN_CURRENT_MA) return base

        val capacity = capacityMah ?: return base
        if (!capacity.isFinite() || capacity <= 0f) return base

        val seconds = elapsedMs.coerceIn(0L, MAX_EXTRAPOLATION_MS) / 1_000f
        if (seconds <= 0f) return base

        val mahMoved = abs(ma) * seconds / SECONDS_PER_HOUR
        val pct = (mahMoved / (capacity / 100f)).coerceAtMost(MAX_ADVANCE_PCT)
        return if (charging) base + pct else base - pct
    }

    private fun reset(): Float? {
        bandLevelPct = null
        bandCharging = false
        lastEmitted = 0f
        bandSeenAtMs = 0L
        bandStartFraction = 0f
        msPerPercent = DEFAULT_MS_PER_PERCENT
        return null
    }

    companion object {
        /**
         * Matches the ceiling [LevelInterpolator] applies, for the same reason: anything from `.995`
         * formats as the next integer at two decimals, which would contradict the status bar.
         */
        const val MAX_FRACTION = 0.99f

        /**
         * How far past a reading the *current integral* is willing to go. Thirty seconds is roughly
         * the worst refresh period seen on real fuel gauges. Beyond it the glide takes over, so this
         * is no longer where the decimals stop -- it is where measured motion hands off to timed
         * motion.
         */
        const val MAX_EXTRAPOLATION_MS = 30_000L

        /**
         * Ceiling on a single integration. Deliberately less than a whole percent: even with a wrong
         * capacity and a badly stale reading, the integrated motion cannot span a band, so the
         * integer always changes because the OS said so and never because of arithmetic here.
         */
        const val MAX_ADVANCE_PCT = 0.6f

        /**
         * Below this the reading is noise around zero, not a rate. Projecting from it would make an
         * idle battery's decimals wander, which is exactly the fake motion this is not for.
         */
        const val MIN_CURRENT_MA = 5f

        /**
         * The glide's bootstrap pace before any step has been observed: one percent per minute,
         * the same figure the reference implementation starts from. Deliberately on the slow side
         * of a typical charge -- undershooting means the first learned rate corrects upward, which
         * the monotonic hold absorbs invisibly.
         */
        const val DEFAULT_MS_PER_PERCENT = 60_000f

        /**
         * Rate clamp. The floor is what a ~10 A charge into a small cell could plausibly do; the
         * ceiling covers a trickle charger on a tablet. Outside that range the observation is a
         * hiccup, not a rate.
         */
        const val MIN_MS_PER_PERCENT = 10_000f
        const val MAX_MS_PER_PERCENT = 1_800_000f

        /** Where the glide stops being linear and starts braking, as a fraction of the band. */
        const val BRAKE_START = 0.90f

        /**
         * Time constant of the brake, in band-fractions. At the default rate this is ~21 s: long
         * enough that the tail visibly creeps, short enough that a fresh integer step still lands
         * ahead of the glide most of the time.
         */
        const val BRAKE_TAU = 0.35f

        private const val SECONDS_PER_HOUR = 3_600f
        private const val FULL_PCT = 100f
    }
}
