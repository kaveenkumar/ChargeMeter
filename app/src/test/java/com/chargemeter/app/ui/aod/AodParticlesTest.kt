package com.chargemeter.app.ui.aod

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The particle field's math.
 *
 * The field is closed-form rather than simulated (see [AodParticles]), and that is exactly what
 * makes it testable: every particle's position at any instant is a pure function of the animation
 * phase and its index, so the properties that matter can be asserted directly instead of being
 * eyeballed on a device.
 *
 * The properties worth defending here are the ones a visual check would miss:
 *  - **Determinism.** If a particle's lane were not a pure function of its index, the whole field
 *    would reshuffle on every recomposition -- a strobe, not a flow.
 *  - **Bounds.** Every output feeds a coordinate, a radius or an alpha. A NaN or an out-of-range
 *    value does not draw a slightly wrong dot; it corrupts a frame or throws.
 *  - **Shape.** Each direction has its own geometry -- a cone into the ring while charging, a radial
 *    burst out of it while discharging -- and the shape *is* the readout. If the cone tapers the
 *    wrong way or the burst leaves an empty wedge, the screen confidently depicts the wrong physics.
 */
class AodParticlesTest {

    private val TAU = 2f * Math.PI.toFloat()

    // --- The hash ---

    @Test
    fun `the hash is deterministic, so the field never reshuffles`() {
        // This is the property that lets the field be stateless. Same index, same lane, forever.
        assertThat(AodParticles.hash(7, salt = 1.7f)).isEqualTo(AodParticles.hash(7, salt = 1.7f))
    }

    @Test
    fun `the hash stays in 0 to 1 across a wide index range`() {
        for (i in -50..500) {
            val h = AodParticles.hash(i, salt = 5.1f)
            assertThat(h).isAtLeast(0f)
            assertThat(h).isAtMost(1f)
        }
    }

    @Test
    fun `adjacent indices get uncorrelated values`() {
        // If neighbouring particles landed on similar hashes they would visibly pair up and travel
        // in lockstep, which is the exact artefact the hash exists to prevent.
        val differences = (0 until 40).map {
            kotlin.math.abs(AodParticles.hash(it, 5.1f) - AodParticles.hash(it + 1, 5.1f))
        }
        assertThat(differences.average()).isGreaterThan(0.2)
    }

    @Test
    fun `different salts give one index independent values`() {
        val lane = AodParticles.hash(11, salt = 5.1f)
        val spawn = AodParticles.hash(11, salt = 1.7f)
        assertThat(lane).isNotEqualTo(spawn)
    }

    // --- Density and speed ---

    @Test
    fun `more current means more particles`() {
        val trickle = AodParticles.particleCount(150f)
        val normal = AodParticles.particleCount(1_000f)
        val fast = AodParticles.particleCount(3_000f)
        assertThat(trickle).isLessThan(normal)
        assertThat(normal).isLessThan(fast)
    }

    @Test
    fun `particle count is clamped at both ends`() {
        assertThat(AodParticles.particleCount(0f)).isEqualTo(AodParticles.MIN_COUNT)
        assertThat(AodParticles.particleCount(30_000f)).isEqualTo(AodParticles.MAX_COUNT)
        // Absurd input, still a drawable field. Without the clamp the loop bound goes wherever the
        // arithmetic goes.
        assertThat(AodParticles.particleCount(-99_999f)).isEqualTo(AodParticles.MAX_COUNT)
    }

    @Test
    fun `the sign of the current does not change the density`() {
        // Discharge reports negative current on most devices; the field's density describes the
        // magnitude of the flow, and direction is expressed by which way the motes travel.
        assertThat(AodParticles.particleCount(-1_800f)).isEqualTo(AodParticles.particleCount(1_800f))
    }

