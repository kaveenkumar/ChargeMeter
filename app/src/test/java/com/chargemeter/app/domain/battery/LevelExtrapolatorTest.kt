package com.chargemeter.app.domain.battery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dead-reckoning invariants.
 *
 * This class exists to make a readout look alive, which makes it uniquely dangerous: every bug in it
 * produces motion, and motion is exactly what a casual glance reads as "working". A projection that
 * drifts past the OS integer, runs backwards, or climbs forever on a dead sensor all look fine on
 * screen for the first few seconds. So the honesty rules in [LevelExtrapolator]'s KDoc are asserted
 * here rather than trusted.
 *
 * A 5000 mAh cell at 2000 mA is used throughout: 50 mAh per percent, so one percent takes 90 s and
 * 0.1% takes 9 s. Those numbers make the expected values below checkable by hand.
 */
class LevelExtrapolatorTest {

    private val capacity = 5_000f
    private val current = 2_000f

    /**
     * A fixed wall clock for tests that are not about the glide. Passing the same instant on every
     * call pins the band timer at zero, so the time-based glide contributes nothing and the physics
     * assertions below stay exact. Tests of the glide itself advance from this value explicitly.
     */
    private val t0 = 1_000_000L

    private fun LevelExtrapolator.charge(
        levelPct: Int = 50,
        base: Float? = 50.2f,
        currentMa: Float? = 2_000f,
        capacityMah: Float? = 5_000f,
        elapsedMs: Long,
        nowMs: Long = t0,
    ) = project(levelPct, base, currentMa, capacityMah, charging = true, elapsedMs = elapsedMs, nowMs = nowMs)

    private fun LevelExtrapolator.drain(
        levelPct: Int = 50,
        base: Float? = 50.5f,
        currentMa: Float? = -2_000f,
        capacityMah: Float? = 5_000f,
        elapsedMs: Long,
        nowMs: Long = t0,
    ) = project(levelPct, base, currentMa, capacityMah, charging = false, elapsedMs = elapsedMs, nowMs = nowMs)

    // --- The physics ------------------------------------------------------------------------------

    @Test
    fun `charge moved is current times time`() {
        // 2000 mA for 9 s = 5 mAh = 0.1% of a 5000 mAh cell.
        val projected = LevelExtrapolator().charge(elapsedMs = 9_000L)
        assertEquals(50.3f, projected!!, 0.005f)
    }

    @Test
    fun `a fresh reading is passed through untouched`() {
        // Zero elapsed means the gauge value *is* the answer; adding anything here would be invention.
        assertEquals(50.2f, LevelExtrapolator().charge(elapsedMs = 0L)!!, 1e-4f)
    }

    @Test
    fun `discharging projects downward`() {
        val projected = LevelExtrapolator().drain(elapsedMs = 9_000L)
        assertEquals(50.4f, projected!!, 0.005f)
    }

    @Test
    fun `a bigger current moves the level faster`() {
        val slow = LevelExtrapolator().charge(currentMa = 500f, elapsedMs = 9_000L)!!
        val fast = LevelExtrapolator().charge(currentMa = 3_000f, elapsedMs = 9_000L)!!
        assertTrue("$fast should outrun $slow", fast > slow)
    }

    @Test
    fun `a bigger battery moves the level slower`() {
        // Same coulombs into a larger cell is a smaller fraction of it.
        val small = LevelExtrapolator().charge(capacityMah = 2_500f, elapsedMs = 9_000L)!!
        val large = LevelExtrapolator().charge(capacityMah = 5_000f, elapsedMs = 9_000L)!!
        assertTrue("$small should outrun $large", small > large)
    }

