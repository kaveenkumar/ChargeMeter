package com.chargemeter.app.work

import com.chargemeter.app.data.db.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DailyRollupTest {
    @Test fun `overnight charge counted on completion day exactly once`() {
        val day = 86_400_000L
        val sessions = listOf(ChargingSessionEntity(startTs = day - 1000, startPct = 20,
            chargeType = "AC", endTs = day + 1000, endPct = 80))
        assertTrue(DailyRollup.completedOnDay(sessions, 0, day).isEmpty())
        assertEquals(1, DailyRollup.completedOnDay(sessions, day, day * 2).size)
    }
    @Test fun `midnight belongs to next day and open sessions are excluded`() {
        val sessions = listOf(
            ChargingSessionEntity(startTs = 0, startPct = 20, chargeType = "AC", endTs = 100),
            ChargingSessionEntity(startTs = 0, startPct = 20, chargeType = "AC"))
        assertTrue(DailyRollup.completedOnDay(sessions, 0, 100).isEmpty())
        assertEquals(1, DailyRollup.completedOnDay(sessions, 100, 200).size)
    }
    @Test fun `local daylight saving day has correct completion bounds`() {
        val start = LocalDate.of(2026, 10, 25).atStartOfDay(ZoneId.of("Europe/Berlin"))
        val end = start.plusDays(1)
        assertEquals(25L, java.time.Duration.between(start, end).toHours())
        val sessions = listOf(ChargingSessionEntity(startTs = start.toInstant().toEpochMilli() - 1000,
            startPct = 20, chargeType = "AC", endTs = end.toInstant().toEpochMilli() - 1))
        assertEquals(1, DailyRollup.completedOnDay(sessions, start.toInstant().toEpochMilli(),
            end.toInstant().toEpochMilli()).size)
    }
    private fun sample(i: Int, on: Boolean = true, session: Long? = null) = BatterySampleEntity(
        ts = i * 300_000L, levelPct = 90 - i, sessionId = session, screenOn = on,
        currentMa = null, voltageMv = null, tempC = null, powerW = null)
    @Test fun `screen off samples cannot be bridged by screen on pairs`() {
        val samples = (0..10).map { sample(it, on = it % 2 == 0) }
        assertNull(DataMaintenanceWorker.averageDrainRate(samples, screenOn = true))
        assertNull(DataMaintenanceWorker.averageDrainRate(samples, screenOn = false))
    }
    @Test fun `charging samples cannot be bridged by discharge pairs`() {
        val samples = (0..10).map { sample(it, session = if (it % 2 == 0) null else 1L) }
        assertNull(DataMaintenanceWorker.averageDrainRate(samples))
    }
}
