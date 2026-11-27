package com.chargemeter.app.notification

import android.Manifest
import android.app.Notification
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.chargemeter.app.R

/**
 * Channel registration. One channel per alert kind, which is a deliberate design choice and not
 * bookkeeping: channels are the only surface where a user can independently silence "overheat"
 * while keeping "charge complete" audible, and importance/sound is per-channel and immutable
 * after creation. A single lumped channel would make those settings all-or-nothing.
 *
 * Creating an existing channel is a no-op apart from name/description refresh, so this is safe to
 * call on every process start.
 */
object NotificationChannels {

    /** Ongoing monitoring status. Deliberately silent and low importance. */
    const val ONGOING = "ongoing_monitoring"

    /** Target/full charge reached. */
    const val CHARGE_COMPLETE = "charge_complete"

    /** Temperature above the user's threshold; the only channel that defaults to high. */
    const val OVERHEAT = "overheat"

    const val LOW_BATTERY = "low_battery"

    /** Plug/unplug chime and unplug reminders. */
    const val POWER_EVENTS = "power_events"

    /**
     * Carries the always-on display's full-screen intent when the charger is connected.
     *
     * Separate from [POWER_EVENTS] for two hard reasons, not tidiness. A full-screen intent is only
     * honoured from a high-importance channel, and POWER_EVENTS is deliberately LOW; importance is
     * immutable after creation, so it could not be raised in place even if that were desirable. And
     * keeping them apart means a user who silences plug chimes does not also lose the nightstand
     * screen, which is a different feature with a different opt-in.
     */
    const val AOD_LAUNCH = "aod_launch"

    fun ensureCreated(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val channels = listOf(
            NotificationChannel(
                ONGOING,
                context.getString(R.string.channel_ongoing_name),
                // MIN keeps the persistent notification from ever making noise or peeking. It is
                // a status readout, not an alert.
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = context.getString(R.string.channel_ongoing_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            },
            NotificationChannel(
                CHARGE_COMPLETE,
                context.getString(R.string.channel_charge_complete_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.channel_charge_complete_desc)
                enableVibration(true)
            },
            NotificationChannel(
                OVERHEAT,
                context.getString(R.string.channel_overheat_name),
                // Thermal problems can damage the cell, so this one is allowed to interrupt.
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.channel_overheat_desc)
                enableVibration(true)
            },
            NotificationChannel(
                LOW_BATTERY,
                context.getString(R.string.channel_low_battery_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.channel_low_battery_desc)
                enableVibration(true)
            },
            NotificationChannel(
                AOD_LAUNCH,
                context.getString(R.string.channel_aod_launch_name),
                // HIGH is a technical requirement, not a judgement about urgency: the platform simply
                // ignores a full-screen intent posted on a lower-importance channel.
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.channel_aod_launch_desc)
                setShowBadge(false)
                // Silent by design. This fires whenever a charger is plugged in, which is usually at
                // night, next to someone asleep. The screen is the notification.
                enableVibration(false)
                setSound(null, null)
            },
            NotificationChannel(
                POWER_EVENTS,
                context.getString(R.string.channel_power_events_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.channel_power_events_desc)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannels(channels)
    }

    /** Optional notifications respect denial; foreground-service promotion remains separate. */
    fun post(context: Context, id: Int, notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return try {
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return false
            manager.notify(id, notification)
            true
        } catch (_: SecurityException) {
            false // Permission may have been revoked after the check.
        }
    }

    /** True if the user has not blocked notifications outright. */
    fun areNotificationsEnabled(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()
}

/** Stable notification ids, grouped here so they cannot collide. */
object NotificationIds {
    const val ONGOING = 1001
    const val CHARGE_COMPLETE = 1002
    const val OVERHEAT = 1003
    const val LOW_BATTERY = 1004
    const val UNPLUG_REMINDER = 1005
    const val POWER_EVENT = 1006
    const val AOD_LAUNCH = 1007

    /**
     * The overlay's foreground-service notification. Here rather than a private constant in the
     * service, because privacy is how the last collision happened: the overlay privately picked
     * 1007, AOD_LAUNCH later took the same value here, and the AOD's launch-notification cleanup
     * silently cancelled the overlay's foreground notification whenever the readout opened.
     */
    const val OVERLAY = 1008

    /**
     * Fallback prompt shown when the app wanted to start monitoring from the background (charger
     * plugged in) but the platform refused the foreground-service start. Tapping it is a user
     * action, which the platform does permit to start the service.
     */
    const val MONITORING_START = 1009
}
