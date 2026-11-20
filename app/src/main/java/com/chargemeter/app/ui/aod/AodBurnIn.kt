package com.chargemeter.app.ui.aod

import com.chargemeter.app.R
import com.chargemeter.app.data.settings.AodBurnInLevel
import kotlin.math.roundToInt

/**
 * Burn-in mitigation geometry for the always-on display.
 *
 * Pure arithmetic with no Compose imports, same reasoning as [AodMotion]: the numbers that decide
 * whether this feature actually protects a panel are worth testing on the JVM, and none of them need
 * a composition to be correct.
 *
 * ### What burn-in actually is, and what therefore works
 *
 * An OLED subpixel dims permanently as it is driven, so a pixel held bright for eight hours ages
 * faster than its neighbours and the difference stays visible afterwards. Two levers follow directly
 * from that: move the bright thing so no single pixel accumulates the whole night, and drive it less
 * hard so the total accumulated is smaller. [BurnInProfile] spends both.
 *
 * ### Why the drift is a Lissajous figure and not a straight line
 *
 * Two axes with periods that are not a small-integer ratio trace a path that takes a long time to
 * repeat, so wear spreads over an area rather than along a line. A single-axis sweep would smear a
 * glyph into a bar -- better than a static glyph, but it still leaves an edge, and the edge is what
 * you notice. The gauge gets a *third* period on top of that, because it is the only element that
 * draws a fixed bright arc in a fixed place: the widest, brightest, most burn-in-shaped thing on the
 * screen deserves to sit still the least.
 *
 * ### Why the brightness cycle is quantised
 *
 * A continuously animated alpha would invalidate whatever reads it sixty times a second for the whole
 * four-minute cycle, on a screen deliberately left lit -- exactly the kind of cost this app is
 * supposed to refuse. Snapping the factor to [DIM_QUANTUM] steps makes it change a couple of dozen
 * times per cycle instead of ~14,000, and a 3% luminance step on a dim OLED is not a step anyone can
 * see. This is the whole reason the feature is affordable.
 */
object AodBurnIn {

    /**
     * Luminance step for the brightness cycle.
     *
     * Small enough to be invisible, large enough that the value settles for seconds at a time. Below
     * about 2% the invalidation savings start to disappear; above about 5% the transitions become
     * perceptible as a flicker on a large dim area.
     */
    const val DIM_QUANTUM = 0.03f

    /** Drift amplitudes, in dp, for the whole layout. Applied as ± about the resting position. */
    const val STANDARD_STAGE_SHIFT_DP = 8f
    const val STRONG_STAGE_SHIFT_DP = 14f

    /** Extra counter-motion applied to the gauge alone, on top of the stage drift. */
    const val STRONG_RING_SHIFT_DP = 6f

    /** Bottom of the brightness cycle: 75% of normal, then back up. */
    const val STRONG_MIN_DIM = 0.75f

    /**
     * Cycle periods. Deliberately not multiples of each other -- 90/140/55 s share no small common
     * factor, so the combined path takes hours to retrace, which is the point.
     */
    const val STAGE_PERIOD_X_MS = 90_000
    const val STAGE_PERIOD_Y_MS = 140_000
    const val RING_PERIOD_MS = 55_000

    /**
     * A full down-and-back brightness cycle takes twice this. Four minutes each way is slow enough
     * that the change is invisible in the moment and still gives every pixel real time at reduced
     * drive over an eight-hour night.
     */
    const val DIM_PERIOD_MS = 240_000

    /**
     * Everything the AOD needs to run one mitigation level.
     *
     * @property stageShiftDp ± drift of the whole layout on each axis. Zero disables the drift, and
     *   the screen then never reads the drift animation at all, so it costs nothing.
     * @property ringShiftDp ± extra diagonal motion of the gauge relative to the layout around it.
     * @property minDimFactor bottom of the brightness cycle as a fraction of normal. 1f means no
     *   cycle, which is the same "never read the value" no-cost path.
     */
    data class BurnInProfile(
        val stageShiftDp: Float,
        val ringShiftDp: Float,
        val minDimFactor: Float,
    ) {
        /** True when the layout drifts at all, i.e. the drift animation's value is worth reading. */
        val drifts: Boolean get() = stageShiftDp > 0f || ringShiftDp > 0f

        /** True when the brightness cycle runs at all. */
        val dims: Boolean get() = minDimFactor < 1f
    }

    fun profile(level: AodBurnInLevel): BurnInProfile = when (level) {
        AodBurnInLevel.OFF -> BurnInProfile(
            stageShiftDp = 0f,
            ringShiftDp = 0f,
            minDimFactor = 1f,
        )

        AodBurnInLevel.STANDARD -> BurnInProfile(
            stageShiftDp = STANDARD_STAGE_SHIFT_DP,
            ringShiftDp = 0f,
            minDimFactor = 1f,
        )

        AodBurnInLevel.STRONG -> BurnInProfile(
            stageShiftDp = STRONG_STAGE_SHIFT_DP,
            ringShiftDp = STRONG_RING_SHIFT_DP,
            minDimFactor = STRONG_MIN_DIM,
        )
    }

    /**
     * Snaps a raw animated brightness factor to the [DIM_QUANTUM] grid.
     *
     * @param raw the animation's current value, nominally between [minDimFactor] and 1. Clamped
     *   rather than trusted: an interruption mid-animation can hand over a value slightly outside the
     *   range, and a factor above 1 would brighten the display past the user's chosen level.
     * @param minDimFactor the profile's floor. Passing 1f short-circuits to 1f, so a profile with no
     *   cycle can call this unconditionally without the grid ever nudging it.
     */
    fun quantiseDim(raw: Float, minDimFactor: Float): Float {
        val floor = minDimFactor.coerceIn(0f, 1f)
        if (floor >= 1f) return 1f
        if (!raw.isFinite()) return 1f
        val snapped = (raw / DIM_QUANTUM).roundToInt() * DIM_QUANTUM
        return snapped.coerceIn(floor, 1f)
    }
}

/**
 * Labels for the burn-in picker.
 *
 * Each states what the level does to the display rather than grading it "low/medium/high", because
 * the choice is a trade against visible motion and brightness, and a user cannot weigh that against
 * a number on a scale they were never shown.
 */
val AodBurnInLevel.labelRes: Int
    get() = when (this) {
        AodBurnInLevel.OFF -> R.string.settings_aod_burn_in_off
        AodBurnInLevel.STANDARD -> R.string.settings_aod_burn_in_standard
        AodBurnInLevel.STRONG -> R.string.settings_aod_burn_in_strong
    }
