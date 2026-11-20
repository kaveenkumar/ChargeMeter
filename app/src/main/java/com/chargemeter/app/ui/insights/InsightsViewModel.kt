package com.chargemeter.app.ui.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.data.db.DailySummaryEntity
import com.chargemeter.app.data.db.HealthEstimateEntity
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.data.usage.AppUsage
import com.chargemeter.app.data.usage.UsageStatsDataSource
import com.chargemeter.app.domain.repository.BatteryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class InsightsUiState(
    val latestHealth: HealthEstimateEntity? = null,
    val healthHistory: List<HealthEstimateEntity> = emptyList(),
    val dailySummaries: List<DailySummaryEntity> = emptyList(),
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    /** True once a design capacity is known, whether detected or user-entered. */
    val hasDesignCapacity: Boolean = false,
    val perAppEnabled: Boolean = false,
    val perAppPermissionGranted: Boolean = false,
    val topApps: List<AppUsage> = emptyList(),
    val loaded: Boolean = false,
) {
    // All derived once at construction (plain vals, not get()) so they carry a stable identity for
    // the lifetime of this state instance. As get() properties every access re-computed the value
    // and, for the list, returned a fresh List; the insights screen reads healthTrend four times per
    // recomposition (size, chart values, min, max), so the chart could never skip and each pass
    // re-walked and re-reversed the history.

    /** Oldest-first health percentages, which is the direction a trend line must be drawn in. */
    val healthTrend: List<Float> = healthHistory.map { it.healthPct }.reversed()

    /** Averaged drain rates across the recorded days, ignoring days with no data for that state. */
    val avgScreenOnDrain: Float? =
        dailySummaries.mapNotNull { it.screenOnDrainPctPerHr }
            .takeIf { it.isNotEmpty() }?.average()?.toFloat()

    val avgScreenOffDrain: Float? =
        dailySummaries.mapNotNull { it.screenOffDrainPctPerHr }
            .takeIf { it.isNotEmpty() }?.average()?.toFloat()
}

@HiltViewModel
class InsightsViewModel @Inject constructor(
    private val repository: BatteryRepository,
    private val settingsRepository: SettingsRepository,
    private val usageStats: UsageStatsDataSource,
) : ViewModel() {

    /**
     * Usage data is fetched imperatively rather than as a Flow: UsageStatsManager offers no change
     * notifications, so there is nothing to observe. This holds the last query's result.
     */
    private val topApps = MutableStateFlow<List<AppUsage>>(emptyList())

    /**
     * Re-read on each refresh instead of cached, because the user can revoke usage access in system
     * settings while this screen is open and we would otherwise keep showing stale rows.
     */
    private val permissionGranted = MutableStateFlow(usageStats.hasPermission())

    val uiState: StateFlow<InsightsUiState> = combine(
        repository.observeLatestHealth(),
        repository.observeHealthEstimates(limit = HEALTH_HISTORY_LIMIT),
        repository.observeDailySummaries(limit = DAILY_LIMIT),
        settingsRepository.settings,
        combine(topApps, permissionGranted) { apps, granted -> apps to granted },
    ) { latest, history, summaries, settings, (apps, granted) ->
        InsightsUiState(
            latestHealth = latest,
            healthHistory = history,
            dailySummaries = summaries,
            temperatureUnit = settings.temperatureUnit,
            hasDesignCapacity = settings.designCapacityOverrideMah != null ||
                repository.detectedDesignCapacityMah() != null,
            perAppEnabled = settings.perAppUsageEnabled,
            perAppPermissionGranted = granted,
            topApps = if (settings.perAppUsageEnabled && granted) apps else emptyList(),
            loaded = true,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = InsightsUiState(),
    )

    /** Called when the screen resumes, so a grant made in system settings takes effect on return. */
    fun refreshUsage() {
        viewModelScope.launch {
            val granted = usageStats.hasPermission()
            permissionGranted.value = granted
            val enabled = settingsRepository.current().perAppUsageEnabled
            topApps.value = if (granted && enabled) usageStats.topApps() else emptyList()
        }
    }

    fun setPerAppEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPerAppUsageEnabled(enabled)
            if (enabled) refreshUsage() else topApps.value = emptyList()
        }
    }

    fun usageSettingsIntent() = usageStats.settingsIntent()

    private companion object {
        const val HEALTH_HISTORY_LIMIT = 60
        const val DAILY_LIMIT = 30
    }
}
