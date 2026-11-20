package com.chargemeter.app.ui.aod

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Motion parameters for the charging ring.
 *
 * Deliberately pure arithmetic in its own file, with no Compose or framework imports, so the
 * behaviour that actually matters can be unit tested on the JVM. The interesting decision here is
 * that the animation is *driven by the measurement* rather than being decoration: the orbiting
 * highlight completes a lap faster when more current is flowing, so the speed of the animation is
 * itself a readout. A 3 A fast charge visibly races; a 200 mA trickle crawls.
 *
 * That only works if the mapping is perceptually sensible, hence the square root: a linear map
 * would bunch every real-world trickle-charge rate into the slowest few percent of the range, and
 * the whole point is to make the difference between 300 mA and 900 mA legible at a glance.
 */
object AodMotion {

    /** How long the ring takes to fill to the current level when the screen opens. */
    const val FILL_TWEEN_MS = 900

    /** Lap time at [FAST_CHARGE_MA] or above. Faster than this reads as a strobe, not a flow. */
    const val FASTEST_ORBIT_MS = 900

    /** Lap time at (or near) zero current. Slower than this looks broken rather than calm. */
    const val SLOWEST_ORBIT_MS = 5_000

    /**
     * Used when the device does not report current at all. A large minority of OEMs stub
     * CURRENT_NOW out entirely, and on those devices the ring still needs to look alive while
     * charging -- it just cannot claim a rate, so it settles on a neutral mid-range lap time.
     */
    const val DEFAULT_ORBIT_MS = 2_600

    /** The top of the scale: roughly a 30 W wired charge on a single-cell phone battery. */
    const val FAST_CHARGE_MA = 3_000f

    /** Number of trailing dots behind the comet head, excluding the head itself. */
    const val TAIL_SEGMENTS = 7

    /** Spacing between tail dots, as a fraction of the ring's total sweep. */
    const val TAIL_STEP_FRACTION = 0.022f

    /**
     * Lap time for the orbiting highlight, in milliseconds.
     *
     * @param currentMa signed current in milliamps; the sign is irrelevant to speed, so the
     *   magnitude is used. Null (device does not report it) and non-finite values both fall back to
     *   [DEFAULT_ORBIT_MS] rather than being coerced to zero, which would imply "no charge flowing".
     */
    fun orbitPeriodMs(currentMa: Float?): Int {
        val ma = currentMa ?: return DEFAULT_ORBIT_MS
        if (!ma.isFinite()) return DEFAULT_ORBIT_MS
        val fraction = sqrt((abs(ma) / FAST_CHARGE_MA).coerceIn(0f, 1f))
        return (SLOWEST_ORBIT_MS + (FASTEST_ORBIT_MS - SLOWEST_ORBIT_MS) * fraction).roundToInt()
    }

    /**
     * Level as a 0..1 arc fraction.
     *
     * Clamped because a handful of fuel gauges report above 100 during the final CV stage, and an
     * unclamped value would draw the progress arc past its own start point.
     */
    fun fillFraction(levelPct: Int): Float = (levelPct / 100f).coerceIn(0f, 1f)

    /**
     * Opacity of tail dot [index], where 0 is the comet head.
     *
     * Quadratic falloff rather than linear: a linear tail reads as a dotted line, a quadratic one
     * reads as motion.
     */
    fun tailAlpha(index: Int, count: Int = TAIL_SEGMENTS): Float {
        if (count <= 0 || index < 0 || index > count) return 0f
        val t = 1f - index.toFloat() / count
        return t * t
    }

    /**
     * Number of ticks in the segmented ring style.
     *
     * 50 rather than 30, because 30 made the gauge quietly disagree with the number underneath it:
     * each tick was worth 3.33%, so the lit boundary could sit up to 1.67% away from the level being
     * displayed to two decimals, and the ring would hold still through several percent of charge
     * before jumping a whole tick. 50 divides 100 evenly -- one tick is exactly 2% -- which halves
     * the worst-case disagreement to 1% and makes the ring readable as a quantity rather than as
     * decoration.
     *
     * Not 100. One tick per percent sounds ideal and is not: at [BAR_STROKE_SCALE] of a 10 dp stroke
     * on a 220 dp ring, 100 pitches leave each tick shorter than the stroke is thick, so the style
     * collapses into a dotted-looking solid ring and stops being a bar gauge at all. 50 is where the
     * geometry runs out, and [BAR_GAP_DEG] and [BAR_STROKE_SCALE] both derive from this so the two
     * can be retuned together if the ring ever grows.
     */
    const val BAR_SEGMENTS = 50

