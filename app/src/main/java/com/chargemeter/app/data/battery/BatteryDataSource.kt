package com.chargemeter.app.data.battery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import com.chargemeter.app.domain.battery.CurrentNormalizer
import com.chargemeter.app.domain.battery.LevelInterpolator
import com.chargemeter.app.domain.model.BatteryHealth
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.model.ChargeStatus
import com.chargemeter.app.domain.model.PlugType
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single source of truth for battery readings, fusing two mechanisms with very different
 * characteristics:
 *
 *  - **ACTION_BATTERY_CHANGED**, a sticky broadcast. Event-driven and cheap, and the only source
 *    for level, status, plug type, health, technology and voltage. The platform throttles it, so
 *    it is far too coarse for a live current readout -- on many devices it only fires when the
 *    percentage changes, which at slow charge rates can be minutes apart.
 *  - **BatteryManager properties**, polled. The only way to get live current, and the reason the
 *    monitoring service exists. Each poll is a sysfs read, so the interval is a direct
 *    battery-cost knob owned by the caller.
 *
 * We therefore keep the latest broadcast as cached context and emit a fused snapshot on each
 * poll tick, so current updates at the sampling rate while the slow-moving fields stay correct.
 *
 * The polling interval is passed as a flow rather than a fixed value so the service can widen it
 * while idle and tighten it while charging without tearing down the collector.
 */
