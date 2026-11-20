package com.chargemeter.app.domain.repository

import com.chargemeter.app.data.battery.BatteryDataSource
import com.chargemeter.app.data.battery.DesignCapacityProvider
import com.chargemeter.app.data.db.BatterySampleDao
import com.chargemeter.app.data.db.BatterySampleEntity
import com.chargemeter.app.data.db.ChargingSessionDao
import com.chargemeter.app.data.db.ChargingSessionEntity
import com.chargemeter.app.data.db.DailySummaryDao
import com.chargemeter.app.data.db.DailySummaryEntity
import com.chargemeter.app.data.db.HealthEstimateDao
import com.chargemeter.app.data.db.HealthEstimateEntity
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.domain.model.BatterySnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single seam between the UI layer and everything below it.
 *
 * It also holds the process-wide "latest snapshot" hot state. The monitoring service is the only
 * writer; screens and widgets are readers. That keeps exactly one poller running no matter how
 * many observers attach, which is the whole point of an app whose selling point is not draining
 * your battery -- three open screens must not mean three sysfs polling loops.
 */
@Singleton
class BatteryRepository @Inject constructor(
    private val dataSource: BatteryDataSource,
    private val designCapacityProvider: DesignCapacityProvider,
    private val settings: SettingsRepository,
    private val sessionDao: ChargingSessionDao,
    private val sampleDao: BatterySampleDao,
    private val healthDao: HealthEstimateDao,
    private val dailyDao: DailySummaryDao,
) {

    private val _latest = MutableStateFlow(BatterySnapshot.Unknown)

    /** Latest reading; [BatterySnapshot.Unknown] until the first sample arrives. */
    val latest: StateFlow<BatterySnapshot> = _latest.asStateFlow()

    /**
     * Rolling in-memory window of recent samples for the live graph. Deliberately not backed by
     * the database: the dashboard chart is transient, and querying Room on every tick to redraw a
     * sparkline would be wasteful I/O for data we already hold.
     */
    private val _recent = MutableStateFlow<List<BatterySnapshot>>(emptyList())
    val recentSnapshots: StateFlow<List<BatterySnapshot>> = _recent.asStateFlow()

    /** Called by the monitoring service for each new reading. */
    fun publish(snapshot: BatterySnapshot) {
        _latest.value = snapshot
        _recent.value = (_recent.value + snapshot).let { list ->
            if (list.size > MAX_RECENT_SAMPLES) list.subList(list.size - MAX_RECENT_SAMPLES, list.size)
            else list
        }
    }

    /**
     * A cold stream of readings, for consumers that must sample independently of the service
     * (notably widget refreshes when monitoring is disabled). Prefer [latest] whenever the
     * service is running.
     */
    fun snapshotStream(intervalMs: Flow<Long>): Flow<BatterySnapshot> =
        dataSource.snapshots(intervalMs, settings.designCapacityOverride)

    suspend fun oneShotSnapshot(): BatterySnapshot? {
        val override = settings.current().designCapacityOverrideMah
        return dataSource.currentSnapshot(override)
    }

    fun supportsCurrentNow(): Boolean = dataSource.supportsCurrentNow()

    fun detectedDesignCapacityMah(): Float? = designCapacityProvider.detectedCapacityMah()

    fun calibrationDescription(): String = dataSource.calibrationDescription()

    /** Re-applies calibration overrides to the live data source. */
    suspend fun refreshCalibration() {
        val s = settings.current()
        dataSource.setCalibration(s.currentUnitOverride, s.currentSignOverride)
    }

    // --- History ---

    fun observeSessions(limit: Int = 100): Flow<List<ChargingSessionEntity>> =
        sessionDao.observeCompleted(limit)

    fun observeSession(id: Long): Flow<ChargingSessionEntity?> = sessionDao.observeById(id)

    /**
     * The charge cycle currently in progress, or null when the device is not on a charger.
     *
     * The source of truth for "how long has this been charging". Deliberately the persisted session
     * rather than a per-screen timer: the cycle begins when the cable goes in, not when a screen
     * happens to be opened, so any consumer that starts its own clock reports the wrong number for
     * every charge it did not personally witness the start of.
     */
    fun observeOpenSession(): Flow<ChargingSessionEntity?> = sessionDao.observeOpenSession()

    fun observeSessionSamples(id: Long): Flow<List<BatterySampleEntity>> =
        sampleDao.observeForSession(id)

    suspend fun deleteSession(id: Long) = sessionDao.deleteById(id)

    fun observeHealthEstimates(limit: Int = 50): Flow<List<HealthEstimateEntity>> =
        healthDao.observeRecent(limit)

    fun observeLatestHealth(): Flow<HealthEstimateEntity?> = healthDao.observeLatest()

    fun observeDailySummaries(limit: Int = 30): Flow<List<DailySummaryEntity>> =
        dailyDao.observeRecent(limit)

    suspend fun sessionsSince(since: Long): List<ChargingSessionEntity> = sessionDao.getSince(since)

    suspend fun samplesSince(since: Long): List<BatterySampleEntity> = sampleDao.getSince(since)

    suspend fun allSessions(): List<ChargingSessionEntity> = sessionDao.getSince(0L)

    suspend fun allHealthEstimates(): List<HealthEstimateEntity> = healthDao.getAll()

    suspend fun allDailySummaries(): List<DailySummaryEntity> = dailyDao.getAll()

    suspend fun samplesForSession(id: Long): List<BatterySampleEntity> = sampleDao.getForSession(id)

    /** Total stored sample count, shown in settings so data growth is never a mystery. */
    suspend fun sampleCount(): Int = sampleDao.count()

    val sessionCount: Flow<Int> = sessionDao.observeCompletedCount()

    val temperatureUnitFlow = settings.settings.map { it.temperatureUnit }

    private companion object {
        /**
         * Enough for a 20-minute window at the default 2 s charging cadence, which is the span the
         * live chart shows. Bounded so a multi-day session cannot grow this list without limit.
         */
        const val MAX_RECENT_SAMPLES = 600
    }
}
