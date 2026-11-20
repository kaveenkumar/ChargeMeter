package com.chargemeter.app.domain.battery

import kotlin.math.abs

/**
 * Turns the raw integer from [android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW] into a
 * signed milliamp value where **positive always means charging**.
 *
 * Two independent OEM quirks have to be untangled, and neither is discoverable from any API:
 *
 *  1. **Unit.** The documented unit is microamps, and most devices honour that. A meaningful
 *     minority report milliamps instead, so a phone pulling 1.5 A reads as `1500` rather than
 *     `1500000`. The two scales cannot be told apart from an *idle* reading, because a milliamp
 *     device doing anything (say 1500 = 1.5 A) and a microamp device sitting near idle (say
 *     3000 = 3 mA) occupy the very same raw range. The only unambiguous evidence is:
 *       - a magnitude too large to be milliamps at all ([MICROAMP_CERTAINTY_FLOOR]; 50 mA read as
 *         mA would be 50 A, which no phone sustains) -> microamps; or
 *       - a small reading taken while the framework says charge is actively flowing in -> the
 *         current is a real charge current, so if it reads small it can only be milliamps (as
 *         microamps it would be a fraction of a mA, which is not a rate any charger pushes).
 *     Idle/near-zero samples carry no unit information and are deliberately excluded, so they can
 *     no longer flip the unit 1000x mid-session.
 *
 *  2. **Sign.** The convention is "positive = into the battery", but several vendors invert it,
 *     reporting a negative number while charging. We settle this by correlating sign against the
 *     charging state reported by the framework, which is independently trustworthy. The magnitude
 *     gate that keeps near-zero noise out of the sign tally is evaluated **in milliamps, after unit
 *     conversion** -- a raw threshold expressed in microamps never fires on a milliamp device,
 *     where a 1.5 A charge is only `raw=1500`.
 *
 * Both inferences are majority votes over many samples rather than snap judgements on one reading,
 * because a single sample near a boundary (the instant a charger is unplugged, a topped-off battery
 * oscillating around zero) is genuinely ambiguous. The unit decision additionally **commits once**
 * -- after [MIN_UNIT_VOTES] informative samples -- and is then **sticky**: a later contrary idle
 * sample cannot undo a verdict reached from strong charging samples, so nothing downstream ever
 * sees a spurious 1000x step. Until that evidence accumulates we apply the documented microamp
 * default, so a well-behaved (microamp) device is correct from the very first sample; a milliamp
 * device -- being the non-standard case -- takes a few charging samples to settle.
 *
 * This class is deliberately pure and framework-free so the inference can be unit tested
 * against captured traces from real hardware.
 */
