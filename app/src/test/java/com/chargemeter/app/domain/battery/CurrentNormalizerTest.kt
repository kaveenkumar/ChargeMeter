package com.chargemeter.app.domain.battery

import com.chargemeter.app.domain.battery.CurrentNormalizer.CurrentUnit
import com.chargemeter.app.domain.battery.CurrentNormalizer.SignConvention
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The single most important piece of arithmetic in the app: everything downstream (power, energy,
 * session totals, health) is derived from a normalised current, so an inverted sign or a factor of
 * 1000 does not produce a slightly wrong reading, it produces a confidently wrong app.
 *
 * The traces below are shaped after what real devices report: a well-behaved Pixel-class device in
 * microamps, an OEM reporting milliamps, and an OEM reporting negative-while-charging.
 */
class CurrentNormalizerTest {

    // --- Units ---

    @Test
    fun `microamp device normalises by a factor of 1000`() {
        val normalizer = CurrentNormalizer()
        // 1_500_000 uA = 1500 mA.
        assertThat(normalizer.normalize(1_500_000, frameworkSaysCharging = true))
            .isWithin(TOLERANCE).of(1500f)
    }

    @Test
    fun `repeated small charging readings remain microamps from a cold start`() {
        val normalizer = CurrentNormalizer()
        repeat(100) {
            assertThat(normalizer.normalize(1500, true)).isWithin(TOLERANCE).of(1.5f)
        }
        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MICROAMPS)
        assertThat(normalizer.hasUnitEvidence).isFalse()
        assertThat(normalizer.applyCalibration(33_750)).isWithin(TOLERANCE).of(33.75f)
    }

    @Test
    fun `idle charging trace followed by real charge never changes scale`() {
        val normalizer = CurrentNormalizer()
        repeat(20) {
            for (raw in listOf(937, 2187, 2812, 4062, 33_750)) {
                assertThat(normalizer.normalize(raw, true))
                    .isWithin(TOLERANCE).of(raw / 1000f)
            }
        }
        assertThat(normalizer.normalize(1_500_000, true)).isWithin(TOLERANCE).of(1500f)
        assertThat(normalizer.normalize(2187, true)).isWithin(TOLERANCE).of(2.187f)
    }

    @Test
    fun `explicit milliamp override supports nonstandard devices`() {
        val normalizer = CurrentNormalizer(unitOverride = CurrentUnit.MILLIAMPS)
        repeat(10) {
            assertThat(normalizer.normalize(1500, true)).isWithin(TOLERANCE).of(1500f)
        }
        assertThat(normalizer.applyCalibration(1200)).isWithin(TOLERANCE).of(1200f)
    }

    @Test
    fun `unit does not commit on a single sample`() {
        val normalizer = CurrentNormalizer()
        // One milliamp-looking charging sample is ambiguous with a uA device idling at a few mA,
        // so it must not commit: the documented microamp default stands until evidence accrues.
        val first = normalizer.normalize(1500, frameworkSaysCharging = true)
        assertThat(normalizer.hasUnitEvidence).isFalse()
        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MICROAMPS)
        assertThat(first).isWithin(TOLERANCE).of(1.5f) // treated as uA until proven otherwise
    }

    @Test
    fun `committed unit is sticky and a contrary idle sample cannot flip it`() {
        val normalizer = CurrentNormalizer()
        // Commit to microamps from strong charging samples.
        repeat(5) { normalizer.normalize(1_400_000, frameworkSaysCharging = true) }
        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MICROAMPS)
        // A uA device idling at 3 mA reports raw=3000. Pre-fix this single reading flipped the unit
        // to milliamps and scaled the sample 1000x high; now the latched verdict holds.
        val idle = normalizer.normalize(3000, frameworkSaysCharging = true)
        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MICROAMPS)
        assertThat(idle).isWithin(TOLERANCE).of(3f) // 3000 uA = 3 mA, not 3000 mA
    }

    @Test
    fun `idle readings that are not charging cast no unit vote`() {
        val normalizer = CurrentNormalizer()
        // A uA device idling/discharging at a few mA (raw 2000-4000). Not charging and below the
        // microamp-certainty floor, so these are ambiguous and must not be counted as evidence --
        // this is what stopped MA_UPPER_BOUND=20_000 from voting "milliamp" on idle uA samples.
        normalizer.normalize(3000, frameworkSaysCharging = false)
        normalizer.normalize(2500, frameworkSaysCharging = null)
        normalizer.normalize(-4000, frameworkSaysCharging = false)
        assertThat(normalizer.hasUnitEvidence).isFalse()
        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MICROAMPS)
    }

    @Test
    fun `large readings provide evidence while small readings remain ambiguous`() {
        val normalizer = CurrentNormalizer()
        // One low outlier among microamp readings must not flip the whole device to milliamps.
        normalizer.normalize(1_200_000, true)
        normalizer.normalize(1_180_000, true)
        normalizer.normalize(900, true) // outlier
        normalizer.normalize(1_150_000, true)
        normalizer.normalize(1_100_000, true)
        normalizer.normalize(1_050_000, true)

        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MICROAMPS)
        assertThat(normalizer.hasUnitEvidence).isTrue()
    }

    @Test
    fun `defaults to the documented unit before any evidence exists`() {
        val normalizer = CurrentNormalizer()
        // A well-behaved device must be correct from the very first sample, never "settle" later.
        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MICROAMPS)
        assertThat(normalizer.hasUnitEvidence).isFalse()
    }

    @Test
    fun `unit override wins over accumulated evidence`() {
        val normalizer = CurrentNormalizer(unitOverride = CurrentUnit.MILLIAMPS)
        repeat(20) { normalizer.normalize(1_500_000, true) }

        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MILLIAMPS)
        // Forced milliamps: the raw value is taken at face value even though it looks like uA.
        assertThat(normalizer.normalize(1_500_000, true)).isWithin(1f).of(1_500_000f)
    }

    // --- Sign ---

    @Test
    fun `inverted device is corrected so charging reads positive`() {
        val normalizer = CurrentNormalizer()
        // Framework says charging while the gauge reports negative: the vendor inverted the sign.
        // The margin means it takes a few consistent samples to overturn the documented default.
        repeat(6) { normalizer.normalize(-1_400_000, frameworkSaysCharging = true) }

        assertThat(normalizer.detectedSign).isEqualTo(SignConvention.INVERTED)
        assertThat(normalizer.normalize(-1_400_000, true)).isWithin(TOLERANCE).of(1400f)
    }

    @Test
    fun `standard device stays standard and discharge stays negative`() {
        val normalizer = CurrentNormalizer()
        repeat(6) { normalizer.normalize(-350_000, frameworkSaysCharging = false) }

        assertThat(normalizer.detectedSign).isEqualTo(SignConvention.STANDARD)
        assertThat(normalizer.normalize(-350_000, false)).isWithin(TOLERANCE).of(-350f)
    }

    @Test
    fun `inverted milliamp device detects sign with an explicit unit override`() {
        val normalizer = CurrentNormalizer(unitOverride = CurrentUnit.MILLIAMPS)
        // Once the user selects mA, sign voting uses the converted milliamp magnitude.
        repeat(10) { normalizer.normalize(-1500, frameworkSaysCharging = true) }

        assertThat(normalizer.detectedUnit).isEqualTo(CurrentUnit.MILLIAMPS)
        assertThat(normalizer.detectedSign).isEqualTo(SignConvention.INVERTED)
        // Charging must read positive after correction, and unscaled (mA passthrough).
        assertThat(normalizer.normalize(-1500, frameworkSaysCharging = true))
            .isWithin(TOLERANCE).of(1500f)
    }

    @Test
    fun `near-zero readings do not vote on sign`() {
        val normalizer = CurrentNormalizer()
        // Establish the unit from real charging current first, so the tiny readings below are
        // correctly interpreted as ~0.9 mA rather than 0.9 A.
        repeat(5) { normalizer.normalize(1_400_000, frameworkSaysCharging = true) }
        // A topped-off battery oscillates around zero (~0.9 mA), below the mA sign floor. If these
        // voted, a handful of noise samples could invert an otherwise well-behaved device.
        repeat(20) { i ->
            normalizer.normalize(if (i % 2 == 0) 900 else -900, frameworkSaysCharging = true)
        }
        assertThat(normalizer.detectedSign).isEqualTo(SignConvention.STANDARD)
    }

    @Test
    fun `unknown framework state is excluded from sign voting`() {
        val normalizer = CurrentNormalizer()
        repeat(10) { normalizer.normalize(-1_400_000, frameworkSaysCharging = null) }
        // No evidence either way, so the documented convention stands.
        assertThat(normalizer.detectedSign).isEqualTo(SignConvention.STANDARD)
    }

    @Test
    fun `sign override wins over accumulated evidence`() {
        val normalizer = CurrentNormalizer(signOverride = SignConvention.INVERTED)
        repeat(20) { normalizer.normalize(1_400_000, frameworkSaysCharging = true) }

        assertThat(normalizer.detectedSign).isEqualTo(SignConvention.INVERTED)
        assertThat(normalizer.normalize(1_400_000, true)).isWithin(TOLERANCE).of(-1400f)
    }

    // --- Unusable input ---

    @Test
    fun `null and MIN_VALUE mean unsupported, not zero`() {
        val normalizer = CurrentNormalizer()
        // Devices that stub out the property return Integer.MIN_VALUE. Rendering that as 0 mA would
        // be a lie; the UI must be able to hide the card instead.
        assertThat(normalizer.normalize(null, true)).isNull()
        assertThat(normalizer.normalize(Int.MIN_VALUE, true)).isNull()
    }

    @Test
    fun `zero is a legitimate reading and is preserved`() {
        val normalizer = CurrentNormalizer()
        assertThat(normalizer.normalize(0, true)).isWithin(TOLERANCE).of(0f)
    }

    @Test
    fun `zero contributes no unit evidence`() {
        val normalizer = CurrentNormalizer()
        repeat(10) { normalizer.normalize(0, true) }
        // Zero has no magnitude information, so it must not be counted as evidence of anything.
        assertThat(normalizer.hasUnitEvidence).isFalse()
    }

    // --- Secondary channels ---

    @Test
    fun `applyCalibration reuses the inference without voting`() {
        val normalizer = CurrentNormalizer()
        repeat(6) { normalizer.normalize(-1_400_000, frameworkSaysCharging = true) }
        val votesBefore = normalizer.describeCalibration()

        // CURRENT_AVERAGE shares the device's unit and sign, but is too smoothed to be evidence.
        assertThat(normalizer.applyCalibration(-1_200_000)).isWithin(TOLERANCE).of(1200f)
        assertThat(normalizer.describeCalibration()).isEqualTo(votesBefore)
    }

    @Test
    fun `applyCalibration rejects unusable input`() {
        val normalizer = CurrentNormalizer()
        assertThat(normalizer.applyCalibration(null)).isNull()
        assertThat(normalizer.applyCalibration(Int.MIN_VALUE)).isNull()
    }

    @Test
    fun `calibration description reports both the source and the verdict`() {
        val forced = CurrentNormalizer(
            unitOverride = CurrentUnit.MILLIAMPS,
            signOverride = SignConvention.INVERTED,
        )
        assertThat(forced.describeCalibration()).contains("unit=forced")
        assertThat(forced.describeCalibration()).contains("sign=forced")

        val auto = CurrentNormalizer()
        assertThat(auto.describeCalibration()).contains("unit=auto")
        assertThat(auto.describeCalibration()).contains("sign=auto")
    }

    private companion object {
        const val TOLERANCE = 0.001f
    }
}
