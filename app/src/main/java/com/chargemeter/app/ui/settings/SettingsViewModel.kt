package com.chargemeter.app.ui.settings

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.BuildConfig
import com.chargemeter.app.data.export.DataExporter
import com.chargemeter.app.data.export.ExportFormat
import com.chargemeter.app.data.export.ExportResult
import com.chargemeter.app.data.settings.AodBurnInLevel
import com.chargemeter.app.data.settings.AodLevelPrecision
import com.chargemeter.app.data.settings.AodRefreshRate
import com.chargemeter.app.data.settings.AodRingType
import com.chargemeter.app.data.settings.AodStyle
import com.chargemeter.app.data.settings.AppSettings
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.data.settings.ThemeMode
import com.chargemeter.app.domain.battery.CurrentNormalizer
import com.chargemeter.app.domain.repository.BatteryRepository
import com.chargemeter.app.notification.NotificationChannels
import com.chargemeter.app.service.MonitoringService
import com.chargemeter.app.ui.aod.AodLauncher
import com.chargemeter.app.ui.overlay.OverlayService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/** One-shot events the screen should surface as a snackbar. */
sealed interface SettingsEvent {
    data class ExportReady(val result: ExportResult, val format: ExportFormat) : SettingsEvent
    data object ExportFailed : SettingsEvent
}