@Singleton
class BatteryDataSource @Inject constructor(
    private val context: Context,
    private val designCapacityProvider: DesignCapacityProvider,
) {

    private val batteryManager: BatteryManager? =
        context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

    /**
     * Calibration state is shared across all collectors and persists for the process lifetime,
     * so unit/sign inference keeps improving instead of restarting whenever a screen is opened.
     */
    @Volatile
    private var normalizer = CurrentNormalizer()

    /**
     * Sub-percent level interpolation. Shared for the same reason as the normaliser: its anchor is
     * the previous reading, so one instance per process keeps the decimals continuous instead of
     * restarting the band every time a screen subscribes. Its own internals are synchronised.
     */
    private val levelInterpolator = LevelInterpolator()

    /** The overrides the live normaliser was built with, so an unchanged re-apply is a no-op. */
    @Volatile private var appliedUnitOverride: CurrentNormalizer.CurrentUnit? = null
    @Volatile private var appliedSignOverride: CurrentNormalizer.SignConvention? = null
    @Volatile private var calibrationApplied = false

    /**
     * Re-creates the normaliser with explicit user overrides. Called when calibration settings
     * change; passing null for both restores full auto-detection.
     *
     * Guarded against a needless rebuild: the monitoring service calls this on every start with the
     * current overrides, which for the common no-override case is (null, null) every time. Rebuilding
     * then would discard all the unit/sign votes the normaliser had learned and restart inference from
     * scratch on each service restart -- exactly what the "persists for the process lifetime" contract
     * is meant to prevent. So an apply that matches what is already in force does nothing; only a real
     * change swaps the normaliser (which correctly resets inference, since the override changed).
     */
    fun setCalibration(
        unitOverride: CurrentNormalizer.CurrentUnit?,
        signOverride: CurrentNormalizer.SignConvention?,
    ) {
        if (calibrationApplied &&
            unitOverride == appliedUnitOverride &&
            signOverride == appliedSignOverride
        ) {
            return
        }
        normalizer = CurrentNormalizer(unitOverride, signOverride)
        appliedUnitOverride = unitOverride
        appliedSignOverride = signOverride
        calibrationApplied = true
    }

    fun calibrationDescription(): String = normalizer.describeCalibration()

    /**
     * True when this device exposes live current at all. API 28 is the floor for
     * BATTERY_PROPERTY_CURRENT_NOW being meaningfully supported; below it, and whenever the property
     * returns the "unsupported" sentinel (mapped to null by [readIntProperty]), we report false.
     *
     * Deliberately *not* also requiring a non-zero reading: this is called once at startup, and a
     * phone that happens to be idle or full at that instant legitimately reads 0 mA, so a non-zero
     * gate would hide the current card on a device that fully supports it. A device that stubs the
     * property to a constant 0 will therefore still report supported and show "0 mA"; distinguishing
     * that from a genuine idle 0 is not possible from a single read, and the false positive is the
     * safer error than hiding a working sensor.
     */
    fun supportsCurrentNow(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val raw = readIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        return raw != null
    }

    /**
     * Emits a fused snapshot every [intervalMsFlow] milliseconds, plus immediately whenever the
     * battery broadcast reports a change, so plugging in registers without waiting for a tick.
     *
     * @param intervalMsFlow the current sampling period; changes take effect on the next tick.
     * @param designCapacityOverrideMah user-entered capacity, consulted per emission so a
     *   settings change is reflected without restarting the stream.
     */
    fun snapshots(
        intervalMsFlow: Flow<Long>,
        designCapacityOverrideMah: Flow<Float?>,
    ): Flow<BatterySnapshot> = channelFlow {
        var latestIntent: Intent? = null
        var intervalMs = DEFAULT_INTERVAL_MS
        var capacityOverride: Float? = null

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                intent ?: return
                latestIntent = intent
                // Emit straight away: a status change (plug/unplug/full) is exactly the moment
                // the UI and the session tracker must not be waiting on a timer for.
                trySend(buildSnapshot(intent, capacityOverride))
            }
        }

        // registerReceiver with a sticky action returns the last broadcast synchronously, so we
        // have a full snapshot before the first poll rather than a frame of placeholder values.
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = context.registerReceiver(receiver, filter)
        if (sticky != null) {
            latestIntent = sticky
            trySend(buildSnapshot(sticky, capacityOverride))
        }

        launch {
            intervalMsFlow.collect { intervalMs = it.coerceAtLeast(MIN_INTERVAL_MS) }
        }
        launch {
            designCapacityOverrideMah.collect { capacityOverride = it }
        }

        try {
            while (isActive) {
                delay(intervalMs)
                val intent = latestIntent
                if (intent != null) {
                    trySend(buildSnapshot(intent, capacityOverride))
                }
            }
        } finally {
            // runCatching: unregistering a receiver that the system already tore down throws
            // IllegalArgumentException, which is noise during process death.
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    /**
     * Reads one snapshot on demand, for widgets and other one-shot consumers.
     *
     * Passing a null receiver returns the sticky broadcast without registering anything, so
     * there is deliberately no matching unregister call here.
     */
    fun currentSnapshot(designCapacityOverrideMah: Float?): BatterySnapshot? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        return buildSnapshot(intent, designCapacityOverrideMah)
    }

    /**
     * Fuses the cached broadcast extras with a fresh poll of the live properties.
     */
    private fun buildSnapshot(intent: Intent, capacityOverrideMah: Float?): BatterySnapshot {
        val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        // EXTRA_SCALE is 100 in practice but is not guaranteed to be, so normalise rather than
        // assuming. A missing scale falls back to the raw level, which is the best we can do.
        val levelPct = when {
            rawLevel < 0 -> 0
            scale > 0 -> (rawLevel * 100f / scale).toInt().coerceIn(0, 100)
            else -> rawLevel.coerceIn(0, 100)
        }

        val status = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> ChargeStatus.CHARGING
            BatteryManager.BATTERY_STATUS_DISCHARGING -> ChargeStatus.DISCHARGING
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> ChargeStatus.NOT_CHARGING
            BatteryManager.BATTERY_STATUS_FULL -> ChargeStatus.FULL
            else -> ChargeStatus.UNKNOWN
        }

        val plugged = when (intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            0 -> PlugType.UNPLUGGED
            BatteryManager.BATTERY_PLUGGED_AC -> PlugType.AC
            BatteryManager.BATTERY_PLUGGED_USB -> PlugType.USB
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> PlugType.WIRELESS
            // BATTERY_PLUGGED_DOCK is API 33+; compare numerically to stay compilable on lower
            // compileSdk and to tolerate OEM-specific values we do not recognise.
            PLUGGED_DOCK -> PlugType.DOCK
            else -> PlugType.OTHER
        }

        val health = when (intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> BatteryHealth.GOOD
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> BatteryHealth.OVERHEAT
            BatteryManager.BATTERY_HEALTH_DEAD -> BatteryHealth.DEAD
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> BatteryHealth.OVER_VOLTAGE
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> BatteryHealth.UNSPECIFIED_FAILURE
            BatteryManager.BATTERY_HEALTH_COLD -> BatteryHealth.COLD
            else -> BatteryHealth.UNKNOWN
        }

        // EXTRA_TEMPERATURE is tenths of a degree Celsius. Some devices omit it entirely, and 0
        // is indistinguishable from a genuine 0 C, so we only reject the explicit -1 sentinel.
        val tempRaw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val temperatureC = if (tempRaw == Int.MIN_VALUE || tempRaw == -1) null else tempRaw / 10f

        val voltageRaw = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        // A handful of devices report volts rather than millivolts here; anything under 100 is
        // not a plausible millivolt reading for a Li-ion cell, so scale it up.
        val voltageMv = when {
            voltageRaw <= 0 -> null
            voltageRaw < 100 -> voltageRaw * 1000
            else -> voltageRaw
        }

        val technology = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)?.takeIf { it.isNotBlank() }

        val frameworkCharging = when (status) {
            ChargeStatus.CHARGING -> true
            ChargeStatus.DISCHARGING, ChargeStatus.NOT_CHARGING -> false
            // FULL and UNKNOWN are ambiguous for sign inference: a full battery may draw a trickle
            // in either direction. Excluded from voting rather than guessed at.
            else -> null
        }

        val currentMa = normalizer.normalize(
            raw = readIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            frameworkSaysCharging = frameworkCharging,
        )
        val currentAvgMa = normalizer.applyCalibration(
            readIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        )

        // CHARGE_COUNTER is microamp-hours; convert to mAh.
        val chargeCounterMah = readIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            ?.takeIf { it > 0 }
            ?.let { it / 1000f }

        val designCapacityMah = designCapacityProvider.designCapacityMah(capacityOverrideMah)

        return BatterySnapshot(
            timestamp = System.currentTimeMillis(),
            levelPct = levelPct,
            status = status,
            plugged = plugged,
            currentMa = currentMa,
            currentAvgMa = currentAvgMa,
            voltageMv = voltageMv,
            temperatureC = temperatureC,
            health = health,
            technology = technology,
            chargeCounterMah = chargeCounterMah,
            designCapacityMah = designCapacityMah,
            // Interpolated here rather than in the snapshot, because it depends on the previous
            // reading and a snapshot is one reading. See LevelInterpolator for why this is not a
            // plain charge-over-capacity ratio.
            preciseLevelPct = levelInterpolator.preciseLevel(
                levelPct = levelPct,
                chargeCounterMah = chargeCounterMah,
                capacityMah = designCapacityMah,
                charging = status == ChargeStatus.CHARGING,
            ),
        )
    }

    /**
     * Reads an integer BatteryManager property, mapping every "not supported" signal to null.
     *
     * The API returns Integer.MIN_VALUE for unsupported properties, but OEM implementations also
     * throw from the underlying HAL call, so the read is guarded.
     */
    private fun readIntProperty(propertyId: Int): Int? {
        val bm = batteryManager ?: return null
        return try {
            val value = bm.getIntProperty(propertyId)
            if (value == Int.MIN_VALUE) null else value
        } catch (_: Throwable) {
            null
        }
    }

    /** Monotonic clock for interval maths, immune to wall-clock adjustments. */
    fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()

    private companion object {
        const val DEFAULT_INTERVAL_MS = 2_000L

        /** Floor on the poll rate. Each sample is a sysfs read; faster buys noise, not insight. */
        const val MIN_INTERVAL_MS = 500L

        /** BatteryManager.BATTERY_PLUGGED_DOCK, inlined to keep minSdk 26 compilable. */
        const val PLUGGED_DOCK = 8
    }
}
