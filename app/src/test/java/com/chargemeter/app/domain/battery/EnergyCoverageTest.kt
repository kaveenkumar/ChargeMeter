package com.chargemeter.app.domain.battery

import org.junit.Assert.*
import org.junit.Test

class EnergyCoverageTest {
    @Test fun `five minute gap invalidates both totals even after readings resume`() {
        val a = EnergyAccumulator()
        a.addSample(0, 1000f, 4f)
        a.addSample(60_000, 1000f, 4f)
        a.addSample(360_000, 1000f, 4f)
        a.addSample(420_000, 1000f, 4f)
        assertFalse(a.snapshot().currentComplete)
        assertFalse(a.snapshot().powerComplete)
        assertEquals(1000.0 / 30, a.mahAccumulated, 0.001)
    }
    @Test fun `missing voltage invalidates Wh but not mAh`() {
        val a = EnergyAccumulator()
        a.addSample(0, 1000f, 4f)
        a.addSample(1000, 1000f, null)
        a.addSample(2000, 1000f, 4f)
        assertTrue(a.snapshot().currentComplete)
        assertFalse(a.snapshot().powerComplete)
    }
    @Test fun `reset restores coverage and zero timestamp is a valid first reading`() {
        val a = EnergyAccumulator()
        a.addSample(0, null, null)
        a.addSample(1000, null, null)
        a.reset()
        a.addSample(0, 1000f, 4f)
        a.addSample(60_000, 1000f, 4f)
        assertTrue(a.snapshot().currentComplete)
        assertTrue(a.snapshot().powerComplete)
        assertEquals(1000.0 / 60, a.mahAccumulated, 0.001)
    }
}
