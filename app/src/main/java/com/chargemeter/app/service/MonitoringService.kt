package com.chargemeter.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.chargemeter.app.MainActivity
import com.chargemeter.app.R
import com.chargemeter.app.data.settings.AppSettings
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.repository.BatteryRepository
import com.chargemeter.app.domain.session.ChargingSessionTracker
import com.chargemeter.app.notification.AlertManager
import com.chargemeter.app.notification.NotificationChannels
import com.chargemeter.app.notification.NotificationIds
import com.chargemeter.app.ui.aod.AlwaysOnActivity
import com.chargemeter.app.ui.aod.AodAutoTrigger
import com.chargemeter.app.ui.aod.AodLauncher
import com.chargemeter.app.util.formatCurrent
import com.chargemeter.app.util.formatPower
import com.chargemeter.app.util.formatTemperature
import com.chargemeter.app.widget.WidgetUpdater
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import javax.inject.Inject

/**
 * The foreground service that does the actual sampling.
 *
 * Design notes that matter more than the code:
 *
 * **Why a foreground service at all.** Live current readings require polling a sysfs-backed
 * property; there is no callback API. Background execution limits (API 26+) and Doze would
 * throttle any other mechanism into uselessness, and a persistent notification is the honest
 * trade: the user can see exactly when we are sampling.
 *
 * **Foreground service type.** Declared `specialUse` with an explicit justification in the
 * manifest. This is the correct classification under current policy: continuous battery telemetry
 * is not `connectedDevice` (no external device), not `dataSync`, and not any other defined type.
 *
 * **Self-drain.** The single largest cost is the sampling interval, so the interval adapts: the
 * charging cadence (default 1 s) applies only while on external power, where the charger supplies power, although CPU activity still consumes energy and creates heat. Unplugged, we back off hard, to a default of 60 s.
 *
 * The gap between those two figures is deliberate and is not a compromise waiting to be split. This
 * loop is the *logging* path, not the display path: the always-on readout runs its own poller and
 * projects between reads, and the in-app dashboard is only on screen while the app is in the
 * foreground. So a coarse idle cadence costs resolution in a discharge curve that takes hours to draw
 * and costs the user nothing they can see, which is the correct side to be wrong on when the sample is
 * paid for by the battery being sampled.
 *
 * The wake lock is the load-bearing part of the trade, in both directions. It is held *only* while
 * charging, because a battery monitor that keeps the CPU awake to watch the battery drain is
 * self-defeating -- but it also means the on-battery interval is a *ceiling* rather than a promise:
 * with nothing holding the CPU up, the loop advances only while the device is already awake, so a
 * dozing phone is not woken to be measured. A user who raises the idle cadence in Settings is
 * therefore buying less than the number suggests, which is the safe direction for that surprise.
 *
 * **Notification update rate.** Throttled independently of sampling: rebuilding and posting a
 * notification is a Binder round trip to the system UI, so doing it once a second would cost more
 * than the sampling itself.
 */
@AndroidEntryPoint
class MonitoringService : LifecycleService() {

    @Inject lateinit var repository: BatteryRepository
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var sessionTracker: ChargingSessionTracker
    @Inject lateinit var alertManager: AlertManager
    @Inject lateinit var widgetUpdater: WidgetUpdater

    private var samplingJob: Job? = null
    private var stopping = false

    private var wakeLock: PowerManager.WakeLock? = null

    /** Monotonic time the wake lock was last (re)armed, so it can be renewed before it expires. */
    private var wakeLockArmedAtMs: Long = 0L

    /** Drives the data source's poll rate; updated as charge state and settings change. */
    private val intervalFlow = MutableStateFlow(SettingsRepository.DEFAULT_IDLE_INTERVAL_MS)

    private var lastNotificationUpdateMs = 0L
    private var screenOn = true
    private var currentSettings: AppSettings? = null

    /** True once the content-free notification has been posted, so it is not re-posted every tick. */
    private var minimalNotificationPosted = false

