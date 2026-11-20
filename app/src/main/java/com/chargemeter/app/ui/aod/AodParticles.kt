package com.chargemeter.app.ui.aod

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The particle field that depicts energy moving between the charge port and the ring.
 *
 * Like [AodMotion], this is pure arithmetic in its own file with no Compose or framework imports, so
 * the behaviour can be unit tested on the JVM. The rendering half lives in [ParticleField].
 *
 * ### Why it is stateless
 *
 * The obvious implementation of a particle system is a mutable list of particle objects, stepped
 * once per frame. That is the wrong shape for this screen for three reasons:
 *
 *  1. **No allocation.** Stepping a list allocates or mutates every frame, all night, on a screen
 *     whose entire premise is low self-drain. Here every particle's position is a *pure function of
 *     one animation phase and its own index*, so a frame is arithmetic on primitives and nothing
 *     else. There is no per-frame heap traffic to make the GC wake up for.
 *  2. **No drift.** A stepped simulation accumulates floating-point error and depends on frame
 *     timing, so it looks subtly different after eight hours. A closed-form field cannot drift.
 *  3. **Testable.** A stepped simulation can only be verified by running it. These functions can be
 *     checked at any phase, in any order, on the JVM.
 *
 * ### Where the randomness comes from
 *
 * Particles need to look scattered rather than marching in formation, but they must not actually be
 * random: an unseeded random would reshuffle the whole field on every recomposition, and a stored
 * seed would be state. Instead each particle derives its lane and its spawn time from [hash], a
 * deterministic index-to-noise function. Particle 7 always occupies the same lane, so the field is
 * stable across recomposition, configuration change and process death, and is identical in a test.
 *
 * ### Two geometries, one per direction
 *
 * The two flow directions are not mirror images, because the physical stories they tell are not
 * mirror images:
 *
 *  - **Charging** is a *cone*: motes leave the charge port at a point and fan out as they climb, so
 *    the stream is an apex at the cable widening into a mouth that meets the gauge -- the ring is
 *    the scoop on top of the cone. Energy has one source and one destination, and the widening says
 *    "this is being poured in".
 *  - **Discharging** is a *burst*: the cell is the source and the load is everywhere -- screen,
 *    radios, SoC -- so motes leave the ring radially in every direction and disperse. There is no
 *    single destination to aim at, and pretending there is (a stream back down to the port) would
 *    depict current flowing to the charger, which is the opposite of what is happening.
 *
 * See [coneLateralFraction] for the first and [burstAngleRad] for the second.
 */
object AodParticles {

    /** Particle count at (or near) zero measured current. Enough to read as a trickle. */
    const val MIN_COUNT = 5

    /** Particle count at [AodMotion.FAST_CHARGE_MA] and above. */
    const val MAX_COUNT = 20

    /**
     * Used when the device does not report current at all, which a large minority of OEMs do not.
     * A mid-range field: the flow is real, its rate is simply unmeasurable here.
     */
    const val DEFAULT_COUNT = 11

    /** Journey time at [AodMotion.FAST_CHARGE_MA] and above. */
    const val FASTEST_TRAVEL_MS = 1_100

    /** Journey time at (or near) zero current. */
    const val SLOWEST_TRAVEL_MS = 3_600

    /** Journey time when current is unknown. */
    const val DEFAULT_TRAVEL_MS = 2_300

    /**
     * Fraction of the journey spent fading in, and again fading out. Particles must never pop into
     * existence at the emitter or vanish on arrival: a hard edge draws the eye to the mechanism.
     */
    const val FADE_FRACTION = 0.22f

    /**
     * Width of the cone's mouth where it meets the ring, as a fraction of the ring's diameter.
     *
     * Under 1 on purpose: the mouth lands just inside the gauge's silhouette, so the cone reads as
     * terminating *at* the circle rather than as a spray that happens to be as wide as it.
     */
    const val CONE_MOUTH_FRACTION = 0.85f

    /** Number of sideways sways over one full journey. Below 1 the path looks bent, not flowing. */
    const val WOBBLE_CYCLES = 1.5f

    /** Sway amplitude, as a fraction of the cone's half-width at that point. Subtle on purpose. */
    const val WOBBLE_AMPLITUDE = 0.22f

    /**
     * How far a burst mote travels beyond the ring's edge, as a multiple of the ring's radius.
     * Capped against the canvas by the caller, so the field never sprays off a short screen.
     */
    const val BURST_REACH = 1.15f

    /** Shortest burst travel, as a fraction of the full reach. Keeps the front ragged, not rigid. */
    const val MIN_BURST_SCALE = 0.65f

