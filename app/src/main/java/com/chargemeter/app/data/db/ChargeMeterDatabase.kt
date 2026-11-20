package com.chargemeter.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * The app's only database. All data is local and never leaves the device.
 *
 * Schemas are exported to `app/schemas` so future migrations can be written against a recorded
 * baseline instead of guesswork; there is no destructive fallback configured, because silently
 * wiping a user's months-long charging history on a schema change would be a data-loss bug, not
 * a convenience.
 */
@Database(
    entities = [
        ChargingSessionEntity::class,
        BatterySampleEntity::class,
        HealthEstimateEntity::class,
        DailySummaryEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class ChargeMeterDatabase : RoomDatabase() {
    abstract fun chargingSessionDao(): ChargingSessionDao
    abstract fun batterySampleDao(): BatterySampleDao
    abstract fun healthEstimateDao(): HealthEstimateDao
    abstract fun dailySummaryDao(): DailySummaryDao

    companion object {
        const val NAME = "chargemeter.db"
    }
}
