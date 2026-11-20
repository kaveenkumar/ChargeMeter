package com.chargemeter.app.domain.model

import com.chargemeter.app.data.settings.AodLevelPrecision
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.battery.LevelInterpolator
import com.chargemeter.app.util.formatLevel
import com.chargemeter.app.util.formatTemperature
import com.chargemeter.app.util.quantiseLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

/**
 * The sub-percent battery level, and the formatter that decides whether to claim that precision.
 *
 * Android has no fractional-percentage API -- `EXTRA_LEVEL` / `EXTRA_SCALE` and
 * `BATTERY_PROPERTY_CAPACITY` are all integers -- so the extra digits have to come from the coulomb
 * counter. The tests here exist to defend one line in the spec: *prioritise correctness of the
 * battery math*, and one hard requirement on top of it: **the ring must never disagree with the
 * status bar**. A user who sees 75% in the app and 80% in the notification shade has been shown a
 * bug, whatever the arithmetic says, so the invariant asserted most often below is that the value
 * stays inside `[levelPct, levelPct + 1)`.
 */
class PreciseLevelTest {

    private val capacity = 5_000f
    private val mahPerPct = capacity / 100f

    private fun interpolator() = LevelInterpolator()

    private fun LevelInterpolator.read(
        level: Int,
        counterMah: Float?,
        charging: Boolean = true,
        capacityMah: Float? = capacity,
    ) = preciseLevel(level, counterMah, capacityMah, charging)

    // --- The invariant ---

    @Test
    fun `the value never leaves the integer the OS reported`() {
        // The whole point. Walked across a wide range of counter values, including ones wildly
        // inconsistent with the reported level, because a mismatched pair is exactly the situation
        // that used to produce "75%" next to a status bar showing 80%.
        val i = interpolator()
        for (level in 0..100) {
            for (counter in listOf(0f, 100f, 2_000f, 3_750f, 4_900f, 12_000f)) {
                val precise = i.read(level, counter) ?: continue
                assertThat(precise).isAtLeast(level.toFloat())
                assertThat(precise).isLessThan(level + 1f)
            }
        }
    }

    @Test
    fun `an aged cell no longer reads below the OS percentage`() {
        // The regression this class was written for. A cell holding 4300 mAh against a 5000 mAh
        // design rating is at ~86% of design while the OS says 100%; the old charge-over-design
        // formula printed 86.00% under a status bar reading 100%.
        val i = interpolator()
        assertThat(i.read(100, 4_300f)).isEqualTo(100f)
        // And at any other level, likewise anchored to the integer rather than to design capacity.
        assertThat(i.read(80, 3_440f)!!).isAtLeast(80f)
        assertThat(i.read(80, 3_440f)!!).isLessThan(81f)
    }

    // --- Interpolation within a band ---

    @Test
    fun `a band entered while charging starts at its bottom and climbs`() {
        val i = interpolator()
        assertThat(i.read(80, 4_000f)).isWithin(1e-4f).of(80f)
        // A quarter of one percent of capacity later.
        assertThat(i.read(80, 4_000f + mahPerPct * 0.25f)).isWithin(1e-3f).of(80.25f)
        assertThat(i.read(80, 4_000f + mahPerPct * 0.60f)).isWithin(1e-3f).of(80.60f)
    }

    @Test
    fun `a band entered while discharging starts at its top and falls`() {
        // Entering 80 from 81 on the way down means the true charge is just under 81, not just over
        // 80. Getting this backwards would run the decimals the wrong way for a whole percent.
        val i = interpolator()
        assertThat(i.read(80, 4_000f, charging = false)).isWithin(1e-4f).of(80.99f)
        assertThat(i.read(80, 4_000f - mahPerPct * 0.5f, charging = false))
            .isWithin(1e-3f).of(80.5f)
    }

    @Test
    fun `the fraction is capped below the next integer`() {
        // 0.995 and above would format as the next whole percent at two decimals, which is precisely
        // the contradiction this class prevents.
        val i = interpolator()
        i.read(80, 4_000f)
        val precise = i.read(80, 4_000f + mahPerPct * 5f)!!
        assertThat(precise).isLessThan(81f)
        assertThat(formatLevel(precise, 80)).isEqualTo(localised("80.99%"))
    }

    @Test
    fun `a stalled counter holds the reading rather than drifting`() {
        // Many fuel gauges refresh CHARGE_COUNTER every 10-30 s. Repeated identical inputs must give
        // repeated identical outputs -- a value that crept on its own would be invented motion.
        val i = interpolator()
        i.read(80, 4_020f)
        val first = i.read(80, 4_020f)
        val second = i.read(80, 4_020f)
        assertThat(second).isEqualTo(first)
    }

