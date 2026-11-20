package com.chargemeter.app.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The percentage-resolution choice.
 *
 * Small enum, but it encodes a claim about the hardware rather than a preference: each decimal place
 * is only worth showing if the underlying measurement can move it. The assertions below pin the two
 * ends of that -- no option coarser than the sensor's useful resolution, and none finer than the
 * projection can justify -- because both failures look identical to a user (a digit that never moves,
 * or one that moves for no reason) and neither is caught by anything else.
 */
class AodLevelPrecisionTest {

    @Test
    fun `the decimal counts are what the labels promise`() {
        assertEquals(2, AodLevelPrecision.TWO.decimals)
        assertEquals(3, AodLevelPrecision.THREE.decimals)
    }

    @Test
    fun `no option asks for more precision than the measurement can support`() {
        // A fourth decimal is ~5 uAh of a typical pack: below the projection error, and far below what
        // the fuel gauge could corroborate. It would be motion without information.
        AodLevelPrecision.entries.forEach { precision ->
            assertTrue("${precision.name} exceeds the useful resolution", precision.decimals <= 3)
        }
    }

    @Test
    fun `no option drops below the sub-percent resolution the feature exists for`() {
        // Zero or one decimal defeats the point: the whole reason for the coulomb-counter path is that
        // the OS integer sits still for minutes at a time.
        AodLevelPrecision.entries.forEach { precision ->
            assertTrue("${precision.name} is too coarse to be worth a setting", precision.decimals >= 2)
        }
    }

    @Test
    fun `the options are strictly ordered from calm to fine`() {
        // Declaration order is what the settings radio group renders, so an out-of-order entry would
        // put a finer option above a coarser one and read as a bug.
        val decimals = AodLevelPrecision.entries.map { it.decimals }
        assertEquals(decimals.sorted(), decimals)
        assertEquals(decimals.distinct(), decimals)
    }

    @Test
    fun `the finest option resolves an order of magnitude more than the calmest`() {
        // The reason the setting exists at all: at a given current, one more decimal is ten times the
        // digit rate. Anything less than a 10x gap would not be worth a user-facing choice.
        val step = { p: AodLevelPrecision -> Math.pow(10.0, -p.decimals.toDouble()) }
        assertEquals(10.0, step(AodLevelPrecision.TWO) / step(AodLevelPrecision.THREE), 1e-9)
    }
}
