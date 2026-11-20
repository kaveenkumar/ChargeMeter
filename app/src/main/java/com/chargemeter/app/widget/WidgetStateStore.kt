package com.chargemeter.app.widget

import com.chargemeter.app.domain.model.BatterySnapshot
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A tiny process-wide holder for the snapshot that widgets should render.
 *
 * Glance composables cannot inject dependencies -- they are created by the framework, not by Hilt
 * -- so they need some ambient way to reach current data. Deliberately in-memory only: if the
 * process was killed and a widget update arrives cold, the widget falls back to reading a fresh
 * snapshot itself via a Hilt entry point rather than rendering stale persisted values.
 */
object WidgetStateStore {

    private val _snapshot = MutableStateFlow<BatterySnapshot?>(null)

    val snapshot: BatterySnapshot? get() = _snapshot.value

    fun publish(value: BatterySnapshot) {
        _snapshot.value = value
    }

    /**
     * Recent readings for the mini graph widget, kept short to bound memory.
     *
     * Guarded by its own monitor because producer and consumer run on different threads: points are
     * appended from the monitoring service's sampling coroutine, while [graphPoints] is read from the
     * Glance rendering coroutine when a widget repaints. A bare [ArrayDeque] would risk a torn read or
     * a ConcurrentModificationException the instant a repaint raced an append.
     */
    private val history = ArrayDeque<Pair<Long, Float>>()

    /**
     * Appends one point to the bounded ring buffer, evicting the oldest beyond [MAX_GRAPH_POINTS].
     *
     * Cheap enough to feed on every sample: the graph's density should track the sampling cadence,
     * not the far coarser widget-push throttle, so callers publish here ahead of any throttle
     * decision.
     */
    fun publishGraphPoint(ts: Long, value: Float) {
        synchronized(history) {
            history.addLast(ts to value)
            while (history.size > MAX_GRAPH_POINTS) history.removeFirst()
        }
    }

    fun graphPoints(): List<Pair<Long, Float>> = synchronized(history) { history.toList() }

    private const val MAX_GRAPH_POINTS = 40
}
