package com.chargemeter.app.ui.aod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargemeter.app.data.settings.AodBurnInLevel
import com.chargemeter.app.data.settings.AodLevelPrecision
import com.chargemeter.app.data.settings.AodRefreshRate
import com.chargemeter.app.data.settings.AodRingType
import com.chargemeter.app.data.settings.AodStyle
import com.chargemeter.app.data.settings.SettingsRepository
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.repository.BatteryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class AlwaysOnUiState(
    val snapshot: BatterySnapshot = BatterySnapshot.Unknown,
    /**
     * The reading behind the four-column electrical readout, held back to
     * [AodRefreshRate.metricIntervalMs] so those numbers change more calmly than the percentage.
     * Always a real past snapshot -- never blended or smoothed -- just an older one.
     */
    val metricsSnapshot: BatterySnapshot = BatterySnapshot.Unknown,
    /**
     * The user's cadence choice, carried into the UI because the percentage's projection ticker runs
     * there rather than in this flow -- a 10 Hz state emission would recompose the whole screen, when
     * the only thing that needs to change ten times a second is one string.
     */
    val refreshRate: AodRefreshRate = AodRefreshRate.FAST,
    /**
     * How many decimals the percentage is drawn with. Carried alongside [refreshRate] and for the
     * same reason: it is consumed inside the ticking readout, not by this flow.
     */
    val levelPrecision: AodLevelPrecision = AodLevelPrecision.TWO,
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val brightness: Float = 0.15f,
    val burnInLevel: AodBurnInLevel = AodBurnInLevel.STANDARD,
    val showSeconds: Boolean = false,
    val style: AodStyle = AodStyle.MINIMAL,
    val chargingRing: Boolean = true,
    val ringType: AodRingType = AodRingType.GRADIENT,
    val particles: Boolean = true,
    val chargingDurationMs: Long? = null,
    /** Set when the charger is removed, which dismisses the AOD. */
    val shouldClose: Boolean = false,
)

@HiltViewModel
class AlwaysOnViewModel @Inject constructor(
    private val repository: BatteryRepository,
    settingsRepository: SettingsRepository,
) : ViewModel() {

    /**
     * Fallback charge-cycle start, used only when there is no persisted session to read.
     *
     * That happens when monitoring is switched off: nothing is tracking cycles, so the honest best
     * effort is "since this screen first saw a charger". Whenever the session tracker *is* running,
     * its start time wins -- see [uiState]. Kept as a flow rather than a plain field so a late first
     * plugged reading re-emits instead of being read once and missed.
     */
    private val fallbackStart = MutableStateFlow<Long?>(null)

    /**
     * True once we have seen a plugged-in reading. Without this, the AOD would close itself
     * immediately when opened manually while unplugged -- the very first snapshot would look like
     * an unplug event.
     */
    private var everSeenPlugged = false

    /**
     * The last reading the metric columns were allowed to see, so they can be held back to a slower
     * cadence than the percentage. Mutable VM state rather than a flow operator because the gate's
     * period is itself a setting that can change mid-session, and a `sample`-style operator would
     * have to be torn down and rebuilt -- restarting the poll along with it.
     */
    private var lastMetrics: BatterySnapshot = BatterySnapshot.Unknown

    /**
     * Samples independently of [BatteryRepository.latest] rather than reading it.
     *
     * `latest` is written only by the monitoring service, which this screen does not start, and
     * which the user may have switched off entirely -- in which case `latest` would sit on
     * [BatterySnapshot.Unknown] and the AOD would confidently display 0%. Worse, even with the
     * service running its interval widens to a minute while unplugged, so the discharge readout
     * would be up to 60 s stale on a screen the user is looking straight at.
     *
     * A dedicated poll at the user's chosen [AodRefreshRate] fixes both, in both charging and
     * discharging states. It is a defensible cost precisely here and nowhere else: this screen is
     * deliberately lit, and a sysfs read is orders of magnitude cheaper than the panel it is being
     * read for. The interval is passed as a flow, so changing the setting takes effect on the next
     * tick instead of tearing the stream down.
     */
    private val samples = repository.snapshotStream(
        settingsRepository.settings
            .map { it.aodRefreshRate.intervalMs }
            .distinctUntilChanged(),
    )

    val uiState: StateFlow<AlwaysOnUiState> = combine(
        samples,
        settingsRepository.settings,
        repository.observeOpenSession(),
        fallbackStart,
    ) { snapshot, settings, session, fallback ->
        if (snapshot.isPlugged) {
            everSeenPlugged = true
            if (fallback == null) fallbackStart.value = snapshot.timestamp
        }

        // Gate on the reading's own timestamp rather than on a wall clock, so the cadence is a
        // property of the data and cannot drift with recomposition or with an unrelated settings
        // emission re-running this block.
        if (snapshot.timestamp - lastMetrics.timestamp >= settings.aodRefreshRate.metricIntervalMs) {
            lastMetrics = snapshot
        }

        // The persisted session's start is the real one: the cycle began when the cable went in,
        // which is usually well before this screen was opened. Gated on being plugged in so a stale
        // open row left behind by an unclean shutdown cannot show a duration while on battery.
        val cycleStart = if (snapshot.isPlugged) session?.startTs ?: fallback else null

        AlwaysOnUiState(
            snapshot = snapshot,
            metricsSnapshot = lastMetrics,
            refreshRate = settings.aodRefreshRate,
            levelPrecision = settings.aodLevelPrecision,
            temperatureUnit = settings.temperatureUnit,
            brightness = settings.aodBrightness,
            burnInLevel = settings.aodBurnInLevel,
            showSeconds = settings.aodShowSeconds,
            style = settings.aodStyle,
            chargingRing = settings.aodChargingRing,
            ringType = settings.aodRingType,
            particles = settings.aodParticles,
            chargingDurationMs = cycleStart?.let { snapshot.timestamp - it }?.takeIf { it > 0 },
            shouldClose = everSeenPlugged && !snapshot.isPlugged && snapshot.timestamp != 0L,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AlwaysOnUiState(),
    )
}
