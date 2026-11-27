package com.chargemeter.app.domain.battery

import kotlin.math.abs

/**
 * Converts BatteryManager current to signed milliamps (positive into the battery).
 *
 * Automatic unit mode uses Android's documented microamps. Raw=1500 can mean either 1.5 mA
 * on a compliant device or 1500 mA on a non-standard device. Even repeated CHARGING states do
 * not disambiguate this: a nearly full or charge-limited battery can draw very little current.
 * Small readings must therefore never trigger a 1000x unit switch. Devices known to report
 * milliamps can use the explicit Settings override. Large readings supply diagnostic evidence
 * for microamps, but never change the scale used in automatic mode.
 *
 * Sign inference still correlates non-trivial converted readings with the framework charge
 * state. Unknown states and near-zero readings do not vote. An explicit sign override wins.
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

    // Bounded diagnostic evidence; ambiguous small samples never vote for milliamps.
    private var microampVotes = 0

    // Vote tallies for sign detection, only counted when the framework state is unambiguous.
    private var standardSignVotes = 0
    private var invertedSignVotes = 0

    /** The explicit override, or Android's documented unit. */
    val detectedUnit: CurrentUnit
        get() = unitOverride ?: CurrentUnit.MICROAMPS

    /** The sign convention currently believed to be in use; the override always wins. */
    val detectedSign: SignConvention
        get() = signOverride ?: when {
            invertedSignVotes > standardSignVotes + SIGN_VOTE_MARGIN -> SignConvention.INVERTED
            else -> SignConvention.STANDARD
        }

    /** Whether the unit is explicitly set or supported by large-magnitude readings. */
    val hasUnitEvidence: Boolean
        get() = unitOverride != null || microampVotes >= MIN_UNIT_VOTES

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

        if (magnitude >= MICROAMP_CERTAINTY_FLOOR) {
            microampVotes = (microampVotes + 1).coerceAtMost(MIN_UNIT_VOTES)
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
        append(" (large-reading evidence=").append(microampVotes).append("); ")
        append(if (signOverride != null) "sign=forced " else "sign=auto ")
        append(detectedSign.name.lowercase())
        append(" (votes std=").append(standardSignVotes).append(" inv=").append(invertedSignVotes).append(")")
    }

    private companion object {
        /** Above this magnitude, milliamps would imply at least 50 A. Diagnostic only. */
        const val MICROAMP_CERTAINTY_FLOOR = 50_000L

        /** Ignore sub-5 mA readings when voting on sign; their direction is mostly noise. Compared
         * against the magnitude *after* unit conversion, so it fires the same way on µA and mA
         * devices. */
        const val SIGN_VOTE_MIN_MAGNITUDE_MA = 5.0

        /** Require inverted to lead by this much before overturning the documented default. */
        const val SIGN_VOTE_MARGIN = 2

        const val MIN_UNIT_VOTES = 5
    }
}
