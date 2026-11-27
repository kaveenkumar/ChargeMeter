package com.chargemeter.app.work

import com.chargemeter.app.data.db.ChargingSessionEntity

/** Whole-session totals belong to the local date on which the charge ended, once only. */
internal object DailyRollup {
    fun completedOnDay(sessions: List<ChargingSessionEntity>, start: Long, end: Long) =
        sessions.filter { session -> session.endTs?.let { it >= start && it < end } == true }
}
