package com.chargemeter.app.data.battery

import android.content.Context
import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves the battery's design capacity in mAh.
 *
 * There is no public API for this. The value lives in `com.android.internal.os.PowerProfile`,
 * which is hidden platform internals, so we reach it by reflection and treat every step as
 * likely to fail: the class may be missing, the constructor signature has changed across
 * releases, the method may be blocked by the hidden-API denylist (API 28+), or the device may
 * simply return 0. Any of those means "unknown", never a crash.
 *
 * Because this is unreliable by construction, a user-supplied override in settings always takes
 * precedence, and the whole app degrades gracefully to null: capacity-dependent features (mAh
 * energy totals, ETA-by-capacity, health estimates) are hidden rather than faked.
 */
@Singleton
class DesignCapacityProvider @Inject constructor(
    private val context: Context,
) {

    /** Cached so we only pay for the reflection lookup, and only log the failure, once. */
    @Volatile
    private var cached: Float? = null

    @Volatile
    private var attempted = false

    /**
     * @param userOverrideMah a value entered manually in settings; wins whenever it is positive.
     * @return capacity in mAh, or null if neither the override nor PowerProfile can supply one.
     */
    fun designCapacityMah(userOverrideMah: Float?): Float? {
        if (userOverrideMah != null && userOverrideMah > 0f) return userOverrideMah
        if (!attempted) {
            attempted = true
            cached = readFromPowerProfile()
        }
        return cached
    }

    /** Exposed so the settings screen can show what we detected before any override. */
    fun detectedCapacityMah(): Float? {
        if (!attempted) {
            attempted = true
            cached = readFromPowerProfile()
        }
        return cached
    }

    private fun readFromPowerProfile(): Float? = try {
        val clazz = Class.forName("com.android.internal.os.PowerProfile")
        // The (Context) constructor is the long-standing shape, but it is not API, so fall back
        // to a no-arg constructor if this platform build differs.
        val instance = try {
            clazz.getConstructor(Context::class.java).newInstance(context)
        } catch (_: NoSuchMethodException) {
            clazz.getConstructor().newInstance()
        }
        val method = clazz.getMethod("getBatteryCapacity")
        val value = method.invoke(instance) as? Double
        // A zero or negative reading means the platform has no value configured, which is
        // "unknown" and must not propagate as a real capacity.
        value?.toFloat()?.takeIf { it > 0f }
    } catch (t: Throwable) {
        // Intentionally broad: reflection into hidden internals can throw essentially anything,
        // including ExceptionInInitializerError and hidden-API SecurityExceptions. None of it is
        // recoverable and none of it should be fatal.
        Log.i(TAG, "PowerProfile design capacity unavailable (${t.javaClass.simpleName}); " +
            "capacity-dependent features need a manual override.")
        null
    }

    private companion object {
        const val TAG = "DesignCapacity"
    }
}
