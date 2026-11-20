package com.chargemeter.app.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.data.db.ChargingSessionEntity
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.repository.BatteryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HistoryUiState(
    val sessions: List<ChargingSessionEntity> = emptyList(),
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val loaded: Boolean = false,
)

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val repository: BatteryRepository,
) : ViewModel() {

    val uiState: StateFlow<HistoryUiState> = combine(
        repository.observeSessions(limit = SESSION_LIMIT),
        repository.temperatureUnitFlow,
    ) { sessions, unit ->
        HistoryUiState(sessions = sessions, temperatureUnit = unit, loaded = true)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HistoryUiState(),
    )

    fun deleteSession(id: Long) {
        viewModelScope.launch { repository.deleteSession(id) }
    }

    private companion object {
        /**
         * The list is capped rather than paged. At a few sessions a day, 200 rows is months of
         * history and comfortably inside what a LazyColumn handles without pagination machinery;
         * the retention worker prunes anything older anyway.
         */
        const val SESSION_LIMIT = 200
    }
}
