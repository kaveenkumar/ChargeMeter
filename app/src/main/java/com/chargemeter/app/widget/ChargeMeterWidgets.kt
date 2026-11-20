package com.chargemeter.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.action.actionStartActivity
import com.chargemeter.app.MainActivity
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.util.formatCurrent
import com.chargemeter.app.util.formatPower
import com.chargemeter.app.util.formatTemperature
import com.chargemeter.app.util.formatVoltage
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import com.chargemeter.app.domain.repository.BatteryRepository

/**
 * Home-screen widgets, built with Glance.
 *
 * Each widget is a thin projection of one or two fields. They share a single rendering helper so
 * the visual language stays consistent and so there is exactly one place that handles the
 * "device does not report this" case -- which, for current and temperature, is common enough that
 * every widget must handle it rather than showing a confident zero.
 *
 * Data comes from [WidgetStateStore] when the monitoring service is live, and falls back to a
 * one-shot read when the process was cold-started purely to service a widget update.
 */

/**
 * Hilt cannot inject into Glance widgets or broadcast receivers cleanly, so we reach singletons via
 * an entry point: the repository for cold-start reads, and the updater so a newly placed widget can
 * force an immediate refresh (see [ChargeMeterWidgetReceiver]).
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun batteryRepository(): BatteryRepository
    fun widgetUpdater(): WidgetUpdater
}

/**
 * Shared receiver behaviour for every ChargeMeter widget.
 *
 * The framework repaints a widget on placement, but only from whatever [WidgetStateStore] already
 * holds; a freshly placed widget would otherwise sit on empty or stale state until the next
 * *throttled* sample happened to push. So we force one unthrottled push here, which repaints every
 * placed widget immediately with current data. Routed through [WidgetEntryPoint] because a
 * BroadcastReceiver has no constructor to inject into.
 */
abstract class ChargeMeterWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        runCatching {
            EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java)
                .widgetUpdater()
                .forceUpdate()
        }
    }
}

private suspend fun resolveSnapshot(context: Context): BatterySnapshot? {
    WidgetStateStore.snapshot?.let { return it }
    // Cold process: read directly rather than rendering an empty widget.
    val entryPoint = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java)
    return runCatching { entryPoint.batteryRepository().oneShotSnapshot() }.getOrNull()
}

// --- Shared UI ---

@Composable
private fun WidgetShell(content: @Composable () -> Unit) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(16.dp)
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
private fun MetricBody(label: String, value: String, accent: Boolean = false) {
    Text(
        text = value,
        style = TextStyle(
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = if (accent) GlanceTheme.colors.primary else GlanceTheme.colors.onSurface,
        ),
        maxLines = 1,
    )
    Text(
        text = label,
        style = TextStyle(fontSize = 11.sp, color = GlanceTheme.colors.onSurfaceVariant),
        maxLines = 1,
    )
}

/** The em-dash placeholder used wherever a device cannot report a value. */
private const val UNAVAILABLE = "—"

// --- Battery level ---

class LevelWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = resolveSnapshot(context)
        provideContent {
            GlanceTheme {
                WidgetShell {
                    val level = snapshot?.let { "${it.levelPct}%" } ?: UNAVAILABLE
                    MetricBody(
                        label = context.getString(com.chargemeter.app.R.string.widget_label_level),
                        value = level,
                        accent = snapshot?.isCharging == true,
                    )
                    snapshot?.let {
                        Text(
                            text = context.getString(
                                if (it.isCharging) com.chargemeter.app.R.string.status_charging
                                else if (it.isPlugged) com.chargemeter.app.R.string.status_plugged_not_charging
                                else com.chargemeter.app.R.string.status_discharging
                            ),
                            style = TextStyle(fontSize = 10.sp, color = GlanceTheme.colors.onSurfaceVariant),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@AndroidEntryPoint
class LevelWidgetReceiver : ChargeMeterWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = LevelWidget()
}

// --- Current (mA) ---

class CurrentWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = resolveSnapshot(context)
        provideContent {
            GlanceTheme {
                WidgetShell {
                    MetricBody(
                        label = context.getString(com.chargemeter.app.R.string.widget_label_current),
                        value = snapshot?.currentMa?.let { formatCurrent(it) } ?: UNAVAILABLE,
                        accent = (snapshot?.currentMa ?: 0f) > 0f,
                    )
                }
            }
        }
    }
}

@AndroidEntryPoint
class CurrentWidgetReceiver : ChargeMeterWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CurrentWidget()
}

// --- Power (W) ---

class PowerWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = resolveSnapshot(context)
        provideContent {
            GlanceTheme {
                WidgetShell {
                    MetricBody(
                        label = context.getString(com.chargemeter.app.R.string.widget_label_power),
                        value = snapshot?.powerW?.let { formatPower(it) } ?: UNAVAILABLE,
                        accent = (snapshot?.powerW ?: 0f) > 0f,
                    )
                }
            }
        }
    }
}