    @Test
    fun `an unreported current gives a mid-range field rather than an empty one`() {
        val count = AodParticles.particleCount(null)
        assertThat(count).isEqualTo(AodParticles.DEFAULT_COUNT)
        assertThat(count).isGreaterThan(AodParticles.MIN_COUNT)
        assertThat(count).isLessThan(AodParticles.MAX_COUNT)
    }

    @Test
    fun `non-finite current falls back to the default field`() {
        assertThat(AodParticles.particleCount(Float.NaN)).isEqualTo(AodParticles.DEFAULT_COUNT)
        assertThat(AodParticles.particleCount(Float.POSITIVE_INFINITY))
            .isEqualTo(AodParticles.DEFAULT_COUNT)
        assertThat(AodParticles.travelPeriodMs(Float.NaN)).isEqualTo(AodParticles.DEFAULT_TRAVEL_MS)
    }

    @Test
    fun `more current means a shorter journey`() {
        assertThat(AodParticles.travelPeriodMs(3_000f)).isEqualTo(AodParticles.FASTEST_TRAVEL_MS)
        assertThat(AodParticles.travelPeriodMs(0f)).isEqualTo(AodParticles.SLOWEST_TRAVEL_MS)
        assertThat(AodParticles.travelPeriodMs(1_000f))
            .isLessThan(AodParticles.travelPeriodMs(200f))
    }

    @Test
    fun `every journey time is a positive duration`() {
        // A non-positive duration is not a slow animation, it is an IllegalArgumentException out of
        // the animation spec. Worth an explicit guard over pathological inputs.
        val inputs = listOf(null, 0f, -0f, 1f, -1f, 50_000f, -50_000f, Float.NaN)
        inputs.forEach { assertThat(AodParticles.travelPeriodMs(it)).isGreaterThan(0) }
    }

    // --- Spawn distribution ---

    @Test
    fun `spawn offsets are spread across the loop rather than bunched`() {
        val count = 12
        val offsets = (0 until count).map { AodParticles.spawnOffset(it, count) }
        // Four quarters of the loop, none of them empty: the field must not arrive in one clump with
        // visible gaps between waves.
        val quarters = offsets.groupBy { (it * 4).toInt().coerceAtMost(3) }
        assertThat(quarters.keys).containsExactly(0, 1, 2, 3)
    }

    @Test
    fun `spawn offsets stay inside the loop`() {
        for (count in 1..25) {
            for (i in 0 until count) {
                val o = AodParticles.spawnOffset(i, count)
                assertThat(o).isAtLeast(0f)
                assertThat(o).isLessThan(1f)
            }
        }
    }

    @Test
    fun `a zero-particle field degrades quietly instead of dividing by zero`() {
        assertThat(AodParticles.spawnOffset(0, count = 0)).isEqualTo(0f)
        assertThat(AodParticles.progress(0.5f, index = 0, count = 0)).isAtLeast(0f)
    }

    // --- Progress ---

    @Test
    fun `progress wraps rather than running off the end of the path`() {
        val count = 8
        for (index in 0 until count) {
            listOf(0f, 0.3f, 0.999f, 1f, 1.7f).forEach { phase ->
                val p = AodParticles.progress(phase, index, count)
                assertThat(p).isAtLeast(0f)
                assertThat(p).isLessThan(1f)
            }
        }
    }

    @Test
    fun `particles are staggered rather than travelling as one blob`() {
        val count = 10
        val positions = (0 until count).map { AodParticles.progress(0.25f, it, count) }
        assertThat(positions.toSet()).hasSize(count)
    }

    @Test
    fun `a non-finite phase does not produce a NaN coordinate`() {
        assertThat(AodParticles.progress(Float.NaN, 3, 10)).isEqualTo(0f)
        assertThat(AodParticles.progress(Float.POSITIVE_INFINITY, 3, 10)).isEqualTo(0f)
    }

    // --- Envelope ---

