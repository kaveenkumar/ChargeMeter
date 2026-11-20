package com.chargemeter.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One plug-to-unplug charging session. Rows are created on power-connect with [endTs] null and
 * finalised on disconnect, so an in-progress session is simply the row whose [endTs] is null.
 */
@Entity(tableName = "charging_session")
data class ChargingSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startTs: Long,
    /** Null while the session is still open. */
    val endTs: Long? = null,
    val startPct: Int,
    val endPct: Int? = null,
    val chargeType: String,
    val avgCurrentMa: Float? = null,
    val peakCurrentMa: Float? = null,
    val avgPowerW: Float? = null,
    val peakPowerW: Float? = null,
    val maxTempC: Float? = null,
    val energyAddedMah: Float? = null,
    val energyAddedWh: Float? = null,
    /** Coulomb-counter reading at session start, used to cross-check the integrated energy. */
    val startChargeCounterMah: Float? = null,
    val endChargeCounterMah: Float? = null,
)

/**
 * A single time-series sample.
 *
 * This is by far the fastest-growing table -- at a 2 s cadence a long overnight charge is
 * thousands of rows -- so [com.chargemeter.app.work.DataMaintenanceWorker] downsamples older
 * sessions and drops rows past the retention window.
 *
 * The foreign key cascades so deleting a session cannot leave orphaned samples behind, and
 * [sessionId] is indexed because every history query filters on it.
 */
@Entity(
    tableName = "battery_sample",
    foreignKeys = [
        ForeignKey(
            entity = ChargingSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("sessionId"), Index("ts")],
)
data class BatterySampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Null for samples captured while discharging, which belong to no charging session. */
    val sessionId: Long? = null,
    val ts: Long,
    val levelPct: Int,
    val currentMa: Float?,
    val voltageMv: Int?,
    val tempC: Float?,
    val powerW: Float?,
    val screenOn: Boolean,
)

/** A point-in-time capacity/health estimate, derived from a sufficiently long charge. */
@Entity(tableName = "health_estimate")
data class HealthEstimateEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val measuredCapacityMah: Float,
    val designCapacityMah: Float,
    val healthPct: Float,
    /** The session this estimate came from, for traceability. */
    val sourceSessionId: Long?,
)

/**
 * Per-day rollup, keyed by ISO date string so the primary key doubles as the natural sort order
 * and no timezone maths is needed to look up "today".
 */
@Entity(tableName = "daily_summary")
data class DailySummaryEntity(
    @PrimaryKey val date: String,
    val screenOnDrainPctPerHr: Float?,
    val screenOffDrainPctPerHr: Float?,
    /** Equivalent full cycles, as a fraction: 40% + 60% charged equals 1.0 cycles. */
    val cycles: Float,
    val avgTempC: Float?,
    val maxTempC: Float?,
    val chargeSessions: Int,
    val energyAddedMah: Float?,
)
