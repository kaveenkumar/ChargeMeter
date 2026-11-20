package com.chargemeter.app.ui.onboarding

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.notification.NotificationChannels
import com.chargemeter.app.service.MonitoringService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class OnboardingUiState(
    val notificationsGranted: Boolean = false,
    val monitoringEnabled: Boolean = false,
    val batteryOptimizationExempt: Boolean = false,
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(readState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private fun readState() = OnboardingUiState(
        notificationsGranted = NotificationChannels.areNotificationsEnabled(context),
        monitoringEnabled = false,
        batteryOptimizationExempt = runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false),
    )

    /** Called on resume and after each permission result; grants happen outside this process. */
    fun refresh() {
        viewModelScope.launch {
            val settings = settingsRepository.current()
            _uiState.value = readState().copy(monitoringEnabled = settings.monitoringEnabled)
        }
    }

    fun enableMonitoring() {
        viewModelScope.launch {
            settingsRepository.setMonitoringEnabled(true)
            MonitoringService.start(context)
            _uiState.value = _uiState.value.copy(monitoringEnabled = true)
        }
    }

    /** Marks onboarding done, which swaps the root composable over to the app proper. */
    fun complete() {
        viewModelScope.launch { settingsRepository.setOnboardingComplete(true) }
    }

    /**
     * The system optimisation list. Not the per-app dialog: that needs
     * `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, a Play-restricted permission this app deliberately
     * does not declare. See [com.chargemeter.app.ui.settings.SettingsViewModel.batteryOptimizationIntent].
     */
    fun batteryOptimizationIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
}
