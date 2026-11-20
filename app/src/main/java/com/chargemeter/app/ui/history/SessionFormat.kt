package com.chargemeter.app.ui.history

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Timestamp formatting for history rows.
 *
 * Uses [DateUtils] rather than a hand-built pattern so the output follows the user's 12/24-hour
 * setting and locale date order for free, and reads as "Yesterday, 23:14" where that is clearer
 * than an absolute date.
 */
@Composable
fun formatSessionTimestamp(millis: Long): String {
    val context = LocalContext.current
    return DateUtils.formatDateTime(
        context,
        millis,
        DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL,
    )
}

/** "14:02 – 15:37" style span for a completed session's header. */
@Composable
fun formatSessionSpan(startMillis: Long, endMillis: Long?): String {
    val context = LocalContext.current
    if (endMillis == null) return formatSessionTimestamp(startMillis)
    return DateUtils.formatDateRange(
        context,
        startMillis,
        endMillis,
        DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL,
    )
}
