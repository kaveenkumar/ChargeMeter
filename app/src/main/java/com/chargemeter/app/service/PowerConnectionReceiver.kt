package com.chargemeter.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.domain.repository.BatteryRepository
import com.chargemeter.app.notification.AlertManager
import com.chargemeter.app.ui.aod.AodLauncher
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Reacts to power connect/disconnect, and to boot completion.
 *
 * ACTION_POWER_CONNECTED and ACTION_POWER_DISCONNECTED are among the few implicit broadcasts still
 * deliverable to manifest-declared receivers on modern Android, which makes them the right hook
 * for waking the service when charging starts even if the app has never been opened this session.
 *
 * The receiver does as little as possible itself: [onReceive] runs on the main thread with a short
 * budget (~10 s) before an ANR, and the process may be killed the moment it returns. So it starts
 * the service, hands off, and uses [goAsync] for the small amount of settings I/O it genuinely
 * needs.
 */
@AndroidEntryPoint
class PowerConnectionReceiver : BroadcastReceiver() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var repository: BatteryRepository
    @Inject lateinit var alertManager: AlertManager

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> handlePowerConnected(context)
            Intent.ACTION_POWER_DISCONNECTED -> handlePowerDisconnected(context)
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
            -> handleBootCompleted(context)
        }
    }

    private fun handlePowerConnected(context: Context) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = settingsRepository.current()
                alertManager.resetSessionLatches()

                if (settings.monitoringEnabled) {
                    MonitoringService.start(context)
                }

                val snapshot = repository.oneShotSnapshot()
                snapshot?.let { alertManager.notifyPowerEvent(true, it.levelPct, settings) }

                // Background activity launches are blocked from a receiver on API 29+, and blocked
                // *silently* -- startActivity returns normally and nothing appears. So this goes
                // through AodLauncher, which picks whichever documented exemption the user has
                // granted and reports back which one it used. See AodLauncher for the full
                // reasoning; the important part here is that BLOCKED is a real answer we can log
                // rather than a success we imagined.
                if (settings.aodEnabled && settings.aodAutoLaunch) {
                    when (val route = AodLauncher.launch(context)) {
                        AodLauncher.Route.BLOCKED -> Log.i(
                            TAG,
                            "AOD auto-launch blocked: no BAL exemption granted (overlay or " +
                                "full-screen-intent permission required)",
                        )

                        else -> Log.d(TAG, "AOD auto-launch via $route")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Power-connected handling failed", t)
            } finally {
                // Must always run, or the system holds the process alive until it times out.
                pendingResult.finish()
            }
        }
    }

    private fun handlePowerDisconnected(context: Context) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = settingsRepository.current()
                val snapshot = repository.oneShotSnapshot()
                snapshot?.let { alertManager.notifyPowerEvent(false, it.levelPct, settings) }
                // The AOD closes itself on unplug by observing the snapshot stream; nothing to do
                // here. The service keeps running (it backs off to the idle interval) so discharge
                // telemetry continues, which is what makes drain analysis possible.
            } catch (t: Throwable) {
                Log.w(TAG, "Power-disconnected handling failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    /**
     * Restarts monitoring after a reboot, but only if the user had it enabled. Starting a
     * foreground service unbidden on boot would be both rude and a policy problem.
     */
    private fun handleBootCompleted(context: Context) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (settingsRepository.current().monitoringEnabled) {
                    MonitoringService.start(context)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Boot handling failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val TAG = "PowerReceiver"

        /**
         * A non-standard boot broadcast used by several OEM "quick boot"/fast-shutdown
         * implementations, which skip ACTION_BOOT_COMPLETED entirely. Harmless where unused.
         */
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}