    @Test
    fun `direction comes from the charge state and not the current's sign`() {
        // Some OEMs report the sign inverted. Trusting it would send the percentage confidently the
        // wrong way, which is worse than not projecting at all.
        val inverted = LevelExtrapolator()
            .project(50, 50.2f, currentMa = -2_000f, capacityMah = capacity, charging = true, elapsedMs = 9_000L)
        assertTrue("charging must rise regardless of sign", inverted!! > 50.2f)

        val alsoInverted = LevelExtrapolator()
            .project(50, 50.5f, currentMa = 2_000f, capacityMah = capacity, charging = false, elapsedMs = 9_000L)
        assertTrue("discharging must fall regardless of sign", alsoInverted!! < 50.5f)
    }

    // --- Never crosses the integer ----------------------------------------------------------------

    @Test
    fun `the projection stays inside the band the OS reported`() {
        val extrapolator = LevelExtrapolator()
        // Anchored near the top of the band with a long stale gap: unclamped this would land past 51.
        val projected = extrapolator.charge(base = 50.9f, elapsedMs = 30_000L)!!
        assertTrue("$projected left the band", projected in 50f..51f)
        assertEquals(50f + LevelExtrapolator.MAX_FRACTION, projected, 1e-4f)
    }

    @Test
    fun `the fraction ceiling stops the readout contradicting the status bar`() {
        // Anything from .995 formats as the next integer at two decimals.
        assertTrue(LevelExtrapolator.MAX_FRACTION < 0.995f)
    }

    @Test
    fun `discharging cannot fall out of the bottom of its band`() {
        val projected = LevelExtrapolator().drain(base = 50.05f, elapsedMs = 30_000L)!!
        assertEquals(50f, projected, 1e-4f)
    }

    @Test
    fun `a full battery is never projected past a hundred percent`() {
        // A phone reporting 100% is usually still trickling, so there is real current to integrate --
        // but no band above to put it in. Same conclusion LevelInterpolator reaches.
        val projected = LevelExtrapolator()
            .project(100, 100f, current, capacity, charging = true, elapsedMs = 20_000L)!!
        assertEquals(100f, projected, 1e-4f)
    }

    @Test
    fun `an out-of-range level is clamped rather than trusted`() {
        val extrapolator = LevelExtrapolator()
        // levelPct comes from the OS and is always sane; garbage must still not produce a percentage
        // no battery can hold.
        assertEquals(100f, extrapolator.project(140, 140f, current, capacity, true, 0L)!!, 1e-4f)
        extrapolator.forget()
        assertEquals(0f, extrapolator.project(-5, -5f, current, capacity, false, 0L)!!, 1e-4f)
    }

    // --- Never runs backwards ---------------------------------------------------------------------

    @Test
    fun `a stalled gauge catching up behind the projection holds instead of regressing`() {
        val extrapolator = LevelExtrapolator()
        // Project 20 s off an old anchor...
        val ahead = extrapolator.charge(base = 50.2f, elapsedMs = 20_000L)!!
        // ...then the gauge finally refreshes with a *lower* truth than we had projected.
        val after = extrapolator.charge(base = 50.3f, elapsedMs = 0L)!!
        assertEquals("the percentage ticked downward while charging", ahead, after, 1e-4f)
    }

    @Test
    fun `discharging never ticks upward`() {
        val extrapolator = LevelExtrapolator()
        val ahead = extrapolator.drain(base = 50.5f, elapsedMs = 20_000L)!!
        val after = extrapolator.drain(base = 50.4f, elapsedMs = 0L)!!
        assertEquals("the percentage ticked upward while draining", ahead, after, 1e-4f)
    }

    @Test
    fun `monotonic across a whole simulated band`() {
        val extrapolator = LevelExtrapolator()
        var previous = 0f
        // 90 s of charging at 2 A covers exactly one percent, sampled the way the UI ticker would:
        // fresh gauge readings every 10 s, projections every 100 ms in between.
        for (tick in 0..900) {
            val elapsed = (tick % 100) * 100L
            val base = 50f + (tick / 900f) * 0.9f
            val value = extrapolator.charge(base = base, elapsedMs = elapsed)!!
            assertTrue("$value went backwards from $previous at tick $tick", value >= previous)
            previous = value
        }
    }