    @Test
    fun `crossing into the next percent re-anchors`() {
        val i = interpolator()
        i.read(80, 4_000f)
        assertThat(i.read(80, 4_000f + mahPerPct * 0.9f)).isWithin(1e-3f).of(80.9f)
        // The OS steps to 81 and the counter keeps climbing from there.
        assertThat(i.read(81, 4_000f + mahPerPct * 1.0f)).isWithin(1e-3f).of(81f)
        assertThat(i.read(81, 4_000f + mahPerPct * 1.3f)).isWithin(1e-3f).of(81.3f)
    }

    @Test
    fun `unplugging mid-band resumes from where it was instead of jumping a percent`() {
        // Charge to the middle of a band, then pull the cable. Snapping to the top of the band would
        // jump the display by nearly a whole percent; snapping to the bottom would freeze it there
        // until the OS stepped down. Neither is what the cell is doing.
        val i = interpolator()
        i.read(80, 4_000f)
        assertThat(i.read(80, 4_000f + mahPerPct * 0.4f)).isWithin(1e-3f).of(80.4f)
        val afterUnplug = i.read(80, 4_000f + mahPerPct * 0.4f, charging = false)!!
        assertThat(afterUnplug).isWithin(1e-3f).of(80.4f)
        // And from there it descends.
        assertThat(i.read(80, 4_000f + mahPerPct * 0.1f, charging = false))
            .isWithin(1e-3f).of(80.1f)
    }

    @Test
    fun `a full battery has no band above it to interpolate into`() {
        val i = interpolator()
        assertThat(i.read(100, 4_900f)).isEqualTo(100f)
        assertThat(i.read(100, 5_000f)).isEqualTo(100f)
    }

    @Test
    fun `an out-of-range level is clamped rather than trusted`() {
        val i = interpolator()
        assertThat(i.read(140, 4_000f)).isEqualTo(100f)
        assertThat(i.read(-20, 4_000f)!!).isAtLeast(0f)
    }

    // --- Refusing to claim precision ---

    @Test
    fun `no charge counter means no claim of precision`() {
        // The important null case: a large minority of devices do not expose a usable
        // CHARGE_COUNTER, and on those the display must fall back to the integer rather than
        // fabricating decimals.
        assertThat(interpolator().read(80, counterMah = null)).isNull()
    }

    @Test
    fun `no capacity means no claim of precision`() {
        assertThat(interpolator().read(80, 4_000f, capacityMah = null)).isNull()
    }

    @Test
    fun `a nonsensical capacity is rejected rather than divided by`() {
        val i = interpolator()
        assertThat(i.read(80, 4_000f, capacityMah = 0f)).isNull()
        assertThat(i.read(80, 4_000f, capacityMah = -5_000f)).isNull()
        assertThat(i.read(80, counterMah = -1f)).isNull()
        assertThat(i.read(80, counterMah = Float.NaN)).isNull()
        assertThat(i.read(80, 4_000f, capacityMah = Float.POSITIVE_INFINITY)).isNull()
    }

    @Test
    fun `losing the counter mid-session forgets the anchor`() {
        // Otherwise a device that drops CHARGE_COUNTER for a while would come back and interpolate
        // from an anchor taken minutes and several percent ago, producing a confident wrong figure.
        val i = interpolator()
        i.read(80, 4_000f)
        assertThat(i.read(80, counterMah = null)).isNull()
        // Re-anchored on return, so back at the bottom of the band rather than 4 percent up it.
        assertThat(i.read(80, 4_200f)).isWithin(1e-4f).of(80f)
    }

    // --- Formatting ---

    @Test
    fun `two decimals when the hardware supports the claim`() {
        assertThat(formatLevel(84.2634f, levelPct = 84)).isEqualTo(localised("84.26%"))
    }

    @Test
    fun `an integer is never padded into false precision`() {
        // "84.00%" would claim two digits no sensor produced, and a value frozen on .00 forever
        // looks broken rather than honest.
        assertThat(formatLevel(null, levelPct = 84)).isEqualTo("84%")
    }

    @Test
    fun `the formatter rounds to two places`() {
        assertThat(formatLevel(80.567f, levelPct = 80)).isEqualTo(localised("80.57%"))
    }

    @Test
    fun `a third decimal is shown when asked for and is a real digit of the value`() {
        // Not zero-padding: 84.2634 to three places is 84.263, which is arithmetic on the projected
        // value rather than a fabricated digit.
        assertThat(formatLevel(84.2634f, levelPct = 84, decimals = 3))
            .isEqualTo(localised("84.263%"))
    }

    @Test
    fun `the third decimal rounds rather than truncates`() {
        assertThat(formatLevel(80.5678f, levelPct = 80, decimals = 3))
            .isEqualTo(localised("80.568%"))
    }

    @Test
    fun `decimals are clamped to what the hardware could possibly support`() {
        // A fourth decimal is 0.0001 percent of the pack, ~5 uAh, below both the projection error and
        // the gauge's own accuracy. Asking for more silently gets three rather than a wall of noise.
        assertThat(formatLevel(84.26349f, levelPct = 84, decimals = 9))
            .isEqualTo(localised("84.263%"))
    }

