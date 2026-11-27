package com.chargemeter.app.ui.dashboard

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.data.settings.AppSettings
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.battery.BatteryEstimator
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.repository.BatteryRepository
import com.chargemeter.app.domain.session.ChargingSessionTracker
import com.chargemeter.app.domain.session.LiveSessionStats
import com.chargemeter.app.service.MonitoringService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DashboardUiState(
    val snapshot: BatterySnapshot = BatterySnapshot.Unknown,
    val hasData: Boolean = false,
    val monitoringEnabled: Boolean = false,
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val targetChargePct: Int = 85,
    val supportsCurrent: Boolean = true,
    val currentHistory: List<Float> = emptyList(),
    val etaMs: Long? = null,
    val isEtaToFull: Boolean = true,
    val liveSession: LiveSessionStats? = null,
    val aodEnabled: Boolean = true,
    /** Percent-per-hour derived from the in-memory sample window; the ETA fallback. */
    val recentRatePctPerHour: Float? = null,
)

@HiltViewModel
class DashboardViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: BatteryRepository,
    private val settingsRepository: SettingsRepository,
    private val sessionTracker: ChargingSessionTracker,
) : ViewModel() {

    /**
     * Whether this device reports current at all. Read once: it is a hardware fact that cannot
     * change during a process lifetime, and the check itself touches sysfs.
     */
    private val supportsCurrent: Boolean = repository.supportsCurrentNow()

    val uiState: StateFlow<DashboardUiState> = combine(
        repository.latest,
        repository.recentSnapshots,
        settingsRepository.settings,
    ) { snapshot, recent, settings ->
        buildState(snapshot, recent, settings)
    }.stateIn(
        scope = viewModelScope,
        // WhileSubscribed with a timeout: keeps the combine alive across a configuration change
        // without leaving it running once the screen is genuinely gone.
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(supportsCurrent = supportsCurrent),
    )

    private fun buildState(
        snapshot: BatterySnapshot,
        recent: List<BatterySnapshot>,
        settings: AppSettings,
    ): DashboardUiState {
        val rate = recentRatePctPerHour(recent)
        val charging = snapshot.isCharging && snapshot.isPlugged

        val eta = if (charging) {
            BatteryEstimator.timeToTargetMs(snapshot, settings.targetChargePct, rate)
                // If the battery is already past the user's target, fall back to time-to-100 so
                // the card shows something useful rather than going blank.
                ?: BatteryEstimator.timeToTargetMs(snapshot, 100, rate)
        } else {
            BatteryEstimator.timeToEmptyMs(snapshot, rate)
        }

        return DashboardUiState(
            snapshot = snapshot,
            hasData = snapshot.timestamp != 0L,
            monitoringEnabled = settings.monitoringEnabled,
            temperatureUnit = settings.temperatureUnit,
            targetChargePct = settings.targetChargePct,
            supportsCurrent = supportsCurrent,
            currentHistory = recent.mapNotNull { it.currentMa },
            etaMs = eta,
            isEtaToFull = charging,
            // The disabled setting arrives before asynchronous service/session cleanup.
            // Hide the card immediately instead of retaining a stale tracker snapshot.
            liveSession = if (settings.monitoringEnabled) sessionTracker.liveSessionStats() else null,
            aodEnabled = settings.aodEnabled,
            recentRatePctPerHour = rate,
        )
    }

    /**
     * Derives percent-per-hour from the oldest and newest samples in the live window.
     *
     * Returns null unless the window spans at least a few minutes: over a shorter span the level
     * has usually not changed at all, and dividing a 0- or 1-point delta by a tiny time base
     * produces a wildly overconfident rate (a single 1% tick over 20 seconds extrapolates to
     * 180%/h).
     */
    private fun recentRatePctPerHour(recent: List<BatterySnapshot>): Float? {
        if (recent.size < 2) return null
        val first = recent.first()
        val last = recent.last()
        val spanMs = last.timestamp - first.timestamp
        if (spanMs < MIN_RATE_SPAN_MS) return null
        val hours = spanMs / 3_600_000f
        return (last.levelPct - first.levelPct) / hours
    }

    fun setMonitoringEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setMonitoringEnabled(enabled)
            if (enabled) MonitoringService.start(context) else MonitoringService.stop(context)
        }
    }

    private companion object {
        /** Three minutes of samples before we trust a rate estimate. */
        const val MIN_RATE_SPAN_MS = 180_000L
    }
}
