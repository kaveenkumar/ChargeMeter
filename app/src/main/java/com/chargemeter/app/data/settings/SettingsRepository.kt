package com.chargemeter.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.chargemeter.app.domain.battery.CurrentNormalizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Theme preference; DYNAMIC colour is a separate toggle since it composes with all three. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class TemperatureUnit { CELSIUS, FAHRENHEIT }

/**
 * Always-on display style. Separate from [ThemeMode] on purpose: the AOD is always dark regardless
 * of the app's theme, and these presets differ in properties that matter for a screen left lit for
 * hours -- blue-light content, absolute luminance and burn-in risk -- not merely in hue.
 *
 * Stored by name, so entries may be added freely; renaming or removing one falls back to the
 * default rather than throwing on existing data.
 */
enum class AodStyle { MINIMAL, AMBER, MONO, NOCTURNE, VIOLET, ICE }

/**
 * How the always-on gauge is drawn. Purely visual, with one exception worth knowing about:
 * [FILLED] lights the ring's whole interior rather than a thin band, which on an OLED panel is
 * genuinely more power for the same information. The others are all stroke-only.
 *
 * Stored by name, same forward-compatibility contract as [AodStyle].
 */
enum class AodRingType { GRADIENT, SOLID, BARS, FILLED }

/**
 * How hard the always-on display works to avoid marking an OLED panel.
 *
 * Burn-in is cumulative and irreversible: a pixel driven bright for hours ages faster than its
 * neighbours, and the ghost that leaves is permanent. The two levers are *where* a lit pixel is and
 * *how hard* it is driven, and this enum picks how much of each to spend.
 *
 *  - [OFF] -- nothing moves. Honest option for an LCD panel, which does not age this way, and for
 *    anyone who finds any drift at all distracting.
 *  - [STANDARD] -- the whole layout drifts slowly on both axes. Enough to stop any glyph owning a
 *    fixed set of pixels, and invisible while you are reading it.
 *  - [STRONG] -- a wider drift, an extra counter-motion on the gauge specifically, and a slow
 *    brightness cycle down and back. The gauge earns its own treatment because it is the one element
 *    that draws a fixed bright arc in a fixed place, which is precisely the shape that marks a panel.
 *    The trade-off is real and not hidden: contents move visibly further, and the display gets
 *    perceptibly dimmer at the bottom of the cycle.
 *
 * The dp amplitudes and cycle periods deliberately live in the UI layer
 * ([com.chargemeter.app.ui.aod.AodBurnIn]), not here -- this layer stores the choice, not the
 * geometry.
 *
 * Stored by name, same forward-compatibility contract as [AodStyle].
 */
enum class AodBurnInLevel {
    OFF,
    STANDARD,
    STRONG,
    ;

    val enabled: Boolean get() = this != OFF
}

/**
 * How often the always-on display re-reads the battery, in both charging and discharging states.
 *
 * Applies only while the AOD is on screen. It has its own knob rather than reusing the monitoring
 * intervals because the trade-off is completely different: the monitoring service samples in the
 * background with the screen off, where a tighter interval is pure cost, whereas here the panel is
 * already lit and a sysfs read is a rounding error against it.
 *
 * The ceiling on smoothness is the hardware, not this setting. Many fuel gauges refresh
 * `CHARGE_COUNTER` only every 10-30 s, and polling faster than the gauge updates returns the same
 * number repeatedly -- so on those devices [FAST] costs twice the reads for identical output.
 *
 * Stored by name, same forward-compatibility contract as [AodStyle].
 */
enum class AodRefreshRate(val intervalMs: Long) {
    FAST(500L),
    NORMAL(1_000L),
    ECONOMY(2_000L),
    ;

    /**
     * How often the electrical readout below the gauge is allowed to change.
     *
     * Deliberately slower than [intervalMs] and derived rather than separately configurable. The
     * percentage benefits from every sample it can get; a current reading that flickers twice a
     * second is simply unreadable, and four numbers redrawing at that rate on a screen left lit all
     * night is cost with negative value. Capped so the slowest setting does not push the readout out
     * to four seconds, at which point it looks frozen rather than calm.
     */
    val metricIntervalMs: Long get() = minOf(intervalMs * 2, MAX_METRIC_INTERVAL_MS)