class CurrentNormalizer(
    private val unitOverride: CurrentUnit? = null,
    private val signOverride: SignConvention? = null,
) {

    enum class CurrentUnit { MICROAMPS, MILLIAMPS }

    enum class SignConvention {
        /** Documented behaviour: positive while charging. */
        STANDARD,

        /** Inverted: the fuel gauge reports negative while charging. */
        INVERTED,
    }

    // Vote tallies for unit detection. Only informative (non-idle) samples ever increment these.
    private var microampVotes = 0
    private var milliampVotes = 0

    // The unit verdict, latched once enough evidence exists. Null means "not yet committed", in
    // which case the documented default applies. Latching is what makes the decision sticky: once
    // set from strong charging samples it is never recomputed, so a stray idle sample cannot flip
    // it and inject a 1000x step into everything derived downstream.
    private var committedUnit: CurrentUnit? = null

    // Vote tallies for sign detection, only counted when the framework state is unambiguous.
    private var standardSignVotes = 0
    private var invertedSignVotes = 0

    /** The unit currently believed to be in use; the override always wins, then the latched verdict,
     * then the documented default. */
    val detectedUnit: CurrentUnit
        get() = unitOverride ?: committedUnit ?: CurrentUnit.MICROAMPS

    /** The sign convention currently believed to be in use; the override always wins. */
    val detectedSign: SignConvention
        get() = signOverride ?: when {
            invertedSignVotes > standardSignVotes + SIGN_VOTE_MARGIN -> SignConvention.INVERTED
            else -> SignConvention.STANDARD
        }

    /** True once we have seen enough samples to trust [detectedUnit] over the default. */
    val hasUnitEvidence: Boolean
        get() = unitOverride != null || (microampVotes + milliampVotes) >= MIN_UNIT_VOTES

    /**
     * Feeds one raw reading through the detector and returns it normalised to signed mA.
     *
     * @param raw the value straight from BatteryManager, in whatever unit the OEM chose.
     * @param frameworkSaysCharging the framework's own view of whether charge is flowing in,
     *   from EXTRA_STATUS. Pass null when the state is unknown or transitional so it is
     *   excluded from sign voting rather than corrupting it.
     * @return signed milliamps, positive while charging, or null if [raw] is unusable.
     */
    fun normalize(raw: Int?, frameworkSaysCharging: Boolean?): Float? {
        if (raw == null) return null
        // Some devices return Integer.MIN_VALUE or 0 to mean "not supported". Zero is also a
        // legitimate reading for a topped-off battery, so we let it through as a real value but
        // never let it influence unit detection, where it carries no magnitude information.
        if (raw == Int.MIN_VALUE) return null

        val magnitude = abs(raw.toLong())

        // Unit voting. Only *informative* samples vote (see class KDoc): idle/near-zero readings
        // sit in the range where the two units overlap, so they carry no unit information and are
        // skipped entirely -- this is what stops a µA device idling at a few mA from voting
        // "milliamp" and flipping the scale.
        if (magnitude >= MICROAMP_CERTAINTY_FLOOR) {
            microampVotes++
        } else if (frameworkSaysCharging == true && magnitude >= MILLIAMP_EVIDENCE_FLOOR) {
            milliampVotes++
        }

        // Commit the unit exactly once, after enough evidence, and never recompute it afterwards.
        // Preferring the accumulated majority (dominated by high-magnitude charging samples) over
        // any single reading is what keeps a lone contrary idle sample from flipping the verdict.
        if (unitOverride == null && committedUnit == null && hasUnitEvidence) {
            committedUnit =
                if (microampVotes >= milliampVotes) CurrentUnit.MICROAMPS else CurrentUnit.MILLIAMPS
        }

        // Only vote on sign when there is a decent magnitude and an unambiguous framework state.
        // The gate is expressed in mA using the unit we actually believe: a raw microamp threshold
        // would never trip on a milliamp device (a 1.5 A charge is only raw=1500), so its sign
        // would never be learned and inverted-gauge mA phones would read negative while charging.
        val magnitudeMa = when (detectedUnit) {
            CurrentUnit.MICROAMPS -> magnitude / 1000.0
            CurrentUnit.MILLIAMPS -> magnitude.toDouble()
        }
        if (frameworkSaysCharging != null && magnitudeMa > SIGN_VOTE_MIN_MAGNITUDE_MA) {
            val rawIsPositive = raw > 0
            if (rawIsPositive == frameworkSaysCharging) standardSignVotes++ else invertedSignVotes++
        }

        val ma = when (detectedUnit) {
            CurrentUnit.MICROAMPS -> raw / 1000f
            CurrentUnit.MILLIAMPS -> raw.toFloat()
        }
        return when (detectedSign) {
            SignConvention.STANDARD -> ma
            SignConvention.INVERTED -> -ma
        }
    }

    /**
     * Applies the already-inferred calibration without contributing new votes. Used for
     * secondary channels such as CURRENT_AVERAGE, which share the device's unit and sign
     * convention but are too smoothed to be good detection evidence.
     */
    fun applyCalibration(raw: Int?): Float? {
        if (raw == null || raw == Int.MIN_VALUE) return null
        val ma = when (detectedUnit) {
            CurrentUnit.MICROAMPS -> raw / 1000f
            CurrentUnit.MILLIAMPS -> raw.toFloat()
        }
        return if (detectedSign == SignConvention.INVERTED) -ma else ma
    }

    /** Diagnostics for the settings screen, so a user can see what we inferred and why. */
    fun describeCalibration(): String = buildString {
        append(if (unitOverride != null) "unit=forced " else "unit=auto ")
        append(detectedUnit.name.lowercase())
        append(" (votes uA=").append(microampVotes).append(" mA=").append(milliampVotes).append("), ")
        append(if (signOverride != null) "sign=forced " else "sign=auto ")
        append(detectedSign.name.lowercase())
        append(" (votes std=").append(standardSignVotes).append(" inv=").append(invertedSignVotes).append(")")
    }

    private companion object {
        /**
         * A magnitude at or above this can only be microamps: 50 mA read as milliamps would be
         * 50 A, which no powered-on phone sustains. Deliberately well clear of the idle band a
         * screen-off phone reporting microamps sits in (a few mA to a few tens of mA), so those
         * idle readings cast no unit vote at all rather than being mistaken for milliamps.
         */
        const val MICROAMP_CERTAINTY_FLOOR = 50_000L

        /**
         * Below this magnitude a charging sample is too close to zero to trust as milliamp
         * evidence (a topped-off battery hovers near zero). Above it, a sample seen while charge is
         * actively flowing in must be milliamps, because as microamps it would be a fraction of a
         * mA -- not a rate any charger pushes.
         */
        const val MILLIAMP_EVIDENCE_FLOOR = 100L

        /** Ignore sub-5 mA readings when voting on sign; their direction is mostly noise. Compared
         * against the magnitude *after* unit conversion, so it fires the same way on µA and mA
         * devices. */
        const val SIGN_VOTE_MIN_MAGNITUDE_MA = 5.0

        /** Require inverted to lead by this much before overturning the documented default. */
        const val SIGN_VOTE_MARGIN = 2

        const val MIN_UNIT_VOTES = 5
    }
}
