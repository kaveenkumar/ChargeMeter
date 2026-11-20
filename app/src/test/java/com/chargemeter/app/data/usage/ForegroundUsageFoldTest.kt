package com.chargemeter.app.data.usage

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Covers [foldForegroundMs], the accounting that replaced the bucket-summing bug.
 *
 * The old path summed each `UsageStats` bucket's *full* `totalTimeInForeground` for every bucket that
 * intersected a rolling window, so a browser used 6 h yesterday and 3 h today reported a physically
 * impossible 9 h of "last 24 h". These traces pin down the property that fixes it: no millisecond is
 * ever counted twice, and no millisecond outside `[start, end]` is counted at all. Timestamps are
 * plain longs (call them "ms into the trace") so the arithmetic is obvious at a glance.
 */
class ForegroundUsageFoldTest {

    @Test
    fun `a fully contained session counts its exact duration`() {
        val result = foldForegroundMs(listOf(fg("a", 20), bg("a", 50)), start = 0, end = 100)
        assertThat(result).containsExactly("a", 30L)
    }

    @Test
    fun `disjoint sessions in the same window sum without bucket inflation`() {
        // The regression this whole change exists for: two real sessions, summed to their true
        // total (20 + 30 = 50 ms), never the inflated cross-bucket figure the old code produced.
        val result = foldForegroundMs(
            listOf(fg("a", 10), bg("a", 30), fg("a", 60), bg("a", 90)),
            start = 0,
            end = 100,
        )
        assertThat(result["a"]).isEqualTo(50L)
        // A total can never exceed the window it was measured over.
        assertThat(result.getValue("a")).isAtMost(100L)
    }

    @Test
    fun `a session already foreground when the window opens is clamped to start`() {
        // First event for the package is a background with no matching foreground: the app was
        // already on screen when the window began, so it counts from `start`, not from time zero.
        val result = foldForegroundMs(listOf(bg("a", 150)), start = 100, end = 200)
        assertThat(result).containsExactly("a", 50L)
    }

    @Test
    fun `a session still foreground at window end is clamped to end`() {
        val result = foldForegroundMs(listOf(fg("a", 80)), start = 0, end = 100)
        assertThat(result).containsExactly("a", 20L)
    }

    @Test
    fun `a session that straddles both edges is clamped on both sides`() {
        // Straddles start (opening bg) and straddles end (trailing fg with no close).
        val result = foldForegroundMs(
            listOf(bg("a", 40), fg("a", 70)),
            start = 0,
            end = 100,
        )
        assertThat(result).containsExactly("a", 70L) // (40-0) + (100-70)
    }

    @Test
    fun `nested foreground events keep the earliest start`() {
        // Activity-to-activity moves inside one app emit extra foregrounds with no background
        // between them; resetting the start on the second would drop the intervening gap.
        val result = foldForegroundMs(
            listOf(fg("a", 20), fg("a", 30), bg("a", 60)),
            start = 0,
            end = 100,
        )
        assertThat(result).containsExactly("a", 40L) // 60 - 20, not 60 - 30
    }

    @Test
    fun `consecutive backgrounds are not double-counted`() {
        // Only the first (straddle) background may credit from `start`; a later unpaired background
        // is noise -- the app is already known to be backgrounded.
        val result = foldForegroundMs(
            listOf(bg("a", 30), bg("a", 50)),
            start = 0,
            end = 100,
        )
        assertThat(result).containsExactly("a", 30L) // not 30 + 50
    }

    @Test
    fun `timestamps outside the window are clamped and never go negative`() {
        // A foreground before `start` and a background after `end`: the visible slice is the whole
        // window, and nothing underflows below zero.
        val spanning = foldForegroundMs(listOf(fg("a", 10), bg("a", 200)), start = 50, end = 150)
        assertThat(spanning).containsExactly("a", 100L)

        // A session entirely before the window collapses to zero, not a negative duration.
        val before = foldForegroundMs(listOf(fg("a", 10), bg("a", 40)), start = 50, end = 150)
        assertThat(before).isEmpty()
    }

    @Test
    fun `packages are tracked independently`() {
        val result = foldForegroundMs(
            listOf(fg("a", 10), fg("b", 20), bg("a", 40), bg("b", 90)),
            start = 0,
            end = 100,
        )
        assertThat(result).containsExactly("a", 30L, "b", 70L)
    }

    @Test
    fun `a zero-length session contributes nothing`() {
        val result = foldForegroundMs(listOf(fg("a", 50), bg("a", 50)), start = 0, end = 100)
        assertThat(result).isEmpty()
    }

    @Test
    fun `no events yields no usage`() {
        assertThat(foldForegroundMs(emptyList(), start = 0, end = 100)).isEmpty()
    }

    private fun fg(pkg: String, t: Long) = UsageTransition(pkg, foreground = true, timeStamp = t)
    private fun bg(pkg: String, t: Long) = UsageTransition(pkg, foreground = false, timeStamp = t)
}