    /**
     * How often the percentage re-projects itself between sensor readings, or null to never do it.
     *
     * This is the knob that makes the decimals actually move, and it is a different problem from
     * [intervalMs]. Polling faster cannot beat the fuel gauge, which on many devices refreshes only
     * every 10-30 s; between those refreshes the level is instead dead-reckoned from measured current
     * (see [com.chargemeter.app.domain.battery.LevelExtrapolator]), and this is the rate at which
     * that projection is recomputed.
     *
     * Only the percentage ticks this fast, and the cost is one text re-measure per tick. [ECONOMY]
     * opts out entirely: someone who chose the lowest-drain sampling did not ask for a 10 Hz readout.
     */
    val projectionTickMs: Long? get() = when (this) {
        FAST -> 100L
        NORMAL -> 250L
        ECONOMY -> null
    }

    private companion object {
        const val MAX_METRIC_INTERVAL_MS = 2_000L
    }
}

/**
 * How many decimals the always-on percentage is drawn with.
 *
 * This is a *display* choice and nothing more -- both options render the same projected value, which
 * is dead-reckoned from measured current either way. What changes is how often the last digit is
 * allowed to move, and that is pure arithmetic rather than taste:
 *
 * At 2 A into a 5000 mAh cell the level climbs about 0.011 %/s, so
 *
 *  - [TWO] -- 0.01 % steps, meaning the last digit can change roughly *once a second* no matter how
 *    fast the screen is polled or projected. Calmer, and honest about the resolution most people
 *    care about.
 *  - [THREE] -- 0.001 % steps, about ten changes a second at the same current. The extra motion is
 *    real measured charge, not invented; it just resolves a finer slice of it.
 *
 * There is deliberately no fourth decimal. 0.0001 % of a 5000 mAh cell is 5 µAh, which is below both
 * the projection's own error and anything the fuel gauge could corroborate -- it would be motion for
 * its own sake, which is the one thing this readout must not do.
 *
 * Note that at low currents neither option churns: the digit rate follows the current, so a phone
 * sipping 200 mA moves the third decimal about as often as [TWO] moves the second at 2 A. That is
 * the physics showing through, and it is the correct behaviour.
 *
 * Stored by name, same forward-compatibility contract as [AodStyle].
 */
enum class AodLevelPrecision(val decimals: Int) {
    TWO(2),
    THREE(3),
}

/** Everything the user can configure, read as one snapshot to keep call sites simple. */
data class AppSettings(
    val monitoringEnabled: Boolean,
    val persistentNotification: Boolean,
    val chargingIntervalMs: Long,
    val idleIntervalMs: Long,
    val temperatureUnit: TemperatureUnit,
    val themeMode: ThemeMode,
    val dynamicColor: Boolean,
    val targetChargePct: Int,
    val alertOnTargetReached: Boolean,
    val overheatThresholdC: Float,
    val alertOnOverheat: Boolean,
    val lowBatteryThresholdPct: Int,
    val alertOnLowBattery: Boolean,
    val unplugReminder: Boolean,
    val plugChime: Boolean,
    val designCapacityOverrideMah: Float?,
    val currentUnitOverride: CurrentNormalizer.CurrentUnit?,
    val currentSignOverride: CurrentNormalizer.SignConvention?,
    val aodEnabled: Boolean,
    val aodAutoLaunch: Boolean,
    /**
     * Open the always-on display immediately when the app is launched. A backup to
     * [aodAutoLaunch] for devices whose aggressive background management blocks the automatic
     * launch: a phone automation (e.g. Samsung Modes and Routines) that opens the app on charge is
     * a user-initiated foreground launch, exempt from the background-activity-launch rules that
     * make [aodAutoLaunch] unreliable, so routing straight to the readout on open makes that path
     * work every time. Off by default so a normal open still lands on the dashboard.
     */
    val aodLaunchOnOpen: Boolean,
    val aodBrightness: Float,
    val aodBurnInLevel: AodBurnInLevel,
    val aodShowSeconds: Boolean,
    val aodStyle: AodStyle,
    val aodChargingRing: Boolean,
    val aodRingType: AodRingType,
    val aodParticles: Boolean,
    val aodRefreshRate: AodRefreshRate,
    val aodLevelPrecision: AodLevelPrecision,
    val overlayEnabled: Boolean,
    val widgetRefreshMs: Long,
    val retentionDays: Int,
    val perAppUsageEnabled: Boolean,
    val onboardingComplete: Boolean,
) {
    /** The sampling period to use right now, given whether charge is flowing. */
    fun intervalFor(charging: Boolean): Long = if (charging) chargingIntervalMs else idleIntervalMs
}

