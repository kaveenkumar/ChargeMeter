package com.chargemeter.app.domain.battery

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Energy integration. The properties worth pinning down are that a constant current over a known
 * duration yields exactly the textbook figure, that the trapezoidal rule is actually trapezoidal
 * (a linear ramp integrates exactly), and that a sampling gap does not invent throughput.
 *
 * Every trace here is fed at a realistic cadence -- [STEP_MS] between samples, matching what the
 * service actually does -- rather than in single giant intervals. That is not cosmetic: intervals
 * wider than the accumulator's gap guard are deliberately discarded, so a test that stepped an hour
 * at a time would measure nothing but the guard.
 */
class EnergyAccumulatorTest {

    @Test
    fun `constant one amp for one hour delivers one thousand mAh`() {
        val accumulator = EnergyAccumulator()
        // Textbook: 1000 mA for 1 h = 1000 mAh, 4 W for 1 h = 4 Wh.
        accumulator.feedConstant(durationMs = HOUR_MS, currentMa = 1000f, powerW = 4f)

        assertThat(accumulator.mahAccumulated).isWithin(0.01).of(1000.0)
        assertThat(accumulator.whAccumulated).isWithin(0.01).of(4.0)
    }

    @Test
    fun `a linear ramp integrates exactly under the trapezoidal rule`() {
        val accumulator = EnergyAccumulator()
        // 0 mA rising linearly to 2000 mA over an hour. The exact integral is the triangle area,
        // 1000 mAh. Trapezoids get a linear ramp precisely right at any step size, which is the
        // whole reason for preferring them to left-edge rectangles during the CV taper.
        val steps = (HOUR_MS / STEP_MS).toInt()
        for (i in 0..steps) {
            accumulator.addSample(BASE_MS + i * STEP_MS, currentMa = 2000f * i / steps, powerW = null)
        }

        assertThat(accumulator.mahAccumulated).isWithin(0.01).of(1000.0)
    }

    @Test
    fun `trapezoidal beats rectangular on a decaying taper`() {
        val accumulator = EnergyAccumulator()
        // Current halving each minute: 1600, 800, 400, 200 mA.
        listOf(1600f, 800f, 400f, 200f).forEachIndexed { i, ma ->
            accumulator.addSample(BASE_MS + i * STEP_MS, ma, null)
        }

        // Trapezoids: (1200 + 600 + 300) mA * (60 s / 3600 s) = 35 mAh.
        // Left-edge rectangles would claim (1600 + 800 + 400) / 60 = 46.67 mAh, a 33% overestimate.
        assertThat(accumulator.mahAccumulated).isWithin(0.01).of(35.0)
    }

    @Test
    fun `the first sample alone accumulates nothing`() {
        val accumulator = EnergyAccumulator()
        accumulator.addSample(1_000L, 1500f, 6f)

        // One reading defines no interval, so there is no energy to attribute yet.
        assertThat(accumulator.mahAccumulated).isEqualTo(0.0)
        assertThat(accumulator.whAccumulated).isEqualTo(0.0)
    }

    @Test
    fun `a long gap is not integrated`() {
        val accumulator = EnergyAccumulator()
        accumulator.addSample(BASE_MS, 1500f, 6f)
        // Ten minutes with no samples: the service was killed or the device dozed. We know nothing
        // about what happened in between, so attributing the whole window to the endpoints would
        // fabricate energy.
        accumulator.addSample(BASE_MS + 10 * 60_000L, 1500f, 6f)

        assertThat(accumulator.mahAccumulated).isEqualTo(0.0)
    }

    @Test
    fun `an interval at the gap limit is still integrated`() {
        val accumulator = EnergyAccumulator()
        // The cap has to sit above the slowest configurable idle interval, otherwise the accumulator
        // would silently discard every sample of a legitimately slow trace.
        accumulator.addSample(BASE_MS, 1000f, null)
        accumulator.addSample(BASE_MS + 120_000L, 1000f, null)

        // 1000 mA for 120 s = 33.33 mAh.
        assertThat(accumulator.mahAccumulated).isWithin(0.01).of(1000.0 * 120_000 / 3_600_000)
    }

