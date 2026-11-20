package com.chargemeter.app.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chargemeter.app.R
import com.chargemeter.app.ui.components.DetailRow
import com.chargemeter.app.ui.components.LineChart
import com.chargemeter.app.ui.components.SectionHeader
import com.chargemeter.app.util.formatCurrent
import com.chargemeter.app.util.formatDuration
import com.chargemeter.app.util.formatMah
import com.chargemeter.app.util.formatPercent
import com.chargemeter.app.util.formatPower
import com.chargemeter.app.util.formatRate
import com.chargemeter.app.util.formatTemperature
import com.chargemeter.app.util.formatWh

/**
 * One session in full: summary statistics plus current, level and temperature over time.
 *
 * Three separate charts rather than one multi-axis chart. Current, percent and degrees share no
 * scale, and overlaying them on a common axis would either flatten one series into a straight line
 * or require dual axes that most people misread.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryDetailScreen(
    onBack: () -> Unit,
    viewModel: HistoryDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val deleted by viewModel.deleted.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }

    // Navigate back once the delete has committed. `deleted` only ever flips false -> true and is
    // never reset, so keying the effect on it guarantees onBack() runs exactly once no matter how
    // many times the confirm button was tapped.
    LaunchedEffect(deleted) {
        if (deleted) onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.history_detail_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.content_desc_back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        val session = state.session

        if (session == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                if (state.loaded) {
                    Text(
                        text = stringResource(R.string.history_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.Top,
        ) {
            Spacer(Modifier.height(8.dp))

            Text(
                text = stringResource(
                    R.string.history_session_range,
                    session.startPct,
                    session.endPct ?: session.startPct,
                ),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = formatSessionSpan(session.startTs, session.endTs),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionHeader(title = stringResource(R.string.history_title))
            Card {
                Column(Modifier.padding(14.dp)) {
                    DetailRow(
                        label = stringResource(R.string.card_charge_type),
                        value = session.chargeType,
                    )
                    session.endTs?.let { end ->
                        DetailRow(
                            label = stringResource(R.string.history_duration),
                            value = formatDuration(end - session.startTs),
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    session.energyAddedMah?.let {
                        DetailRow(
                            label = stringResource(R.string.history_energy),
                            value = "${formatMah(it)} · ${formatWh(session.energyAddedWh)}",
                        )
                    }
                    session.avgCurrentMa?.let {
                        DetailRow(
                            label = stringResource(R.string.card_avg_current),
                            value = formatCurrent(it),
                        )
                    }
                    session.peakCurrentMa?.let {
                        DetailRow(
                            label = stringResource(R.string.card_peak_current),
                            value = formatCurrent(it),
                        )
                    }
                    session.avgPowerW?.let {
                        DetailRow(
                            label = stringResource(R.string.history_avg_power),
                            value = formatPower(it),
                        )
                    }
                    session.peakPowerW?.let {
                        DetailRow(
                            label = stringResource(R.string.history_peak_power),
                            value = formatPower(it),
                        )
                    }
                    session.maxTempC?.let {
                        DetailRow(
                            label = stringResource(R.string.history_max_temp),
                            value = formatTemperature(it, state.temperatureUnit),
                        )
                    }
                    state.speedPctPerHour?.let {
                        DetailRow(
                            label = stringResource(R.string.history_speed),
                            value = formatRate(it),
                        )
                    }
                }
            }

            // --- Charts ---

            if (state.samples.isEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.history_no_samples),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                ChartCard(
                    title = stringResource(R.string.history_chart_current),
                    values = state.currentSeries,
                    description = chartDescription(
                        R.string.card_current,
                        state.currentSeries,
                    ) { formatCurrent(it) },
                )
                ChartCard(
                    title = stringResource(R.string.history_chart_level),
                    values = state.levelSeries,
                    // Level never goes negative, so the signed zero baseline would just waste
                    // vertical space here.
                    showZeroLine = false,
                    description = chartDescription(
                        R.string.card_level,
                        state.levelSeries,
                    ) { formatPercent(it.toInt()) },
                )
                ChartCard(
                    title = stringResource(R.string.history_chart_temp),
                    values = state.tempSeries,
                    showZeroLine = false,
                    description = chartDescription(
                        R.string.card_temperature,
                        state.tempSeries,
                    ) { formatTemperature(it, state.temperatureUnit) },
                )
            }

            Spacer(Modifier.height(24.dp))
            OutlinedButton(
                onClick = { confirmDelete = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.history_delete))
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.history_delete)) },
            text = { Text(stringResource(R.string.history_delete_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        viewModel.delete()
                    },
                ) { Text(stringResource(R.string.history_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun ChartCard(
    title: String,
    values: List<Float>,
    description: String,
    showZeroLine: Boolean = true,
) {
    // A single point cannot be plotted; omit the card rather than showing an empty frame.
    if (values.size < 2) return

    Spacer(Modifier.height(16.dp))
    Card {
        Column(Modifier.padding(14.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(10.dp))
            LineChart(
                values = values,
                showZeroLine = showZeroLine,
                contentDescription = description,
            )
        }
    }
}

/** Builds the spoken summary of a chart from its own extremes. */
@Composable
private fun chartDescription(
    labelRes: Int,
    values: List<Float>,
    format: (Float) -> String,
): String {
    if (values.isEmpty()) return stringResource(R.string.history_no_samples)
    return stringResource(
        R.string.content_desc_chart,
        stringResource(labelRes),
        format(values.min()),
        format(values.max()),
    )
}
