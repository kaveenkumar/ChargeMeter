package com.chargemeter.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.data.settings.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Only the state the root needs: theming and whether onboarding has been completed. */
data class MainUiState(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val onboardingComplete: Boolean = true,
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    /**
     * Whether opening the app should route straight to the always-on display. Read once at launch
     * rather than observed, so toggling the setting while the app is open does not suddenly throw
     * the user into the readout -- the decision belongs to the moment of opening. Reads the persisted
     * value directly, so it reflects the real setting rather than the flow's initial default.
     */
    suspend fun shouldLaunchAodOnOpen(): Boolean = settingsRepository.current().aodLaunchOnOpen

    val uiState: StateFlow<MainUiState> = settingsRepository.settings
        .map { s ->
            MainUiState(
                themeMode = s.themeMode,
                dynamicColor = s.dynamicColor,
                onboardingComplete = s.onboardingComplete,
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            // Default to onboardingComplete = true so the very first frame, before DataStore has
            // been read, does not flash the onboarding flow at a returning user.
            initialValue = MainUiState(),
        )
}