    /**
     * Screen state is tracked by broadcast rather than polled, so each persisted sample can be
     * attributed to screen-on or screen-off drain. These two actions cannot be declared in the
     * manifest and must be registered at runtime.
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> screenOn = true
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    maybeLaunchAodOnScreenOff()
                }
            }
        }
    }

    /**
     * The screen-off half of AOD auto-launch.
     *
     * The plug-in half lives in [PowerConnectionReceiver], and by itself it misses the moment that
     * matters most: plugging in while *using* the phone. At that instant the direct route would
     * interrupt the user and the full-screen-intent route deliberately degrades to a heads-up, so
     * nothing opens -- correctly. The readout is actually wanted a few minutes later, when the
     * phone is put down and the screen goes dark while still on the charger. That event is only
     * observable here: ACTION_SCREEN_OFF cannot be declared in a manifest receiver, so this trigger
     * exists exactly as long as monitoring does, which is the same contract the reference apps
     * have -- their charging screen rides on their foreground service too.
     *
     * Launch, not decision, is the only thing done here; the decision is [AodAutoTrigger], where it
     * can be tested. The snapshot read is the repository's hot state rather than a fresh poll: this
     * runs on the main thread inside a broadcast, and the service's own sampling keeps that state
     * no staler than one interval.
     */
    private fun maybeLaunchAodOnScreenOff() {
        val settings = currentSettings ?: return
        val shouldLaunch = AodAutoTrigger.shouldLaunchOnScreenOff(
            plugged = repository.latest.value.isPlugged,
            aodEnabled = settings.aodEnabled,
            autoLaunchEnabled = settings.aodAutoLaunch,
            alreadyShowing = AlwaysOnActivity.isShowing,
        )
        if (!shouldLaunch) return

        when (val route = AodLauncher.launch(this)) {
            AodLauncher.Route.BLOCKED -> Log.i(
                TAG,
                "AOD screen-off launch blocked: no BAL exemption granted (overlay or " +
                    "full-screen-intent permission required)",
            )

            else -> Log.d(TAG, "AOD screen-off launch via $route")
        }
    }

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.ensureCreated(this)

        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        screenOn = powerManager?.isInteractive ?: true

        registerReceiver(
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
        )

        // Promote to foreground immediately. The platform kills a service that has not called
        // startForeground within ~5 s of being started this way, so this must not wait on any
        // suspending work such as reading settings.
        startForegroundCompat(buildNotification(BatterySnapshot.Unknown, null))

