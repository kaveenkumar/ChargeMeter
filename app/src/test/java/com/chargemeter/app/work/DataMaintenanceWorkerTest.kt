package com.chargemeter.app.work

import com.chargemeter.app.data.db.BatterySampleEntity
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Drain-rate arithmetic for the daily rollup.
 *
 * The one property that actually bit us in review is the first test here: a phone parked on a
 * charger produces hours of flat, level-unchanged samples, and if those reach the denominator the
 * reported screen-on/off drain collapses to near zero. The rollup separates samples only by screen
 * state, so the charging exclusion has to live inside [DataMaintenanceWorker.averageDrainRate]
 * itself -- a flat charging sample is indistinguishable from a flat idle one except for its
 * session. The remaining tests pin the gap guard, the rising-level guard, and the "no answer"
 * cases, which are the other ways this figure quietly goes wrong.
 */
class DataMaintenanceWorkerTest {

    @Test
    fun `charging samples never inflate the drain denominator`() {
        // 6% dropped over 30 min of real discharge = 12 %/h. Then 100 min parked at 100% on the
        // charger: flat, drop=0, and small enough gaps to pass the pair guard, so before the fix
        // they added ~1.67 h of zero-drain time and pulled the rate down to ~2.8 %/h.
        val discharge = (0..6).map { i -> sample(ts = i * FIVE_MIN, levelPct = 90 - i, sessionId = null) }
        val onCharger = (0..20).map { i -> sample(ts = HOUR + i * FIVE_MIN, levelPct = 100, sessionId = 42L) }

        val rate = DataMaintenanceWorker.averageDrainRate(discharge + onCharger)

        assertThat(rate!!).isWithin(0.01f).of(12f)
    }

    @Test
    fun `rate is total drop over total hours`() {
        // Levels 90,88,...,78: 12 points dropped over 6 * 5 min = 0.5 h => 24 %/h.
        val samples = (0..6).map { i -> sample(ts = i * FIVE_MIN, levelPct = 90 - 2 * i, sessionId = null) }

        assertThat(DataMaintenanceWorker.averageDrainRate(samples)!!).isWithin(0.01f).of(24f)
    }

    @Test
    fun `a rising level within a discharge trace is not counted`() {
        // A single gauge blip upward must not register as negative drain and dilute the real rate.
        // Blip at the second sample; the remaining five 5-min steps drop 1% each => 5 / (25/60) h.
        val samples = listOf(
            sample(ts = 0, levelPct = 80, sessionId = null),
            sample(ts = FIVE_MIN, levelPct = 82, sessionId = null), // jitter up: skipped
            sample(ts = 2 * FIVE_MIN, levelPct = 81, sessionId = null),
            sample(ts = 3 * FIVE_MIN, levelPct = 80, sessionId = null),
            sample(ts = 4 * FIVE_MIN, levelPct = 79, sessionId = null),
            sample(ts = 5 * FIVE_MIN, levelPct = 78, sessionId = null),
            sample(ts = 6 * FIVE_MIN, levelPct = 77, sessionId = null),
        )

        assertThat(DataMaintenanceWorker.averageDrainRate(samples)!!).isWithin(0.01f).of(12f)
    }

    @Test
    fun `pairs wider than the gap guard contribute nothing`() {
        // 20 min between readings tells us nothing reliable about the rate in between, so the pair
        // is dropped -- leaving zero elapsed hours and therefore no rate at all.
        val samples = listOf(
            sample(ts = 0, levelPct = 90, sessionId = null),
            sample(ts = 20 * MINUTE, levelPct = 80, sessionId = null),
        )

        assertThat(DataMaintenanceWorker.averageDrainRate(samples)).isNull()
    }

    @Test
    fun `too short a window yields no rate`() {
        // A single 5-min pair is under the minimum window; extrapolating it would be noise.
        val samples = listOf(
            sample(ts = 0, levelPct = 90, sessionId = null),
            sample(ts = FIVE_MIN, levelPct = 89, sessionId = null),
        )

        assertThat(DataMaintenanceWorker.averageDrainRate(samples)).isNull()
    }

    @Test
    fun `fewer than two discharge samples yields no rate`() {
        assertThat(DataMaintenanceWorker.averageDrainRate(emptyList())).isNull()
        assertThat(
            DataMaintenanceWorker.averageDrainRate(listOf(sample(ts = 0, levelPct = 90, sessionId = null))),
        ).isNull()
    }

    @Test
    fun `an all-charging window yields no rate`() {
        // Every sample belongs to a session, so after the charging exclusion nothing is left to
        // measure -- the correct answer is "no drain figure", not zero.
        val onCharger = (0..10).map { i -> sample(ts = i * FIVE_MIN, levelPct = 100, sessionId = 7L) }

        assertThat(DataMaintenanceWorker.averageDrainRate(onCharger)).isNull()
    }

    private fun sample(
        ts: Long,
        levelPct: Int,
        sessionId: Long?,
        screenOn: Boolean = false,
    ) = BatterySampleEntity(
        sessionId = sessionId,
        ts = ts,
        levelPct = levelPct,
        currentMa = null,
        voltageMv = null,
        tempC = null,
        powerW = null,
        screenOn = screenOn,
    )

    private companion object {
        const val MINUTE = 60_000L
        const val FIVE_MIN = 5 * MINUTE
        const val HOUR = 60 * MINUTE
    }
}
