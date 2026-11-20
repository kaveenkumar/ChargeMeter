package com.chargemeter.app.domain.model

/**
 * One immutable reading of the battery, assembled from every source we can reach:
 * the ACTION_BATTERY_CHANGED sticky broadcast plus live BatteryManager properties.
 *
 * Any field that a device does not report is null rather than a sentinel value. Callers
 * must treat null as "this device cannot tell us" and hide the corresponding UI, because a
 * surprising number of OEMs stub out current/energy counters entirely.
 */
data class BatterySnapshot(
    val timestamp: Long,
    val levelPct: Int,
    val status: ChargeStatus,
    val plugged: PlugType,
    /** Signed, normalised to milliamps: positive means charge flowing *into* the battery. */
    val currentMa: Float?,
    /** Rolling average current as reported by the fuel gauge, same sign convention. */
    val currentAvgMa: Float?,
    val voltageMv: Int?,
    val temperatureC: Float?,
    val health: BatteryHealth,
    val technology: String?,
    /** Remaining charge in the battery right now, from the coulomb counter. */
    val chargeCounterMah: Float?,
    /** Design capacity, from PowerProfile or the user's manual override. */
    val designCapacityMah: Float?,
    /**
     * [levelPct] to sub-percent resolution, or null if this device cannot support the claim.
     *
     * Always within `[levelPct, levelPct + 1)`, so it never contradicts the OS percentage the user
     * can see in their status bar. Computed by
     * [com.chargemeter.app.domain.battery.LevelInterpolator], which is where the reasoning lives --
     * in particular why this is *not* simply `chargeCounterMah / designCapacityMah`.
     *
     * Carried as a field rather than derived here because the interpolation needs the previous
     * reading, and a snapshot is by definition a single reading.
     */
    val preciseLevelPct: Float? = null,
) {
    /** True while charge is actually flowing in, as opposed to merely being plugged in. */
    val isCharging: Boolean get() = status == ChargeStatus.CHARGING || status == ChargeStatus.FULL

    val isPlugged: Boolean get() = plugged != PlugType.UNPLUGGED

    /**
     * Instantaneous power in watts, signed like [currentMa]. Derived rather than measured:
     * P(W) = V(volts) * I(amps). Null whenever either input is missing, which keeps a
     * missing current from silently rendering as 0 W.
     */
    val powerW: Float?
        get() {
            val i = currentMa ?: return null
            val v = voltageMv ?: return null
            return (v / 1000f) * (i / 1000f)
        }

    /** Absolute charge rate in watts, for display where the direction is already implied. */
    val absPowerW: Float? get() = powerW?.let { kotlin.math.abs(it) }

    companion object {
        /** A placeholder used before the first real reading lands. */
        val Unknown = BatterySnapshot(
            timestamp = 0L,
            levelPct = 0,
            status = ChargeStatus.UNKNOWN,
            plugged = PlugType.UNPLUGGED,
            currentMa = null,
            currentAvgMa = null,
            voltageMv = null,
            temperatureC = null,
            health = BatteryHealth.UNKNOWN,
            technology = null,
            chargeCounterMah = null,
            designCapacityMah = null,
        )
    }
}

enum class ChargeStatus { UNKNOWN, CHARGING, DISCHARGING, NOT_CHARGING, FULL }

enum class PlugType { UNPLUGGED, AC, USB, WIRELESS, DOCK, OTHER }

enum class BatteryHealth { UNKNOWN, GOOD, OVERHEAT, DEAD, OVER_VOLTAGE, UNSPECIFIED_FAILURE, COLD }
