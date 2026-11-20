package com.chargemeter.app.ui.aod

import com.chargemeter.app.data.settings.AodBurnInLevel
import com.chargemeter.app.data.settings.AodStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Burn-in mitigation invariants.
 *
 * The failure mode this suite exists for is silent: a profile that quietly stops moving, or a
 * brightness cycle that clamps to nothing, still renders a perfectly good-looking always-on display —
 * it just no longer protects the panel, and the user finds out months later when the ghost is
 * permanent. None of that throws, so it has to be asserted.
 */
class AodBurnInTest {

    // --- Profiles ---------------------------------------------------------------------------------

    @Test
    fun `off moves nothing and dims nothing`() {
        val profile = AodBurnIn.profile(AodBurnInLevel.OFF)
        assertEquals(0f, profile.stageShiftDp, 0f)
        assertEquals(0f, profile.ringShiftDp, 0f)
        assertEquals(1f, profile.minDimFactor, 0f)
        assertFalse(profile.drifts)
        assertFalse(profile.dims)
    }

    @Test
    fun `standard drifts the layout without touching brightness`() {
        val profile = AodBurnIn.profile(AodBurnInLevel.STANDARD)
        assertTrue(profile.stageShiftDp > 0f)
        assertTrue(profile.drifts)
        // Dimming is the one mitigation with a visible cost at any moment, so it belongs only to the
        // level whose label warns about it.
        assertFalse(profile.dims)
    }

    @Test
    fun `strong is stronger than standard on every axis it has`() {
        val standard = AodBurnIn.profile(AodBurnInLevel.STANDARD)
        val strong = AodBurnIn.profile(AodBurnInLevel.STRONG)
        assertTrue(strong.stageShiftDp > standard.stageShiftDp)
        assertTrue(strong.ringShiftDp > standard.ringShiftDp)
        assertTrue(strong.minDimFactor < standard.minDimFactor)
        assertTrue(strong.drifts)
        assertTrue(strong.dims)
    }

    @Test
    fun `the gauge always travels at least as far as the layout it sits in`() {
        AodBurnInLevel.entries.forEach { level ->
            val profile = AodBurnIn.profile(level)
            // The ring shift is additive on top of the stage shift, so its own total is the sum. The
            // gauge is the highest-risk element, so it must never end up moving less than the text.
            assertTrue(
                "$level moves the gauge less than the layout",
                profile.stageShiftDp + profile.ringShiftDp >= profile.stageShiftDp,
            )
        }
    }

    @Test
    fun `the brightness floor stays inside a range that is dimmer but still legible`() {
        val strong = AodBurnIn.profile(AodBurnInLevel.STRONG)
        // Below about two thirds the readout becomes hard to see across a room, which is the whole
        // job of this screen; above about 0.9 the cycle is not worth the recomposition it costs.
        assertTrue(strong.minDimFactor in 0.65f..0.9f)
    }

    @Test
    fun `every level resolves to a profile`() {
        // The `when` is exhaustive at compile time, but a future entry added with a copy-pasted
        // branch would still resolve to something inert. Assert the shape instead.
        AodBurnInLevel.entries.forEach { level ->
            val profile = AodBurnIn.profile(level)
            assertTrue("$level has a negative amplitude", profile.stageShiftDp >= 0f)
            assertTrue("$level has a negative ring amplitude", profile.ringShiftDp >= 0f)
            assertTrue("$level brightens past normal", profile.minDimFactor <= 1f)
            assertTrue("$level dims to nothing", profile.minDimFactor > 0f)
            assertEquals("$level disagrees with its own drifts flag", profile.drifts, level.enabled)
        }
    }

    @Test
    fun `the drift periods share no small common factor`() {
        // Two axes on a 1:1 or 1:2 ratio retrace the same short path, which defeats the point of
        // moving on two axes at all.
        val periods = listOf(
            AodBurnIn.STAGE_PERIOD_X_MS,
            AodBurnIn.STAGE_PERIOD_Y_MS,
            AodBurnIn.RING_PERIOD_MS,
        )
        periods.forEachIndexed { i, a ->
            periods.drop(i + 1).forEach { b ->
                val ratio = maxOf(a, b).toFloat() / minOf(a, b)
                assertTrue(
                    "$a and $b are too close to a simple ratio",
                    ratio % 1f > 0.1f && ratio % 1f < 0.9f,
                )
            }
        }
    }

