package com.chargemeter.app.domain.session

import com.chargemeter.app.data.db.*
import com.chargemeter.app.domain.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class ChargingSessionTrackerTest {
    private class Store {
        val sessions = linkedMapOf<Long, ChargingSessionEntity>()
        val samples = mutableListOf<BatterySampleEntity>()
        var nextId = 1L
        private inline fun <reified T> dao(crossinline call: (String, Array<out Any?>) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args ->
                call(m.name, args ?: emptyArray())
            } as T
        val sessionDao = dao<ChargingSessionDao> { name, args -> when(name) {
            "getOpenSession" -> sessions.values.lastOrNull { it.endTs == null }
            "getById" -> sessions[args[0] as Long]
            "insert" -> nextId++.also { sessions[it] = (args[0] as ChargingSessionEntity).copy(id = it) }
            "update" -> { val s = args[0] as ChargingSessionEntity; sessions[s.id] = s; Unit }
            "closeStaleSessions" -> {
                val rows = sessions.values.filter { it.endTs == null }
                rows.forEach { s ->
                    val last = samples.lastOrNull { it.sessionId == s.id }
                    sessions[s.id] = s.copy(endTs = last?.ts ?: s.startTs, endPct = last?.levelPct ?: s.startPct)
                }
                rows.size
            }
            else -> error("Unexpected session DAO method $name")
        } }
        val sampleDao = dao<BatterySampleDao> { name, args -> when(name) {
            "insert" -> { samples += args[0] as BatterySampleEntity; samples.size.toLong() }
            else -> error("Unexpected sample DAO method $name")
        } }
        val healthDao = dao<HealthEstimateDao> { _, _ -> Unit }
        fun tracker() = ChargingSessionTracker(sessionDao, sampleDao, healthDao)
    }
    private fun plugged(ts: Long) = BatterySnapshot.Unknown.copy(timestamp = ts, levelPct = 50,
        plugged = PlugType.AC, status = ChargeStatus.CHARGING, currentMa = 1000f, voltageMv = 4000)

    @Test fun `stop and restart while plugged records a fresh session`() = runBlocking {
        val store = Store(); val tracker = store.tracker()
        tracker.onSnapshot(plugged(1000), true)
        tracker.onServiceStopping()
        tracker.onSnapshot(plugged(5000), true)
        assertEquals(2, store.sessions.size)
        assertEquals(2L, tracker.currentSessionId)
        assertNotNull(store.sessions[1L]!!.endTs)
    }
    @Test fun `cold restart closes old row at last sample instead of merging charges`() = runBlocking {
        val store = Store(); val old = store.tracker()
        old.onSnapshot(plugged(1000), true)
        old.onSnapshot(plugged(4000).copy(levelPct = 51), true)
        val fresh = store.tracker()
        fresh.onSnapshot(plugged(100_000), true)
        assertEquals(4000L, store.sessions[1L]!!.endTs)
        assertEquals(2L, fresh.currentSessionId)
    }
    @Test fun `restart unplugged reconciles abandoned charge without waiting for maintenance`() = runBlocking {
        val store = Store(); store.tracker().onSnapshot(plugged(1000), true)
        val fresh = store.tracker()
        fresh.onSnapshot(plugged(5000).copy(plugged = PlugType.UNPLUGGED), true)
        assertNull(fresh.currentSessionId)
        assertEquals(1000L, store.sessions[1L]!!.endTs)
    }
    @Test fun `service recreation in same process starts a new observed segment`() = runBlocking {
        val store = Store(); val tracker = store.tracker()
        tracker.onSnapshot(plugged(1000), true)
        tracker.onServiceStarting()
        tracker.onSnapshot(plugged(5000), true)
        assertEquals(2L, tracker.currentSessionId)
    }
}
