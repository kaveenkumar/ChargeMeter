package com.chargemeter.app.domain.battery

import com.chargemeter.app.domain.model.BatteryHealth
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.model.ChargeStatus
import com.chargemeter.app.domain.model.PlugType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * ETA, capacity-extrapolation and health arithmetic.
 *
 * The recurring theme in these assertions is that "no answer" is a valid and preferred answer. Every
 * estimate here has prerequisites -- a capacity figure, a meaningful current, a wide enough level
 * span -- and returning null when they are absent is what keeps the UI from showing a confident
 * number assembled out of noise.
 */
class BatteryEstimatorTest {

    // --- Time to target ---

    @Test
    fun `time to full is remaining charge over present current`() {
        // 4000 mAh design, 50% to go, 2000 mA in: 2000 mAh needed at 2 A = exactly 1 h.
        val eta = BatteryEstimator.timeToTargetMs(
            snapshot = charging(levelPct = 50, currentMa = 2000f, capacityMah = 4000f),
            targetPct = 100,
        )
        assertThat(eta).isNotNull()
        assertThat(eta!!).isWithin(1000L).of(HOUR_MS)
    }

    @Test
    fun `time to target honours a target below full`() {
        // 80% target from 40%: 40% of 4000 mAh = 1600 mAh at 1600 mA = 1 h.
        val eta = BatteryEstimator.timeToTargetMs(
            snapshot = charging(levelPct = 40, currentMa = 1600f, capacityMah = 4000f),
            targetPct = 80,
        )
        assertThat(eta!!).isWithin(1000L).of(HOUR_MS)
    }

    @Test
    fun `no ETA while discharging`() {
        val snapshot = discharging(levelPct = 50, currentMa = -500f, capacityMah = 4000f)
        assertThat(BatteryEstimator.timeToTargetMs(snapshot, targetPct = 100)).isNull()
    }

    @Test
    fun `no ETA once the target is already reached`() {
        val snapshot = charging(levelPct = 85, currentMa = 900f, capacityMah = 4000f)
        assertThat(BatteryEstimator.timeToTargetMs(snapshot, targetPct = 80)).isNull()
    }

    @Test
    fun `noise-level current yields no ETA`() {
        // A few milliamps at the end of a charge would extrapolate to an absurd number of hours.
        val snapshot = charging(levelPct = 99, currentMa = 4f, capacityMah = 4000f)
        assertThat(BatteryEstimator.timeToTargetMs(snapshot, targetPct = 100)).isNull()
    }

    @Test
    fun `falls back to observed percent-per-hour when capacity is unknown`() {
        // Many OEMs expose no design capacity and the user has not entered one. Reasoning in
        // percentage points is less accurate but has no prerequisites beyond an observed rate.
        val snapshot = charging(levelPct = 50, currentMa = 2000f, capacityMah = null)
        val eta = BatteryEstimator.timeToTargetMs(snapshot, targetPct = 100, recentPctPerHour = 50f)

        assertThat(eta!!).isWithin(1000L).of(HOUR_MS)
    }

    @Test
    fun `no ETA when neither capacity nor a rate is available`() {
        val snapshot = charging(levelPct = 50, currentMa = null, capacityMah = null)
        assertThat(BatteryEstimator.timeToTargetMs(snapshot, targetPct = 100)).isNull()
    }

    @Test
    fun `a stalled percentage rate yields no ETA`() {
        // Rate at or below the floor would divide out to hours or an infinity.
        val snapshot = charging(levelPct = 50, currentMa = null, capacityMah = null)
        assertThat(BatteryEstimator.timeToTargetMs(snapshot, 100, recentPctPerHour = 0f)).isNull()
        assertThat(BatteryEstimator.timeToTargetMs(snapshot, 100, recentPctPerHour = -5f)).isNull()
    }

    @Test
    fun `a non-positive capacity is treated as absent`() {
        // A zero or negative override must not divide through and produce an infinity.
        val snapshot = charging(levelPct = 50, currentMa = 2000f, capacityMah = 0f)
        assertThat(BatteryEstimator.timeToTargetMs(snapshot, targetPct = 100)).isNull()
    }

