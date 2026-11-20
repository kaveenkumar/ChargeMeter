package com.chargemeter.app.ui.aod

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.chargemeter.app.R
import com.chargemeter.app.notification.NotificationChannels
import com.chargemeter.app.notification.NotificationIds
import com.chargemeter.app.ui.overlay.OverlayService

/**
 * Gets the always-on readout on screen when the charger is plugged in, from the background.
 *
 * ### Why this class exists at all
 *
 * `startActivity` from a manifest [android.content.BroadcastReceiver] has been blocked since API 29
 * by the background-activity-launch (BAL) rules, and the failure mode is the worst possible one: the
 * call returns normally, logs a line to the system log, and *nothing happens*. No exception, so
 * `runCatching { ... }.onFailure { ... }` never fires and the app cannot even tell the user it was
 * refused. Declaring `showWhenLocked`/`turnScreenOn` on the activity does not grant an exemption --
 * those govern how a window behaves once it exists, not permission to create one.
 *
 * ### The two routes that actually work
 *
 * There is no way to bypass BAL, so this picks whichever documented exemption the user has granted:
 *
 *  - [Route.DIRECT] -- **SYSTEM_ALERT_WINDOW granted.** An app the user has allowed to draw over
 *    other apps is exempt from BAL and may start an activity from anywhere. This is the route every
 *    third-party app with a working "open on charge" feature is using, and it is why the same feature
 *    appears to work in one app and not another on the same phone: the difference is a granted
 *    permission, not a cleverer API.
 *  - [Route.FULL_SCREEN_INTENT] -- **a full-screen-intent notification.** A high-importance
 *    notification carrying [NotificationCompat.Builder.setFullScreenIntent] is launched by the system
 *    on the app's behalf, so BAL never applies. On a locked or dark screen it opens the activity
 *    directly; when the device is unlocked and in use the platform deliberately degrades it to a
 *    heads-up notification instead, which is the correct behaviour -- nobody wants a nightstand clock
 *    hijacking the screen mid-task, and one tap gets there.
 *
 * Android 14 gated full-screen intents behind a per-app grant
 * ([NotificationManager.canUseFullScreenIntent]) precisely because they were abused, so on API 34+
 * that route is only offered once the user has allowed it.
 *
 * If neither is available the answer is [Route.BLOCKED], returned rather than silently swallowed, so
 * settings can tell the user exactly which permission would fix it instead of leaving them with a
 * toggle that does nothing.
 */
object AodLauncher {

    /** How -- or whether -- the readout can be brought up without a user gesture. */
    enum class Route {
        /** Started directly; the overlay permission exempts the app from BAL. */
        DIRECT,

        /** Handed to the system as a full-screen-intent notification. */
        FULL_SCREEN_INTENT,

        /** No exemption available. Nothing was shown, and the caller should say so. */
        BLOCKED,
        ;

        val canLaunch: Boolean get() = this != BLOCKED
    }

    /**
     * Which route a background launch would take right now, without launching anything.
     *
     * Cheap enough to call from a settings refresh: two permission lookups and no I/O. Recomputed on
     * every call rather than cached, because both grants can change while the app is running.
     */
    fun route(context: Context): Route = resolveRoute(
        sdkInt = Build.VERSION.SDK_INT,
        overlayGranted = canDrawOverlays(context),
        fullScreenIntentAllowed = canUseFullScreenIntent(context),
    )

    /**
     * The decision itself, with the platform lookups already done.
     *
     * Split out because the choice is the part with rules worth pinning down, and it is untestable
     * while entangled with a [Context]: every branch depends on a permission grant that cannot be
     * faked in a unit test. Ordering matters -- the direct route is strictly better than the
     * notification, which the platform is free to degrade to a heads-up.
     */
    internal fun resolveRoute(
        sdkInt: Int,
        overlayGranted: Boolean,
        fullScreenIntentAllowed: Boolean,
    ): Route = when {
        // Below API 29 there is no BAL to work around, so the direct start genuinely works.
        sdkInt < Build.VERSION_CODES.Q -> Route.DIRECT
        overlayGranted -> Route.DIRECT
        fullScreenIntentAllowed -> Route.FULL_SCREEN_INTENT
        else -> Route.BLOCKED
    }

    /**
     * Brings up the readout by the best route available, returning the one taken.
     *
     * The return value is the whole point: a caller that logs [Route.BLOCKED] has diagnosed a real
     * user-visible failure, where the previous `runCatching { startActivity(...) }` reported success
     * for a launch that never happened.
     */
    fun launch(context: Context): Route {
        val route = route(context)
        when (route) {
            Route.DIRECT -> runCatching { AlwaysOnActivity.launch(context) }
                .onFailure { return Route.BLOCKED }

            Route.FULL_SCREEN_INTENT -> if (!postFullScreenIntent(context)) return Route.BLOCKED

            Route.BLOCKED -> Unit
        }
        return route
    }

    /**
     * True if the overlay grant is held, which is the exemption that makes [Route.DIRECT] legal.
     *
     * Delegated rather than re-checked: the overlay feature already owns this question, and two
     * copies of a permission check are two things to keep in step.
     */
    fun canDrawOverlays(context: Context): Boolean = OverlayService.canDrawOverlays(context)

    /**
     * True if a full-screen intent would actually be honoured.
     *
     * Two gates, both required. Notifications must not be blocked -- a full-screen intent is
     * delivered *as* a notification, so a muted app has no route at all -- and on API 34+ the
     * per-app full-screen-intent grant must be held. Below 34 the permission is install-time and
     * always granted.
     */
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (!NotificationChannels.areNotificationsEnabled(context)) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { manager.canUseFullScreenIntent() }.getOrDefault(false)
    }

    /**
     * Settings intent for the API 34+ full-screen-intent grant, or null where the concept does not
     * exist (below 34 it is install-time, so there is no screen to send anyone to).
     */
    fun fullScreenIntentSettingsIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return Intent(
            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
            android.net.Uri.parse("package:${context.packageName}"),
        )
    }

    /**
     * Clears the launcher notification.
     *
     * Called from [AlwaysOnActivity] once the readout is actually up. A full-screen intent that the
     * platform chose to degrade to a heads-up leaves the notification sitting in the shade after the
     * user taps it, and a stale "tap to open" entry for a screen already in front of them is litter.
     */
    fun dismissLaunchNotification(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NotificationIds.AOD_LAUNCH)
        }
    }

    private fun postFullScreenIntent(context: Context): Boolean {
        val fullScreenIntent = PendingIntent.getActivity(
            context,
            NotificationIds.AOD_LAUNCH,
            Intent(context, AlwaysOnActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, NotificationChannels.AOD_LAUNCH)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(context.getString(R.string.aod_launch_title))
            .setContentText(context.getString(R.string.aod_launch_text))
            // Same PendingIntent for both: tapping the degraded heads-up should do exactly what the
            // full-screen launch would have done.
            .setContentIntent(fullScreenIntent)
            .setFullScreenIntent(fullScreenIntent, true)
            // CATEGORY_ALARM, not a made-up category: it is what the platform matches when deciding
            // whether a full-screen intent is allowed to take over the screen.
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            // No sound or vibration. This fires every time a charger is plugged in, at night, next to
            // someone asleep. It is a screen, not an alarm.
            .setSilent(true)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(NotificationIds.AOD_LAUNCH, notification)
            true
        }.getOrDefault(false)
    }
}