    @Test
    fun `a new band starts from the truth rather than carrying the projection over`() {
        val extrapolator = LevelExtrapolator()
        extrapolator.charge(base = 50.9f, elapsedMs = 30_000L)
        // The OS integer changed, so the old band's monotonicity guarantee no longer applies and the
        // new reading is ground truth.
        val fresh = extrapolator.charge(levelPct = 51, base = 51.05f, elapsedMs = 0L)!!
        assertEquals(51.05f, fresh, 1e-4f)
    }

    @Test
    fun `unplugging resets the direction immediately`() {
        val extrapolator = LevelExtrapolator()
        val charged = extrapolator.charge(base = 50.6f, elapsedMs = 20_000L)!!
        assertTrue(charged > 50.6f)
        // Without the reversal check, the forward-only clamp from the charging band would pin the
        // discharging readout to a value it can no longer reach.
        val drained = extrapolator.drain(base = 50.5f, elapsedMs = 0L)!!
        assertEquals(50.5f, drained, 1e-4f)
    }

    // --- Bounded --------------------------------------------------------------------------------

    @Test
    fun `a reading older than the cap stops advancing`() {
        val atCap = LevelExtrapolator().charge(base = 50f, elapsedMs = LevelExtrapolator.MAX_EXTRAPOLATION_MS)!!
        val wayPast = LevelExtrapolator().charge(base = 50f, elapsedMs = 600_000L)!!
        assertEquals("a broken gauge must not climb forever", atCap, wayPast, 1e-4f)
    }

    @Test
    fun `a single projection cannot span a whole percent`() {
        // A 20 A reading on a 500 mAh cell: physically absurd, and exactly the shape of a misparsed
        // sysfs unit. The integer must still only ever change because the OS said so.
        val projected = LevelExtrapolator()
            .project(50, 50f, currentMa = 20_000f, capacityMah = 500f, charging = true, elapsedMs = 30_000L)!!
        assertTrue("$projected advanced a full band", projected - 50f <= LevelExtrapolator.MAX_ADVANCE_PCT)
    }

    @Test
    fun `the advance ceiling is less than a band`() {
        assertTrue(LevelExtrapolator.MAX_ADVANCE_PCT < 1f)
    }

    @Test
    fun `negative elapsed time does not run the projection in reverse`() {
        // A clock adjustment mid-charge, or a snapshot stamped slightly in the future.
        val projected = LevelExtrapolator().charge(base = 50.2f, elapsedMs = -5_000L)!!
        assertEquals(50.2f, projected, 1e-4f)
    }

    // --- The band-rate glide ----------------------------------------------------------------------
    //
    // The stall this exists to remove: many fuel gauges refresh CHARGE_COUNTER every 10-30 s or only
    // at integer boundaries, and the physics advance deliberately gives up MAX_EXTRAPOLATION_MS past
    // a reading. Honest, but the visible result was decimals that crawl, freeze for a minute, then
    // jump -- while the reference implementation (AmpereFlow) glides continuously across the whole
    // band at the rate the previous band was observed to take. The glide reproduces that: time-based
    // motion at the learned per-band rate, braked asymptotically below the ceiling so it can slow
    // down but never leave the band or contradict the OS integer.

    @Test
    fun `a stalled gauge no longer freezes the decimals mid-band`() {
        val extrapolator = LevelExtrapolator()
        extrapolator.charge(base = 50.2f, currentMa = null, elapsedMs = 0L, nowMs = t0)
        // Thirty seconds pass with no fresh anchor and no usable current. The old contract held the
        // reading; the glide keeps it moving at the default band rate (one percent per minute), so
        // half a band's worth of time is half a percent of motion.
        val projected = extrapolator.charge(base = 50.2f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 30_000L)!!
        assertEquals(50.7f, projected, 0.01f)
    }

