package com.chargemeter.app.ui.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint

/**
 * Full-screen nightstand readout, shown while charging.
 *
 * IMPORTANT SCOPE NOTE: this is an app-level screen, not a replacement for the OEM's native
 * always-on display. No third-party app can hook the panel's low-power AOD mode -- that is
 * privileged firmware/system functionality. What this does instead is hold the screen on at a very
 * low brightness with a true-black, drifting layout, which is the closest an app can get.
 *
 * Why an Activity and not only the overlay service: an Activity can legitimately keep the screen on
 * and show over the lock screen, which an overlay window cannot. The overlay
 * ([com.chargemeter.app.ui.overlay.OverlayService]) exists for the different use case of watching
 * the current while using other apps.
 *
 * Screen-on is a window flag (FLAG_KEEP_SCREEN_ON), never a wake lock: the flag is scoped to window
 * visibility, so it cannot leak and hold the display on after this screen goes away, which is the
 * classic way an app like this ends up draining the battery it claims to measure.
 */
@AndroidEntryPoint
class AlwaysOnActivity : ComponentActivity() {

    private val viewModel: AlwaysOnViewModel by viewModels()

    /**
     * Dismisses the readout when the user unlocks the device.
     *
     * ACTION_USER_PRESENT fires only on keyguard dismissal, so a readout opened by hand on an
     * already-unlocked phone is unaffected. Without this, a showWhenLocked activity survives the
     * unlock and the user lands on a nightstand clock instead of their launcher -- unlocking the
     * phone is as clear a "I am done with this screen" signal as the unplug the ViewModel already
     * watches for. The reference implementations finish here too.
     */
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureWindow()

        // Registered for the activity's whole lifetime rather than start/stop: the unlock can
        // happen while another showWhenLocked surface briefly covers us, and missing it would
        // leave this instance parked behind the launcher.
        registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT))

        // If we got here via the full-screen-intent fallback, the notification that carried us has
        // done its job. Leaving a "tap to open" entry in the shade for a screen already in front of
        // the user is litter, and it is worse on the degraded path where they tapped it themselves.
        AodLauncher.dismissLaunchNotification(this)

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            // Brightness is applied as a side effect keyed on the value, so dragging the slider in
            // settings does not re-apply window attributes on every unrelated recomposition.
            LaunchedEffect(state.brightness) { applyBrightness(state.brightness) }

            // Auto-dismiss on unplug. The ViewModel only sets this once it has actually observed a
            // plugged snapshot, so opening this screen manually while on battery does not
            // immediately close it again.
            LaunchedEffect(state.shouldClose) { if (state.shouldClose) finish() }

            AlwaysOnScreen(state = state, onExit = { finish() })
        }
    }

    private fun configureWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }

        // Edge-to-edge with the bars hidden: any lit pixel is wasted power on an OLED panel, and a
        // status bar full of icons defeats the point of a dark readout. Swipe still reveals them.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /**
     * Window-local brightness override. Floored just above zero: a literal 0f is legal but on some
     * panels is indistinguishable from off, which reads as a crash to the user.
     */
    private fun applyBrightness(brightness: Float) {
        window.attributes = window.attributes.apply {
            screenBrightness = brightness.coerceIn(MIN_BRIGHTNESS, 1f)
        }
    }

    override fun onStart() {
        super.onStart()
        isShowing = true
    }

    override fun onStop() {
        super.onStop()
        isShowing = false
    }

    override fun onPause() {
        super.onPause()
        // Belt and braces: the flag is already scoped to the window, but clearing it on pause means
        // a backgrounded-but-not-destroyed instance cannot contribute to keeping the screen awake.
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(unlockReceiver) }
        super.onDestroy()
    }

    companion object {
        private const val MIN_BRIGHTNESS = 0.01f

        /**
         * True while an instance is started (visible or behind another window in the started
         * state). Read by the monitoring service's screen-off trigger so a display that blinks off
         * underneath an already-open readout is not treated as a fresh reason to launch one --
         * harmless on the direct route, but on the full-screen-intent route every spurious relaunch
         * posts a fresh notification.
         *
         * A static flag rather than a bound service or a flow on purpose: the reader is a broadcast
         * branch that must decide synchronously, the writer is lifecycle-serial, and the worst
         * failure mode of staleness (process death wiped it) fails towards launching, which the
         * singleTask launch mode absorbs.
         */
        @Volatile
        var isShowing: Boolean = false
            private set

        /**
         * Launches the readout. NEW_TASK is required because callers include a BroadcastReceiver
         * (power-connected) which has no activity context of its own; SINGLE_TOP plus the manifest's
         * singleTask launch mode means repeated plug events reuse the existing instance.
         *
         * Only safe to call directly from the foreground, or with a background-activity-launch
         * exemption in hand. From the background without one the platform refuses *silently* -- no
         * exception, no window -- so anything not driven by a user gesture must go through
         * [AodLauncher] instead, which checks first and reports what it actually managed to do.
         */
        fun launch(context: Context) {
            val intent = Intent(context, AlwaysOnActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(intent)
        }
    }
}