    /**
     * Deterministic noise in 0..1 from an integer index and a salt.
     *
     * The `fract(sin(x) * large)` construction is the standard GPU-shader hash: no state, no
     * allocation, and wildly different outputs for adjacent inputs, which is exactly what stops
     * particle 7 and particle 8 from sharing a lane. Computed in [Double] because the same
     * expression in [Float] loses so much precision in the multiply that adjacent indices start
     * correlating -- visible as particles pairing up.
     *
     * The salt exists so one index can produce several independent values (a lane, a spawn time, a
     * sway phase) without those values being correlated with each other.
     */
    fun hash(index: Int, salt: Float): Float {
        val x = index * 12.9898 + salt * 78.233
        val v = sin(x) * 43758.5453
        val f = v - floor(v)
        // floor() guarantees 0..1 mathematically; the coerce is belt-and-braces against a
        // non-finite input reaching the trig, since a NaN here would propagate into a coordinate.
        return if (f.isFinite()) f.toFloat().coerceIn(0f, 1f) else 0.5f
    }

    /**
     * How many particles to draw for a given measured current.
     *
     * Square-root mapped for the same reason as [AodMotion.orbitPeriodMs]: linear would put every
     * real-world trickle rate in the bottom couple of particles and waste the whole range on the
     * difference between a 25 W and a 30 W charger.
     */
    fun particleCount(currentMa: Float?): Int {
        val ma = currentMa ?: return DEFAULT_COUNT
        if (!ma.isFinite()) return DEFAULT_COUNT
        val fraction = sqrt((abs(ma) / AodMotion.FAST_CHARGE_MA).coerceIn(0f, 1f))
        return (MIN_COUNT + (MAX_COUNT - MIN_COUNT) * fraction).roundToInt()
    }

    /**
     * Journey time end to end, in milliseconds. Same square-root curve and same null handling as
     * [particleCount], so the field's density and its speed always agree about the rate.
     */
    fun travelPeriodMs(currentMa: Float?): Int {
        val ma = currentMa ?: return DEFAULT_TRAVEL_MS
        if (!ma.isFinite()) return DEFAULT_TRAVEL_MS
        val fraction = sqrt((abs(ma) / AodMotion.FAST_CHARGE_MA).coerceIn(0f, 1f))
        return (SLOWEST_TRAVEL_MS + (FASTEST_TRAVEL_MS - SLOWEST_TRAVEL_MS) * fraction).roundToInt()
    }

    /**
     * Where particle [index] starts in the loop, as a fraction of one journey.
     *
     * Evenly spaced *then* jittered by up to half a slot. Pure even spacing reads as a conveyor
     * belt; pure noise clumps and leaves visible gaps. This gets an even flow that is not obviously
     * periodic, which is the whole trick.
     */
    fun spawnOffset(index: Int, count: Int): Float {
        if (count <= 0) return 0f
        val even = index.toFloat() / count
        val jitter = (hash(index, SALT_SPAWN) - 0.5f) / count
        return wrap(even + jitter)
    }

    /**
     * How far particle [index] is along its journey, 0 at the emitter and 1 at the destination.
     *
     * @param phase the shared 0..1 animation ramp. Every particle rides the same ramp offset by its
     *   own [spawnOffset], which is why one animation drives the entire field.
     */
    fun progress(phase: Float, index: Int, count: Int): Float {
        if (!phase.isFinite()) return 0f
        return wrap(phase + spawnOffset(index, count))
    }

    /**
     * Opacity envelope over one journey: fades in from the emitter, holds, fades out on arrival.
     *
     * The fade-out is what makes the destination look like a destination -- particles dissolve into
     * the ring rather than colliding with it.
     */
    fun envelope(progress: Float): Float {
        if (!progress.isFinite()) return 0f
        val p = progress.coerceIn(0f, 1f)
        val a = when {
            p < FADE_FRACTION -> p / FADE_FRACTION
            p > 1f - FADE_FRACTION -> (1f - p) / FADE_FRACTION
            else -> 1f
        }
        return a.coerceIn(0f, 1f)
    }

