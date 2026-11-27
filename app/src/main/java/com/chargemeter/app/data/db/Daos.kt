package com.chargemeter.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ChargingSessionDao {

    @Insert
    suspend fun insert(session: ChargingSessionEntity): Long

    @Update
    suspend fun update(session: ChargingSessionEntity)

    @Query("SELECT * FROM charging_session WHERE id = :id")
    suspend fun getById(id: Long): ChargingSessionEntity?

    @Query("SELECT * FROM charging_session WHERE id = :id")
    fun observeById(id: Long): Flow<ChargingSessionEntity?>

    /**
     * The currently open session, if any. Ordered by start time so that if a crash ever left a
     * stale open row behind, we adopt the newest and the older one gets swept up by maintenance.
     */
    @Query("SELECT * FROM charging_session WHERE endTs IS NULL ORDER BY startTs DESC LIMIT 1")
    suspend fun getOpenSession(): ChargingSessionEntity?

    /**
     * The open session as a stream, for UI that must show how long the *charge cycle* has been
     * running rather than how long that screen has been open. Emits null the moment the session is
     * closed, so a consumer's elapsed counter disappears on unplug without needing its own clock.
     */
    @Query("SELECT * FROM charging_session WHERE endTs IS NULL ORDER BY startTs DESC LIMIT 1")
    fun observeOpenSession(): Flow<ChargingSessionEntity?>

    @Query("SELECT * FROM charging_session WHERE endTs IS NOT NULL ORDER BY startTs DESC LIMIT :limit")
    fun observeCompleted(limit: Int): Flow<List<ChargingSessionEntity>>

    @Query("SELECT * FROM charging_session WHERE startTs >= :since ORDER BY startTs DESC")
    suspend fun getSince(since: Long): List<ChargingSessionEntity>

    @Query("SELECT COUNT(*) FROM charging_session WHERE endTs IS NOT NULL")
    fun observeCompletedCount(): Flow<Int>

    @Query("DELETE FROM charging_session WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** Retention sweep: drops sessions (and, by cascade, their samples) past the window. */
    @Query("DELETE FROM charging_session WHERE endTs IS NOT NULL AND endTs < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    /**
     * Closes sessions left open by an unclean shutdown, WITHOUT ever touching a charge that is
     * still live. Without this a crash mid-charge leaves a row that looks like "charging in
     * progress" forever and gets adopted as the open session on next boot, silently merging two
     * unrelated charges.
     *
     * Staleness is judged by the newest *sample*, not by [startTs] age. This matters because the
     * maintenance worker runs while the device is plugged in (setRequiresCharging(true)): a
     * genuinely long charge -- a 30 h dock session -- has a startTs well past any age cutoff yet is
     * still receiving samples every couple of seconds. Keying off startTs age would force-close
     * that live row mid-charge, so observeOpenSession() emits null (the "charging for X" card
     * vanishes) and history gains a 0-second charge. A session whose latest sample is recent is by
     * definition still alive and must be left open; only one whose newest sample -- or, if it never
     * produced one, its startTs -- predates the cutoff is genuinely abandoned.
     *
     * On close we backdate endTs/endPct to the last known sample rather than to now, so the
     * recorded span reflects what actually happened up to the crash. A session that never produced
     * a sample falls back to startTs/startPct, i.e. a zero-length row: we genuinely do not know when
     * it ended, and fabricating a duration would be worse.
     */
    @Query(
        "UPDATE charging_session SET " +
            "endTs = COALESCE(" +
            "(SELECT MAX(ts) FROM battery_sample WHERE sessionId = charging_session.id), startTs), " +
            "endPct = COALESCE(" +
            "(SELECT levelPct FROM battery_sample WHERE sessionId = charging_session.id " +
            "ORDER BY ts DESC LIMIT 1), startPct) " +
            "WHERE endTs IS NULL AND COALESCE(" +
            "(SELECT MAX(ts) FROM battery_sample WHERE sessionId = charging_session.id), startTs) < :cutoff"
    )
    suspend fun closeStaleSessions(cutoff: Long): Int
}

@Dao
interface BatterySampleDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(sample: BatterySampleEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(samples: List<BatterySampleEntity>)

    @Query("SELECT * FROM battery_sample WHERE sessionId = :sessionId ORDER BY ts ASC")
    suspend fun getForSession(sessionId: Long): List<BatterySampleEntity>

    @Query("SELECT * FROM battery_sample WHERE sessionId = :sessionId ORDER BY ts ASC")
    fun observeForSession(sessionId: Long): Flow<List<BatterySampleEntity>>

    @Query("SELECT * FROM battery_sample WHERE ts >= :since ORDER BY ts ASC")
    suspend fun getSince(since: Long): List<BatterySampleEntity>

    @Query("SELECT * FROM battery_sample WHERE ts >= :start AND ts < :end ORDER BY ts ASC")
    suspend fun getBetween(start: Long, end: Long): List<BatterySampleEntity>

    @Query("SELECT * FROM battery_sample WHERE ts >= :since AND screenOn = :screenOn ORDER BY ts ASC")
    suspend fun getSinceByScreen(since: Long, screenOn: Boolean): List<BatterySampleEntity>

    @Query("SELECT COUNT(*) FROM battery_sample")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM battery_sample WHERE sessionId = :sessionId")
    suspend fun countForSession(sessionId: Long): Int

    @Query("DELETE FROM battery_sample WHERE ts < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    /** Drops samples not attached to a session (discharge telemetry) past the window. */
    @Query("DELETE FROM battery_sample WHERE sessionId IS NULL AND ts < :cutoff")
    suspend fun deleteOrphanedOlderThan(cutoff: Long): Int

    /**
     * Deletes every sample of a session except the given ids.
     *
     * DANGER: Room expands `id NOT IN (:keepIds)` into one bind variable per element, and
     * SQLITE_MAX_VARIABLE_NUMBER is 999 on API 26-31 (our minSdk). A multi-day charge routinely
     * keeps more than 999 significant samples, so calling this with a large keep-set throws
     * SQLiteException at runtime. Production downsampling therefore must NOT use this -- it deletes
     * the keep-set's complement in bounded chunks via [deleteByIds] instead. Retained only for
     * small, fixed-size callers (and DAO tests).
     */
    @Query("DELETE FROM battery_sample WHERE sessionId = :sessionId AND id NOT IN (:keepIds)")
    suspend fun deleteForSessionExcept(sessionId: Long, keepIds: List<Long>): Int

    /**
     * Deletes the given sample rows by primary key.
     *
     * Callers MUST chunk [ids] to stay under SQLITE_MAX_VARIABLE_NUMBER (999 on API 26-31): Room
     * binds one variable per element, so an unbounded list throws exactly like
     * [deleteForSessionExcept] would. This is the chunk-safe primitive the maintenance downsampler
     * builds on, so that a session of any length can be thinned without ever tripping the limit.
     */
    @Query("DELETE FROM battery_sample WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>): Int

    @Query("SELECT id FROM battery_sample WHERE sessionId = :sessionId ORDER BY ts ASC")
    suspend fun idsForSession(sessionId: Long): List<Long>
}

@Dao
interface HealthEstimateDao {

    @Insert
    suspend fun insert(estimate: HealthEstimateEntity): Long

    @Query("SELECT * FROM health_estimate ORDER BY ts DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<HealthEstimateEntity>>

    @Query("SELECT * FROM health_estimate ORDER BY ts DESC LIMIT 1")
    fun observeLatest(): Flow<HealthEstimateEntity?>

    @Query("SELECT * FROM health_estimate ORDER BY ts ASC")
    suspend fun getAll(): List<HealthEstimateEntity>

    @Query("DELETE FROM health_estimate WHERE ts < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int
}

@Dao
interface DailySummaryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(summary: DailySummaryEntity)

    @Query("SELECT * FROM daily_summary ORDER BY date DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<DailySummaryEntity>>

    @Query("SELECT * FROM daily_summary WHERE date = :date")
    suspend fun getByDate(date: String): DailySummaryEntity?

    @Query("SELECT * FROM daily_summary ORDER BY date ASC")
    suspend fun getAll(): List<DailySummaryEntity>

    @Query("DELETE FROM daily_summary WHERE date < :cutoffDate")
    suspend fun deleteOlderThan(cutoffDate: String): Int
}
