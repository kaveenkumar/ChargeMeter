package com.chargemeter.app.ui.insights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chargemeter.app.R
import com.chargemeter.app.data.db.DailySummaryEntity
import com.chargemeter.app.data.usage.AppUsage
import com.chargemeter.app.ui.components.DetailRow
import com.chargemeter.app.ui.components.LineChart
import com.chargemeter.app.ui.components.SectionHeader
import com.chargemeter.app.util.formatDuration
import com.chargemeter.app.util.formatMah
import com.chargemeter.app.util.formatRate
import com.chargemeter.app.util.formatTemperature

/**
 * Longer-horizon analysis: health trend, drain rates, per-day rollups, and the optional per-app
 * breakdown.
 *
 * Everything here is derived from stored samples, so each section states what it is based on and
 * says so plainly when there is not enough data yet. A confident-looking number computed from two
 * samples is worse than an empty state.
 */
@Composable
fun InsightsScreen(viewModel: InsightsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Usage access is granted in system settings, i.e. outside this process. Re-checking on resume
    // is the only way to notice the grant when the user comes back.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshUsage()
        onPauseOrDispose { }
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // --- Health ---

        item { SectionHeader(title = stringResource(R.string.insights_health_title)) }
        item { HealthCard(state = state) }

        if (state.healthTrend.size >= 2) {
            item {
                Spacer(Modifier.height(12.dp))
                Card {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            text = stringResource(R.string.insights_health_trend),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(10.dp))
                        LineChart(
                            values = state.healthTrend,
                            // Health is a percentage, never negative; a zero baseline is noise here.
                            showZeroLine = false,
                            contentDescription = stringResource(
                                R.string.content_desc_chart,
                                stringResource(R.string.insights_health_title),
                                "${state.healthTrend.min().toInt()}%",
                                "${state.healthTrend.max().toInt()}%",
                            ),
                        )
                    }
                }
            }
        }

        // --- Drain ---

        item { SectionHeader(title = stringResource(R.string.insights_drain_title)) }
        item { DrainCard(state = state) }

        // --- Daily rollups ---

        item { SectionHeader(title = stringResource(R.string.insights_daily_title)) }

        if (state.dailySummaries.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.insights_no_data),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(state.dailySummaries, key = { it.date }) { summary ->
                DailyRow(summary = summary, state = state)
            }
        }

        // --- Optional per-app usage ---

        item { SectionHeader(title = stringResource(R.string.insights_per_app_title)) }
        item {
            PerAppSection(
                state = state,
                onEnable = { viewModel.setPerAppEnabled(true) },
                onDisable = { viewModel.setPerAppEnabled(false) },
                onOpenSettings = {
                    // The grant screen is a system activity; failing to resolve it on an unusual ROM
                    // must not take the app down.
                    runCatching { context.startActivity(viewModel.usageSettingsIntent()) }
                },
            )
        }

        items(state.topApps, key = { it.packageName }) { usage ->
            AppUsageRow(usage)
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun HealthCard(state: InsightsUiState) {
    val health = state.latestHealth

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(Modifier.padding(16.dp)) {
            if (health != null) {
                Text(
                    text = stringResource(R.string.insights_health_value, health.healthPct),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (health.healthPct / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        // The percentage is announced by the text above it.
                        .clearAndSetSemantics {},
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(
                        R.string.insights_health_detail,
                        formatMah(health.measuredCapacityMah),
                        formatMah(health.designCapacityMah),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    // Two distinct reasons for having no estimate, and the fix differs: either the
                    // design capacity is unknown, or no charge has been long enough yet.
                    text = if (state.hasDesignCapacity) {
                        stringResource(R.string.insights_health_pending)
                    } else {
                        stringResource(R.string.insights_health_needs_capacity)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.insights_health_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DrainCard(state: InsightsUiState) {
    val on = state.avgScreenOnDrain
    val off = state.avgScreenOffDrain

    Card {
        Column(Modifier.padding(14.dp)) {
            if (on == null && off == null) {
                Text(
                    text = stringResource(R.string.insights_no_data),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                DetailRow(
                    label = stringResource(R.string.insights_drain_screen_on),
                    value = formatRate(on),
                )
                DetailRow(
                    label = stringResource(R.string.insights_drain_screen_off),
                    value = formatRate(off),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.insights_drain_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DailyRow(summary: DailySummaryEntity, state: InsightsUiState) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        ),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = summary.date, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = stringResource(R.string.insights_cycles, summary.cycles),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = buildString {
                    append(stringResource(R.string.insights_drain_screen_on))
                    append(' ')
                    append(formatRate(summary.screenOnDrainPctPerHr))
                    append("  ·  ")
                    append(stringResource(R.string.insights_drain_screen_off))
                    append(' ')
                    append(formatRate(summary.screenOffDrainPctPerHr))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            summary.avgTempC?.let { temp ->
                Text(
                    text = buildString {
                        append(stringResource(R.string.card_temperature))
                        append(' ')
                        append(formatTemperature(temp, state.temperatureUnit))
                        summary.maxTempC?.let {
                            append(" / ")
                            append(formatTemperature(it, state.temperatureUnit))
                        }
                        summary.energyAddedMah?.let {
                            append("  ·  ")
                            append(formatMah(it))
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PerAppSection(
    state: InsightsUiState,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Card {
        Column(Modifier.padding(14.dp)) {
            Text(
                text = stringResource(R.string.insights_per_app_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                // Stated up front, not buried: this is screen time, not energy attribution.
                text = stringResource(R.string.insights_per_app_caveat),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))

            when {
                !state.perAppEnabled -> Button(onClick = onEnable) {
                    Text(stringResource(R.string.insights_per_app_enable))
                }

                !state.perAppPermissionGranted -> Column {
                    Text(
                        text = stringResource(R.string.insights_per_app_permission_missing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenSettings) {
                            Text(stringResource(R.string.permission_open_settings))
                        }
                        OutlinedButton(onClick = onDisable) {
                            Text(stringResource(R.string.insights_per_app_disable))
                        }
                    }
                }

                state.topApps.isEmpty() -> Column {
                    Text(
                        text = stringResource(R.string.insights_per_app_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onDisable) {
                        Text(stringResource(R.string.insights_per_app_disable))
                    }
                }

                else -> OutlinedButton(onClick = onDisable) {
                    Text(stringResource(R.string.insights_per_app_disable))
                }
            }
        }
    }
}

@Composable
private fun AppUsageRow(usage: AppUsage) {
    DetailRow(
        label = usage.label,
        value = stringResource(
            R.string.insights_per_app_screen_time,
            formatDuration(usage.foregroundTimeMs),
        ),
    )
}