    /**
     * Sideways offset at position [along] the charging cone, as a signed fraction of the cone's
     * half-width at its mouth. Zero at the apex, widest at the ring.
     *
     * Two components: a per-particle lane, and a slow sway. Both scale *up* with distance from the
     * port, which is what makes the stream a cone rather than a column -- a single point of origin
     * at the cable opening out into the gauge. The sway scales with the lane rather than being
     * constant, so a mote just leaving the port travels straight and only starts to meander once it
     * has room to.
     *
     * The output can exceed 1 by up to [WOBBLE_AMPLITUDE] at the mouth, which is deliberate: a hard
     * clamp would pile the outermost motes onto the cone's edge and draw a visible boundary line.
     */
    fun coneLateralFraction(along: Float, index: Int): Float {
        if (!along.isFinite()) return 0f
        val p = along.coerceIn(0f, 1f)
        val lane = (hash(index, SALT_LANE) - 0.5f) * 2f
        val swayPhase = hash(index, SALT_WOBBLE) * TAU
        val sway = sin(p * WOBBLE_CYCLES * TAU + swayPhase) * WOBBLE_AMPLITUDE
        return (lane + sway) * p
    }

    /**
     * Particle size at position [along] its journey, as a fraction of the base radius.
     *
     * Smallest at the far end. Combined with the [envelope] fade, an arriving mote reads as being
     * absorbed rather than as a dot sliding under the gauge; a departing one reads as dispersing
     * into the load rather than as a dot leaving the screen.
     */
    fun sizeFraction(along: Float): Float {
        if (!along.isFinite()) return 0f
        val p = along.coerceIn(0f, 1f)
        return (1f - SHRINK * p).coerceIn(0f, 1f)
    }

    /**
     * The compass bearing particle [index] takes when leaving the ring, in radians.
     *
     * Evenly spaced around the full circle *then* jittered by up to half a slot, for the same reason
     * as [spawnOffset]: pure even spacing draws a rigid starburst, pure noise leaves whole quadrants
     * empty. Full [TAU] coverage is the point -- a discharging cell feeds the screen, the radios and
     * the SoC at once, so there is no single direction the energy is going.
     */
    fun burstAngleRad(index: Int, count: Int): Float {
        if (count <= 0) return 0f
        val even = index.toFloat() / count
        val jitter = (hash(index, SALT_ANGLE) - 0.5f) / count
        return wrap(even + jitter) * TAU
    }

    /**
     * How far along its outward flight a burst mote is, as a fraction of its full reach.
     *
     * Eased out (fast off the ring, slowing as it goes) rather than linear. That is what dispersal
     * looks like: energy leaves the cell abruptly and thins out, it does not cruise away at a
     * constant speed like a projectile.
     */
    fun burstDistanceFraction(progress: Float): Float {
        if (!progress.isFinite()) return 0f
        val p = progress.coerceIn(0f, 1f)
        val inverse = 1f - p
        return 1f - inverse * inverse
    }

    /**
     * Per-particle reach multiplier, so motes stop at different distances.
     *
     * Without this every mote in a lap sits on the same expanding circle and the burst reads as a
     * pulsing ring -- a shape the gauge itself already occupies. Varying the reach breaks that up
     * into an actual cloud.
     */
    fun burstReachFraction(index: Int): Float =
        MIN_BURST_SCALE + (1f - MIN_BURST_SCALE) * hash(index, SALT_REACH)

    /**
     * Where along the port-to-centre line the charging cone should end, so its mouth meets the
     * ring's outer edge instead of piling onto the percentage in the middle.
     *
     * Falls back to the centre when the geometry is degenerate -- a zero or non-finite distance, or
     * no ring to stop at. Floored at [MIN_END_FRACTION] rather than at zero for the case where the
     * emitter sits *inside* the ring, which a very short screen could produce: a zero-length journey
     * would stack every mote on a single pixel, which looks like a rendering fault rather than like
     * a field with nowhere to go.
     */
    fun pathEndFraction(distancePx: Float, ringRadiusPx: Float): Float {
        if (!distancePx.isFinite() || distancePx <= 0f) return 1f
        if (!ringRadiusPx.isFinite() || ringRadiusPx <= 0f) return 1f
        return ((distancePx - ringRadiusPx) / distancePx).coerceIn(MIN_END_FRACTION, 1f)
    }

    /** Wraps into 0..1, so a phase past the end of the loop restarts rather than running off. */
    private fun wrap(value: Float): Float {
        if (!value.isFinite()) return 0f
        return value - floor(value)
    }

    /** Shortest journey the field will draw, as a fraction of the emitter-to-centre distance. */
    const val MIN_END_FRACTION = 0.2f

    /** How much of its radius a particle loses over the journey. */
    private const val SHRINK = 0.55f

    private const val TAU = (2.0 * Math.PI).toFloat()

    // Arbitrary but fixed: any distinct values work, and changing them only reshuffles the lanes.
    private const val SALT_SPAWN = 1.7f
    private const val SALT_LANE = 5.1f
    private const val SALT_WOBBLE = 9.4f
    private const val SALT_ANGLE = 13.3f
    private const val SALT_REACH = 21.8f
}
