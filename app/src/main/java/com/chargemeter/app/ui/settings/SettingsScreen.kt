package com.chargemeter.app.ui.settings

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chargemeter.app.R
import com.chargemeter.app.data.export.ExportFormat
import com.chargemeter.app.data.settings.AodBurnInLevel
import com.chargemeter.app.data.settings.AodLevelPrecision
import com.chargemeter.app.data.settings.AodRefreshRate
import com.chargemeter.app.data.settings.AodRingType
import com.chargemeter.app.data.settings.AodStyle
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.data.settings.ThemeMode
import com.chargemeter.app.domain.battery.CurrentNormalizer
import com.chargemeter.app.ui.aod.AodLauncher
import com.chargemeter.app.ui.aod.labelRes
import com.chargemeter.app.ui.components.SectionHeader
import com.chargemeter.app.util.formatDuration
import com.chargemeter.app.util.formatMah
import com.chargemeter.app.util.formatPercent
import com.chargemeter.app.util.formatTemperature
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Every user-configurable option, grouped by what it affects.
 *
 * Special-access permissions (overlay, battery-optimisation exemption) are re-checked on resume,
 * because they are granted in system settings outside this process and there is no callback.
 */
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val event by viewModel.events.collectAsStateWithLifecycle()
    val exporting by viewModel.exporting.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshEnvironment()
        onPauseOrDispose { }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshEnvironment() }

    // One notifications-fix action, shared by the Alerts row and the always-on auto-launch block so
    // both behave identically. Whether it fires the runtime prompt or bounces to system settings is
    // decided by [notificationPermissionAction]; the `requested` flag is what lets it tell a
    // never-asked user (prompt) from a permanently-denied one (settings, because the prompt is a
    // no-op there). It survives config changes via rememberSaveable, so rotating mid-flow does not
    // reset the app back into re-firing a dead request.
    val activity = context as? Activity
    var notificationRequested by rememberSaveable { mutableStateOf(false) }
    val requestNotifications: () -> Unit = {
        val shouldShowRationale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(
                it,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        } ?: false else false
        when (
            notificationPermissionAction(
                sdkInt = Build.VERSION.SDK_INT,
                alreadyRequested = notificationRequested,
                shouldShowRationale = shouldShowRationale,
            )
        ) {
            NotificationPermissionAction.REQUEST_RUNTIME -> {
                notificationRequested = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            NotificationPermissionAction.OPEN_SETTINGS ->
                runCatching { context.startActivity(viewModel.notificationSettingsIntent()) }
        }
    }

    val exportReadyLabel = stringResource(R.string.settings_export_success)
    val exportFailedLabel = stringResource(R.string.settings_export_failed)
    val shareLabel = stringResource(R.string.settings_share_export)

    LaunchedEffect(event) {
        when (val e = event) {
            is SettingsEvent.ExportReady -> {
                val result = snackbarHostState.showSnackbar(
                    message = exportReadyLabel,
                    actionLabel = shareLabel,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    runCatching { context.startActivity(viewModel.shareIntent(e.result, e.format)) }
                }
                viewModel.consumeEvent()
            }

            SettingsEvent.ExportFailed -> {
                snackbarHostState.showSnackbar(exportFailedLabel)
                viewModel.consumeEvent()
            }

            null -> Unit
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { innerPadding ->
        // The first DataStore read is async, so on a cold start `settings` is briefly null. Show a
        // spinner rather than an empty screen -- a blank settings tab is indistinguishable from a
        // crash, and every other screen in the app renders an explicit placeholder here.
        val settings = state.settings
        if (settings == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            // ------------------------------------------------------------------ Monitoring
            item { SectionHeader(title = stringResource(R.string.settings_section_monitoring)) }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_monitoring_enabled),
                    summary = stringResource(R.string.settings_monitoring_enabled_summary),
                    checked = settings.monitoringEnabled,
                    onCheckedChange = viewModel::setMonitoringEnabled,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_persistent_notification),
                    summary = stringResource(R.string.settings_persistent_notification_summary),
                    checked = settings.persistentNotification,
                    onCheckedChange = viewModel::setPersistentNotification,
                )
            }
            item {
                IntervalSlider(
                    title = stringResource(R.string.settings_charging_interval),
                    valueMs = settings.chargingIntervalMs,
                    onValueChange = viewModel::setChargingIntervalMs,
                )
            }
            item {
                IntervalSlider(
                    title = stringResource(R.string.settings_idle_interval),
                    valueMs = settings.idleIntervalMs,
                    onValueChange = viewModel::setIdleIntervalMs,
                    summary = stringResource(R.string.settings_interval_hint),
                )
            }

            // ------------------------------------------------------------------ Display
            item { SectionHeader(title = stringResource(R.string.settings_section_display)) }
            item {
                RadioGroupRow(
                    title = stringResource(R.string.settings_temperature_unit),
                    options = listOf(
                        TemperatureUnit.CELSIUS to stringResource(R.string.settings_temp_celsius),
                        TemperatureUnit.FAHRENHEIT to stringResource(R.string.settings_temp_fahrenheit),
                    ),
                    selected = settings.temperatureUnit,
                    onSelect = viewModel::setTemperatureUnit,
                )
            }
            item {
                RadioGroupRow(
                    title = stringResource(R.string.settings_theme),
                    options = listOf(
                        ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
                        ThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
                        ThemeMode.DARK to stringResource(R.string.settings_theme_dark),
                    ),
                    selected = settings.themeMode,
                    onSelect = viewModel::setThemeMode,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_dynamic_color),
                    summary = stringResource(R.string.settings_dynamic_color_summary),
                    checked = settings.dynamicColor,
                    onCheckedChange = viewModel::setDynamicColor,
                    // Dynamic colour needs API 31. Disabled rather than hidden, so its absence is
                    // explained instead of just missing.
                    enabled = state.supportsDynamicColor,
                )
            }

            // ------------------------------------------------------------------ Alerts
            item { SectionHeader(title = stringResource(R.string.settings_section_alerts)) }

            if (!state.notificationsEnabled) {
                item {
                    Column {
                        Text(
                            text = stringResource(R.string.settings_notification_permission_needed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                        // Routes to the runtime prompt, or -- once that has been permanently denied
                        // and the prompt would silently no-op -- to the app's notification settings.
                        Button(onClick = requestNotifications) {
                            Text(stringResource(R.string.settings_grant_notifications))
                        }
                    }
                }
            }

            item {
                SliderRow(
                    title = stringResource(R.string.settings_target_charge),
                    valueLabel = { formatPercent(it.roundToInt()) },
                    value = settings.targetChargePct.toFloat(),
                    onValueChange = { viewModel.setTargetChargePct(it.roundToInt()) },
                    valueRange = 50f..100f,
                    steps = 49,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_alert_target),
                    summary = stringResource(R.string.settings_alert_target_summary),
                    checked = settings.alertOnTargetReached,
                    onCheckedChange = viewModel::setAlertOnTargetReached,
                )
            }
            item {
                SliderRow(
                    title = stringResource(R.string.settings_overheat_threshold),
                    valueLabel = {
                        formatTemperature(
                            it.roundToInt().toFloat(),
                            settings.temperatureUnit,
                            decimals = 0,
                        )
                    },
                    value = settings.overheatThresholdC,
                    onValueChange = { viewModel.setOverheatThresholdC(it.roundToInt().toFloat()) },
                    valueRange = 30f..60f,
                    steps = 29,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_alert_overheat),
                    checked = settings.alertOnOverheat,
                    onCheckedChange = viewModel::setAlertOnOverheat,
                )
            }
            item {
                SliderRow(
                    title = stringResource(R.string.settings_low_battery_threshold),
                    valueLabel = { formatPercent(it.roundToInt()) },
                    value = settings.lowBatteryThresholdPct.toFloat(),
                    onValueChange = { viewModel.setLowBatteryThresholdPct(it.roundToInt()) },
                    valueRange = 1f..50f,
                    steps = 48,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_alert_low_battery),
                    checked = settings.alertOnLowBattery,
                    onCheckedChange = viewModel::setAlertOnLowBattery,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_unplug_reminder),
                    summary = stringResource(R.string.settings_unplug_reminder_summary),
                    checked = settings.unplugReminder,
                    onCheckedChange = viewModel::setUnplugReminder,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_plug_chime),
                    checked = settings.plugChime,
                    onCheckedChange = viewModel::setPlugChime,
                )
            }

            // ------------------------------------------------------------------ Always-on display
            item { SectionHeader(title = stringResource(R.string.settings_section_aod)) }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_aod_enabled),
                    checked = settings.aodEnabled,
                    onCheckedChange = viewModel::setAodEnabled,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_aod_auto_launch),
                    summary = stringResource(R.string.settings_aod_auto_launch_summary),
                    checked = settings.aodAutoLaunch,
                    onCheckedChange = viewModel::setAodAutoLaunch,
                    enabled = settings.aodEnabled,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_aod_launch_on_open),
                    summary = stringResource(R.string.settings_aod_launch_on_open_summary),
                    checked = settings.aodLaunchOnOpen,
                    onCheckedChange = viewModel::setAodLaunchOnOpen,
                    enabled = settings.aodEnabled,
                )
            }

            // Only shown once the feature is actually switched on, and it reports the *current*
            // capability rather than a generic warning. Without this the toggle is a lie on any
            // device where neither exemption is granted: it stays on and nothing ever opens.
            if (settings.aodEnabled && settings.aodAutoLaunch) {
                item {
                    InfoText(
                        stringResource(
                            when (state.aodAutoLaunchRoute) {
                                AodLauncher.Route.DIRECT -> R.string.settings_aod_auto_launch_direct
                                AodLauncher.Route.FULL_SCREEN_INTENT ->
                                    R.string.settings_aod_auto_launch_fsi
                                AodLauncher.Route.BLOCKED -> R.string.settings_aod_auto_launch_blocked
                            },
                        ),
                    )
                }
                // The overlay grant is the best fix -- it upgrades any route straight to DIRECT --
                // so it is offered whenever it is missing. It is the SAME system permission the
                // floating-readout row asks for lower down, so the combined-purpose copy is used and
                // that lower button is suppressed while this one shows (see below); two identical
                // grant buttons a screenful apart read as a rendering bug.
                if (!state.overlayPermissionGranted) {
                    item {
                        OverlayGrantButton(onClick = {
                            runCatching { context.startActivity(viewModel.overlaySettingsIntent()) }
                        })
                    }
                }
                // Only the full-screen-intent path is left to disambiguate, and only when BLOCKED.
                // An FSI is delivered *as* a notification, so a notifications-off device is BLOCKED
                // for that reason -- and pointing it at the FSI grant (often already held) is a
                // closed loop that never mentions the real blocker. Surface the notifications fix in
                // that case; offer the FSI grant only once notifications are on and the grant itself
                // is what's missing. Below API 34 the FSI grant is install-time, so on 29-33 the
                // only way to reach BLOCKED here is notifications-off, which this still covers.
                if (state.aodAutoLaunchRoute == AodLauncher.Route.BLOCKED) {
                    if (!state.notificationsEnabled) {
                        item {
                            OutlinedButton(onClick = requestNotifications) {
                                Text(stringResource(R.string.settings_grant_notifications))
                            }
                        }
                    } else if (state.fullScreenIntentSettingsAvailable) {
                        item {
                            OutlinedButton(onClick = {
                                viewModel.fullScreenIntentSettingsIntent()?.let { intent ->
                                    runCatching { context.startActivity(intent) }
                                }
                            }) { Text(stringResource(R.string.settings_grant_full_screen_intent)) }
                        }
                    }
                }
            }

            item {
                RadioGroupRow(
                    title = stringResource(R.string.settings_aod_style),
                    options = AodStyle.entries.map { it to stringResource(it.labelRes) },
                    selected = settings.aodStyle,
                    onSelect = viewModel::setAodStyle,
                )
            }
            item { InfoText(stringResource(R.string.settings_aod_style_hint)) }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_aod_charging_ring),
                    summary = stringResource(R.string.settings_aod_charging_ring_summary),
                    checked = settings.aodChargingRing,
                    onCheckedChange = viewModel::setAodChargingRing,
                )
            }
            item {
                RadioGroupRow(
                    title = stringResource(R.string.settings_aod_ring_type),
                    options = AodRingType.entries.map { it to stringResource(it.labelRes) },
                    selected = settings.aodRingType,
                    onSelect = viewModel::setAodRingType,
                    enabled = settings.aodChargingRing,
                )
            }
            item {
                RadioGroupRow(
                    title = stringResource(R.string.settings_aod_refresh_rate),
                    summary = stringResource(R.string.settings_aod_refresh_rate_summary),
                    options = AodRefreshRate.entries.map { it to stringResource(it.labelRes) },
                    selected = settings.aodRefreshRate,
                    onSelect = viewModel::setAodRefreshRate,
                )
            }
            item {
                RadioGroupRow(
                    title = stringResource(R.string.settings_aod_precision),
                    summary = stringResource(R.string.settings_aod_precision_summary),
                    options = AodLevelPrecision.entries.map { it to stringResource(it.labelRes) },
                    selected = settings.aodLevelPrecision,
                    onSelect = viewModel::setAodLevelPrecision,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_aod_particles),
                    summary = stringResource(R.string.settings_aod_particles_summary),
                    checked = settings.aodParticles,
                    onCheckedChange = viewModel::setAodParticles,
                    enabled = settings.aodChargingRing,
                )
            }
            item {
                SliderRow(
                    title = stringResource(R.string.settings_aod_brightness),
                    valueLabel = { "${(it * 100).roundToInt()}%" },
                    value = settings.aodBrightness,
                    onValueChange = viewModel::setAodBrightness,
                    valueRange = 0.01f..1f,
                )
            }
            item {
                RadioGroupRow(
                    title = stringResource(R.string.settings_aod_burn_in),
                    summary = stringResource(R.string.settings_aod_burn_in_summary),
                    options = AodBurnInLevel.entries.map { it to stringResource(it.labelRes) },
                    selected = settings.aodBurnInLevel,
                    onSelect = viewModel::setAodBurnInLevel,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_aod_show_seconds),
                    summary = stringResource(R.string.settings_aod_show_seconds_summary),
                    checked = settings.aodShowSeconds,
                    onCheckedChange = viewModel::setAodShowSeconds,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_overlay_enabled),
                    summary = stringResource(R.string.settings_overlay_enabled_summary),
                    checked = settings.overlayEnabled,
                    onCheckedChange = viewModel::setOverlayEnabled,
                    enabled = state.overlayPermissionGranted,
                )
            }
            // Same single overlay grant, but only when the auto-launch block above is not already
            // showing it -- otherwise the identical button would appear twice in one section.
            if (!state.overlayPermissionGranted &&
                !(settings.aodEnabled && settings.aodAutoLaunch)
            ) {
                item {
                    OverlayGrantButton(onClick = {
                        runCatching { context.startActivity(viewModel.overlaySettingsIntent()) }
                    })
                }
            }

            // ------------------------------------------------------------------ Calibration
            item { SectionHeader(title = stringResource(R.string.settings_section_calibration)) }
            item {
                DesignCapacityField(
                    override = settings.designCapacityOverrideMah,
                    detected = state.detectedCapacityMah,
                    onSet = viewModel::setDesignCapacityOverride,
                )
            }

            if (state.supportsCurrent) {
                item {
                    RadioGroupRow(
                        title = stringResource(R.string.settings_current_unit),
                        options = listOf(
                            null to stringResource(R.string.settings_current_unit_auto),
                            CurrentNormalizer.CurrentUnit.MICROAMPS to
                                stringResource(R.string.settings_current_unit_ua),
                            CurrentNormalizer.CurrentUnit.MILLIAMPS to
                                stringResource(R.string.settings_current_unit_ma),
                        ),
                        selected = settings.currentUnitOverride,
                        onSelect = viewModel::setCurrentUnitOverride,
                    )
                }
                item {
                    RadioGroupRow(
                        title = stringResource(R.string.settings_current_sign),
                        options = listOf(
                            null to stringResource(R.string.settings_current_sign_auto),
                            CurrentNormalizer.SignConvention.STANDARD to
                                stringResource(R.string.settings_current_sign_standard),
                            CurrentNormalizer.SignConvention.INVERTED to
                                stringResource(R.string.settings_current_sign_inverted),
                        ),
                        selected = settings.currentSignOverride,
                        onSelect = viewModel::setCurrentSignOverride,
                    )
                }
                item {
                    StatusText(
                        stringResource(
                            R.string.settings_calibration_status,
                            state.calibrationDescription,
                        ),
                    )
                }
                item { InfoText(stringResource(R.string.settings_calibration_hint)) }
            } else {
                item { InfoText(stringResource(R.string.dashboard_no_current_support)) }
            }

            // ------------------------------------------------------------------ Data
            item { SectionHeader(title = stringResource(R.string.settings_section_data)) }
            item {
                SliderRow(
                    title = stringResource(R.string.settings_widget_refresh),
                    // Snap to 30 s increments in both the readout and the commit; the platform floor
                    // is 30 s and finer control here would imply precision the widget pipeline lacks.
                    valueLabel = { formatDuration((it / WIDGET_STEP_MS).roundToLong() * WIDGET_STEP_MS) },
                    value = settings.widgetRefreshMs.toFloat(),
                    onValueChange = {
                        val snapped = (it / WIDGET_STEP_MS).roundToLong() * WIDGET_STEP_MS
                        viewModel.setWidgetRefreshMs(snapped)
                    },
                    valueRange = SettingsRepository.MIN_WIDGET_REFRESH_MS.toFloat()..600_000f,
                )
            }
            item {
                SliderRow(
                    title = stringResource(R.string.settings_retention),
                    valueLabel = { stringResource(R.string.settings_retention_days, it.roundToInt()) },
                    value = settings.retentionDays.toFloat(),
                    onValueChange = { viewModel.setRetentionDays(it.roundToInt()) },
                    valueRange = 1f..365f,
                )
            }
            item {
                StatusText(
                    stringResource(R.string.settings_stored_samples, state.storedSampleCount),
                )
            }
            item {
                Row(Modifier.padding(vertical = 8.dp)) {
                    OutlinedButton(enabled = !exporting, onClick = { viewModel.export(ExportFormat.CSV) }) {
                        Text(stringResource(R.string.settings_export_csv))
                    }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(enabled = !exporting, onClick = { viewModel.export(ExportFormat.JSON) }) {
                        Text(stringResource(R.string.settings_export_json))
                    }
                }
            }
            item {
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(
                        text = stringResource(R.string.settings_battery_optimization),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    InfoText(stringResource(R.string.settings_battery_optimization_summary))
                    if (state.batteryOptimizationExempt) {
                        StatusText(stringResource(R.string.settings_battery_optimization_exempt))
                    } else {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(viewModel.batteryOptimizationIntent())
                                }
                            },
                        ) { Text(stringResource(R.string.settings_request_exemption)) }
                    }
                }
            }

            // ------------------------------------------------------------------ Privacy
            item { SectionHeader(title = stringResource(R.string.settings_section_privacy)) }
            item { InfoText(stringResource(R.string.settings_privacy_summary)) }
            item {
                SwitchRow(
                    title = stringResource(R.string.settings_per_app_usage),
                    summary = stringResource(R.string.settings_per_app_usage_summary),
                    checked = settings.perAppUsageEnabled,
                    onCheckedChange = viewModel::setPerAppUsageEnabled,
                )
            }

            // ------------------------------------------------------------------ About
            item { SectionHeader(title = stringResource(R.string.settings_section_about)) }
            item { StatusText(stringResource(R.string.settings_version, state.versionName)) }
            item {
                Column {
                    Text(
                        text = stringResource(R.string.settings_oem_caveats),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    InfoText(stringResource(R.string.oem_caveats_body))
                }
            }
            item {
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/**
 * Sampling-interval slider.
 *
 * Exposed in seconds rather than milliseconds because nobody thinks about a sampling period in
 * thousandths of a second, and the underlying setter clamps to the repository's own bounds anyway.
 */
@Composable
private fun IntervalSlider(
    title: String,
    valueMs: Long,
    onValueChange: (Long) -> Unit,
    summary: String? = null,
) {
    SliderRow(
        title = title,
        // Slider value is in seconds; the readout formats the equivalent millisecond duration so it
        // tracks the drag live rather than freezing at the last committed reading.
        valueLabel = { formatDuration(it.roundToInt() * 1000L) },
        value = (valueMs / 1000f),
        onValueChange = { onValueChange((it.roundToInt() * 1000L)) },
        valueRange = (SettingsRepository.MIN_INTERVAL_MS / 1000f)..
            (SettingsRepository.MAX_INTERVAL_MS / 1000f),
        summary = summary,
    )
}

/**
 * Design-capacity override.
 *
 * Held in local state while typing and committed only on an explicit Save, so a half-typed "1" does
 * not briefly become a 1 mAh battery and poison every derived estimate. Save on a blank or
 * non-positive field is a deliberate no-op, not a clear: removing the override is the Clear button's
 * job, and a "Save" that silently deletes the stored value -- leaving a state indistinguishable from
 * Clear -- is data loss nobody expects from a button with that label.
 */
@Composable
private fun DesignCapacityField(
    override: Float?,
    detected: Float?,
    onSet: (Float?) -> Unit,
) {
    var text by rememberSaveable(override) {
        mutableStateOf(override?.roundToInt()?.toString().orEmpty())
    }

    Column(Modifier.padding(vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.settings_design_capacity),
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { new -> text = new.filter { it.isDigit() }.take(6) },
            label = { Text(stringResource(R.string.settings_design_capacity_hint)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row {
            // Commit only a real, positive value. A blank or non-positive field is ignored rather
            // than passed through as null (which the repository treats as "remove") -- clearing the
            // override is exclusively the Clear button's job.
            Button(onClick = { text.toFloatOrNull()?.takeIf { it > 0f }?.let(onSet) }) {
                Text(stringResource(R.string.action_save))
            }
            if (override != null) {
                Spacer(Modifier.width(12.dp))
                OutlinedButton(
                    onClick = {
                        text = ""
                        onSet(null)
                    },
                ) { Text(stringResource(R.string.settings_capacity_clear)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        InfoText(
            if (detected != null) {
                stringResource(R.string.settings_design_capacity_detected, formatMah(detected))
            } else {
                stringResource(R.string.settings_design_capacity_undetected)
            },
        )
    }
}

/**
 * The single overlay-permission affordance for the Always-on section.
 *
 * SYSTEM_ALERT_WINDOW powers two separate features here -- opening the readout on charge and the
 * floating current panel -- so the copy names both, and the two call sites are guarded to render
 * this at most once: the same unlabelled button printed twice, a screenful apart, read as a bug.
 */
@Composable
private fun OverlayGrantButton(onClick: () -> Unit) {
    OutlinedButton(onClick = onClick) {
        Text(stringResource(R.string.settings_grant_overlay_combined))
    }
}

private const val WIDGET_STEP_MS = 30_000L