        lifecycleScope.launch { repository.refreshCalibration() }
        observeSettings()
        startSampling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopMonitoring()
            return START_NOT_STICKY
        }
        // START_STICKY: if the system reclaims us under memory pressure we want to come back,
        // since the user explicitly asked for continuous monitoring.
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    private fun observeSettings() {
        lifecycleScope.launch {
            settingsRepository.settings.collect { settings ->
                currentSettings = settings
                // Recompute the interval on every settings change so a slider drag takes effect
                // without a service restart.
                applyInterval(repository.latest.value, settings)
            }
        }
    }

    private fun startSampling() {
        samplingJob = lifecycleScope.launch {
            sessionTracker.onServiceStarting()
            repository.snapshotStream(intervalFlow).collect { snapshot ->
                val settings = currentSettings ?: settingsRepository.current().also { currentSettings = it }

                repository.publish(snapshot)
                applyInterval(snapshot, settings)
                updateWakeLock(snapshot)

                // Session tracking and alerting both need every sample, not a throttled subset:
                // the tracker's integration accuracy depends on sample density, and a missed
                // sample could be the one that crossed a threshold.
                sessionTracker.onSnapshot(snapshot, screenOn)
                alertManager.evaluate(snapshot, settings)

                maybeUpdateNotification(snapshot, settings)
                widgetUpdater.requestUpdate(snapshot)
            }
        }
    }

    /**
     * Picks the sampling cadence from the charge state. Plugged in, we sample fast because the
     * data is changing and external power is available; on battery, we back off hard.
     */
    private fun applyInterval(snapshot: BatterySnapshot, settings: AppSettings) {
        intervalFlow.value = settings.intervalFor(snapshot.isPlugged)
    }

    /**
     * Holds a partial wake lock only while plugged in.
     *
     * Rationale: while charging, the device may sleep between our samples and we would miss the
     * shape of the charge curve entirely -- the exact data the app exists to collect -- and the
     * CPU cost is borne by the charger, not the battery. On battery, the opposite is true, so no
     * lock is taken and the sampling loop simply proceeds whenever the device happens to be awake.
     */
    private fun updateWakeLock(snapshot: BatterySnapshot) {
        if (!snapshot.isPlugged) {
            releaseWakeLock()
            return
        }
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
        }.also {
            wakeLock = it
            Log.d(TAG, "Wake lock created (charging)")
        }

        // Re-arm before the bounded lock can lapse, not only once it already has. The old code
        // re-acquired solely when `isHeld` was false, but observing that requires a sample, and the
        // loop only advances while the CPU is awake -- which is the very thing the lock keeps true.
        // If the 10-minute lock expired overnight the device could doze, the delay()-based loop
        // would stall, and the charge curve the app exists to record would be lost to the
        // accumulator's 2-minute gap guard. The plugged sampling interval is capped at 5 minutes, so
        // re-arming whenever half the timeout has elapsed always beats expiry, while the bound still
        // caps a leak after an unexpected stop.
        val now = SystemClock.elapsedRealtime()
        if (!lock.isHeld || now - wakeLockArmedAtMs >= WAKE_LOCK_RENEW_MS) {
            runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
            wakeLockArmedAtMs = now
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) runCatching { lock.release() }
        }
        wakeLock = null
    }

    /**
     * Throttles notification updates. Charging gets a faster refresh than idle because the numbers
     * are actually moving, but both are far slower than the sampling rate.
     */
    private fun maybeUpdateNotification(snapshot: BatterySnapshot, settings: AppSettings) {
        if (!settings.persistentNotification) {
            // The service must keep a foreground notification to exist at all, so "off" means a
            // minimal, content-free one rather than none. Post it once and stop: without this the
            // shade sat on the "Starting monitoring..." placeholder from onCreate forever, because
            // the old early-return never replaced it. Re-posting every tick would be a needless
            // Binder round trip, so a flag makes it a one-shot.
            if (!minimalNotificationPosted) {
                minimalNotificationPosted = NotificationChannels.post(
                    this, NotificationIds.ONGOING, buildMinimalNotification(),
                )
            }
            return
        }
        // The user turned the detailed notification back on: allow the minimal one to be replaced.
        minimalNotificationPosted = false
        val now = System.currentTimeMillis()
        val throttle = if (snapshot.isPlugged) NOTIFICATION_THROTTLE_CHARGING_MS else NOTIFICATION_THROTTLE_IDLE_MS
        if (now - lastNotificationUpdateMs < throttle) return
        lastNotificationUpdateMs = now

        NotificationChannels.post(this, NotificationIds.ONGOING, buildNotification(snapshot, settings))
    }

    private fun buildNotification(snapshot: BatterySnapshot, settings: AppSettings?): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MonitoringService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title: String
        val text: String
        if (snapshot.timestamp == 0L) {
            title = getString(R.string.notification_starting_title)
            text = getString(R.string.notification_starting_text)
        } else {
            val unit = settings?.temperatureUnit ?: com.chargemeter.app.data.settings.TemperatureUnit.CELSIUS
            title = getString(
                R.string.notification_title_format,
                snapshot.levelPct,
                statusLabel(snapshot),
            )
            // Only include fields the device actually reports, so a phone without a current sensor
            // shows a shorter line rather than a row of em-dashes.
            text = listOfNotNull(
                snapshot.currentMa?.let { formatCurrent(it) },
                snapshot.powerW?.let { formatPower(it) },
                snapshot.temperatureC?.let { formatTemperature(it, unit) },
            ).joinToString("  •  ").ifEmpty { getString(R.string.notification_no_detail) }
        }

        return NotificationCompat.Builder(this, NotificationChannels.ONGOING)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.action_stop_monitoring), stopIntent)
            .build()
    }

    /**
     * The content-free notification shown when the user has turned the detailed one off. It carries
     * no live readings -- that is the point of the setting -- but a foreground service must show
     * *something*, so this is the app name, an open action, and nothing that changes. Deliberately
     * has no Stop action: monitoring is stopped from in-app, and an alarm-free minimal chip should
     * not invite an accidental tap that kills logging.
     */
    private fun buildMinimalNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, NotificationChannels.ONGOING)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(getString(R.string.app_name))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun statusLabel(snapshot: BatterySnapshot): String = getString(
        when {
            snapshot.isCharging && snapshot.isPlugged -> R.string.status_charging
            snapshot.isPlugged -> R.string.status_plugged_not_charging
            else -> R.string.status_discharging
        }
    )

    /**
     * startForeground with the declared type where the platform requires it.
     *
     * API 34+ mandates a type that matches the manifest; API 29-33 accept the two-arg form. The
     * call is guarded because the platform throws (rather than returning an error) when a
     * foreground service start is disallowed -- for example if the app was moved to the background
     * before this ran -- and crashing the process is a strictly worse outcome than stopping.
     */
    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationIds.ONGOING,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NotificationIds.ONGOING, notification)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground rejected; stopping service", t)
            stopSelf()
        }
    }

    private fun stopMonitoring() {
        if (stopping) return
        stopping = true
        lifecycleScope.launch {
            samplingJob?.cancelAndJoin()
            settingsRepository.setMonitoringEnabled(false)
            sessionTracker.onServiceStopping()
            stopSelf()
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        runCatching { unregisterReceiver(screenReceiver) }
        // Deliberately not calling onServiceStopping() here: onDestroy may run after the process
        // is already being torn down, when a suspending database write cannot be relied on to
        // complete. Stale open sessions are instead closed by the maintenance worker and on the
        // next session open, both of which run in a context that can actually finish the write.
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MonitoringService"
        const val ACTION_STOP = "com.chargemeter.app.action.STOP_MONITORING"

        private const val WAKE_LOCK_TAG = "ChargeMeter:sampling"

        /**
         * 10 minutes. Long enough to cover a stretch of charging without churn, short enough that
         * a leaked lock cannot hold the CPU awake for long.
         */
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L

        /**
         * Re-arm the lock once half its timeout has elapsed. Half, not more, so that even at the
         * 5-minute maximum plugged sampling interval a renewal always lands before the 10-minute
         * bound expires -- the loop cannot outrun its own keep-alive.
         */
        private const val WAKE_LOCK_RENEW_MS = WAKE_LOCK_TIMEOUT_MS / 2

        private const val NOTIFICATION_THROTTLE_CHARGING_MS = 5_000L
        private const val NOTIFICATION_THROTTLE_IDLE_MS = 60_000L

        fun start(context: Context) {
            val intent = Intent(context, MonitoringService::class.java)
            // startForegroundService is required from the background on API 26+; it obliges us to
            // call startForeground promptly, which onCreate does.
            runCatching { context.startForegroundService(intent) }
                .onFailure { t ->
                    // On API 31+ this throws ForegroundServiceStartNotAllowedException when the call
                    // comes from the background with no exemption in hand -- which is exactly the
                    // charger-plugged-in-while-app-idle case, since ACTION_POWER_CONNECTED is not on
                    // the platform's FGS-start allowlist. The old code swallowed this and the whole
                    // charge went unlogged. We cannot force the start, but a notification the user
                    // taps is an allowed trigger, so we offer one rather than failing silently.
                    Log.w(TAG, "Foreground start refused; posting tap-to-start prompt", t)
                    postStartPrompt(context)
                }
        }

        /**
         * Fallback for a refused background start: a notification whose tap starts the service.
         *
         * A notification the user acts on grants a temporary allowance to start a foreground
         * service, so [PendingIntent.getForegroundService] here succeeds where the direct background
         * start could not. Best-effort: if notifications are blocked there is genuinely no route,
         * and the next time the app is opened, monitoring starts normally.
         */
        private fun postStartPrompt(context: Context) {
            NotificationChannels.ensureCreated(context)
            val tapToStart = PendingIntent.getForegroundService(
                context,
                NotificationIds.MONITORING_START,
                Intent(context, MonitoringService::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(context, NotificationChannels.POWER_EVENTS)
                .setSmallIcon(R.drawable.ic_stat_bolt)
                .setContentTitle(context.getString(R.string.monitoring_start_prompt_title))
                .setContentText(context.getString(R.string.monitoring_start_prompt_text))
                .setContentIntent(tapToStart)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            NotificationChannels.post(context, NotificationIds.MONITORING_START, notification)
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, MonitoringService::class.java).setAction(ACTION_STOP)
                )
            }
        }
    }
}
