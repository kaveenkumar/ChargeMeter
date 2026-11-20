package com.chargemeter.app.ui.dashboard

import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chargemeter.app.R
import com.chargemeter.app.domain.model.BatteryHealth
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.model.PlugType
import com.chargemeter.app.ui.aod.AlwaysOnActivity
import com.chargemeter.app.ui.components.LineChart
import com.chargemeter.app.ui.components.MetricCard
import com.chargemeter.app.ui.theme.MetricLargeStyle
import com.chargemeter.app.util.formatCurrent
import com.chargemeter.app.util.formatEta
import com.chargemeter.app.util.formatMah
import com.chargemeter.app.util.formatPower
import com.chargemeter.app.util.formatTemperature
import com.chargemeter.app.util.formatVoltage
import com.chargemeter.app.util.formatWh

/**
 * The live dashboard.
 *
 * Layout is a two-column grid of metric tiles under a hero readout. Tiles for values this device
 * cannot report are omitted entirely rather than shown with a dash -- a phone with no current
 * sensor gets a shorter, honest dashboard instead of a wall of placeholders.
 */
@Composable
fun DashboardScreen(viewModel: DashboardViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        item(span = { GridItemSpan(2) }) {
            HeroCard(state = state)
        }

        if (!state.monitoringEnabled) {
            item(span = { GridItemSpan(2) }) {
                MonitoringPrompt(onStart = { viewModel.setMonitoringEnabled(true) })
            }
        }

        if (!state.supportsCurrent) {
            item(span = { GridItemSpan(2) }) {
                InfoBanner(text = stringResource(R.string.dashboard_no_current_support))
            }
        }

        // --- Metric tiles ---

        item {
            MetricCard(
                label = stringResource(R.string.card_charge_type),
                value = stringResource(state.snapshot.plugged.labelRes()),
            )
        }

        state.snapshot.currentMa?.let { current ->
            item {
                MetricCard(
                    label = stringResource(R.string.card_current),
                    value = formatCurrent(current),
                    valueColor = if (current > 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.secondary,
                )
            }
        }

        state.snapshot.powerW?.let { power ->
            item {
                MetricCard(
                    label = stringResource(R.string.card_power),
                    value = formatPower(power),
                    valueColor = if (power > 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.secondary,
                )
            }
        }

        state.snapshot.voltageMv?.let { mv ->
            item {
                MetricCard(
                    label = stringResource(R.string.card_voltage),
                    value = formatVoltage(mv),
                )
            }
        }

        state.snapshot.temperatureC?.let { temp ->
            item {
                MetricCard(
                    label = stringResource(R.string.card_temperature),
                    value = formatTemperature(temp, state.temperatureUnit),
                    // Temperature is the one metric where an unsafe value must be visually obvious,
                    // not just numerically present.
                    valueColor = if (temp >= HOT_THRESHOLD_C) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        item {
            MetricCard(
                label = stringResource(R.string.card_health),
                value = stringResource(state.snapshot.health.labelRes()),
            )
        }

        state.snapshot.technology?.let { tech ->
            item {
                MetricCard(label = stringResource(R.string.card_technology), value = tech)
            }
        }

        state.snapshot.designCapacityMah?.let { capacity ->
            item {
                MetricCard(
                    label = stringResource(R.string.card_capacity),
                    value = formatMah(capacity),
                )
            }
        }

        state.etaMs?.let { eta ->
            item {
                MetricCard(
                    label = if (state.isEtaToFull) {
                        stringResource(R.string.card_time_to_full, state.targetChargePct)
                    } else {
                        stringResource(R.string.card_time_to_empty)
                    },
                    value = formatEta(eta),
                )
            }
        }

        // --- Live session ---

        state.liveSession?.let { session ->
            item(span = { GridItemSpan(2) }) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.dashboard_session_in_progress),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                            Text(
                                text = stringResource(R.string.card_session_energy),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                text = "${formatMah(session.energyAddedMah)} · ${formatWh(session.energyAddedWh)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                            Text(
                                text = stringResource(R.string.card_avg_current),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                text = formatCurrent(session.avgCurrentMa),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
            }
        }

        // --- Live chart ---

        if (state.supportsCurrent) {
            item(span = { GridItemSpan(2) }) {
                Card {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.dashboard_live_chart_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(12.dp))
                        LineChart(
                            values = state.currentHistory,
                            emptyLabel = stringResource(R.string.dashboard_chart_empty),
                            contentDescription = chartDescription(state),
                        )
                    }
                }
            }
        }

        // --- Actions ---

        item(span = { GridItemSpan(2) }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.aodEnabled) {
                    OutlinedButton(
                        onClick = { AlwaysOnActivity.launch(context) },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.dashboard_open_aod)) }
                }
                if (state.monitoringEnabled) {
                    OutlinedButton(
                        onClick = { viewModel.setMonitoringEnabled(false) },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.dashboard_stop_monitoring)) }
                }
            }
        }
    }
}

