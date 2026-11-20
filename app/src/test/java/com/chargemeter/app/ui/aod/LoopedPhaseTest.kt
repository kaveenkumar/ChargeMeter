package com.chargemeter.app.ui.aod

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The frame-advance math behind the comet and the particle field.
 *
 * Worth testing rather than eyeballing, because this is the fix for a bug that only shows up in
 * motion: the animations used to be infinite tweens whose duration was the live measured current, so
 * every jitter in that current restarted them and teleported the comet and the motes back to their
 * start about twice a second. [advanceLoopedPhase] replaces that with an accumulator whose defining
 * property -- a changing period changes only the *rate*, never resetting the phase -- cannot be
 * confirmed by looking at one still frame.
 *
 * The recurring theme, as elsewhere in this codebase: a missing or degenerate reading must not
 * degrade into a NaN that would blank the canvas.
 */
class LoopedPhaseTest {

    @Test
    fun `advancing by half a period moves the phase by half`() {
        assertThat(advanceLoopedPhase(current = 0f, dtMs = 500f, periodMs = 1_000f))
            .isWithin(1e-6f).of(0.5f)
    }

    @Test
    fun `a full period wraps back to the start`() {
        assertThat(advanceLoopedPhase(current = 0.25f, dtMs = 1_000f, periodMs = 1_000f))
            .isWithin(1e-6f).of(0.25f)
    }

    @Test
    fun `the phase stays in 0 until 1 no matter how large the delta`() {
        // A dropped frame or a wedged main thread can hand over an enormous delta; the result must
        // still be a valid phase rather than running off the end of the loop.
        val phase = advanceLoopedPhase(current = 0.9f, dtMs = 37_500f, periodMs = 1_000f)
        assertThat(phase).isAtLeast(0f)
        assertThat(phase).isLessThan(1f)
    }

    @Test
    fun `a changing period never resets the phase`() {
        // The whole point of the accumulator, and the bug it fixes: after advancing under one period
        // the phase must carry forward when the period changes, not snap back to zero the way a
        // current-keyed tween spec did.
        val afterSlow = advanceLoopedPhase(current = 0f, dtMs = 300f, periodMs = 3_000f) // -> 0.1
        val afterFast = advanceLoopedPhase(current = afterSlow, dtMs = 300f, periodMs = 1_000f)
        assertThat(afterSlow).isWithin(1e-6f).of(0.1f)
        // 0.1 + 300/1000 = 0.4, continuing from where the slow leg left off rather than from 0.
        assertThat(afterFast).isWithin(1e-6f).of(0.4f)
    }

    @Test
    fun `a non-positive period leaves the phase untouched`() {
        // A degenerate period must freeze the motion, not divide by zero into a NaN coordinate.
        assertThat(advanceLoopedPhase(current = 0.3f, dtMs = 16f, periodMs = 0f)).isEqualTo(0.3f)
        assertThat(advanceLoopedPhase(current = 0.3f, dtMs = 16f, periodMs = -5f)).isEqualTo(0.3f)
    }

    @Test
    fun `a non-positive or non-finite delta leaves the phase untouched`() {
        assertThat(advanceLoopedPhase(current = 0.3f, dtMs = 0f, periodMs = 1_000f)).isEqualTo(0.3f)
        assertThat(advanceLoopedPhase(current = 0.3f, dtMs = -8f, periodMs = 1_000f)).isEqualTo(0.3f)
        assertThat(advanceLoopedPhase(current = 0.3f, dtMs = Float.NaN, periodMs = 1_000f))
            .isEqualTo(0.3f)
    }

    @Test
    fun `a non-finite period is treated as degenerate`() {
        assertThat(advanceLoopedPhase(current = 0.3f, dtMs = 16f, periodMs = Float.NaN))
            .isEqualTo(0.3f)
        assertThat(advanceLoopedPhase(current = 0.3f, dtMs = 16f, periodMs = Float.POSITIVE_INFINITY))
            .isWithin(1e-6f).of(0.3f)
    }

    @Test
    fun `a non-finite starting phase degrades to zero rather than propagating a NaN`() {
        assertThat(advanceLoopedPhase(current = Float.NaN, dtMs = 16f, periodMs = 1_000f))
            .isEqualTo(0f)
    }
}