    @Test
    fun `the glide learns its rate from the previous integer step`() {
        val extrapolator = LevelExtrapolator()
        // Band 50 is entered at t0 and band 51 arrives 90 s later: the charger is doing 90 s/percent.
        extrapolator.charge(base = 50.0f, currentMa = null, elapsedMs = 0L, nowMs = t0)
        extrapolator.charge(levelPct = 51, base = 51.0f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 90_000L)
        // 45 s into band 51 the glide should sit half a band up at the learned rate, not at the
        // 60 s/percent bootstrap default (which would claim 0.75 by now).
        val projected = extrapolator.charge(levelPct = 51, base = 51.0f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 135_000L)!!
        assertEquals(51.5f, projected, 0.01f)
    }

    @Test
    fun `the glide brakes into the ceiling instead of sailing through it`() {
        val extrapolator = LevelExtrapolator()
        extrapolator.charge(base = 50.0f, currentMa = null, elapsedMs = 0L, nowMs = t0)
        // In the window a user actually watches -- a band overrunning its estimate by tens of
        // seconds -- the value visibly creeps rather than parking: at 1.5 estimated bands the brake
        // has it near .974, at 2.0 near .986.
        val over = extrapolator.charge(base = 50.0f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 90_000L)!!
        val moreOver = extrapolator.charge(base = 50.0f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 120_000L)!!
        assertTrue("$over did not reach the brake zone", over > 50.9f)
        assertTrue("the glide stopped dead at $over", moreOver > over)
        // And however stale the gauge gets -- ten estimated bands here -- the asymptote saturates at
        // the ceiling and never beyond it: .99 still formats as this integer, never the next one.
        val late = extrapolator.charge(base = 50.0f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 600_000L)!!
        assertTrue("$late left the band", late <= 50f + LevelExtrapolator.MAX_FRACTION)
    }

    @Test
    fun `an implausibly fast integer step cannot make the glide sprint`() {
        val extrapolator = LevelExtrapolator()
        extrapolator.charge(base = 50.0f, currentMa = null, elapsedMs = 0L, nowMs = t0)
        // The OS integer jumps after 100 ms -- a gauge hiccup, not a real rate. Unclamped, the
        // learned rate would be 100 ms/percent and the next band would be crossed in a blink.
        extrapolator.charge(levelPct = 51, base = 51.0f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 100L)
        val projected = extrapolator.charge(levelPct = 51, base = 51.0f, currentMa = null, elapsedMs = 0L, nowMs = t0 + 100L + 5_000L)!!
        // Five seconds at the clamp floor (10 s/percent) is at most half a band.
        assertTrue("$projected sprinted through the band", projected <= 51.5f + 0.01f)
    }

    @Test
    fun `the glide and the physics advance take whichever is further along`() {
        val extrapolator = LevelExtrapolator()
        extrapolator.charge(base = 50.2f, elapsedMs = 0L, nowMs = t0)
        // 9 s of 2 A physics is +0.1 %; 9 s of default-rate glide is +0.15 %. The reading follows
        // the glide. With a fast charger the physics term wins instead -- the point is that the
        // slower signal never holds the faster one back.
        val projected = extrapolator.charge(base = 50.2f, elapsedMs = 9_000L, nowMs = t0 + 9_000L)!!
        assertEquals(50.35f, projected, 0.01f)
    }

    // --- Guards ---------------------------------------------------------------------------------

    @Test
    fun `no fractional anchor still glides from the bottom of the band while charging`() {
        // The old contract refused to invent decimals on a device with no coulomb counter. The
        // reference implementation glides regardless -- its decimals are always time-based -- and
        // matching it is the point: on such a device the readout starts each band at .00 and walks
        // up at the learned rate. Current is withheld here to isolate the glide; with a current
        // sensor the physics term integrates from the band floor as well and wins when it is ahead.
        val extrapolator = LevelExtrapolator()
        val first = extrapolator.charge(base = null, currentMa = null, elapsedMs = 9_000L, nowMs = t0)
        assertEquals(50.0f, first!!, 1e-4f)
        val later = extrapolator.charge(base = null, currentMa = null, elapsedMs = 9_000L, nowMs = t0 + 30_000L)!!
        assertEquals(50.5f, later, 0.01f)
    }