    /**
     * Gap between segments, in degrees, as a share of the pitch rather than a fixed angle.
     *
     * A hard-coded 3.2 degrees was right at 30 segments and wrong at 50: the pitch shrinks with the
     * segment count, so a fixed gap eats a growing share of each tick until the ticks are narrower
     * than the spaces between them. Expressed as a ratio the style survives a change to
     * [BAR_SEGMENTS]; floored so it can never round away to a solid ring.
     */
    val BAR_GAP_DEG: Float =
        maxOf(FULL_CIRCLE_DEG / BAR_SEGMENTS * BAR_GAP_RATIO, MIN_BAR_GAP_DEG)

    /**
     * Bars draw thinner than the continuous styles, at this share of the ring stroke.
     *
     * Purely a consequence of the segment count: a tick is only legible as a *tick* while it is
     * longer than it is thick, and at 50 pitches on a 220 dp ring the arc length of one tick is
     * about 10 dp against a 10 dp stroke. Thinning the stroke restores the dash shape. The ring's
     * radius is deliberately unchanged, so switching styles does not move the gauge.
     */
    const val BAR_STROKE_SCALE = 0.7f

    /**
     * How many segments of the bar ring are lit at [fraction] full.
     *
     * Rounds to the nearest segment, so the ring tracks the true level rather than systematically
     * under-reading it -- except at the bottom, where any non-zero charge lights at least one
     * segment. Without that floor a phone at 1% would draw a completely empty ring, which reads as
     * "no data" rather than "nearly flat", and those two states must never look the same.
     */
    fun litSegmentCount(fraction: Float, total: Int = BAR_SEGMENTS): Int {
        if (total <= 0) return 0
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        if (f <= 0f) return 0
        return (f * total).roundToInt().coerceIn(1, total)
    }

    /**
     * Below this magnitude, there is nothing worth depicting as flow. A phone in deep idle reads a
     * few milliamps; animating that would imply activity that is not happening.
     */
    const val IDLE_THRESHOLD_MA = 5f

    /**
     * Which way energy is moving, which drives the direction of every animation on the screen.
     *
     * The same AOD is shown whether the charger is attached or not, so both cases need an answer.
     * [IN] runs the ring clockwise and pulls particles up from the charge port; [OUT] reverses both,
     * so a discharging phone visibly bleeds energy outward. [NONE] freezes everything.
     *
     * @param currentMa null means the device does not report current at all. That is not the same as
     *   "no current": an unplugged phone is definitionally discharging, so direction is inferred from
     *   the plug state instead of being given up on.
     */
    fun flowDirection(charging: Boolean, currentMa: Float?, levelPct: Int): FlowDirection {
        // A full battery on a charger is drawing essentially nothing, and a comet still circling a
        // completed ring is a lie about what the hardware is doing.
        if (charging && levelPct >= 100) return FlowDirection.NONE
        currentMa?.let { if (abs(it) < IDLE_THRESHOLD_MA) return FlowDirection.NONE }
        return if (charging) FlowDirection.IN else FlowDirection.OUT
    }

    /**
     * Whether the ring and particle field should animate.
     *
     * Honest cost note: motion during [FlowDirection.OUT] is paid for by the battery being measured,
     * unlike motion while charging, where the wall picks up the tab. It is enabled because the same
     * screen serves both states and a dead-still discharge view reads as a frozen app, but it is why
     * the particle field has its own switch and why the system animation preference is respected
     * rather than assumed -- a user who has turned animations off has already told us what they want.
     */
    fun shouldAnimate(direction: FlowDirection, motionAllowed: Boolean): Boolean =
        direction != FlowDirection.NONE && motionAllowed

    private const val FULL_CIRCLE_DEG = 360f

    /** Share of one segment's pitch given over to the gap. Tuned at 30 segments and kept since. */
    private const val BAR_GAP_RATIO = 0.27f

    /** Below roughly this, the gap stops surviving rasterisation at typical screen densities. */
    private const val MIN_BAR_GAP_DEG = 1.2f
}

/** Direction of energy flow, as depicted on screen. */
enum class FlowDirection {
    /** Into the battery: charging. */
    IN,

    /** Out of the battery: running on battery. */
    OUT,

    /** Nothing meaningful is moving -- full on a charger, or measured current below the noise floor. */
    NONE,
    ;

    /**
     * Multiplier applied to every animation phase. Negative reverses the motion, which is the whole
     * mechanism by which discharge looks like discharge rather than like a slow charge.
     */
    val sign: Float get() = if (this == OUT) -1f else 1f
}