@AndroidEntryPoint
class PowerWidgetReceiver : ChargeMeterWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PowerWidget()
}

// --- Voltage + temperature combo ---

class VoltageTempWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = resolveSnapshot(context)
        provideContent {
            GlanceTheme {
                WidgetShell {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            MetricBody(
                                label = context.getString(com.chargemeter.app.R.string.widget_label_voltage),
                                value = snapshot?.voltageMv?.let { formatVoltage(it) } ?: UNAVAILABLE,
                            )
                        }
                        Column(
                            modifier = GlanceModifier.padding(start = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            MetricBody(
                                label = context.getString(com.chargemeter.app.R.string.widget_label_temp),
                                // Widgets render in a host process where reading DataStore is not
                                // worth a suspend round trip, so temperature always displays in
                                // Celsius here; the in-app unit preference governs the app UI.
                                value = snapshot?.temperatureC
                                    ?.let { formatTemperature(it, TemperatureUnit.CELSIUS, decimals = 0) }
                                    ?: UNAVAILABLE,
                            )
                        }
                    }
                }
            }
        }
    }
}

@AndroidEntryPoint
class VoltageTempWidgetReceiver : ChargeMeterWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = VoltageTempWidget()
}

// --- Mini graph ---

/**
 * A compact bar-style sparkline of recent current readings.
 *
 * Glance has no Canvas, so a real line chart is impossible in a widget; we approximate with a row
 * of proportionally-sized blocks, which reads as a trend at a glance and costs nothing to render.
 */
class GraphWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = resolveSnapshot(context)
        val points = WidgetStateStore.graphPoints()
        provideContent {
            GlanceTheme {
                WidgetShell {
                    Text(
                        text = snapshot?.currentMa?.let { formatCurrent(it) } ?: UNAVAILABLE,
                        style = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = GlanceTheme.colors.onSurface,
                        ),
                        maxLines = 1,
                    )
                    if (points.size >= 2) {
                        val maxAbs = points.maxOf { kotlin.math.abs(it.second) }.coerceAtLeast(1f)
                        Row(
                            modifier = GlanceModifier.fillMaxWidth().padding(top = 6.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            // Cap the bar count so a wide widget does not inflate dozens of views.
                            points.takeLast(MAX_BARS).forEach { (_, value) ->
                                val fraction = (kotlin.math.abs(value) / maxAbs).coerceIn(0.08f, 1f)
                                Column(
                                    modifier = GlanceModifier
                                        .size(width = 4.dp, height = (MAX_BAR_HEIGHT_DP * fraction).dp)
                                        .padding(end = 1.dp)
                                        .background(
                                            if (value > 0) GlanceTheme.colors.primary
                                            else GlanceTheme.colors.error
                                        )
                                        .cornerRadius(1.dp),
                                ) {}
                            }
                        }
                    } else {
                        Text(
                            text = context.getString(com.chargemeter.app.R.string.widget_graph_waiting),
                            style = TextStyle(fontSize = 10.sp, color = GlanceTheme.colors.onSurfaceVariant),
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_BARS = 24
        const val MAX_BAR_HEIGHT_DP = 28
    }
}

@AndroidEntryPoint
class GraphWidgetReceiver : ChargeMeterWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GraphWidget()
}

/** Every widget, so [WidgetUpdater] can refresh them without hardcoding the list twice. */
object WidgetRegistry {
    val all: List<GlanceAppWidget> = listOf(
        LevelWidget(),
        CurrentWidget(),
        PowerWidget(),
        VoltageTempWidget(),
        GraphWidget(),
    )
}