/**
 * Settings persistence over DataStore Preferences.
 *
 * Every alert defaults to off, so the app is silent until asked.
 *
 * The sampling defaults are 1 s while charging and 60 s on battery, and the asymmetry is the whole
 * point rather than an oversight. While charging, the samples are paid for by the charger and the
 * wake lock is already held, so the only question is what resolution the charge curve deserves; on
 * battery, every sample is paid for by the thing being measured, which is the one cost a battery
 * monitor has no excuse for.
 *
 * The tempting mistake -- made and reverted here -- is to raise the battery cadence so the *live
 * readout* stops lagging. It does not need this loop: the always-on display polls the sensor itself
 * and projects between reads ([AodRefreshRate]), and the dashboard is only visible while the app is
 * in the foreground. So the coarse cadence costs resolution in the logged discharge curve and nothing
 * the user can see, and a minute is ample resolution for a curve that takes hours.
 *
 * Two properties of the code keep even the charging cadence honest, and they are worth knowing before
 * changing either default:
 *
 *  1. No wake lock is ever taken on battery ([com.chargemeter.app.service.MonitoringService]), so the
 *     idle interval is a ceiling rather than a promise -- the loop only advances while the device is
 *     already awake, and a dozing phone is never woken to be measured.
 *  2. Persistence is downsampled independently of sampling. [com.chargemeter.app.domain.session]'s
 *     tracker writes a row only on a significant change or after a 60 s gap, with a 2 s floor between
 *     rows, so raising the sample rate does not multiply database writes or storage.
 *
 * Both are user-adjustable in Settings between [MIN_INTERVAL_MS] and [MAX_INTERVAL_MS], so a user who
 * wants a second-by-second discharge log can have one, having been told what it costs.
 */