    @Test
    fun `no fractional anchor while discharging stays an integer`() {
        // The glide is a charging feature: its rate is learned from rising integer steps, and the
        // reference behaviour on battery is a plain integer too. Inventing downward motion with no
        // sensor behind it would be motion for its own sake.
        assertNull(LevelExtrapolator().drain(base = null, elapsedMs = 9_000L))
    }

    @Test
    fun `a non-finite anchor is treated like a missing one`() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY).forEach { bad ->
            // While charging that means starting from the bottom of the band (current withheld so
            // the floor itself is observable)...
            assertEquals(
                50.0f,
                LevelExtrapolator().charge(base = bad, currentMa = null, elapsedMs = 9_000L)!!,
                1e-4f,
            )
            // ...and while discharging, no fraction at all.
            assertNull(LevelExtrapolator().drain(base = bad, elapsedMs = 9_000L))
        }
    }

    @Test
    fun `an unusable current holds the reading instead of guessing`() {
        listOf(null, Float.NaN, 0f, 2f, -2f).forEach { bad ->
            val projected = LevelExtrapolator().charge(currentMa = bad, elapsedMs = 9_000L)
            assertNotNull("current=$bad should still return the anchor", projected)
            assertEquals("current=$bad invented motion", 50.2f, projected!!, 1e-4f)
        }
    }

    @Test
    fun `noise around zero does not make an idle battery's decimals wander`() {
        assertTrue(LevelExtrapolator.MIN_CURRENT_MA > 0f)
        val projected = LevelExtrapolator()
            .charge(currentMa = LevelExtrapolator.MIN_CURRENT_MA - 0.1f, elapsedMs = 30_000L)!!
        assertEquals(50.2f, projected, 1e-4f)
    }

    @Test
    fun `an unusable capacity holds the reading`() {
        listOf(null, 0f, -100f, Float.NaN).forEach { bad ->
            val projected = LevelExtrapolator().charge(capacityMah = bad, elapsedMs = 9_000L)
            assertEquals("capacity=$bad invented motion", 50.2f, projected!!, 1e-4f)
        }
    }

    @Test
    fun `forgetting drops the anchor so a stale projection cannot resume`() {
        val extrapolator = LevelExtrapolator()
        val ahead = extrapolator.charge(base = 50.5f, elapsedMs = 20_000L)!!
        assertTrue(ahead > 50.5f)
        extrapolator.forget()
        // Back to the truth, not held at the value from before the gap.
        assertEquals(50.5f, extrapolator.charge(base = 50.5f, elapsedMs = 0L)!!, 1e-4f)
    }

    @Test
    fun `a device that stops reporting a fraction mid-charge degrades to the glide, not to a freeze`() {
        val extrapolator = LevelExtrapolator()
        val anchored = extrapolator.charge(base = 50.5f, elapsedMs = 20_000L)!!
        // The counter dies mid-band. While charging the reading keeps its continuity -- the
        // monotonic hold means losing the anchor cannot make the number step backwards -- and the
        // glide keeps it moving rather than parking it on the last projected value.
        val withoutAnchor = extrapolator.charge(base = null, elapsedMs = 0L)!!
        assertTrue("$withoutAnchor regressed from $anchored", withoutAnchor >= anchored)
    }

    @Test
    fun `a device that stops reporting a fraction on battery resets rather than freezing`() {
        val extrapolator = LevelExtrapolator()
        extrapolator.drain(base = 50.4f, elapsedMs = 20_000L)
        assertNull(extrapolator.drain(base = null, elapsedMs = 0L))
        // And the next real reading is trusted, not clamped against what the gap had projected.
        assertEquals(50.4f, extrapolator.drain(base = 50.4f, elapsedMs = 0L)!!, 1e-4f)
    }
}