    // --- Time to empty ---

    @Test
    fun `time to empty is remaining charge over drain`() {
        // 50% of 4000 mAh = 2000 mAh remaining, drained at 500 mA = 4 h.
        val eta = BatteryEstimator.timeToEmptyMs(
            discharging(levelPct = 50, currentMa = -500f, capacityMah = 4000f),
        )
        assertThat(eta!!).isWithin(1000L).of(4 * HOUR_MS)
    }

    @Test
    fun `time to empty uses the magnitude regardless of reported sign`() {
        // If sign calibration is still settling, the ETA must not come out negative.
        val eta = BatteryEstimator.timeToEmptyMs(
            discharging(levelPct = 50, currentMa = 500f, capacityMah = 4000f),
        )
        assertThat(eta!!).isWithin(1000L).of(4 * HOUR_MS)
    }

    @Test
    fun `no time to empty while plugged in`() {
        val snapshot = charging(levelPct = 50, currentMa = 1000f, capacityMah = 4000f)
        assertThat(BatteryEstimator.timeToEmptyMs(snapshot)).isNull()
    }

    @Test
    fun `no time to empty at zero percent`() {
        val snapshot = discharging(levelPct = 0, currentMa = -500f, capacityMah = 4000f)
        assertThat(BatteryEstimator.timeToEmptyMs(snapshot)).isNull()
    }

    @Test
    fun `time to empty falls back to observed drain rate`() {
        val snapshot = discharging(levelPct = 50, currentMa = null, capacityMah = null)
        val eta = BatteryEstimator.timeToEmptyMs(snapshot, recentPctPerHour = -25f)

        assertThat(eta!!).isWithin(1000L).of(2 * HOUR_MS)
    }

    @Test
    fun `a positive rate while discharging yields no time to empty`() {
        // Contradictory inputs: the level is rising while we believe we are on battery. Refuse.
        val snapshot = discharging(levelPct = 50, currentMa = null, capacityMah = null)
        assertThat(BatteryEstimator.timeToEmptyMs(snapshot, recentPctPerHour = 10f)).isNull()
    }

    // --- Capacity extrapolation ---

    @Test
    fun `full-charge capacity extrapolates from the span covered`() {
        // 900 mAh delivered across 40 points implies 900 / 0.40 = 2250 mAh full.
        val capacity = BatteryEstimator.estimateFullChargeCapacityMah(
            energyDeliveredMah = 900.0,
            startPct = 40,
            endPct = 80,
        )
        assertThat(capacity!!).isWithin(0.1f).of(2250f)
    }

    @Test
    fun `a full zero-to-hundred charge extrapolates to itself`() {
        val capacity = BatteryEstimator.estimateFullChargeCapacityMah(3800.0, 0, 100)
        assertThat(capacity!!).isWithin(0.1f).of(3800f)
    }

    @Test
    fun `a narrow span is refused because quantisation swamps it`() {
        // The reported level moves in whole points, so over a few points the error term dominates.
        assertThat(BatteryEstimator.estimateFullChargeCapacityMah(100.0, 50, 55)).isNull()
    }

    @Test
    fun `the minimum span is configurable`() {
        assertThat(
            BatteryEstimator.estimateFullChargeCapacityMah(100.0, 50, 55, minSpanPct = 5),
        ).isNotNull()
    }

    @Test
    fun `a non-positive or backwards measurement is refused`() {
        assertThat(BatteryEstimator.estimateFullChargeCapacityMah(0.0, 20, 80)).isNull()
        assertThat(BatteryEstimator.estimateFullChargeCapacityMah(-500.0, 20, 80)).isNull()
        // Level went down during a "charge": nothing to extrapolate from.
        assertThat(BatteryEstimator.estimateFullChargeCapacityMah(900.0, 80, 40)).isNull()
    }

    // --- Health ---

    @Test
    fun `health is measured over design capacity`() {
        assertThat(BatteryEstimator.healthPct(3400f, 4000f)!!).isWithin(0.1f).of(85f)
    }