/** The hero readout: level, status and a progress bar. */
@Composable
private fun HeroCard(state: DashboardUiState) {
    val snapshot = state.snapshot
    val animatedLevel by animateFloatAsState(
        targetValue = snapshot.levelPct / 100f,
        animationSpec = tween(600),
        label = "level",
    )

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "${snapshot.levelPct}%",
                style = MetricLargeStyle,
                color = if (snapshot.isCharging) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(snapshot.statusLabelRes()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { animatedLevel },
                modifier = Modifier
                    .fillMaxWidth()
                    // The percentage is already announced by the text above, so the bar itself is
                    // redundant to a screen reader.
                    .clearAndSetSemantics {},
            )
            // The single most useful number while charging, given prominence.
            snapshot.currentMa?.let { current ->
                Spacer(Modifier.height(14.dp))
                Text(
                    text = formatCurrent(current),
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (current > 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.secondary,
                )
            }
        }
    }
}

@Composable
private fun MonitoringPrompt(onStart: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.dashboard_monitoring_off_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.dashboard_monitoring_off_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = onStart) {
                Text(stringResource(R.string.dashboard_start_monitoring))
            }
        }
    }
}

@Composable
private fun InfoBanner(text: String) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Start,
            modifier = Modifier.padding(14.dp),
        )
    }
}

/** Builds the chart's spoken description from its actual extremes. */
@Composable
private fun chartDescription(state: DashboardUiState): String {
    val values = state.currentHistory
    if (values.isEmpty()) return stringResource(R.string.dashboard_chart_empty)
    return stringResource(
        R.string.content_desc_chart,
        stringResource(R.string.card_current),
        formatCurrent(values.min()),
        formatCurrent(values.max()),
    )
}

private fun BatterySnapshot.statusLabelRes(): Int = when {
    isCharging && isPlugged && levelPct >= 100 -> R.string.status_full
    isCharging && isPlugged -> R.string.status_charging
    isPlugged -> R.string.status_plugged_not_charging
    timestamp == 0L -> R.string.status_unknown
    else -> R.string.status_discharging
}

private fun PlugType.labelRes(): Int = when (this) {
    PlugType.AC -> R.string.plug_ac
    PlugType.USB -> R.string.plug_usb
    PlugType.WIRELESS -> R.string.plug_wireless
    PlugType.DOCK -> R.string.plug_dock
    PlugType.OTHER -> R.string.plug_other
    PlugType.UNPLUGGED -> R.string.plug_unplugged
}

private fun BatteryHealth.labelRes(): Int = when (this) {
    BatteryHealth.GOOD -> R.string.health_good
    BatteryHealth.OVERHEAT -> R.string.health_overheat
    BatteryHealth.DEAD -> R.string.health_dead
    BatteryHealth.OVER_VOLTAGE -> R.string.health_over_voltage
    BatteryHealth.UNSPECIFIED_FAILURE -> R.string.health_failure
    BatteryHealth.COLD -> R.string.health_cold
    BatteryHealth.UNKNOWN -> R.string.health_unknown
}

/** 42 C: above typical fast-charge warmth, below the point most OEMs throttle. */
private const val HOT_THRESHOLD_C = 42f