    @Test
    fun `a request for no decimals still keeps one`() {
        // Zero places would render the fractional level as a bare integer, which is indistinguishable
        // from the no-coulomb-counter case and so quietly lies about which path produced it.
        assertThat(formatLevel(84.26f, levelPct = 84, decimals = 0))
            .isEqualTo(localised("84.3%"))
    }

    @Test
    fun `precision never changes which integer is displayed`() {
        // The one invariant this whole file defends: whatever the resolution, the value in front of
        // the decimal point must still be the OS percentage.
        val precise = 80.99f
        AodLevelPrecision.entries.forEach { precision ->
            assertThat(formatLevel(precise, levelPct = 80, decimals = precision.decimals))
                .startsWith("80")
        }
    }

    @Test
    fun `an absent fractional reading ignores precision entirely`() {
        // No counter means no fraction to resolve, so the third decimal must not conjure one.
        AodLevelPrecision.entries.forEach { precision ->
            assertThat(formatLevel(null, levelPct = 84, decimals = precision.decimals))
                .isEqualTo("84%")
        }
    }

    // --- Quantisation for recomposition ---

    @Test
    fun `ticks that format identically quantise to the identical Float`() {
        // The entire point of quantiseLevel. Compose's produceState uses structural equality, so two
        // ticks that print the same string must *be* equal or the readout re-measures its text ten
        // times a second to draw glyphs that did not change.
        val ticks = listOf(80.4201f, 80.4233f, 80.4249f)
        val quantised = ticks.map { quantiseLevel(it, decimals = 2) }.toSet()

        assertThat(quantised).hasSize(1)
        assertThat(ticks.map { formatLevel(it, levelPct = 80, decimals = 2) }.toSet()).hasSize(1)
    }

    @Test
    fun `a tick that moves a visible digit is not collapsed`() {
        // The other half: over-quantising would freeze the readout, which is worse than churn.
        assertThat(quantiseLevel(80.4249f, decimals = 2))
            .isNotEqualTo(quantiseLevel(80.4251f, decimals = 2))
    }

    @Test
    fun `quantising agrees with what the formatter would print`() {
        // Truncation would read systematically low and eventually disagree with the string by a full
        // step at the moment the digit flips, so the two must round the same way.
        listOf(80.4249f, 80.4251f, 80.4999f, 3.005f, 99.994f).forEach { raw ->
            val viaQuantise = formatLevel(quantiseLevel(raw, decimals = 2), levelPct = 80, decimals = 2)
            assertThat(viaQuantise).isEqualTo(formatLevel(raw, levelPct = 80, decimals = 2))
        }
    }

    @Test
    fun `quantising never carries a level over its own integer`() {
        // Same invariant as the rest of this file, now applied to the rounding step: a value parked at
        // x point 99 must never be rounded up into x plus one, which would make the ring disagree with
        // the status bar for one tick.
        AodLevelPrecision.entries.forEach { precision ->
            val quantised = quantiseLevel(80.99f, decimals = precision.decimals)
            assertThat(quantised).isNotNull()
            assertThat(quantised!!).isAtLeast(80f)
            assertThat(quantised).isLessThan(81f)
        }
    }

    @Test
    fun `quantising clamps its resolution at both ends`() {
        // Reuses the formatter's bounds rather than its own, so the two can never drift apart and
        // quietly round to a different place than the one being displayed.
        assertThat(quantiseLevel(84.26349f, decimals = 9))
            .isEqualTo(quantiseLevel(84.26349f, decimals = 3))
        assertThat(quantiseLevel(84.26f, decimals = 0))
            .isEqualTo(quantiseLevel(84.26f, decimals = 1))
    }

    @Test
    fun `a missing or nonsense level passes straight through`() {
        // No counter means nothing to quantise, and NaN must not become a confident zero -- the
        // recurring rule in this codebase.
        assertThat(quantiseLevel(null, decimals = 2)).isNull()
        assertThat(quantiseLevel(Float.NaN, decimals = 2)!!.isNaN()).isTrue()
        assertThat(quantiseLevel(Float.POSITIVE_INFINITY, decimals = 2))
            .isEqualTo(Float.POSITIVE_INFINITY)
    }

    @Test
    fun `the compact temperature column drops the decimal`() {
        // The four-column AOD readout has no room for a tenth of a degree, and battery temperature
        // is not accurate to one anyway.
        assertThat(formatTemperature(31.4f, TemperatureUnit.CELSIUS, decimals = 0))
            .isEqualTo(localised("31°C"))
    }

    /**
     * The formatters are deliberately locale-aware for display, so an expectation written with a
     * decimal point would fail under a comma locale. Reformatting the expectation the same way keeps
     * the assertion about the *shape* of the output rather than about the test machine's locale.
     */
    private fun localised(ascii: String): String {
        val separator = String.format(Locale.getDefault(), "%.1f", 1.5f)[1]
        return ascii.replace('.', separator)
    }
}
