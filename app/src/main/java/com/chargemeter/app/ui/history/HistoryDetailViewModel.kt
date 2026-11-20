package com.chargemeter.app.ui.history

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.data.db.BatterySampleEntity
import com.chargemeter.app.data.db.ChargingSessionEntity
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.battery.BatteryEstimator
import com.chargemeter.app.domain.repository.BatteryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HistoryDetailUiState(
    val session: ChargingSessionEntity? = null,
    val samples: List<BatterySampleEntity> = emptyList(),
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    /** Percentage points per hour over the session, or null if it was too short to be meaningful. */
    val speedPctPerHour: Float? = null,
    val loaded: Boolean = false,
) {
    // Mapped once at construction (plain vals, not get()) so each series has a stable list identity
    // for the lifetime of this state instance. As get() properties they re-mapped the samples --
    // and handed back a fresh List every time -- on each access; the detail screen reads each series
    // twice per recomposition (once for the chart, once for its content description), so nothing
    // could ever compare equal and Compose was forced to re-run the charts and re-scan `samples`
    // repeatedly.
    val currentSeries: List<Float> = samples.mapNotNull { it.currentMa }
    val levelSeries: List<Float> = samples.map { it.levelPct.toFloat() }
    val tempSeries: List<Float> = samples.mapNotNull { it.tempC }
}

@HiltViewModel
class HistoryDetailViewModel @Inject constructor(
    private val repository: BatteryRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    /**
     * The route argument. Navigation supplies it as a string, and a malformed value yields -1,
     * which simply matches no row -- the screen then renders its empty state rather than throwing.
     */
    private val sessionId: Long =
        savedStateHandle.get<String>(ARG_SESSION_ID)?.toLongOrNull()
            ?: savedStateHandle.get<Long>(ARG_SESSION_ID)
            ?: -1L

    val uiState: StateFlow<HistoryDetailUiState> = combine(
        repository.observeSession(sessionId),
        repository.observeSessionSamples(sessionId),
        repository.temperatureUnitFlow,
    ) { session, samples, unit ->
        HistoryDetailUiState(
            session = session,
            samples = samples,
            temperatureUnit = unit,
            speedPctPerHour = session?.let { s ->
                val end = s.endTs ?: return@let null
                val endPct = s.endPct ?: return@let null
                BatteryEstimator.chargingSpeedPctPerHour(s.startPct, endPct, end - s.startTs)
            },
            loaded = true,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HistoryDetailUiState(),
    )

    /**
     * One-shot signal that the session row has actually been removed. The screen observes this and
     * navigates back exactly once.
     *
     * Navigation is deliberately kept out of this ViewModel. Popping the detail entry clears the
     * ViewModel and cancels [viewModelScope]; holding the nav lambda here and invoking it from the
     * delete coroutine risks tearing down the very scope the delete runs in. Committing the delete
     * first and letting the UI react to this flag decouples the two.
     */
    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    /**
     * Guards against a second confirm tap. Two taps can be dispatched before the dialog recomposes
     * away, and without this guard each would launch its own delete and its own back-navigation --
     * popping the user clean past the history list to the dashboard. All reads and writes happen on
     * the main thread (Compose click handlers plus [viewModelScope]'s main dispatcher), so a plain
     * flag is sufficient; no synchronisation is needed.
     */
    private var deleteRequested = false

    fun delete() {
        if (deleteRequested) return
        deleteRequested = true
        viewModelScope.launch {
            repository.deleteSession(sessionId)
            _deleted.value = true
        }
    }

    companion object {
        const val ARG_SESSION_ID = "sessionId"
    }
}
