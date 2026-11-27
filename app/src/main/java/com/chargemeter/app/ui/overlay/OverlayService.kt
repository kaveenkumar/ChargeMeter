package com.chargemeter.app.ui.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.chargemeter.app.MainActivity
import com.chargemeter.app.R
import com.chargemeter.app.data.settings.AppSettings
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.repository.BatteryRepository
import com.chargemeter.app.notification.NotificationChannels
import com.chargemeter.app.notification.NotificationIds
import com.chargemeter.app.util.formatCurrent
import com.chargemeter.app.util.formatPower
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The overlay path for the always-on readout: a small draggable panel drawn over other apps via
 * [WindowManager] with [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY].
 *
 * This is the *second* of the two always-on approaches, and the less reliable one. Documented
 * trade-offs versus [com.chargemeter.app.ui.aod.AlwaysOnActivity]:
 *  - It needs SYSTEM_ALERT_WINDOW, a special-access grant the user must approve in system settings.
 *    Play scrutinises apps that request it, so the feature is opt-in and off by default.
 *  - The platform hides overlays over some surfaces regardless of the grant: the system settings
 *    app, permission dialogs, and any window that sets HIDE_NON_SYSTEM_OVERLAY_WINDOWS. That is by
 *    design (tapjacking defence) and cannot be worked around.
 *  - It does *not* keep the screen on. An overlay is not a window with focus, so FLAG_KEEP_SCREEN_ON
 *    on it is unreliable across OEMs; the activity path is the one that pins the display.
 *
 * Neither path replaces the OEM's native low-power always-on display -- see the note in
 * AlwaysOnActivity.
 *
 * Built with Views rather than Compose deliberately: hosting a ComposeView in a WindowManager
 * overlay needs a manually-driven ViewTreeLifecycleOwner/SavedStateRegistryOwner, and for two lines
 * of text that machinery is pure liability.
 */
@AndroidEntryPoint
class OverlayService : LifecycleService() {

    @Inject lateinit var repository: BatteryRepository

    @Inject lateinit var settingsRepository: SettingsRepository

    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private var currentText: TextView? = null
    private var powerText: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    // Last accessibility text pushed to the panel. Guards against re-announcing an unchanged
    // readout to TalkBack on every sample tick (see render()).
    private var lastContentDescription: String? = null

    override fun onCreate() {
        super.onCreate()

        // Re-check the grant BEFORE going foreground, not just when the toggle was flipped: the user
        // may have revoked SYSTEM_ALERT_WINDOW in system settings since (or in the narrow race
        // between start()'s guard and this callback), and without it there is nothing to draw --
        // addView would throw. Bailing here avoids briefly posting then tearing down a foreground
        // notification for a service that has no reason to run.
        //
        // This ordering still honours the startForegroundService contract (API 26+: startForeground
        // must be called within ~5s or the platform throws ForegroundServiceDidNotStartInTimeException):
        // a service torn down via stopSelf() before that deadline has its pending foreground-timeout
        // message cancelled during teardown, so bailing here -- rather than posting a throwaway
        // notification purely to satisfy the timer -- does not crash.
        if (!canDrawOverlays(this)) {
            stopSelf()
            return
        }

        NotificationChannels.ensureCreated(this)
        startForegroundCompat()
        addOverlay()
        observe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Not sticky: an overlay reappearing on its own after a process kill would be startling,
        // and the monitoring service re-starts it on the next plug event anyway.
        return START_NOT_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addOverlay() {
        val wm = getSystemService(WindowManager::class.java) ?: run { stopSelf(); return }
        windowManager = wm

        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                // Translucent black: legible over both light and dark content without obscuring
                // much of what is underneath.
                setColor(Color.argb(190, 0, 0, 0))
            }
            contentDescription = getString(R.string.settings_overlay_enabled)
        }

        currentText = TextView(this).apply {
            setTextColor(ACCENT)
            textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        powerText = TextView(this).apply {
            setTextColor(SECONDARY)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        container.addView(currentText)
        container.addView(powerText)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            // NOT_FOCUSABLE so the overlay never steals keyboard focus or the back button from the
            // app underneath. NOT_TOUCH_MODAL so taps outside our bounds pass straight through --
            // without it the panel would swallow input across the whole screen.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(96)
        }
        layoutParams = params

        container.setOnTouchListener(DragListener(wm, container, params) { stopSelf() })

        runCatching { wm.addView(container, params) }
            .onFailure {
                // Grant revoked between the check and the call, or an OEM refusing the window type.
                stopSelf()
                return
            }
        rootView = container
    }

    private fun observe() {
        lifecycleScope.launch {
            combine(repository.latest, settingsRepository.settings) { snapshot, settings ->
                snapshot to settings
            }.collect { (snapshot, settings) ->
                if (!settings.overlayEnabled) {
                    stopSelf()
                    return@collect
                }
                render(snapshot, settings)
            }
        }
    }