data class SettingsUiState(
    val settings: AppSettings? = null,
    val detectedCapacityMah: Float? = null,
    val calibrationDescription: String = "",
    val storedSampleCount: Int = 0,
    val notificationsEnabled: Boolean = true,
    val overlayPermissionGranted: Boolean = false,
    /**
     * Whether the always-on readout can actually open itself when a charger is connected, and by
     * which route. Surfaced because the alternative is a toggle the platform silently ignores: the
     * user turns it on, nothing happens, and the app looks broken rather than un-permitted.
     */
    val aodAutoLaunchRoute: AodLauncher.Route = AodLauncher.Route.BLOCKED,
    /** Null below API 34, where the full-screen-intent grant is install-time and always held. */
    val fullScreenIntentSettingsAvailable: Boolean = false,
    val batteryOptimizationExempt: Boolean = false,
    val supportsDynamicColor: Boolean = false,
    val supportsCurrent: Boolean = true,
    val versionName: String = BuildConfig.VERSION_NAME,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val repository: BatteryRepository,
    private val exporter: DataExporter,
) : ViewModel() {

    /**
     * Values that live outside DataStore -- special-access grants, the sample count -- and so have
     * no Flow to observe. Refreshed on resume and after any action that could change them.
     */
    private val environment = MutableStateFlow(readEnvironment())

    private val _exporting = MutableStateFlow(false)
    val exporting: StateFlow<Boolean> = _exporting

    private val _events = MutableStateFlow<SettingsEvent?>(null)
    val events: StateFlow<SettingsEvent?> = _events

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        environment,
    ) { settings, env ->
        env.copy(settings = settings)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(),
    )

    private fun readEnvironment() = SettingsUiState(
        detectedCapacityMah = repository.detectedDesignCapacityMah(),
        calibrationDescription = repository.calibrationDescription(),
        notificationsEnabled = NotificationChannels.areNotificationsEnabled(context),
        overlayPermissionGranted = OverlayService.canDrawOverlays(context),
        aodAutoLaunchRoute = AodLauncher.route(context),
        fullScreenIntentSettingsAvailable = AodLauncher.fullScreenIntentSettingsIntent(context) != null,
        batteryOptimizationExempt = isIgnoringBatteryOptimizations(),
        supportsDynamicColor = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S,
        supportsCurrent = repository.supportsCurrentNow(),
    )

    fun refreshEnvironment() {
        viewModelScope.launch {
            val count = repository.sampleCount()
            environment.value = readEnvironment().copy(storedSampleCount = count)
        }
    }

    fun consumeEvent() {
        _events.value = null
    }

    // --- Monitoring ---

    fun setMonitoringEnabled(enabled: Boolean) = update {
        settingsRepository.setMonitoringEnabled(enabled)
        if (enabled) MonitoringService.start(context) else MonitoringService.stop(context)
    }

    fun setPersistentNotification(value: Boolean) = update {
        settingsRepository.setPersistentNotification(value)
    }

    fun setChargingIntervalMs(value: Long) = update {
        settingsRepository.setChargingIntervalMs(value)
    }

    fun setIdleIntervalMs(value: Long) = update { settingsRepository.setIdleIntervalMs(value) }

    // --- Display ---

    fun setTemperatureUnit(value: TemperatureUnit) = update {
        settingsRepository.setTemperatureUnit(value)
    }

    fun setThemeMode(value: ThemeMode) = update { settingsRepository.setThemeMode(value) }

    fun setDynamicColor(value: Boolean) = update { settingsRepository.setDynamicColor(value) }

    // --- Alerts ---

    fun setTargetChargePct(value: Int) = update { settingsRepository.setTargetChargePct(value) }

    fun setAlertOnTargetReached(value: Boolean) = update {
        settingsRepository.setAlertOnTargetReached(value)
    }

    fun setOverheatThresholdC(value: Float) = update {
        settingsRepository.setOverheatThresholdC(value)
    }

    fun setAlertOnOverheat(value: Boolean) = update { settingsRepository.setAlertOnOverheat(value) }

    fun setLowBatteryThresholdPct(value: Int) = update {
        settingsRepository.setLowBatteryThresholdPct(value)
    }

    fun setAlertOnLowBattery(value: Boolean) = update {
        settingsRepository.setAlertOnLowBattery(value)
    }

    fun setUnplugReminder(value: Boolean) = update { settingsRepository.setUnplugReminder(value) }

    fun setPlugChime(value: Boolean) = update { settingsRepository.setPlugChime(value) }

    // --- Always-on / overlay ---

    fun setAodEnabled(value: Boolean) = update { settingsRepository.setAodEnabled(value) }

    fun setAodAutoLaunch(value: Boolean) = update { settingsRepository.setAodAutoLaunch(value) }

    fun setAodLaunchOnOpen(value: Boolean) = update { settingsRepository.setAodLaunchOnOpen(value) }

    fun setAodBrightness(value: Float) = update { settingsRepository.setAodBrightness(value) }

    fun setAodBurnInLevel(value: AodBurnInLevel) = update {
        settingsRepository.setAodBurnInLevel(value)
    }

    fun setAodShowSeconds(value: Boolean) = update { settingsRepository.setAodShowSeconds(value) }

    fun setAodStyle(value: AodStyle) = update { settingsRepository.setAodStyle(value) }

    fun setAodChargingRing(value: Boolean) = update {
        settingsRepository.setAodChargingRing(value)
    }

    fun setAodRingType(value: AodRingType) = update { settingsRepository.setAodRingType(value) }

    fun setAodParticles(value: Boolean) = update { settingsRepository.setAodParticles(value) }

    fun setAodRefreshRate(value: AodRefreshRate) =
        update { settingsRepository.setAodRefreshRate(value) }

    fun setAodLevelPrecision(value: AodLevelPrecision) =
        update { settingsRepository.setAodLevelPrecision(value) }

    /**
     * Enabling the overlay without the grant is a no-op on the service side, so the setting is only
     * written when the permission is actually held; otherwise the UI would show it as on while
     * nothing appeared on screen.
     */
    fun setOverlayEnabled(value: Boolean) = update {
        if (value && !OverlayService.canDrawOverlays(context)) return@update
        settingsRepository.setOverlayEnabled(value)
        if (value) OverlayService.start(context) else OverlayService.stop(context)
    }

    fun overlaySettingsIntent(): Intent = OverlayService.overlaySettingsIntent(context)

    /**
     * Where to send the user to allow full-screen notifications, which is the fallback route for
     * opening the always-on readout on charge. Null below API 34, where there is no such screen.
     */
    fun fullScreenIntentSettingsIntent(): Intent? =
        AodLauncher.fullScreenIntentSettingsIntent(context)

    // --- Calibration ---

    fun setDesignCapacityOverride(value: Float?) = update {
        settingsRepository.setDesignCapacityOverride(value)
    }

    fun setCurrentUnitOverride(value: CurrentNormalizer.CurrentUnit?) = update {
        settingsRepository.setCurrentUnitOverride(value)
        repository.refreshCalibration()
        environment.value = environment.value.copy(
            calibrationDescription = repository.calibrationDescription(),
        )
    }

    fun setCurrentSignOverride(value: CurrentNormalizer.SignConvention?) = update {
        settingsRepository.setCurrentSignOverride(value)
        repository.refreshCalibration()
        environment.value = environment.value.copy(
            calibrationDescription = repository.calibrationDescription(),
        )
    }

    // --- Data ---

    fun setWidgetRefreshMs(value: Long) = update { settingsRepository.setWidgetRefreshMs(value) }

    fun setRetentionDays(value: Int) = update { settingsRepository.setRetentionDays(value) }

    fun setPerAppUsageEnabled(value: Boolean) = update {
        settingsRepository.setPerAppUsageEnabled(value)
    }

    fun export(format: ExportFormat) {
        if (exporting.value) return
        _exporting.value = true
        viewModelScope.launch {
            try {
                _events.value = runCatching { exporter.export(format) }
                    .fold(
                        onSuccess = { SettingsEvent.ExportReady(it, format) },
                        // Full storage, or a locale/permission edge case. Report it rather than
                        // silently doing nothing.
                        onFailure = { if (it is CancellationException) throw it else SettingsEvent.ExportFailed },
                    )
            } finally { _exporting.value = false }
        }
    }

    fun shareIntent(result: ExportResult, format: ExportFormat): Intent =
        exporter.shareIntent(result, format)

    // --- Battery optimisation ---

    private fun isIgnoringBatteryOptimizations(): Boolean = runCatching {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    /**
     * The system optimisation list, *not* the per-app request dialog.
     *
     * `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` would be one tap instead of three, but it
     * requires `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, which Play restricts to apps that genuinely
     * cannot function without the exemption. A battery monitor gets *less accurate* without it,
     * which is not the same claim, so the app trades the nicer flow for a clean policy position and
     * declares no permission at all. The copy tells the user they need to find ChargeMeter in the
     * list, because a settings screen that does not obviously relate to what you just tapped is
     * worse than an extra sentence.
     */
    fun batteryOptimizationIntent(): Intent =
        Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    fun notificationSettingsIntent(): Intent = Intent(
        AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS,
    ).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)

    private inline fun update(crossinline block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