@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {

    val settings: Flow<AppSettings> = dataStore.data.map { prefs -> prefs.toAppSettings() }

    /** Narrow projections, so hot paths do not re-read or recompose on unrelated changes. */
    val samplingIntervalCharging: Flow<Long> = settings.map { it.chargingIntervalMs }
    val designCapacityOverride: Flow<Float?> = settings.map { it.designCapacityOverrideMah }
    val monitoringEnabled: Flow<Boolean> = settings.map { it.monitoringEnabled }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setMonitoringEnabled(value: Boolean) = put(Keys.MONITORING_ENABLED, value)
    suspend fun setPersistentNotification(value: Boolean) = put(Keys.PERSISTENT_NOTIFICATION, value)
    suspend fun setChargingIntervalMs(value: Long) =
        put(Keys.CHARGING_INTERVAL_MS, value.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS))

    suspend fun setIdleIntervalMs(value: Long) =
        put(Keys.IDLE_INTERVAL_MS, value.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS))

    suspend fun setTemperatureUnit(value: TemperatureUnit) = put(Keys.TEMPERATURE_UNIT, value.name)
    suspend fun setThemeMode(value: ThemeMode) = put(Keys.THEME_MODE, value.name)
    suspend fun setDynamicColor(value: Boolean) = put(Keys.DYNAMIC_COLOR, value)
    suspend fun setTargetChargePct(value: Int) = put(Keys.TARGET_CHARGE_PCT, value.coerceIn(50, 100))
    suspend fun setAlertOnTargetReached(value: Boolean) = put(Keys.ALERT_TARGET, value)
    suspend fun setOverheatThresholdC(value: Float) =
        put(Keys.OVERHEAT_THRESHOLD_C, value.coerceIn(30f, 60f))

    suspend fun setAlertOnOverheat(value: Boolean) = put(Keys.ALERT_OVERHEAT, value)
    suspend fun setLowBatteryThresholdPct(value: Int) =
        put(Keys.LOW_BATTERY_PCT, value.coerceIn(1, 50))

    suspend fun setAlertOnLowBattery(value: Boolean) = put(Keys.ALERT_LOW_BATTERY, value)
    suspend fun setUnplugReminder(value: Boolean) = put(Keys.UNPLUG_REMINDER, value)
    suspend fun setPlugChime(value: Boolean) = put(Keys.PLUG_CHIME, value)

    /** Pass null to clear the override and fall back to PowerProfile detection. */
    suspend fun setDesignCapacityOverride(value: Float?) {
        dataStore.edit { prefs ->
            if (value == null || value <= 0f) prefs.remove(Keys.DESIGN_CAPACITY_MAH)
            else prefs[Keys.DESIGN_CAPACITY_MAH] = value
        }
    }

    suspend fun setCurrentUnitOverride(value: CurrentNormalizer.CurrentUnit?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(Keys.CURRENT_UNIT_OVERRIDE)
            else prefs[Keys.CURRENT_UNIT_OVERRIDE] = value.name
        }
    }

    suspend fun setCurrentSignOverride(value: CurrentNormalizer.SignConvention?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(Keys.CURRENT_SIGN_OVERRIDE)
            else prefs[Keys.CURRENT_SIGN_OVERRIDE] = value.name
        }
    }

    suspend fun setAodEnabled(value: Boolean) = put(Keys.AOD_ENABLED, value)
    suspend fun setAodAutoLaunch(value: Boolean) = put(Keys.AOD_AUTO_LAUNCH, value)
    suspend fun setAodLaunchOnOpen(value: Boolean) = put(Keys.AOD_LAUNCH_ON_OPEN, value)
    suspend fun setAodBrightness(value: Float) = put(Keys.AOD_BRIGHTNESS, value.coerceIn(0.01f, 1f))
    suspend fun setAodBurnInLevel(value: AodBurnInLevel) = put(Keys.AOD_BURN_IN_LEVEL, value.name)
    suspend fun setAodShowSeconds(value: Boolean) = put(Keys.AOD_SHOW_SECONDS, value)
    suspend fun setAodStyle(value: AodStyle) = put(Keys.AOD_STYLE, value.name)
    suspend fun setAodChargingRing(value: Boolean) = put(Keys.AOD_CHARGING_RING, value)
    suspend fun setAodRingType(value: AodRingType) = put(Keys.AOD_RING_TYPE, value.name)
    suspend fun setAodParticles(value: Boolean) = put(Keys.AOD_PARTICLES, value)
    suspend fun setAodRefreshRate(value: AodRefreshRate) = put(Keys.AOD_REFRESH_RATE, value.name)
    suspend fun setAodLevelPrecision(value: AodLevelPrecision) =
        put(Keys.AOD_LEVEL_PRECISION, value.name)

    suspend fun setOverlayEnabled(value: Boolean) = put(Keys.OVERLAY_ENABLED, value)
    suspend fun setWidgetRefreshMs(value: Long) =
        put(Keys.WIDGET_REFRESH_MS, value.coerceAtLeast(MIN_WIDGET_REFRESH_MS))

    suspend fun setRetentionDays(value: Int) = put(Keys.RETENTION_DAYS, value.coerceIn(1, 365))
    suspend fun setPerAppUsageEnabled(value: Boolean) = put(Keys.PER_APP_USAGE, value)
    suspend fun setOnboardingComplete(value: Boolean) = put(Keys.ONBOARDING_COMPLETE, value)

    private suspend fun <T> put(key: Preferences.Key<T>, value: T) {
        dataStore.edit { it[key] = value }
    }

    private fun Preferences.toAppSettings() = AppSettings(
        monitoringEnabled = this[Keys.MONITORING_ENABLED] ?: false,
        persistentNotification = this[Keys.PERSISTENT_NOTIFICATION] ?: true,
        chargingIntervalMs = this[Keys.CHARGING_INTERVAL_MS] ?: DEFAULT_CHARGING_INTERVAL_MS,
        idleIntervalMs = this[Keys.IDLE_INTERVAL_MS] ?: DEFAULT_IDLE_INTERVAL_MS,
        temperatureUnit = this[Keys.TEMPERATURE_UNIT].toEnumOr(TemperatureUnit.CELSIUS),
        themeMode = this[Keys.THEME_MODE].toEnumOr(ThemeMode.SYSTEM),
        dynamicColor = this[Keys.DYNAMIC_COLOR] ?: true,
        targetChargePct = this[Keys.TARGET_CHARGE_PCT] ?: 85,
        alertOnTargetReached = this[Keys.ALERT_TARGET] ?: false,
        overheatThresholdC = this[Keys.OVERHEAT_THRESHOLD_C] ?: 42f,
        alertOnOverheat = this[Keys.ALERT_OVERHEAT] ?: false,
        lowBatteryThresholdPct = this[Keys.LOW_BATTERY_PCT] ?: 15,
        alertOnLowBattery = this[Keys.ALERT_LOW_BATTERY] ?: false,
        unplugReminder = this[Keys.UNPLUG_REMINDER] ?: false,
        plugChime = this[Keys.PLUG_CHIME] ?: false,
        designCapacityOverrideMah = this[Keys.DESIGN_CAPACITY_MAH],
        currentUnitOverride = this[Keys.CURRENT_UNIT_OVERRIDE].toEnumOrNull(),
        currentSignOverride = this[Keys.CURRENT_SIGN_OVERRIDE].toEnumOrNull(),
        aodEnabled = this[Keys.AOD_ENABLED] ?: true,
        aodAutoLaunch = this[Keys.AOD_AUTO_LAUNCH] ?: false,
        aodLaunchOnOpen = this[Keys.AOD_LAUNCH_ON_OPEN] ?: false,
        aodBrightness = this[Keys.AOD_BRIGHTNESS] ?: 0.15f,
        // Migrated in place from the boolean this setting used to be. An installation that
        // explicitly turned protection off keeps it off; everything else lands on STANDARD, which is
        // exactly what the old `true` did. Read-only fallback -- nothing writes the legacy key again.
        aodBurnInLevel = this[Keys.AOD_BURN_IN_LEVEL].toEnumOrNull<AodBurnInLevel>()
            ?: if (this[Keys.AOD_BURN_IN] == false) AodBurnInLevel.OFF else AodBurnInLevel.STANDARD,
        aodShowSeconds = this[Keys.AOD_SHOW_SECONDS] ?: false,
        aodStyle = this[Keys.AOD_STYLE].toEnumOr(AodStyle.MINIMAL),
        aodChargingRing = this[Keys.AOD_CHARGING_RING] ?: true,
        aodRingType = this[Keys.AOD_RING_TYPE].toEnumOr(AodRingType.GRADIENT),
        aodParticles = this[Keys.AOD_PARTICLES] ?: true,
        aodRefreshRate = this[Keys.AOD_REFRESH_RATE].toEnumOr(AodRefreshRate.FAST),
        aodLevelPrecision = this[Keys.AOD_LEVEL_PRECISION].toEnumOr(AodLevelPrecision.TWO),
        overlayEnabled = this[Keys.OVERLAY_ENABLED] ?: false,
        widgetRefreshMs = this[Keys.WIDGET_REFRESH_MS] ?: DEFAULT_WIDGET_REFRESH_MS,
        retentionDays = this[Keys.RETENTION_DAYS] ?: 30,
        perAppUsageEnabled = this[Keys.PER_APP_USAGE] ?: false,
        onboardingComplete = this[Keys.ONBOARDING_COMPLETE] ?: false,
    )

    /**
     * Enums are stored by name. A rename or removal in a future version would otherwise throw
     * here on old data, so an unrecognised value falls back to the default rather than crashing.
     */
    private inline fun <reified T : Enum<T>> String?.toEnumOr(default: T): T =
        this?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    private inline fun <reified T : Enum<T>> String?.toEnumOrNull(): T? =
        this?.let { runCatching { enumValueOf<T>(it) }.getOrNull() }

    private object Keys {
        val MONITORING_ENABLED = booleanPreferencesKey("monitoring_enabled")
        val PERSISTENT_NOTIFICATION = booleanPreferencesKey("persistent_notification")
        val CHARGING_INTERVAL_MS = longPreferencesKey("charging_interval_ms")
        val IDLE_INTERVAL_MS = longPreferencesKey("idle_interval_ms")
        val TEMPERATURE_UNIT = stringPreferencesKey("temperature_unit")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val TARGET_CHARGE_PCT = intPreferencesKey("target_charge_pct")
        val ALERT_TARGET = booleanPreferencesKey("alert_target")
        val OVERHEAT_THRESHOLD_C = floatPreferencesKey("overheat_threshold_c")
        val ALERT_OVERHEAT = booleanPreferencesKey("alert_overheat")
        val LOW_BATTERY_PCT = intPreferencesKey("low_battery_pct")
        val ALERT_LOW_BATTERY = booleanPreferencesKey("alert_low_battery")
        val UNPLUG_REMINDER = booleanPreferencesKey("unplug_reminder")
        val PLUG_CHIME = booleanPreferencesKey("plug_chime")
        val DESIGN_CAPACITY_MAH = floatPreferencesKey("design_capacity_mah")
        val CURRENT_UNIT_OVERRIDE = stringPreferencesKey("current_unit_override")
        val CURRENT_SIGN_OVERRIDE = stringPreferencesKey("current_sign_override")
        val AOD_ENABLED = booleanPreferencesKey("aod_enabled")
        val AOD_AUTO_LAUNCH = booleanPreferencesKey("aod_auto_launch")
        val AOD_LAUNCH_ON_OPEN = booleanPreferencesKey("aod_launch_on_open")
        val AOD_BRIGHTNESS = floatPreferencesKey("aod_brightness")
        /** Superseded by [AOD_BURN_IN_LEVEL]; still read so existing opt-outs survive an update. */
        val AOD_BURN_IN = booleanPreferencesKey("aod_burn_in")
        val AOD_BURN_IN_LEVEL = stringPreferencesKey("aod_burn_in_level")
        val AOD_SHOW_SECONDS = booleanPreferencesKey("aod_show_seconds")
        val AOD_STYLE = stringPreferencesKey("aod_style")
        val AOD_CHARGING_RING = booleanPreferencesKey("aod_charging_ring")
        val AOD_RING_TYPE = stringPreferencesKey("aod_ring_type")
        val AOD_PARTICLES = booleanPreferencesKey("aod_particles")
        val AOD_REFRESH_RATE = stringPreferencesKey("aod_refresh_rate")
        val AOD_LEVEL_PRECISION = stringPreferencesKey("aod_level_precision")
        val OVERLAY_ENABLED = booleanPreferencesKey("overlay_enabled")
        val WIDGET_REFRESH_MS = longPreferencesKey("widget_refresh_ms")
        val RETENTION_DAYS = intPreferencesKey("retention_days")
        val PER_APP_USAGE = booleanPreferencesKey("per_app_usage")
        val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
    }

    companion object {
        /**
         * Charging cadence. At the floor, deliberately: the power comes from the charger, the wake
         * lock is already held so the samples actually happen, and this is the window the whole app
         * exists to measure -- a 1 s curve resolves the CC-to-CV knee and taper steps that a 2 s one
         * smears.
         */
        const val DEFAULT_CHARGING_INTERVAL_MS = 1_000L

        /**
         * Battery cadence. Coarse on purpose, and 60x the charging interval rather than 2x: on
         * battery every sample is paid for by the thing being measured, which is the one cost this
         * app has no excuse for. A brief experiment with 2 s here was reverted -- the argument for it
         * was that the *live readout* should not lag, but the readout does not need this loop at all.
         * The always-on display polls the sensor itself and projects between reads
         * ([AodRefreshRate]), and the in-app dashboard is only on screen while the app is in the
         * foreground, so a slow background cadence costs the user nothing they can see. What it does
         * cost is resolution in the *logged* discharge curve, and a minute is ample for a curve that
         * takes hours.
         *
         * Freely raised or lowered in Settings up to [MAX_INTERVAL_MS]; a user who wants a
         * second-by-second discharge log can have one, having been told what it costs.
         */
        const val DEFAULT_IDLE_INTERVAL_MS = 60_000L

        const val MIN_INTERVAL_MS = 1_000L
        const val MAX_INTERVAL_MS = 300_000L

        /**
         * Widgets refresh no faster than 30 s. AppWidget updates cross a Binder boundary and wake
         * the launcher process, so this is a real power floor, not an arbitrary limit.
         */
        const val MIN_WIDGET_REFRESH_MS = 30_000L
        const val DEFAULT_WIDGET_REFRESH_MS = 60_000L
    }
}
