package com.chargemeter.app.work

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chargemeter.app.data.db.BatterySampleDao
import com.chargemeter.app.data.db.BatterySampleEntity
import com.chargemeter.app.data.db.ChargingSessionDao
import com.chargemeter.app.data.db.DailySummaryDao
import com.chargemeter.app.data.db.DailySummaryEntity
import com.chargemeter.app.data.db.HealthEstimateDao
import com.chargemeter.app.data.settings.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Periodic housekeeping: enforce the retention window, downsample old sessions, and roll up daily
 * summaries.
 *
 * This exists because the sample table is unbounded by nature. Without maintenance, a user who
 * leaves monitoring on for a year accumulates a database that slows every history query and eats
 * storage for data nobody will ever zoom into. Old sessions keep their shape but lose resolution,
 * which is the right trade: you want per-second detail for last night's charge, not for a charge
 * from six weeks ago.
 *
 * Constrained to run only while charging, so maintenance never competes with the user's
 * battery.
 */
@HiltWorker
class DataMaintenanceWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val sessionDao: ChargingSessionDao,
    private val sampleDao: BatterySampleDao,
    private val healthDao: HealthEstimateDao,
    private val dailyDao: DailySummaryDao,
    private val settingsRepository: SettingsRepository,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        val settings = settingsRepository.current()
        val now = System.currentTimeMillis()
        val retentionCutoff = now - TimeUnit.DAYS.toMillis(settings.retentionDays.toLong())

        // 1. Close sessions orphaned by a crash or an unclean process kill. Staleness is measured
        //    from the newest sample, not the session's age: this worker runs while charging, so a
        //    genuinely long charge is old by startTs yet still live. closeStaleSessions leaves any
        //    session still receiving samples untouched so the live charge is never force-closed --
        //    see its KDoc.
        val staleCutoff = now - STALE_SESSION_AGE_MS
        val closed = sessionDao.closeStaleSessions(staleCutoff)
        if (closed > 0) Log.i(TAG, "Closed $closed stale session(s)")

        // 2. Retention sweep. Sessions cascade to their samples; unattached discharge samples are
        //    swept separately since no cascade covers them.
        val deletedSessions = sessionDao.deleteOlderThan(retentionCutoff)
        val deletedOrphans = sampleDao.deleteOrphanedOlderThan(retentionCutoff)
        healthDao.deleteOlderThan(now - TimeUnit.DAYS.toMillis(HEALTH_RETENTION_DAYS))

        // Roll up retained dates before thinning samples. Catch up after delayed work.
        rollUpDailySummaries(now, settings.retentionDays)
        val downsampled = downsampleOldSessions(now)

        Log.i(
            TAG,
            "Maintenance done: -$deletedSessions sessions, -$deletedOrphans orphan samples, " +
                "$downsampled sessions downsampled, ${sampleDao.count()} samples remain",
        )
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Exception) {
        Log.e(TAG, "Maintenance failed", t)
        // Retry rather than fail: this is idempotent and the next window is cheap.
        Result.retry()
    }

    /**
     * Reduces stored resolution for sessions past [HIGH_RES_WINDOW_MS].
     *
     * Selection is importance-based rather than a blind every-Nth stride, so the retained series
     * keeps its inflection points: we always keep the first and last sample, every sample where the
     * battery percentage changed, and any sample where current moved by more than
     * [DOWNSAMPLE_CURRENT_DELTA_MA]. That preserves the CC-to-CV knee, which a fixed stride would
     * happily discard.
     */
    private suspend fun downsampleOldSessions(now: Long): Int {
        val cutoff = now - HIGH_RES_WINDOW_MS
        val sessions = sessionDao.getSince(0L).filter { session ->
            val end = session.endTs ?: return@filter false
            end < cutoff
        }
        var count = 0
        for (session in sessions) {
            val samples = sampleDao.getForSession(session.id)
            if (samples.size <= DOWNSAMPLE_TARGET_ROWS) continue

            val keep = selectSignificantSamples(samples)
            if (keep.size >= samples.size) continue

            // Delete the complement of the keep-set in bounded chunks. A `NOT IN (:keepIds)` query
            // binds one SQLite variable per kept id, and a multi-day charge keeps far more than
            // SQLITE_MAX_VARIABLE_NUMBER (999 on API 26-31) significant rows -- that throws
            // SQLiteException, the blanket catch in doWork() turns it into Result.retry(), and
            // because the keep-set is deterministic every future run dies on the same session, so
            // retention/orphan-sweep/rollups never complete again and the DB grows without bound.
            // Chunking caps the bind count regardless of how long the session is.
            val keepIds = keep.mapTo(HashSet(keep.size)) { it.id }
            val toDelete = samples.map { it.id }.filter { it !in keepIds }
            for (chunk in toDelete.chunked(DELETE_CHUNK_SIZE)) {
                sampleDao.deleteByIds(chunk)
            }
            count++
        }
        return count
    }

    /** Picks the samples worth keeping. Pure logic, extracted for testability. */
    internal fun selectSignificantSamples(samples: List<BatterySampleEntity>): List<BatterySampleEntity> {
        if (samples.size <= 2) return samples
        val kept = mutableListOf<BatterySampleEntity>()
        kept += samples.first()

        var lastKept = samples.first()
        for (i in 1 until samples.lastIndex) {
            val s = samples[i]
            val levelChanged = s.levelPct != lastKept.levelPct
            val currentJumped = run {
                val a = s.currentMa
                val b = lastKept.currentMa
                a != null && b != null && abs(a - b) >= DOWNSAMPLE_CURRENT_DELTA_MA
            }
            val gapTooLong = s.ts - lastKept.ts >= DOWNSAMPLE_MAX_GAP_MS
            if (levelChanged || currentJumped || gapTooLong) {
                kept += s
                lastKept = s
            }
        }
        kept += samples.last()
        return kept
    }

    /**
     * Computes drain rates and cycle counts for recent days.
     *
     * Drain rate is derived from consecutive same-screen-state discharge samples: we sum the
     * percentage dropped across the qualifying adjacent pairs and divide by the total elapsed hours
     * -- a duration-weighted figure (a long slow stretch counts for more than a brief steep one),
     * not the plain mean of per-pair rates. Pairs spanning a gap longer than [MAX_PAIR_GAP_MS] are
     * skipped, because a 6-hour gap between two samples says nothing reliable about the rate in
     * between. Samples taken while charging/plugged are excluded outright (see [averageDrainRate]):
     * a battery held flat on the charger contributes drop=0 over many hours, which would otherwise
     * dominate the denominator and drag the reported drain toward zero.
     */
    private suspend fun rollUpDailySummaries(now: Long, retentionDays: Int) {
        val zone = ZoneId.systemDefault()
        val formatter = DateTimeFormatter.ISO_LOCAL_DATE

        val allSessions = sessionDao.getSince(0L)
        for (dayOffset in 0..retentionDays.coerceIn(1, 365)) {
            val dayStart = Instant.ofEpochMilli(now)
                .atZone(zone)
                .minusDays(dayOffset.toLong())
                .toLocalDate()
                .atStartOfDay(zone)
            val dayStartMs = dayStart.toInstant().toEpochMilli()
            val dayEndMs = dayStart.plusDays(1).toInstant().toEpochMilli()
            val dateKey = dayStart.toLocalDate().format(formatter)

            val samples = sampleDao.getBetween(dayStartMs, dayEndMs)
            val sessions = DailyRollup.completedOnDay(allSessions, dayStartMs, dayEndMs)
            if (samples.isEmpty() && sessions.isEmpty()) continue

            val screenOnRate = averageDrainRate(samples, screenOn = true)
            val screenOffRate = averageDrainRate(samples, screenOn = false)

            val temps = samples.mapNotNull { it.tempC }
            // Count a charge once, on its completion date, including overnight sessions.

            // Equivalent full cycles: summed percentage gained over 100. Two 50% charges is one
            // cycle, which is the industry convention and far more meaningful than counting plugs.
            val cycles = sessions.sumOf { s ->
                val end = s.endPct ?: return@sumOf 0.0
                ((end - s.startPct).coerceAtLeast(0)) / 100.0
            }.toFloat()

            dailyDao.upsert(
                DailySummaryEntity(
                    date = dateKey,
                    screenOnDrainPctPerHr = screenOnRate,
                    screenOffDrainPctPerHr = screenOffRate,
                    cycles = cycles,
                    avgTempC = temps.average().takeIf { temps.isNotEmpty() }?.toFloat(),
                    maxTempC = temps.maxOrNull(),
                    chargeSessions = sessions.count { it.endTs != null },
                    energyAddedMah = sessions.mapNotNull { it.energyAddedMah }.sum().takeIf { it > 0f },
                )
            )
        }
    }

    companion object {
        private const val TAG = "MaintenanceWorker"
        const val WORK_NAME = "chargemeter_maintenance"

        /** Sessions keep full resolution for a day, then get thinned. */
        private const val HIGH_RES_WINDOW_MS = 24 * 60 * 60 * 1000L

        private const val STALE_SESSION_AGE_MS = 24 * 60 * 60 * 1000L
        private const val HEALTH_RETENTION_DAYS = 365L
        private const val DOWNSAMPLE_TARGET_ROWS = 120
        private const val DOWNSAMPLE_CURRENT_DELTA_MA = 250f
        private const val DOWNSAMPLE_MAX_GAP_MS = 5 * 60 * 1000L
        private const val MAX_PAIR_GAP_MS = 10 * 60 * 1000L
        private const val MIN_HOURS_FOR_RATE = 0.25

        /**
         * Max ids bound in one DELETE. Comfortably under SQLITE_MAX_VARIABLE_NUMBER (999 on API
         * 26-31) so [BatterySampleDao.deleteByIds] can never trip the bind-variable limit.
         */
        private const val DELETE_CHUNK_SIZE = 500

        /**
         * Discharge rate in percent per hour (positive means losing charge), computed as total
         * percentage dropped divided by total elapsed hours over the qualifying adjacent pairs --
         * a duration-weighted average, not the mean of per-pair rates.
         *
         * Pairs touching charging/plugged samples (sessionId != null) are excluded, because
         * only an unattached sample is discharge telemetry. Without this, a phone left plugged at a
         * desk feeds hours of flat, level-unchanged pairs (drop=0) into the denominator, so an
         * all-day charge makes the reported drain read as near-zero. The screenOn/screenOff split
         * alone never removes them: a flat charging sample is indistinguishable from a flat idle one
         * except for its session. Pure logic, in the companion so it is unit-testable without a
         * Worker instance.
         */
        internal fun averageDrainRate(samples: List<BatterySampleEntity>, screenOn: Boolean? = null): Float? {
            if (samples.size < 2) return null
            val sorted = samples.sortedBy { it.ts }
            var totalDrop = 0.0
            var totalHours = 0.0
            for (i in 1 until sorted.size) {
                val prev = sorted[i - 1]
                val cur = sorted[i]
                if (prev.sessionId != null || cur.sessionId != null) continue
                if (prev.screenOn != cur.screenOn) continue
                if (screenOn != null && cur.screenOn != screenOn) continue
                val gap = cur.ts - prev.ts
                if (gap <= 0 || gap > MAX_PAIR_GAP_MS) continue
                val drop = prev.levelPct - cur.levelPct
                // Level rose: fuel-gauge jitter on a discharge sample, not real drain. Skip.
                if (drop < 0) continue
                totalDrop += drop
                totalHours += gap / 3_600_000.0
            }
            if (totalHours <= MIN_HOURS_FOR_RATE) return null
            return (totalDrop / totalHours).toFloat()
        }

        /**
         * Schedules the worker. Daily is plenty: the data being cleaned is by definition not
         * urgent, and a rarer job means fewer wakeups.
         */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<DataMaintenanceWorker>(1, TimeUnit.DAYS)
                .setConstraints(
                    Constraints.Builder()
                        // Charging only. Adding setRequiresDeviceIdle would make this nominally
                        // cheaper, but the two constraints together can go unsatisfied for days on
                        // a phone that only ever gets topped up while in use -- and maintenance
                        // that never runs is a database that grows forever.
                        .setRequiresCharging(true)
                        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                        .build()
                )
                .setInitialDelay(1, TimeUnit.HOURS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                // KEEP, not UPDATE: re-enqueueing on every app start would otherwise reset the
                // schedule and the job might never actually run.
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