    @Test
    fun `sampling resumes normally after a skipped gap`() {
        val accumulator = EnergyAccumulator()
        accumulator.addSample(BASE_MS, 1000f, null)
        accumulator.addSample(BASE_MS + 10 * 60_000L, 1000f, null) // skipped: too wide
        accumulator.addSample(BASE_MS + 10 * 60_000L + STEP_MS, 1000f, null)

        // Only the trailing minute counts: 1000 mA for 60 s = 16.67 mAh.
        assertThat(accumulator.mahAccumulated).isWithin(0.01).of(1000.0 / 60)
    }

    @Test
    fun `a non-advancing timestamp is ignored`() {
        val accumulator = EnergyAccumulator()
        accumulator.addSample(BASE_MS + STEP_MS, 1000f, null)
        accumulator.addSample(BASE_MS + STEP_MS, 1000f, null) // same instant
        accumulator.addSample(BASE_MS, 1000f, null) // backwards

        assertThat(accumulator.mahAccumulated).isEqualTo(0.0)
    }

    @Test
    fun `net discharge subtracts from the energy total`() {
        val accumulator = EnergyAccumulator()
        // A charging session fed a stretch of net drain (weak charger under load): the energy total
        // is signed net charge, so this goes negative, matching what the coulomb counter's delta
        // would report. The magnitude-based average still reads how much current flowed.
        accumulator.feedConstant(durationMs = HOUR_MS, currentMa = -500f, powerW = -2f)

        assertThat(accumulator.mahAccumulated).isWithin(0.01).of(-500.0)
        assertThat(accumulator.whAccumulated).isWithin(0.01).of(-2.0)
        assertThat(accumulator.averageCurrentMa).isWithin(0.5f).of(500f)
    }

    @Test
    fun `a discharge dip cancels part of the charge delivered but not the average`() {
        val accumulator = EnergyAccumulator()
        // 1000 mA in for the first half, 1000 mA out for the second. The net charge nearly cancels,
        // so the total must be far below the 1000 mAh a magnitude integral would have claimed --
        // this is the exact "discharge while plugged counted as energy in" bug. The average is
        // magnitude-weighted, so it stays ~1000 mA: current flowed the whole hour, just both ways.
        var t = BASE_MS
        for (i in 0..60) {
            accumulator.addSample(t, if (i < 30) 1000f else -1000f, null)
            t += STEP_MS
        }

        assertThat(accumulator.mahAccumulated).isLessThan(100.0)
        assertThat(accumulator.averageCurrentMa).isWithin(1f).of(1000f)
    }

    @Test
    fun `snapshot reports the same figures as the live accessors`() {
        val accumulator = EnergyAccumulator()
        accumulator.feedConstant(durationMs = HOUR_MS, currentMa = 1500f, powerW = 6f)

        val snap = accumulator.snapshot()
        assertThat(snap.mahAccumulated).isEqualTo(accumulator.mahAccumulated)
        assertThat(snap.whAccumulated).isEqualTo(accumulator.whAccumulated)
        assertThat(snap.averageCurrentMa).isEqualTo(accumulator.averageCurrentMa)
        assertThat(snap.peakCurrentMa).isEqualTo(accumulator.peakCurrentMa)
        assertThat(snap.averagePowerW).isEqualTo(accumulator.averagePowerW)
        assertThat(snap.peakPowerW).isEqualTo(accumulator.peakPowerW)
    }

    @Test
    fun `averages are weighted by duration, not sample count`() {
        val accumulator = EnergyAccumulator()
        // One long interval at 1000 mA, then a one-second one at 100 mA. A count-based mean would
        // report ~550 mA; the time-weighted mean stays near 1000 because that is where the time went.
        accumulator.addSample(BASE_MS, 1000f, null)
        accumulator.addSample(BASE_MS + 120_000L, 1000f, null)
        accumulator.addSample(BASE_MS + 121_000L, 100f, null)

        assertThat(accumulator.averageCurrentMa).isGreaterThan(900f)
        assertThat(accumulator.averageCurrentMa).isLessThan(1000f)
    }

