package com.chargemeter.app.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The always-on cadence contract.
 *
 * Small surface, but worth pinning: these numbers are read on a screen that stays lit for hours, and
 * both directions of the trade-off have a way to go wrong silently. Too fast and the app spends real
 * power redrawing numbers nobody can read; too slow and the readout looks frozen. Neither failure
 * throws, so a test is the only thing that notices.
 */
class AodRefreshRateTest {

    @Test
    fun `the fast setting samples twice a second`() {
        assertEquals(500L, AodRefreshRate.FAST.intervalMs)
    }

    @Test
    fun `every option stays at or above the data source's polling floor`() {
        // BatteryDataSource clamps anything below 500 ms, so a faster entry here would silently
        // become 500 ms and the setting would stop meaning what its label says.
        AodRefreshRate.entries.forEach { rate ->
            assertTrue(
                "${rate.name} is below the polling floor",
                rate.intervalMs >= 500L,
            )
        }
    }

    @Test
    fun `the options are ordered from fastest to slowest`() {
        // The settings radio group renders `entries` in declaration order, so this ordering is what
        // the user actually sees.
        val intervals = AodRefreshRate.entries.map { it.intervalMs }
        assertEquals(intervals.sorted(), intervals)
    }

    @Test
    fun `the metric columns change more calmly than the percentage`() {
        AodRefreshRate.entries.forEach { rate ->
            assertTrue(
                "${rate.name} does not slow its metric columns down",
                rate.metricIntervalMs > rate.intervalMs || rate.intervalMs >= 2_000L,
            )
        }
    }

    @Test
    fun `the metric cadence is double the sample rate`() {
        assertEquals(1_000L, AodRefreshRate.FAST.metricIntervalMs)
        assertEquals(2_000L, AodRefreshRate.NORMAL.metricIntervalMs)
    }

    @Test
    fun `the metric cadence is capped so the readout never looks frozen`() {
        // Doubling 2 s would give 4 s, which reads as a stalled display rather than a calm one.
        assertEquals(2_000L, AodRefreshRate.ECONOMY.metricIntervalMs)
    }

    @Test
    fun `no option pushes the metric columns past two seconds`() {
        AodRefreshRate.entries.forEach { rate ->
            assertTrue(
                "${rate.name} holds its metrics too long",
                rate.metricIntervalMs <= 2_000L,
            )
        }
    }

    // --- Projection cadence -----------------------------------------------------------------------

    @Test
    fun `the percentage re-projects faster than the sensor is read`() {
        // The whole point of the projection: it exists to fill the gaps between readings, so a tick
        // at or slower than the sample rate would be doing nothing at all.
        AodRefreshRate.entries.mapNotNull { rate -> rate.projectionTickMs?.let { rate to it } }
            .forEach { (rate, tick) ->
                assertTrue(
                    "${rate.name} projects no faster than it samples",
                    tick < rate.intervalMs,
                )
            }
    }

    @Test
    fun `the fast setting projects at ten hertz`() {
        assertEquals(100L, AodRefreshRate.FAST.projectionTickMs)
        assertEquals(250L, AodRefreshRate.NORMAL.projectionTickMs)
    }

    @Test
    fun `the lowest-drain setting opts out of projection entirely`() {
        // Someone who picked the slowest sampling did not ask for a 10 Hz readout.
        assertNull(AodRefreshRate.ECONOMY.projectionTickMs)
    }

    @Test
    fun `no option ticks fast enough to outrun a frame`() {
        // Below ~16 ms the projection would recompute more than once per displayed frame, which is
        // pure cost: the text cannot change between frames the panel never draws.
        AodRefreshRate.entries.forEach { rate ->
            rate.projectionTickMs?.let { tick ->
                assertTrue("${rate.name} ticks faster than the display", tick >= 16L)
            }
        }
    }
}
