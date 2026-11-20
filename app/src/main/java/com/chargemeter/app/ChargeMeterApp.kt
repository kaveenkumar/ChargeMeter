package com.chargemeter.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.chargemeter.app.notification.NotificationChannels
import com.chargemeter.app.work.DataMaintenanceWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application entry point.
 *
 * Implements [Configuration.Provider] so WorkManager uses Hilt's worker factory, which is what
 * lets [DataMaintenanceWorker] receive its DAOs by constructor injection. Note that this requires
 * the default WorkManager initializer to be removed from the manifest, or the framework will
 * initialise itself first with the wrong factory and every injected worker will fail to
 * instantiate.
 *
 * Deliberately minimal otherwise: no monitoring is started here. The service runs only when the
 * user has enabled it, and boot restarts are handled by the power receiver.
 */
@HiltAndroidApp
class ChargeMeterApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) android.util.Log.DEBUG else android.util.Log.WARN)
            .build()

    override fun onCreate() {
        super.onCreate()
        // Channels must exist before any notification is posted, including the foreground-service
        // notification, which may be posted from a boot receiver before any UI has run.
        NotificationChannels.ensureCreated(this)
        DataMaintenanceWorker.schedule(this)
    }
}