    @Test
    fun `the drift is slow enough to be invisible while reading`() {
        val strong = AodBurnIn.profile(AodBurnInLevel.STRONG)
        // Full amplitude is traversed over half a period (RepeatMode.Reverse), so speed is
        // 2 * amplitude / period. Anything past ~1 dp/s reads as the layout sliding around.
        val dpPerSecond = 2f * strong.stageShiftDp / (AodBurnIn.STAGE_PERIOD_X_MS / 1_000f)
        assertTrue("drift is $dpPerSecond dp/s", dpPerSecond < 1f)
    }

    // --- Brightness quantisation ------------------------------------------------------------------

    @Test
    fun `a profile with no cycle is left at full brightness`() {
        // Every value the animation could hand over, including nonsense, resolves to no dimming.
        listOf(0f, 0.5f, 1f, -3f, Float.NaN).forEach { raw ->
            assertEquals(1f, AodBurnIn.quantiseDim(raw, minDimFactor = 1f), 0f)
        }
    }

    @Test
    fun `the factor never leaves the range between the floor and normal`() {
        val floor = AodBurnIn.STRONG_MIN_DIM
        var raw = -0.5f
        while (raw <= 1.5f) {
            val dim = AodBurnIn.quantiseDim(raw, floor)
            assertTrue("$raw produced $dim", dim in floor..1f)
            raw += 0.01f
        }
    }

    @Test
    fun `values snap to the quantum grid`() {
        // The saving comes entirely from the value holding still between steps, so the output has to
        // actually land on the grid rather than merely being rounded-ish.
        var raw = AodBurnIn.STRONG_MIN_DIM
        while (raw <= 1f) {
            val dim = AodBurnIn.quantiseDim(raw, AodBurnIn.STRONG_MIN_DIM)
            val steps = dim / AodBurnIn.DIM_QUANTUM
            val offGrid = minOf(steps % 1f, 1f - steps % 1f)
            assertTrue("$dim is not on the grid", offGrid < 1e-3f || dim == AodBurnIn.STRONG_MIN_DIM)
            raw += 0.005f
        }
    }

    @Test
    fun `quantisation is monotonic`() {
        // A non-monotonic snap would make the display brighten during the dimming half of the cycle,
        // which reads as a flicker rather than a fade.
        var previous = AodBurnIn.quantiseDim(AodBurnIn.STRONG_MIN_DIM, AodBurnIn.STRONG_MIN_DIM)
        var raw = AodBurnIn.STRONG_MIN_DIM
        while (raw <= 1f) {
            val dim = AodBurnIn.quantiseDim(raw, AodBurnIn.STRONG_MIN_DIM)
            assertTrue("$dim went backwards from $previous at raw=$raw", dim >= previous)
            previous = dim
            raw += 0.005f
        }
    }

    @Test
    fun `the cycle produces a handful of steps rather than one per frame`() {
        // The point of the grid: enough distinct values that the fade is smooth to the eye, few
        // enough that the palette recomposes a couple of dozen times per cycle instead of ~14,000.
        val distinct = (0..200)
            .map { AodBurnIn.quantiseDim(AodBurnIn.STRONG_MIN_DIM + it * 0.00125f, AodBurnIn.STRONG_MIN_DIM) }
            .distinct()
        assertTrue("only ${distinct.size} steps", distinct.size >= 4)
        assertTrue("${distinct.size} steps is too many to be a saving", distinct.size <= 20)
    }

    @Test
    fun `the quantum is imperceptible but worth having`() {
        assertTrue(AodBurnIn.DIM_QUANTUM in 0.02f..0.05f)
    }

    // --- Palette scaling --------------------------------------------------------------------------

    @Test
    fun `the cycle never dims a style below legibility`() {
        val floor = AodBurnIn.profile(AodBurnInLevel.STRONG).minDimFactor
        AodStyle.entries.forEach { style ->
            val scaled = style.palette().scaledBy(floor)
            // The two multipliers compose, and the dim styles start low -- Nocturne at 0.62 would
            // multiply out to 0.46, which is not readable across a room.
            assertTrue(
                "$style bottoms out at ${scaled.dimAlpha}",
                scaled.dimAlpha >= 0.5f,
            )
            // ...and it must still actually dim, or the mitigation is decorative.
            assertTrue("$style did not dim at all", scaled.dimAlpha < style.palette().dimAlpha)
        }
    }

    @Test
    fun `full brightness leaves a palette untouched`() {
        AodStyle.entries.forEach { style ->
            assertEquals(style.palette(), style.palette().scaledBy(1f))
        }
    }
}
