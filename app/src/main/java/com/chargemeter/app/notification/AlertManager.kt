package com.chargemeter.app.notification

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.chargemeter.app.MainActivity
import com.chargemeter.app.R
import com.chargemeter.app.data.settings.AppSettings
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.util.formatTemperature
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decides when to fire user-facing alerts, and holds the hysteresis state that keeps them from
 * becoming spam.
 *
 * The hard problem here is not sending a notification; it is *not* re-sending it. Every threshold
 * in this class is latched: once an alert fires it will not fire again until the underlying value
 * has moved back across a reset boundary. Without that, a battery hovering at exactly the
 * overheat threshold would notify on every single 2-second sample.
 *
 * All state is in memory. A process restart may therefore re-fire one alert, which is a far better
 * failure mode than persisting latch state and risking a *suppressed* overheat warning.
 */
@Singleton
class AlertManager @Inject constructor(
    private val context: Context,
) {

    private var targetAlertFired = false
    private var overheatAlertFired = false
    private var lowBatteryAlertFired = false
    private var lastUnplugReminderTs = 0L

    /**
     * Evaluates all alert rules against a snapshot and posts whatever is due.
     * No-ops entirely if the notification permission is missing.
     */
    fun evaluate(snapshot: BatterySnapshot, settings: AppSettings) {
        if (!hasNotificationPermission()) return

        evaluateTargetCharge(snapshot, settings)
        evaluateOverheat(snapshot, settings)
        evaluateLowBattery(snapshot, settings)
        evaluateUnplugReminder(snapshot, settings)
    }

    private fun evaluateTargetCharge(snapshot: BatterySnapshot, settings: AppSettings) {
        if (!settings.alertOnTargetReached) return
        val target = settings.targetChargePct

        if (snapshot.isPlugged && snapshot.levelPct >= target) {
            if (!targetAlertFired) {
                targetAlertFired = true
                notify(
                    id = NotificationIds.CHARGE_COMPLETE,
                    channel = NotificationChannels.CHARGE_COMPLETE,
                    title = context.getString(R.string.alert_target_title, target),
                    text = if (target >= 100) {
                        context.getString(R.string.alert_target_text_full)
                    } else {
                        context.getString(R.string.alert_target_text, target)
                    },
                )
            }
        } else if (snapshot.levelPct < target - TARGET_RESET_MARGIN_PCT || !snapshot.isPlugged) {
            // Re-arm once we drop clear of the target, or on unplug.
            targetAlertFired = false
        }
    }

    private fun evaluateOverheat(snapshot: BatterySnapshot, settings: AppSettings) {
        if (!settings.alertOnOverheat) return
        val temp = snapshot.temperatureC ?: return
        val threshold = settings.overheatThresholdC

        if (temp >= threshold) {
            if (!overheatAlertFired) {
                overheatAlertFired = true
                val display = formatTemperature(temp, settings.temperatureUnit)
                notify(
                    id = NotificationIds.OVERHEAT,
                    channel = NotificationChannels.OVERHEAT,
                    title = context.getString(R.string.alert_overheat_title),
                    text = context.getString(R.string.alert_overheat_text, display),
                    highPriority = true,
                )
            }
        } else if (temp <= threshold - OVERHEAT_RESET_MARGIN_C) {
            // A full 2 C of hysteresis: battery temperature oscillates by tenths of a degree
            // sample to sample, so a tight reset band would re-trigger constantly.
            overheatAlertFired = false
        }
    }

    private fun evaluateLowBattery(snapshot: BatterySnapshot, settings: AppSettings) {
        if (!settings.alertOnLowBattery) return
        val threshold = settings.lowBatteryThresholdPct

        if (!snapshot.isPlugged && snapshot.levelPct <= threshold) {
            if (!lowBatteryAlertFired) {
                lowBatteryAlertFired = true
                notify(
                    id = NotificationIds.LOW_BATTERY,
                    channel = NotificationChannels.LOW_BATTERY,
                    title = context.getString(R.string.alert_low_battery_title),
                    text = context.getString(R.string.alert_low_battery_text, snapshot.levelPct),
                )
            }
        } else if (snapshot.levelPct > threshold + LOW_BATTERY_RESET_MARGIN_PCT || snapshot.isPlugged) {
            lowBatteryAlertFired = false
        }
    }

    /**
     * Nags -- gently, and on a cooldown -- while charging continues past the target. Distinct from
     * the target alert: that one fires once on arrival, this one is a recurring reminder for
     * someone who wants to actually unplug.
     */
    private fun evaluateUnplugReminder(snapshot: BatterySnapshot, settings: AppSettings) {
        if (!settings.unplugReminder) return
        if (!snapshot.isPlugged || snapshot.levelPct < settings.targetChargePct) {
            lastUnplugReminderTs = 0L
            cancel(NotificationIds.UNPLUG_REMINDER)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastUnplugReminderTs < UNPLUG_REMINDER_COOLDOWN_MS) return
        lastUnplugReminderTs = now
        notify(
            id = NotificationIds.UNPLUG_REMINDER,
            channel = NotificationChannels.POWER_EVENTS,
            title = context.getString(R.string.alert_unplug_title),
            text = context.getString(R.string.alert_unplug_text, snapshot.levelPct),
        )
    }

    /** Plug/unplug chime, fired from the power receiver rather than the sampling loop. */
    fun notifyPowerEvent(connected: Boolean, levelPct: Int, settings: AppSettings) {
        if (!settings.plugChime) return
        if (!hasNotificationPermission()) return
        notify(
            id = NotificationIds.POWER_EVENT,
            channel = NotificationChannels.POWER_EVENTS,
            title = context.getString(
                if (connected) R.string.alert_connected_title else R.string.alert_disconnected_title
            ),
            text = context.getString(R.string.alert_power_event_text, levelPct),
            autoCancel = true,
        )
    }

    /** Clears latches so a new charging session starts with a clean slate. */
    fun resetSessionLatches() {
        targetAlertFired = false
        overheatAlertFired = false
        lastUnplugReminderTs = 0L
        cancel(NotificationIds.UNPLUG_REMINDER)
    }

    private fun notify(
        id: Int,
        channel: String,
        title: String,
        text: String,
        highPriority: Boolean = false,
        autoCancel: Boolean = true,
    ) {
        val contentIntent = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(autoCancel)
            .setPriority(if (highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (highPriority) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .build()

        // Guarded: the permission can be revoked between our check and this call.
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    private fun cancel(id: Int) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(id)
        }
    }

    /**
     * POST_NOTIFICATIONS is only a runtime permission on API 33+. Below that, the ability to post
     * is governed by the user's per-app notification toggle, which we honour too.
     */
    private fun hasNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationChannels.areNotificationsEnabled(context)
        }

    private companion object {
        const val TARGET_RESET_MARGIN_PCT = 2
        const val OVERHEAT_RESET_MARGIN_C = 2f
        const val LOW_BATTERY_RESET_MARGIN_PCT = 3

        /** 15 minutes between unplug nags. Frequent enough to matter, rare enough to tolerate. */
        const val UNPLUG_REMINDER_COOLDOWN_MS = 15 * 60 * 1000L
    }
}

/** Temperature display helper shared with the UI layer. */
internal fun tempUnitSuffix(unit: TemperatureUnit): String =
    if (unit == TemperatureUnit.CELSIUS) "°C" else "°F"
