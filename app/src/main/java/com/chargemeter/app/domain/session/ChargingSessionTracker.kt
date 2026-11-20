package com.chargemeter.app.domain.session

import android.os.SystemClock
import android.util.Log
import com.chargemeter.app.data.db.BatterySampleDao
import com.chargemeter.app.data.db.BatterySampleEntity
import com.chargemeter.app.data.db.ChargingSessionDao
import com.chargemeter.app.data.db.ChargingSessionEntity
import com.chargemeter.app.data.db.HealthEstimateDao
import com.chargemeter.app.data.db.HealthEstimateEntity
import com.chargemeter.app.domain.battery.BatteryEstimator
import com.chargemeter.app.domain.battery.EnergyAccumulator
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.domain.model.PlugType
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Owns the lifecycle of a charging session and the persistence of samples.
 *
 * Responsibilities, in the order they matter:
 *  1. Detect plug and unplug transitions from the snapshot stream, and open/close session rows.
 *  2. Integrate current into energy totals while a session runs, tracking peaks and max temp.
 *  3. Persist a *downsampled* sample stream -- writing every 2 s tick would be thousands of rows
 *     and needless I/O, so we only store a row when a value moved meaningfully or enough time
 *     elapsed. See [shouldPersistSample].
 *  4. On close, derive a capacity/health estimate when the charge span was wide enough to support
 *     one.
 *
 * Single-threaded by contract: the monitoring service feeds it from one coroutine. It is not
 * synchronised and must not be shared across concurrent callers.
 */