    @Test
    fun `peaks come from the raw stream so spikes survive averaging`() {
        val accumulator = EnergyAccumulator()
        accumulator.addSample(BASE_MS, 1000f, 4f)
        accumulator.addSample(BASE_MS + 2_000L, 3300f, 13f) // brief spike
        accumulator.addSample(BASE_MS + 4_000L, 1000f, 4f)

        assertThat(accumulator.peakCurrentMa).isWithin(0.01f).of(3300f)
        assertThat(accumulator.peakPowerW).isWithin(0.01f).of(13f)
    }

    @Test
    fun `peaks are tracked by magnitude while discharging`() {
        val accumulator = EnergyAccumulator()
        accumulator.addSample(BASE_MS, -1800f, -7f)
        assertThat(accumulator.peakCurrentMa).isWithin(0.01f).of(1800f)
        assertThat(accumulator.peakPowerW).isWithin(0.01f).of(7f)
    }

    @Test
    fun `missing current does not stop power integration or vice versa`() {
        val accumulator = EnergyAccumulator()
        // A device with no current-now still reports voltage, and vice versa on some OEMs. Each
        // channel integrates independently rather than one nulling out the other.
        accumulator.feedConstant(durationMs = HOUR_MS, currentMa = null, powerW = 4f)

        assertThat(accumulator.mahAccumulated).isEqualTo(0.0)
        assertThat(accumulator.whAccumulated).isWithin(0.01).of(4.0)
    }

    @Test
    fun `averages are zero rather than NaN before any interval closes`() {
        val accumulator = EnergyAccumulator()
        // Division by an empty weight must not escape as NaN into the UI.
        assertThat(accumulator.averageCurrentMa).isEqualTo(0f)
        assertThat(accumulator.averagePowerW).isEqualTo(0f)
    }

    @Test
    fun `reset clears every accumulated figure`() {
        val accumulator = EnergyAccumulator()
        accumulator.feedConstant(durationMs = HOUR_MS, currentMa = 1000f, powerW = 4f)
        accumulator.reset()

        assertThat(accumulator.mahAccumulated).isEqualTo(0.0)
        assertThat(accumulator.whAccumulated).isEqualTo(0.0)
        assertThat(accumulator.peakCurrentMa).isEqualTo(0f)
        assertThat(accumulator.peakPowerW).isEqualTo(0f)
        assertThat(accumulator.averageCurrentMa).isEqualTo(0f)

        // And a reset instance must behave like a fresh one: the first sample after reset defines no
        // interval, so nothing is integrated across the reset boundary even at a normal cadence.
        accumulator.addSample(BASE_MS + HOUR_MS + STEP_MS, 1000f, 4f)
        assertThat(accumulator.mahAccumulated).isEqualTo(0.0)
    }

    /** Feeds a flat trace at the service's real cadence, starting at t=0. */
    private fun EnergyAccumulator.feedConstant(durationMs: Long, currentMa: Float?, powerW: Float?) {
        var t = 0L
        while (t <= durationMs) {
            addSample(BASE_MS + t, currentMa, powerW)
            t += STEP_MS
        }
    }

    private companion object {
        const val HOUR_MS = 3_600_000L

        /** One minute: a plausible idle-mode sampling interval, and well inside the gap guard. */
        const val STEP_MS = 60_000L

        /**
         * Every trace is offset by this rather than starting at t=0, because the accumulator uses a
         * zero timestamp as its "no previous sample" sentinel: a trace whose first sample sits
         * exactly at 0 quietly loses its first interval. Real callers pass elapsedRealtime, which is
         * only 0 at the instant of boot, so this mirrors production rather than dodging a bug.
         */
        const val BASE_MS = 10_000_000L
    }
}
