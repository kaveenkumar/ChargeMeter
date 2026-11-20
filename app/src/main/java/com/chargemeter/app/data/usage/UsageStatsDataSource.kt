package com.chargemeter.app.data.usage

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** One app's foreground time over the queried window. */
data class AppUsage(
    val packageName: String,
    val label: String,
    val foregroundTimeMs: Long,
)

/**
 * Optional per-app usage, via [UsageStatsManager].
 *
 * Two things to be honest about, both surfaced in the UI rather than hidden:
 *
 *  1. This is *screen time*, not battery consumption. Android exposes no per-app energy figure to
 *     third-party apps -- the framework's own battery-usage attribution lives behind privileged
 *     APIs (BatteryStatsManager's detailed accessors are system-only). Presenting foreground time
 *     as "battery used by app" would be a lie, so the strings say screen time and nothing else.
 *  2. PACKAGE_USAGE_STATS is a special-access grant. It cannot be requested with a runtime dialog;
 *     the user has to toggle it in system settings. So the whole feature is off by default, gated
 *     behind an explicit consent screen, and every other part of the app works without it.
 */
@Singleton
class UsageStatsDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /**
     * Whether usage access has actually been granted.
     *
     * Checked through AppOpsManager rather than by attempting a query: a denied
     * queryUsageStats returns an *empty list*, not an error, so a permission problem would be
     * indistinguishable from a genuinely idle device.
     */
    fun hasPermission(): Boolean = runCatching {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        // checkOpNoThrow, not unsafeCheckOpNoThrow: the "unsafe" alias introduced in API 29 has
        // since been deprecated again, while this form has been present and current since API 19.
        val mode = appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName,
        )
        if (mode == AppOpsManager.MODE_DEFAULT) {
            // MODE_DEFAULT means "defer to the permission", so fall through to a real check.
            context.checkCallingOrSelfPermission(
                android.Manifest.permission.PACKAGE_USAGE_STATS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }.getOrDefault(false)

    /** The system screen where the user grants usage access. */
    fun settingsIntent(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)

    /**
     * Foreground time per app over the window ending now, highest first.
     *
     * Computed from [UsageEvents], not [UsageStatsManager.queryUsageStats]. The bucketed query is
     * the obvious API but it lies about a rolling window: it returns every bucket that *intersects*
     * `[start, end]`, and each bucket's `totalTimeInForeground` is that bucket's full lifetime total,
     * not the slice inside the window. Daily buckets are midnight-aligned, so a 24 h rolling window
     * always straddles two of them -- an app used 6 h yesterday and 3 h today would be summed to a
     * flat-out impossible 9 h of "last 24 h". Foreground/background events instead carry exact
     * timestamps, so we can sum only the durations that actually fall inside the window and clamp the
     * two sessions that straddle its edges. See [foldForegroundMs] for the accounting rules.
     */
    suspend fun topApps(
        windowMs: Long = DEFAULT_WINDOW_MS,
        limit: Int = 15,
    ): List<AppUsage> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext emptyList()

        val manager = context.getSystemService(UsageStatsManager::class.java)
            ?: return@withContext emptyList()
        val end = System.currentTimeMillis()
        val start = end - windowMs

        // A denied query or a device with no recorded events both surface as an empty stream, which
        // folds to an empty result -- the same graceful no-data outcome the bucket path had.
        val transitions = runCatching { readTransitions(manager, start, end) }
            .getOrDefault(emptyList())

        val packageManager = context.packageManager
        foldForegroundMs(transitions, start, end)
            .mapNotNull { (pkg, total) ->
                if (total < MIN_REPORTABLE_MS) return@mapNotNull null
                // Skip our own row: it is noise, and seeing ChargeMeter top its own chart because
                // the user was reading this very screen is just confusing.
                if (pkg == context.packageName) return@mapNotNull null
                AppUsage(
                    packageName = pkg,
                    label = labelFor(packageManager, pkg),
                    foregroundTimeMs = total,
                )
            }
            .sortedByDescending { it.foregroundTimeMs }
            .take(limit)
    }

    /**
     * Drains the raw [UsageEvents] stream into the framework-independent [UsageTransition] list that
     * [foldForegroundMs] consumes. Only the foreground/background transitions matter; screen-on,
     * config-change and the rest are dropped here so the fold stays a pure duration sum.
     */
    private fun readTransitions(
        manager: UsageStatsManager,
        start: Long,
        end: Long,
    ): List<UsageTransition> {
        val events = manager.queryEvents(start, end) ?: return emptyList()
        val out = ArrayList<UsageTransition>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName ?: continue
            // MOVE_TO_FOREGROUND / MOVE_TO_BACKGROUND (API 21) are the *same* constant values as the
            // API 29 renames ACTIVITY_RESUMED / ACTIVITY_PAUSED, so matching these two covers both
            // naming eras across every supported OS level.
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND ->
                    out.add(UsageTransition(pkg, foreground = true, timeStamp = event.timeStamp))
                UsageEvents.Event.MOVE_TO_BACKGROUND ->
                    out.add(UsageTransition(pkg, foreground = false, timeStamp = event.timeStamp))
            }
        }
        return out
    }

    /** Human-readable app name, falling back to the package id for uninstalled entries. */
    private fun labelFor(packageManager: PackageManager, pkg: String): String = runCatching {
        val info: ApplicationInfo = packageManager.getApplicationInfo(pkg, 0)
        packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(pkg)

    private companion object {
        /** 24 h: matches the daily-summary granularity everything else on Insights uses. */
        const val DEFAULT_WINDOW_MS = 24 * 60 * 60 * 1000L

        /** Under a minute of foreground time is launcher passes and notification taps, not usage. */
        const val MIN_REPORTABLE_MS = 60_000L
    }
}