@Singleton
class ChargingSessionTracker @Inject constructor(
    private val sessionDao: ChargingSessionDao,
    private val sampleDao: BatterySampleDao,
    private val healthDao: HealthEstimateDao,
) {

    private val accumulator = EnergyAccumulator()

    // These are written from the sampling coroutine and read from the dashboard's collector on
    // another thread (liveSessionStats). @Volatile gives each read the latest value; the composite
    // read is not atomic across fields, but the worst case is a one-tick-stale card, never a
    // corrupt one. The energy totals themselves are read through EnergyAccumulator.snapshot(),
    // which is synchronised, so a 64-bit total can never be observed torn.
    @Volatile private var activeSessionId: Long? = null
    @Volatile private var sessionStartPct: Int = 0
    @Volatile private var sessionStartTs: Long = 0L
    private var sessionStartCounterMah: Float? = null
    @Volatile private var maxTempC: Float? = null

    /**
     * Whether the energy integral covers the *whole* session. True for a session we opened and
     * watched from the start; false when we adopted a row already in progress (service restarted
     * mid-charge). A partial integral divided by the full percentage span produces a badly wrong
     * health figure, so this gates that estimate -- see [closeSession].
     */
    @Volatile private var sessionEnergyComplete: Boolean = false

    /** Previous snapshot, for edge detection. Null before the first sample. */
    private var previous: BatterySnapshot? = null

    /** State of the last persisted sample, so downsampling can compare against it. */
    private var lastPersistedTs: Long = 0L
    private var lastPersistedCurrentMa: Float? = null
    private var lastPersistedLevelPct: Int = -1

    val currentSessionId: Long? get() = activeSessionId

    /**
     * Feeds one snapshot through the tracker. Safe to call at any cadence.
     *
     * @param screenOn whether the display is on, recorded per sample so discharge analysis can
     *   separate screen-on from screen-off drain.
     */
    suspend fun onSnapshot(snapshot: BatterySnapshot, screenOn: Boolean) {
        val prev = previous
        previous = snapshot

        val wasPlugged = prev?.isPlugged ?: false
        val isPlugged = snapshot.isPlugged

        // Edge detection on the plug state rather than the charge status: status flips to FULL
        // mid-session, and treating that as an unplug would truncate every complete charge.
        when {
            !wasPlugged && isPlugged -> openSession(snapshot)
            wasPlugged && !isPlugged -> closeSession(snapshot)
            // First-ever sample while already plugged in (app installed or service started
            // mid-charge). Adopt the existing charge rather than ignoring it entirely.
            prev == null && isPlugged -> openSession(snapshot)
        }

        if (activeSessionId != null) {
            // Elapsed-realtime, not wall clock, for the integration base: an NTP correction must not
            // turn one interval into a negative or huge one. The accumulator's own gap guard drops
            // anything implausibly wide.
            accumulator.addSample(SystemClock.elapsedRealtime(), snapshot.currentMa, snapshot.powerW)
            snapshot.temperatureC?.let { t -> maxTempC = maxOf(maxTempC ?: t, t) }
        }

        if (shouldPersistSample(snapshot)) {
            persistSample(snapshot, screenOn)
        }
    }

    /**
     * Called when the service stops while a session is open. We finalise with the data we have
     * rather than leaving a dangling row, since the alternative is a session that looks like it
     * is still charging forever.
     */
    suspend fun onServiceStopping() {
        val snapshot = previous ?: return
        if (activeSessionId != null) closeSession(snapshot)
    }

    private suspend fun openSession(snapshot: BatterySnapshot) {
        // Adopt an already-open row if one exists (service restart mid-charge) instead of
        // creating a duplicate that would split one physical charge across two records.
        val existing = sessionDao.getOpenSession()
        if (existing != null) {
            activeSessionId = existing.id
            sessionStartPct = existing.startPct
            sessionStartTs = existing.startTs
            sessionStartCounterMah = existing.startChargeCounterMah
            // Adopted mid-charge: our integral will only ever cover from here to the end, but the
            // row's startPct/startTs are the real ones from before we were running. The integral is
            // therefore partial against the full span, so it must not feed the health estimate
            // unless the coulomb counter can supply a full-span delta instead (see closeSession).
            sessionEnergyComplete = false
            Log.d(TAG, "Adopted open session ${existing.id}")
        } else {
            val entity = ChargingSessionEntity(
                startTs = snapshot.timestamp,
                startPct = snapshot.levelPct,
                chargeType = snapshot.plugged.name,
                startChargeCounterMah = snapshot.chargeCounterMah,
            )
            val id = sessionDao.insert(entity)
            activeSessionId = id
            sessionStartPct = snapshot.levelPct
            sessionStartTs = snapshot.timestamp
            sessionStartCounterMah = snapshot.chargeCounterMah
            // We saw this charge from the start, so the integral spans the whole session.
            sessionEnergyComplete = true
            Log.d(TAG, "Opened session $id at ${snapshot.levelPct}%")
        }
        accumulator.reset()
        maxTempC = snapshot.temperatureC
        lastPersistedTs = 0L
        lastPersistedCurrentMa = null
        lastPersistedLevelPct = -1
    }

    private suspend fun closeSession(snapshot: BatterySnapshot) {
        val id = activeSessionId ?: return
        val session = sessionDao.getById(id)
        if (session == null) {
            activeSessionId = null
            return
        }

        // Prefer the coulomb counter delta when both endpoints are available: it is a direct
        // hardware measurement, whereas our integral is a reconstruction from point samples and
        // inherits any gap in the sampling. Fall back to the integral otherwise.
        val counterDelta = run {
            val start = sessionStartCounterMah
            val end = snapshot.chargeCounterMah
            if (start != null && end != null && end > start) (end - start) else null
        }
        val energy = accumulator.snapshot()

        // The integral is trustworthy as a session total only when it spanned the whole session.
        // The counter delta always does (it reads the row's original start counter), so it makes an
        // adopted session's energy complete again. When neither holds -- adopted mid-charge on a
        // device with no counter -- we record no energy rather than a partial figure that would read
        // as the whole charge and, worse, feed a halved health estimate.
        val energyComplete = counterDelta != null || sessionEnergyComplete
        val integratedMah = energy.mahAccumulated.toFloat()
        val energyMah = counterDelta ?: integratedMah.takeIf { it > 0f && energyComplete }
        val energyWh = energy.whAccumulated.toFloat().takeIf { it > 0f && energyComplete }

        val updated = session.copy(
            endTs = snapshot.timestamp,
            endPct = snapshot.levelPct,
            avgCurrentMa = energy.averageCurrentMa.takeIf { it > 0f },
            peakCurrentMa = energy.peakCurrentMa.takeIf { it > 0f },
            avgPowerW = energy.averagePowerW.takeIf { it > 0f },
            peakPowerW = energy.peakPowerW.takeIf { it > 0f },
            maxTempC = maxTempC,
            energyAddedMah = energyMah,
            energyAddedWh = energyWh,
            endChargeCounterMah = snapshot.chargeCounterMah,
        )
        sessionDao.update(updated)

        // Always persist a final sample so the session's graph reaches its true end point rather
        // than stopping at whatever the last downsampled row happened to be.
        persistSample(snapshot, screenOn = false, force = true)

        recordHealthEstimate(updated, energyMah, snapshot)

        Log.d(TAG, "Closed session $id: ${session.startPct}% -> ${snapshot.levelPct}%, " +
            "${energyMah ?: 0f} mAh (counter=${counterDelta != null})")

        activeSessionId = null
        accumulator.reset()
        maxTempC = null
    }

    /**
     * Derives a capacity estimate from a completed session, when the charge covered enough of the
     * range to be meaningful. Sessions that are too short simply produce no estimate -- a wrong
     * health number is worse than no health number.
     */
    private suspend fun recordHealthEstimate(
        session: ChargingSessionEntity,
        energyMah: Float?,
        snapshot: BatterySnapshot,
    ) {
        val design = snapshot.designCapacityMah ?: return
        val delivered = energyMah?.toDouble() ?: return
        val endPct = session.endPct ?: return
        val measured = BatteryEstimator.estimateFullChargeCapacityMah(
            energyDeliveredMah = delivered,
            startPct = session.startPct,
            endPct = endPct,
        ) ?: return
        val health = BatteryEstimator.healthPct(measured, design) ?: return
        healthDao.insert(
            HealthEstimateEntity(
                ts = snapshot.timestamp,
                measuredCapacityMah = measured,
                designCapacityMah = design,
                healthPct = health,
                sourceSessionId = session.id,
            )
        )
    }

    /**
     * Adaptive downsampling. We persist a row when any of these holds:
     *  - the battery percentage changed (the single most important axis for later charts),
     *  - current moved by more than [CURRENT_DELTA_MA] (captures the CC-to-CV knee and spikes),
     *  - [MAX_SAMPLE_GAP_MS] elapsed since the last row (keeps flat stretches represented),
     *  - nothing has been persisted yet for this session.
     *
     * The effect on a typical overnight charge is roughly an order-of-magnitude fewer rows than
     * naive per-tick writes, with the interesting shape preserved.
     */
    private fun shouldPersistSample(snapshot: BatterySnapshot): Boolean {
        if (lastPersistedTs == 0L) return true
        if (snapshot.levelPct != lastPersistedLevelPct) return true
        if (snapshot.timestamp - lastPersistedTs >= MAX_SAMPLE_GAP_MS) return true
        val last = lastPersistedCurrentMa
        val now = snapshot.currentMa
        if (last != null && now != null && abs(now - last) >= CURRENT_DELTA_MA) return true
        if ((last == null) != (now == null)) return true
        return false
    }

    private suspend fun persistSample(
        snapshot: BatterySnapshot,
        screenOn: Boolean,
        force: Boolean = false,
    ) {
        if (!force && snapshot.timestamp - lastPersistedTs < MIN_SAMPLE_GAP_MS && lastPersistedTs != 0L) return
        sampleDao.insert(
            BatterySampleEntity(
                sessionId = activeSessionId,
                ts = snapshot.timestamp,
                levelPct = snapshot.levelPct,
                currentMa = snapshot.currentMa,
                voltageMv = snapshot.voltageMv,
                tempC = snapshot.temperatureC,
                powerW = snapshot.powerW,
                screenOn = screenOn,
            )
        )
        lastPersistedTs = snapshot.timestamp
        lastPersistedCurrentMa = snapshot.currentMa
        lastPersistedLevelPct = snapshot.levelPct
    }

    /**
     * Live in-progress stats for the dashboard, without a database round trip.
     *
     * Called from the dashboard's collector on a different thread than the sampler. The energy
     * figures come from [EnergyAccumulator.snapshot], which reads them under a lock so a 64-bit
     * total can't be seen torn; the id/start/temp fields are @Volatile. Net energy is floored at
     * zero for the live view -- a brief net-drain dip on a weak charger should read as "nothing
     * added yet", not a negative counter ticking on screen.
     */
    fun liveSessionStats(): LiveSessionStats? {
        val id = activeSessionId ?: return null
        val energy = accumulator.snapshot()
        return LiveSessionStats(
            sessionId = id,
            startTs = sessionStartTs,
            startPct = sessionStartPct,
            energyAddedMah = energy.mahAccumulated.toFloat().coerceAtLeast(0f),
            energyAddedWh = energy.whAccumulated.toFloat().coerceAtLeast(0f),
            avgCurrentMa = energy.averageCurrentMa,
            peakCurrentMa = energy.peakCurrentMa,
            avgPowerW = energy.averagePowerW,
            peakPowerW = energy.peakPowerW,
            maxTempC = maxTempC,
        )
    }

    private companion object {
        const val TAG = "SessionTracker"

        /** Current swing that justifies a row, in mA. Below this is fuel-gauge jitter. */
        const val CURRENT_DELTA_MA = 150f

        /** Never leave a gap longer than this in a session's time series. */
        const val MAX_SAMPLE_GAP_MS = 60_000L

        /** Hard floor between rows, so a noisy gauge cannot cause a write storm. */
        const val MIN_SAMPLE_GAP_MS = 2_000L
    }
}

/** In-memory view of the running session, mirrored from the accumulator. */
data class LiveSessionStats(
    val sessionId: Long,
    val startTs: Long,
    val startPct: Int,
    val energyAddedMah: Float,
    val energyAddedWh: Float,
    val avgCurrentMa: Float,
    val peakCurrentMa: Float,
    val avgPowerW: Float,
    val peakPowerW: Float,
    val maxTempC: Float?,
)

/** Convenience for display: a human label for the plug type. */
fun PlugType.isWired(): Boolean = this == PlugType.AC || this == PlugType.USB
