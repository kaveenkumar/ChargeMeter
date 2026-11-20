package com.chargemeter.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import com.chargemeter.app.data.db.BatterySampleDao
import com.chargemeter.app.data.db.ChargeMeterDatabase
import com.chargemeter.app.data.db.ChargingSessionDao
import com.chargemeter.app.data.db.DailySummaryDao
import com.chargemeter.app.data.db.HealthEstimateDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

/** Marks the long-lived, application-scoped coroutine scope. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /**
     * Plain Context binding so data-layer classes need not depend on Hilt's qualifier annotation.
     */
    @Provides
    fun provideContext(@ApplicationContext context: Context): Context = context

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ChargeMeterDatabase =
        Room.databaseBuilder(context, ChargeMeterDatabase::class.java, ChargeMeterDatabase.NAME)
            // No fallbackToDestructiveMigration: losing a user's charge history on upgrade would
            // be a bug. Version bumps must ship a real migration.
            .build()

    @Provides
    fun provideChargingSessionDao(db: ChargeMeterDatabase): ChargingSessionDao = db.chargingSessionDao()

    @Provides
    fun provideBatterySampleDao(db: ChargeMeterDatabase): BatterySampleDao = db.batterySampleDao()

    @Provides
    fun provideHealthEstimateDao(db: ChargeMeterDatabase): HealthEstimateDao = db.healthEstimateDao()

    @Provides
    fun provideDailySummaryDao(db: ChargeMeterDatabase): DailySummaryDao = db.dailySummaryDao()

    @Provides
    @Singleton
    fun provideDataStore(
        @ApplicationContext context: Context,
        @AppScope scope: CoroutineScope,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope) {
        File(context.filesDir, "datastore/chargemeter.preferences_pb")
    }

    /**
     * A supervisor scope on the IO dispatcher: one failed child (say, a DataStore write) must not
     * cancel unrelated background work.
     */
    @Provides
    @Singleton
    @AppScope
    fun provideAppScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