    @Test
    fun `health is capped at one hundred percent`() {
        // Measuring above design is physically ordinary for a new cell -- manufacturers under-rate
        // -- but it is also what a bad extrapolation looks like, and "115% health" helps nobody.
        assertThat(BatteryEstimator.healthPct(4600f, 4000f)!!).isWithin(0.1f).of(100f)
    }

    @Test
    fun `health is floored above zero`() {
        assertThat(BatteryEstimator.healthPct(1f, 4000f)!!).isEqualTo(1f)
    }

    @Test
    fun `health is refused on non-positive inputs`() {
        assertThat(BatteryEstimator.healthPct(3400f, 0f)).isNull()
        assertThat(BatteryEstimator.healthPct(0f, 4000f)).isNull()
        assertThat(BatteryEstimator.healthPct(-100f, 4000f)).isNull()
    }

    // --- Charging speed ---

    @Test
    fun `charging speed is points per hour`() {
        // 30 points in half an hour = 60 %/h.
        val speed = BatteryEstimator.chargingSpeedPctPerHour(20, 50, HOUR_MS / 2)
        assertThat(speed!!).isWithin(0.01f).of(60f)
    }

    @Test
    fun `discharge shows as a negative speed`() {
        val speed = BatteryEstimator.chargingSpeedPctPerHour(50, 30, HOUR_MS)
        assertThat(speed!!).isWithin(0.01f).of(-20f)
    }

    @Test
    fun `a sub-minute window yields no speed`() {
        // Under a minute the figure is dominated by whenever a level boundary happened to tick.
        assertThat(BatteryEstimator.chargingSpeedPctPerHour(20, 21, 30_000L)).isNull()
        assertThat(BatteryEstimator.chargingSpeedPctPerHour(20, 21, 0L)).isNull()
    }

    // --- Derived power, on the snapshot itself ---

    @Test
    fun `power is volts times amps`() {
        // 4200 mV at 2000 mA = 4.2 V * 2 A = 8.4 W.
        val snapshot = charging(levelPct = 50, currentMa = 2000f, capacityMah = 4000f)
        assertThat(snapshot.powerW!!).isWithin(0.01f).of(8.4f)
    }

    @Test
    fun `power is null rather than zero when an input is missing`() {
        // A missing current must not render as 0 W, which reads as "charger delivering nothing".
        val noCurrent = charging(levelPct = 50, currentMa = null, capacityMah = 4000f)
        assertThat(noCurrent.powerW).isNull()

        val noVoltage = charging(levelPct = 50, currentMa = 2000f, capacityMah = 4000f)
            .copy(voltageMv = null)
        assertThat(noVoltage.powerW).isNull()
    }

    @Test
    fun `power is signed and absPower is not`() {
        val snapshot = discharging(levelPct = 50, currentMa = -1000f, capacityMah = 4000f)
        assertThat(snapshot.powerW!!).isLessThan(0f)
        assertThat(snapshot.absPowerW!!).isWithin(0.01f).of(4.2f)
    }

    // --- Fixtures ---

    private fun charging(levelPct: Int, currentMa: Float?, capacityMah: Float?) = BatterySnapshot(
        timestamp = 1_000L,
        levelPct = levelPct,
        status = ChargeStatus.CHARGING,
        plugged = PlugType.AC,
        currentMa = currentMa,
        currentAvgMa = currentMa,
        voltageMv = 4200,
        temperatureC = 30f,
        health = BatteryHealth.GOOD,
        technology = "Li-ion",
        chargeCounterMah = null,
        designCapacityMah = capacityMah,
    )

    private fun discharging(levelPct: Int, currentMa: Float?, capacityMah: Float?) = charging(
        levelPct = levelPct,
        currentMa = currentMa,
        capacityMah = capacityMah,
    ).copy(status = ChargeStatus.DISCHARGING, plugged = PlugType.UNPLUGGED)

    private companion object {
        const val HOUR_MS = 3_600_000L
    }
}