/**
 * A single foreground/background transition, deliberately decoupled from Android's `UsageEvents`
 * (which is unconstructable off-device). Lifting the accounting into plain data makes
 * [foldForegroundMs] a pure function that runs under JVM JUnit with no Robolectric.
 */
internal data class UsageTransition(
    val packageName: String,
    val foreground: Boolean,
    val timeStamp: Long,
)

/**
 * Sums per-package foreground time that actually falls inside `[start, end]`.
 *
 * The accounting rules, all aimed at never counting a millisecond twice or a millisecond outside the
 * window:
 *
 *  - A foreground transition opens a session at its timestamp. Nested resumes without an intervening
 *    background (activity-to-activity moves inside the same app) keep the *earliest* start, so the
 *    micro-gap between activities is not silently dropped.
 *  - A background transition closes the open session, adding only `[open, close]`.
 *  - **Straddling `start`:** if a package's very first event in the window is a background with no
 *    open session, the app was already foreground when the window opened; its session is clamped to
 *    begin at `start`. A *later* unpaired background is discarded -- the app is already known to be
 *    backgrounded, and crediting it again from `start` would double-count.
 *  - **Straddling `end`:** a session still open when the stream ends was foreground right up to
 *    `now`, so it is closed at `end`.
 *
 * Timestamps are defensively clamped into `[start, end]`; `queryEvents` already bounds them, but the
 * fold must not trust that, or a stray out-of-range event could inflate a total.
 */
internal fun foldForegroundMs(
    transitions: List<UsageTransition>,
    start: Long,
    end: Long,
): Map<String, Long> {
    val totals = HashMap<String, Long>()
    val openSince = HashMap<String, Long>()
    val seen = HashSet<String>()

    for (t in transitions) {
        val pkg = t.packageName
        val firstForPkg = seen.add(pkg)
        val ts = t.timeStamp.coerceIn(start, end)
        if (t.foreground) {
            if (pkg !in openSince) openSince[pkg] = ts
        } else {
            val from = openSince.remove(pkg) ?: if (firstForPkg) start else continue
            if (ts > from) totals[pkg] = (totals[pkg] ?: 0L) + (ts - from)
        }
    }
    for ((pkg, from) in openSince) {
        if (end > from) totals[pkg] = (totals[pkg] ?: 0L) + (end - from)
    }
    return totals
}