    @Test
    fun `particles fade in at the start and out at the end`() {
        assertThat(AodParticles.envelope(0f)).isEqualTo(0f)
        assertThat(AodParticles.envelope(1f)).isEqualTo(0f)
        assertThat(AodParticles.envelope(0.5f)).isEqualTo(1f)
        assertThat(AodParticles.envelope(0.05f)).isLessThan(AodParticles.envelope(0.15f))
        assertThat(AodParticles.envelope(0.95f)).isLessThan(AodParticles.envelope(0.85f))
    }

    @Test
    fun `the envelope is a valid alpha everywhere`() {
        for (step in -5..105) {
            val a = AodParticles.envelope(step / 100f)
            assertThat(a).isAtLeast(0f)
            assertThat(a).isAtMost(1f)
        }
        assertThat(AodParticles.envelope(Float.NaN)).isEqualTo(0f)
    }

    // --- Geometry ---

    @Test
    fun `the cone is a point at the charge port and widest at the ring`() {
        // The ice-cream-cone shape. The apex is asserted per particle -- every mote leaves the port
        // dead on the axis, or the tip frays. The widening is asserted on the *field's* half-width
        // rather than per particle, because a mote whose lane is near zero legitimately travels
        // straight up the middle and never spreads at all.
        val count = 20
        for (index in 0 until count) {
            assertThat(AodParticles.coneLateralFraction(0f, index)).isWithin(1e-5f).of(0f)
        }
        fun halfWidthAt(along: Float) = (0 until count)
            .maxOf { kotlin.math.abs(AodParticles.coneLateralFraction(along, it)) }

        var previous = 0f
        for (step in 1..10) {
            val width = halfWidthAt(step / 10f)
            assertThat(width).isGreaterThan(previous)
            previous = width
        }
    }

    @Test
    fun `the cone is bounded by a widening wedge at every point`() {
        // The defining property of a cone as opposed to a column or a vase: the stream's half-width
        // is never wider than the wedge that opens linearly from the apex. Asserted at every point
        // of every lane, because a single mote outside the wedge is a visible stray.
        val wedge = 1f + AodParticles.WOBBLE_AMPLITUDE
        for (index in 0 until 30) {
            for (step in 0..20) {
                val along = step / 20f
                assertThat(kotlin.math.abs(AodParticles.coneLateralFraction(along, index)))
                    .isAtMost(wedge * along)
            }
        }
    }

    @Test
    fun `cone spread stays within its budget`() {
        // Bounded by the mouth half-width plus the sway allowance. Anything beyond this range flings
        // particles off the side of the ring rather than into it.
        val maxSpread = 1f + AodParticles.WOBBLE_AMPLITUDE
        for (index in 0 until 30) {
            for (step in 0..20) {
                val l = AodParticles.coneLateralFraction(step / 20f, index)
                assertThat(kotlin.math.abs(l)).isAtMost(maxSpread)
            }
        }
        assertThat(AodParticles.coneLateralFraction(Float.NaN, 3)).isEqualTo(0f)
    }

    @Test
    fun `particles shrink as they travel and never invert`() {
        assertThat(AodParticles.sizeFraction(0f)).isEqualTo(1f)
        assertThat(AodParticles.sizeFraction(1f)).isLessThan(AodParticles.sizeFraction(0f))
        for (step in -5..105) {
            val s = AodParticles.sizeFraction(step / 100f)
            assertThat(s).isAtLeast(0f)
            assertThat(s).isAtMost(1f)
        }
    }

    // --- The discharge burst ---

    @Test
    fun `burst bearings leave no empty wedge`() {
        // "Flows out in all directions" is the whole feature, and the failure mode is a gap the eye
        // reads as a shadow. Asserted on the largest angular gap rather than on quadrant occupancy,
        // which is the property the even-spacing-plus-half-slot-jitter construction actually
        // guarantees: two adjacent motes can drift apart by at most one extra slot between them.
        for (count in AodParticles.MIN_COUNT..AodParticles.MAX_COUNT) {
            val slot = TAU / count
            val sorted = (0 until count).map { AodParticles.burstAngleRad(it, count) }.sorted()
            val gaps = sorted.indices.map { i ->
                if (i == sorted.lastIndex) TAU - sorted[i] + sorted[0] else sorted[i + 1] - sorted[i]
            }
            assertThat(gaps.max()).isAtMost(2f * slot + 1e-4f)
        }
    }

