package com.chargemeter.app.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.di.AppScope
import com.chargemeter.app.domain.model.BatterySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pushes battery state out to home-screen widgets, with aggressive throttling.
 *
 * Widget updates are expensive in a way that is easy to underestimate: each one serialises a view
 * tree across a Binder boundary and wakes the launcher process to re-inflate it. Doing that at the
 * 2-second sampling cadence would cost more battery than everything else in this app combined --
 * on the launcher's side of the process boundary, where it would not even show up in our own
 * power attribution.
 *
 * So we throttle on two axes:
 *  - **Time**: never more often than the user's widget refresh interval.
 *  - **Content**: skip the update entirely when nothing a widget actually displays has changed.
 *    Current fluctuating by 30 mA is invisible at widget resolution and not worth a wakeup.
 *
 * We also skip the work entirely when no widgets are placed, which is the common case.
 */
@Singleton
class WidgetUpdater @Inject constructor(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    @AppScope private val scope: CoroutineScope,
) {

    private val mutex = Mutex()
    private var lastUpdateMs = 0L
    private var lastLevelPct = -1
    private var lastCurrentBucket = Int.MIN_VALUE
    private var lastPlugged: Boolean? = null

    @Volatile
    private var refreshIntervalMs = DEFAULT_REFRESH_MS

    init {
        // Honour the user's WIDGET_REFRESH_MS preference instead of the compiled-in default. Observed
        // as a flow so dragging the Settings slider retunes the throttle live -- no widget
        // re-placement or service restart -- and distinctUntilChanged keeps unrelated settings edits
        // from churning it. setRefreshInterval clamps every value to the MIN_REFRESH_MS floor.
        scope.launch {
            settingsRepository.settings
                .map { it.widgetRefreshMs }
                .distinctUntilChanged()
                .collect { setRefreshInterval(it) }
        }
    }

    fun setRefreshInterval(ms: Long) {
        refreshIntervalMs = ms.coerceAtLeast(MIN_REFRESH_MS)
    }

    /**
     * Asks for a widget refresh, subject to throttling. Cheap to call on every sample.
     */
    fun requestUpdate(snapshot: BatterySnapshot) {
        val now = System.currentTimeMillis()

        // Feed the sparkline on every sample, before the push throttle below can early-return. The
        // ring-buffer append is a cheap in-memory op; the throttle exists only to bound the expensive
        // cross-process widget refresh, so gating the two together would starve the graph of points.
        // A null current means the device has no sensor for it -- there is no bar to draw -- so skip.
        snapshot.currentMa?.let { WidgetStateStore.publishGraphPoint(snapshot.timestamp, it) }

        // Bucket current to the nearest 100 mA: below that granularity the displayed string is
        // usually identical anyway, so an update would be pure overhead.
        val currentBucket = snapshot.currentMa?.let { (it / CURRENT_BUCKET_MA).toInt() } ?: Int.MIN_VALUE

        val contentChanged = snapshot.levelPct != lastLevelPct ||
            currentBucket != lastCurrentBucket ||
            snapshot.isPlugged != lastPlugged

        // A plug/unplug is worth pushing immediately: it flips the widget's whole visual state and
        // is exactly the moment a user glances at their home screen.
        val plugStateChanged = snapshot.isPlugged != lastPlugged
        val throttleExpired = now - lastUpdateMs >= refreshIntervalMs

        if (!plugStateChanged && (!throttleExpired || !contentChanged)) return

        lastUpdateMs = now
        lastLevelPct = snapshot.levelPct
        lastCurrentBucket = currentBucket
        lastPlugged = snapshot.isPlugged

        scope.launch {
            // Serialised so overlapping samples cannot trigger concurrent updateAll calls.
            mutex.withLock { pushToWidgets(snapshot) }
        }
    }

    /** Forces an update regardless of throttling; used when a widget is first placed. */
    fun forceUpdate() {
        scope.launch { mutex.withLock { pushToWidgets(null) } }
    }

    private suspend fun pushToWidgets(snapshot: BatterySnapshot?) {
        try {
            val manager = GlanceAppWidgetManager(context)
            // Skip everything if the user has no widgets placed -- the overwhelmingly common case.
            val hasAny = WidgetRegistry.all.any { widget ->
                manager.getGlanceIds(widget::class.java).isNotEmpty()
            }
            if (!hasAny) return

            snapshot?.let { WidgetStateStore.publish(it) }
            for (widget in WidgetRegistry.all) {
                widget.updateAll(context)
            }
        } catch (t: Throwable) {
            // A widget host that has gone away, or a launcher that rejects the update, must never
            // take down the sampling loop.
            Log.w(TAG, "Widget update failed", t)
        }
    }

    private companion object {
        const val TAG = "WidgetUpdater"
        const val DEFAULT_REFRESH_MS = 60_000L
        const val MIN_REFRESH_MS = 30_000L
        const val CURRENT_BUCKET_MA = 100f
    }
}