    private fun render(snapshot: BatterySnapshot, settings: AppSettings) {
        val current = snapshot.currentMa
        currentText?.text = if (current != null) {
            formatCurrent(current)
        } else {
            // No current sensor: fall back to the level so the panel is never blank.
            "${snapshot.levelPct}%"
        }
        currentText?.setTextColor(
            when {
                current == null -> PRIMARY
                current > 0 -> ACCENT
                else -> DRAIN
            },
        )

        val power = snapshot.powerW
        powerText?.text = buildString {
            append("${snapshot.levelPct}%")
            if (power != null && abs(power) > 0.01f) {
                append("  ")
                append(formatPower(power))
            }
        }
        // Announce meaningful changes to TalkBack without spamming it every tick: setting
        // contentDescription fires an accessibility event, so only push it when the composed text
        // actually changed since the last sample rather than on every tick.
        val description = "${currentText?.text}  ${powerText?.text}"
        if (description != lastContentDescription) {
            rootView?.contentDescription = description
            lastContentDescription = description
        }
    }

    private fun startForegroundCompat() {
        val stopIntent = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification: Notification = NotificationCompat.Builder(this, NotificationChannels.ONGOING)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(getString(R.string.settings_overlay_enabled))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationIds.OVERLAY,
                    notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NotificationIds.OVERLAY, notification)
            }
        }.onFailure {
            // ForegroundServiceStartNotAllowedException on 12+ if we were started from the
            // background. Nothing to salvage: give up rather than leave a zombie service.
            stopSelf()
        }
    }

    override fun onDestroy() {
        rootView?.let { view ->
            // removeView throws if the view was never attached or already removed; both are
            // harmless here.
            runCatching { windowManager?.removeView(view) }
        }
        rootView = null
        currentText = null
        powerText = null
        windowManager = null
        super.onDestroy()
    }

    /** Drags the panel with the finger; a long press dismisses it. */
    private class DragListener(
        private val windowManager: WindowManager,
        private val view: View,
        private val params: WindowManager.LayoutParams,
        private val onDismiss: () -> Unit,
    ) : View.OnTouchListener {

        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var downTime = 0L
        private var moved = false

        override fun onTouch(v: View, event: MotionEvent): Boolean = when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                startX = params.x
                startY = params.y
                touchX = event.rawX
                touchY = event.rawY
                downTime = event.eventTime
                moved = false
                true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - touchX
                val dy = event.rawY - touchY
                if (abs(dx) > TOUCH_SLOP_PX || abs(dy) > TOUCH_SLOP_PX) moved = true
                // Clamp to the display bounds so a fast flick toward an edge can't slide the panel
                // fully off-screen. FLAG_LAYOUT_NO_LIMITS otherwise accepts any coordinate, and once
                // the panel leaves the display the long-press-to-dismiss target -- and the readout
                // itself -- become permanently unreachable. Gravity is TOP|START, so x/y are offsets
                // from the top-left and the on-screen range is [0, displayEdge - viewSize].
                val (screenW, screenH) = displaySize()
                val maxX = (screenW - view.width).coerceAtLeast(0)
                val maxY = (screenH - view.height).coerceAtLeast(0)
                params.x = (startX + dx.roundToInt()).coerceIn(0, maxX)
                params.y = (startY + dy.roundToInt()).coerceIn(0, maxY)
                runCatching { windowManager.updateViewLayout(view, params) }
                true
            }

            MotionEvent.ACTION_UP -> {
                if (!moved && event.eventTime - downTime >= LONG_PRESS_MS) onDismiss()
                true
            }

            else -> false
        }

        /**
         * Full display size in pixels, used to clamp the panel on-screen. currentWindowMetrics
         * (API 30+) already reports the whole display including system bars; getRealMetrics is the
         * pre-30 equivalent. The non-"real" getMetrics is deliberately avoided -- it excludes the
         * system bars, which would let the panel hide behind the status/navigation bars.
         */
        private fun displaySize(): Pair<Int, Int> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                bounds.width() to bounds.height()
            } else {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(metrics)
                metrics.widthPixels to metrics.heightPixels
            }

        private companion object {
            const val TOUCH_SLOP_PX = 8f
            const val LONG_PRESS_MS = 500L
        }
    }

    companion object {
        private const val REQUEST_STOP = 71
        private const val REQUEST_OPEN = 72
        const val ACTION_STOP = "com.chargemeter.app.action.STOP_OVERLAY"

        private val PRIMARY = Color.rgb(0xE8, 0xE8, 0xE8)
        private val SECONDARY = Color.rgb(0xA8, 0xA8, 0xA8)
        private val ACCENT = Color.rgb(0x63, 0xC9, 0xC4)
        private val DRAIN = Color.rgb(0xFF, 0xB8, 0x68)

        /**
         * TYPE_APPLICATION_OVERLAY is the only overlay type available to apps since Oreo; the older
         * TYPE_SYSTEM_ALERT / TYPE_PHONE types were removed for apps targeting O+. minSdk is 26 so
         * the modern type always applies, but the branch documents why there is no alternative.
         */
        private fun overlayWindowType(): Int =
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        fun canDrawOverlays(context: Context): Boolean =
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

        /** Intent that opens the system screen where SYSTEM_ALERT_WINDOW is granted. */
        fun overlaySettingsIntent(context: Context): Intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:${context.packageName}"),
        )

        fun start(context: Context) {
            if (!canDrawOverlays(context)) return
            runCatching {
                context.startForegroundService(Intent(context, OverlayService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, OverlayService::class.java).setAction(ACTION_STOP),
                )
            }
        }
    }
}
