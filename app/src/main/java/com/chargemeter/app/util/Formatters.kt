package com.chargemeter.app.util

import com.chargemeter.app.data.settings.TemperatureUnit
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Display formatting. Locale-aware throughout: [String.format] without an explicit locale uses
 * the default, which is what we want for user-facing numbers (a German user expects "4,21 V"),
 * but that must never leak into machine-readable output -- see the CSV exporter, which forces
 * [Locale.US] so decimal commas cannot corrupt the file.
 */

fun celsiusToFahrenheit(c: Float): Float = c * 9f / 5f + 32f

fun formatTemperature(celsius: Float, unit: TemperatureUnit, decimals: Int = 1): String {
    val value = if (unit == TemperatureUnit.CELSIUS) celsius else celsiusToFahrenheit(celsius)
    val suffix = if (unit == TemperatureUnit.CELSIUS) "°C" else "°F"
    return String.format(Locale.getDefault(), "%.${decimals}f%s", value, suffix)
}

/** Signed current with an explicit plus for charging, since the direction is the whole point. */
fun formatCurrent(ma: Float?): String {
    if (ma == null) return "—"
    val sign = if (ma > 0) "+" else ""
    return String.format(Locale.getDefault(), "%s%.0f mA", sign, ma)
}

fun formatVoltage(mv: Int?): String {
    if (mv == null) return "—"
    return String.format(Locale.getDefault(), "%.3f V", mv / 1000f)
}

fun formatPower(w: Float?): String {
    if (w == null) return "—"
    val sign = if (w > 0) "+" else ""
    // Sub-watt readings need a second decimal to be legible at all; above that it is noise.
    return if (abs(w) < 10f) {
        String.format(Locale.getDefault(), "%s%.2f W", sign, w)
    } else {
        String.format(Locale.getDefault(), "%s%.1f W", sign, w)
    }
}

fun formatMah(mah: Float?): String {
    if (mah == null) return "—"
    return String.format(Locale.getDefault(), "%.0f mAh", mah)
}

fun formatWh(wh: Float?): String {
    if (wh == null) return "—"
    return String.format(Locale.getDefault(), "%.2f Wh", wh)
}

/**
 * Compact duration, e.g. "1h 24m" or "48s". Deliberately drops seconds once minutes are involved:
 * on an estimate that is accurate to within tens of minutes, showing seconds implies a precision
 * that does not exist.
 */
fun formatDuration(millis: Long): String {
    if (millis < 0) return "—"
    val hours = TimeUnit.MILLISECONDS.toHours(millis)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(millis) % 60
    val seconds = TimeUnit.MILLISECONDS.toSeconds(millis) % 60
    return when {
        hours > 0 -> String.format(Locale.getDefault(), "%dh %02dm", hours, minutes)
        minutes > 0 -> String.format(Locale.getDefault(), "%dm %02ds", minutes, seconds)
        else -> String.format(Locale.getDefault(), "%ds", seconds)
    }
}

/** Rounded-to-the-minute duration for ETAs, where second-level detail is false precision. */
fun formatEta(millis: Long): String {
    if (millis < 0) return "—"
    val totalMinutes = (millis / 60_000.0).roundToInt()
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours > 0 -> String.format(Locale.getDefault(), "%dh %02dm", hours, minutes)
        totalMinutes > 0 -> String.format(Locale.getDefault(), "%dm", totalMinutes)
        else -> "<1m"
    }
}

fun formatPercent(pct: Int): String = String.format(Locale.getDefault(), "%d%%", pct)

/**
 * Battery level at the finest resolution the hardware actually supports.
 *
 * Decimals when the coulomb counter gives us a real fractional reading, and the plain integer
 * otherwise. Deliberately *not* `%.2f` on the integer: `84` formatted as `84.00%` claims two digits
 * of precision that no sensor produced, and a number that sits on `.00` forever is worse than no
 * decimals at all because it looks broken rather than honest.
 *
 * [decimals] exists because digit *rate* is a function of resolution, not of polling: at 2 A into a
 * 5000 mAh cell the level moves ~0.011 %/s, so a second decimal can only change about once a second
 * however hard the screen is refreshed, while a third changes roughly ten times as often. The
 * always-on readout passes the user's [com.chargemeter.app.data.settings.AodLevelPrecision]; every
 * other caller takes the two-decimal default, because a dashboard figure you glance at does not
 * benefit from a digit that never sits still. Clamped rather than trusted: a format string built
 * from an out-of-range value would produce either a bare integer or a wall of noise digits.
 *
 * See [com.chargemeter.app.domain.model.BatterySnapshot.preciseLevelPct] for where the fractional
 * value comes from and why it can read slightly below the OS percentage on an aged cell.
 */
fun formatLevel(preciseLevelPct: Float?, levelPct: Int, decimals: Int = 2): String =
    if (preciseLevelPct != null) {
        val places = decimals.coerceIn(MIN_LEVEL_DECIMALS, MAX_LEVEL_DECIMALS)
        String.format(Locale.getDefault(), "%.${places}f%%", preciseLevelPct)
    } else {
        formatPercent(levelPct)
    }

/**
 * Rounds a level to the resolution it will be *displayed* at.
 *
 * This exists for recomposition, not for arithmetic. The always-on readout re-projects the level up
 * to ten times a second, and the projection is continuous, so every single tick produces a different
 * `Float` even when nine out of ten of them format to the identical string. Feeding those straight
 * into state means ten invalidations and ten text re-measures per second to redraw the same glyphs --
 * the exact cost the projection was carefully scoped to avoid. Quantising first makes the equal ticks
 * *actually equal*, so Compose's structural-equality check drops them and the readout invalidates
 * only when a visible digit changes.
 *
 * Rounds rather than truncates, so it agrees with what [formatLevel] would print rather than reading
 * systematically low. Safe against crossing the integer for the same reason the band ceiling is
 * `x.99`: `x.99` rounds to `x.99` at two places and `x.990` at three, never to `x + 1`.
 */
fun quantiseLevel(preciseLevelPct: Float?, decimals: Int): Float? {
    if (preciseLevelPct == null || !preciseLevelPct.isFinite()) return preciseLevelPct
    val scale = LEVEL_SCALES[decimals.coerceIn(MIN_LEVEL_DECIMALS, MAX_LEVEL_DECIMALS)]
    // Rounded in double precision: at float precision the multiply itself introduces error at the
    // digit being rounded, which is the one place it cannot be tolerated.
    return (Math.round(preciseLevelPct.toDouble() * scale) / scale).toFloat()
}

/** Powers of ten indexed by decimal place, so [quantiseLevel] does no `pow` per tick. */
private val LEVEL_SCALES = doubleArrayOf(1.0, 10.0, 100.0, 1_000.0)

private const val MIN_LEVEL_DECIMALS = 1

/**
 * Ceiling on level decimals. Three is the last digit with anything behind it: a fourth would be
 * 0.0001 % of the pack, ~5 uAh on a typical phone, which is smaller than the projection error and
 * far smaller than the fuel gauge's own accuracy.
 */
private const val MAX_LEVEL_DECIMALS = 3

fun formatRate(pctPerHour: Float?): String {
    if (pctPerHour == null) return "—"
    val sign = if (pctPerHour > 0) "+" else ""
    return String.format(Locale.getDefault(), "%s%.1f%%/h", sign, pctPerHour)
}