    @Test
    fun `a full field reaches every quadrant`() {
        val count = AodParticles.MAX_COUNT
        val quadrants = (0 until count)
            .map { (AodParticles.burstAngleRad(it, count) / TAU * 4f).toInt().coerceIn(0, 3) }
            .toSet()
        assertThat(quadrants).containsExactly(0, 1, 2, 3)
    }

    @Test
    fun `burst bearings stay inside one revolution and are deterministic`() {
        for (index in 0 until 20) {
            val angle = AodParticles.burstAngleRad(index, 20)
            assertThat(angle).isAtLeast(0f)
            assertThat(angle).isLessThan(2f * Math.PI.toFloat())
            assertThat(angle).isEqualTo(AodParticles.burstAngleRad(index, 20))
        }
        assertThat(AodParticles.burstAngleRad(0, count = 0)).isEqualTo(0f)
    }

    @Test
    fun `no two motes share a bearing`() {
        // Overlapping bearings would draw one visibly brighter spoke.
        val count = 16
        val angles = (0 until count).map { AodParticles.burstAngleRad(it, count) }
        assertThat(angles.toSet()).hasSize(count)
    }

    @Test
    fun `burst travel eases outward and is bounded`() {
        assertThat(AodParticles.burstDistanceFraction(0f)).isEqualTo(0f)
        assertThat(AodParticles.burstDistanceFraction(1f)).isEqualTo(1f)
        // Eased out, not linear: past the halfway point of its life a mote has covered more than
        // half its distance, which is what dispersal looks like.
        assertThat(AodParticles.burstDistanceFraction(0.5f)).isGreaterThan(0.5f)
        for (step in -5..105) {
            val d = AodParticles.burstDistanceFraction(step / 100f)
            assertThat(d).isAtLeast(0f)
            assertThat(d).isAtMost(1f)
        }
        assertThat(AodParticles.burstDistanceFraction(Float.NaN)).isEqualTo(0f)
    }

    @Test
    fun `burst reach varies per mote without collapsing to zero`() {
        // A uniform reach would draw an expanding ring -- a shape the gauge already occupies.
        val reaches = (0 until 20).map { AodParticles.burstReachFraction(it) }
        assertThat(reaches.toSet().size).isGreaterThan(15)
        reaches.forEach {
            assertThat(it).isAtLeast(AodParticles.MIN_BURST_SCALE)
            assertThat(it).isAtMost(1f)
        }
    }

    @Test
    fun `the cone stops short of the ring centre`() {
        // Ending at the centre would drop motes on top of the percentage; ending at the edge makes
        // the ring look like the destination.
        assertThat(AodParticles.pathEndFraction(distancePx = 1_000f, ringRadiusPx = 250f))
            .isWithin(1e-5f)
            .of(0.75f)
    }

    @Test
    fun `a degenerate geometry falls back to the centre instead of dividing by zero`() {
        assertThat(AodParticles.pathEndFraction(0f, 250f)).isEqualTo(1f)
        assertThat(AodParticles.pathEndFraction(-40f, 250f)).isEqualTo(1f)
        assertThat(AodParticles.pathEndFraction(Float.NaN, 250f)).isEqualTo(1f)
        assertThat(AodParticles.pathEndFraction(1_000f, 0f)).isEqualTo(1f)
        // Emitter already inside the ring: a floored journey rather than a zero-length one, which
        // would stack the whole field on one pixel.
        assertThat(AodParticles.pathEndFraction(100f, 250f))
            .isEqualTo(AodParticles.MIN_END_FRACTION)
    }
}
