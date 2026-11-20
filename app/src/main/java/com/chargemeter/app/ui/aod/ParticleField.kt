package com.chargemeter.app.ui.aod

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Energy in transit, drawn as a field of motes whose *shape* encodes which way it is going.
 *
 * The two directions get two genuinely different geometries, because they are not the same event
 * viewed backwards:
 *
 *  - **Charging** draws a cone. The apex is the bottom-centre of the canvas -- where the USB-C port
 *    is on effectively every phone -- and it opens out into a mouth that meets the ring, so the
 *    gauge sits on the cone like a scoop on a wafer. One source, one destination, visibly widening.
 *  - **Discharging** draws a radial burst out of the ring in every direction. A cell under load is
 *    not feeding the charge port, it is feeding the screen, the radios and the SoC at once, and a
 *    stream running back down to the cable would depict the exact opposite of that.
 *
 * All of the arithmetic lives in [AodParticles], which is stateless and unit tested. This composable
 * only maps it onto pixels, and it is written to keep that mapping cheap:
 *  - **One animation for the whole field.** A single 0..1 ramp drives every particle; they differ
 *    only by a deterministic per-index offset. N particles cost one animation, not N.
 *  - **Draw-phase only.** The ramp is held as a `State` and read *inside* the draw lambda, so a
 *    moving field re-issues draw commands without re-running composition or layout. This is the
 *    difference between a cheap animation and a battery monitor that drains the battery.
 *  - **No allocation per frame.** No particle list to step, nothing to garbage collect at 60 Hz for
 *    eight hours. See [AodParticles] for why the field is closed-form rather than simulated.
 *
 * Honest cost note: while discharging, this animation is paid for by the very battery it is
 * measuring. It is a couple of dozen small circles per frame -- cheap, but not free -- which is why
 * it has its own setting, and why it stops dead when [direction] is [FlowDirection.NONE].
 *
 * Accessibility: purely decorative, and deliberately given no semantics. Every fact it conveys is
 * also on screen as text, so a screen reader announcing "particles" would be noise. It also stops
 * entirely when the system animation scale is zero -- see the `animate` flag threaded in by the
 * caller.
 *
 * @param target the ring's centre in *this canvas's* coordinate space, in pixels, as a deferred
 *   provider. Sampled inside the draw phase rather than passed by value, so the caller's burn-in
 *   drift re-aims the field without recomposing the screen that owns the centre. It is the cone's
 *   destination while charging and the burst's origin while discharging.
 * @param targetRadius the ring's radius. Sets where the cone stops, how wide its mouth is, and the
 *   radius the burst starts from -- so motes always meet the gauge's edge rather than the percentage
 *   in the middle of it.
 */
@Composable
fun ParticleField(
    direction: FlowDirection,
    currentMa: Float?,
    palette: AodPalette,
    target: () -> Offset,
    targetRadius: Dp,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    baseRadius: Dp = 2.6.dp,
) {
    val running = direction != FlowDirection.NONE && animate

    // The field's phase is advanced by hand, and only while running, for two reasons that both come
    // down to this screen's power budget:
    //
    //  - An InfiniteTransition installs a withInfiniteAnimationFrameNanos loop for as long as it is
    //    *composed*, whether or not its value is ever read -- unreading a value skips recomposition,
    //    not the frame loop. Gating the loop on [running] via LaunchedEffect is what actually lets a
    //    stopped field cost nothing per frame all night.
    //  - The journey time is a live function of [currentMa], which jitters constantly. Feeding it to
    //    a tween spec restarted the animation from phase 0 on every jitter, teleporting every mote
    //    back to the charge port about twice a second. Accumulating dt/period instead changes only
    //    the *rate* of advance, so a rising current speeds the flow up smoothly and never resets it.
    //
    // [phase] is read inside the Canvas draw lambda, so the field redraws without recomposing.
    val phase = remember { mutableFloatStateOf(0f) }
    val travelPeriodMs = rememberUpdatedState(AodParticles.travelPeriodMs(currentMa))
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var lastFrameMs = -1L
        while (true) {
            withInfiniteAnimationFrameMillis { frameTimeMs ->
                if (lastFrameMs >= 0L) {
                    phase.floatValue = advanceLoopedPhase(
                        current = phase.floatValue,
                        dtMs = (frameTimeMs - lastFrameMs).toFloat(),
                        periodMs = travelPeriodMs.value.toFloat(),
                    )
                }
                lastFrameMs = frameTimeMs
            }
        }
    }

    if (!running) return

    val count = AodParticles.particleCount(currentMa)
    // Charging pours in in the accent colour; discharging bleeds away in the dimmer secondary, so
    // the direction survives being seen out of the corner of an eye. Colour is never the only cue --
    // the cone-versus-burst shape carries the same information for a user who cannot distinguish
    // the two hues.
    val colour = palette.dim(
        if (direction == FlowDirection.IN) palette.accent else palette.secondary,
    )

    Canvas(modifier = modifier) {
        val radiusPx = baseRadius.toPx()
        val ringRadiusPx = targetRadius.toPx()
        val currentPhase = phase.floatValue
        // Deferred read: sampling the ring's centre here in the draw phase means a drifting ring
        // (burn-in mitigation moves it several pixels a second) re-aims the field without recomposing
        // the always-on screen that owns the target state.
        val targetOffset = target()

        if (direction == FlowDirection.IN) {
            drawChargeCone(currentPhase, count, colour, targetOffset, ringRadiusPx, radiusPx)
        } else {
            drawDischargeBurst(currentPhase, count, colour, targetOffset, ringRadiusPx, radiusPx)
        }
    }
}

/**
 * The charging cone: apex at the charge port, mouth on the ring.
 *
 * The path and its perpendicular are derived once per frame rather than per particle -- every mote
 * rides the same axis and differs only in how far along it is and how far off it sits.
 */
private fun DrawScope.drawChargeCone(
    phase: Float,
    count: Int,
    colour: Color,
    target: Offset,
    ringRadiusPx: Float,
    dotRadiusPx: Float,
) {
    val emitter = Offset(x = size.width / 2f, y = size.height)
    val toCentre = target - emitter
    val distance = hypot(toCentre.x, toCentre.y)
    if (distance <= 0f) return

    // Stop short of the centre by the ring's radius, so the mouth lands on the gauge itself.
    val endFraction = AodParticles.pathEndFraction(distance, ringRadiusPx)
    val end = emitter + toCentre * endFraction
    val journey = end - emitter
    val journeyLength = hypot(journey.x, journey.y)

    val lateralX = if (journeyLength > 0f) -journey.y / journeyLength else 1f
    val lateralY = if (journeyLength > 0f) journey.x / journeyLength else 0f

    // Half-width at the mouth. Keyed to the ring rather than to the journey length so the cone
    // terminates on the circle on every screen size, instead of being a fixed-angle wedge that is
    // too wide on a tall phone and too narrow on a short one.
    val mouthHalfWidth = ringRadiusPx * AodParticles.CONE_MOUTH_FRACTION

    for (i in 0 until count) {
        val along = AodParticles.progress(phase, i, count)
        val alpha = AodParticles.envelope(along)
        // Below this the mote is not perceptible, and drawing it is pure cost.
        if (alpha <= 0.02f) continue

        val lateral = AodParticles.coneLateralFraction(along, i) * mouthHalfWidth
        val radius = dotRadiusPx * AodParticles.sizeFraction(along)
        if (radius <= 0f) continue

        drawCircle(
            color = colour.copy(alpha = colour.alpha * alpha),
            radius = radius,
            center = Offset(
                x = emitter.x + journey.x * along + lateralX * lateral,
                y = emitter.y + journey.y * along + lateralY * lateral,
            ),
        )
    }
}

/**
 * The discharge burst: motes leaving the ring's edge in every direction and thinning out.
 *
 * Each mote's reach is clipped against the canvas *along its own bearing* rather than against the
 * narrowest direction. Taking a single global limit would shrink the whole cloud to whatever fits
 * sideways, wasting the tall empty space above and below the gauge that is the whole reason the
 * layout sits off-centre.
 */
private fun DrawScope.drawDischargeBurst(
    phase: Float,
    count: Int,
    colour: Color,
    target: Offset,
    ringRadiusPx: Float,
    dotRadiusPx: Float,
) {
    if (ringRadiusPx <= 0f) return
    val maxReach = ringRadiusPx * AodParticles.BURST_REACH

    for (i in 0 until count) {
        val progress = AodParticles.progress(phase, i, count)
        val alpha = AodParticles.envelope(progress)
        if (alpha <= 0.02f) continue

        val angle = AodParticles.burstAngleRad(i, count)
        val dx = cos(angle)
        val dy = sin(angle)

        // Distance from the ring's edge to the canvas boundary along this bearing. INFINITY when
        // the component is zero, so a purely vertical mote is not constrained by the side edges.
        val toEdgeX = when {
            dx > 0f -> (size.width - target.x) / dx
            dx < 0f -> -target.x / dx
            else -> Float.POSITIVE_INFINITY
        }
        val toEdgeY = when {
            dy > 0f -> (size.height - target.y) / dy
            dy < 0f -> -target.y / dy
            else -> Float.POSITIVE_INFINITY
        }
        val available = minOf(toEdgeX, toEdgeY) - ringRadiusPx

        // A floor rather than a skip: a gauge close to an edge still bursts in that direction, just
        // a short distance. Skipping would carve a flat side off the cloud.
        val reach = (maxReach * AodParticles.burstReachFraction(i))
            .coerceAtMost(available.coerceAtLeast(ringRadiusPx * MIN_EDGE_REACH))

        val travelled = ringRadiusPx + reach * AodParticles.burstDistanceFraction(progress)
        val radius = dotRadiusPx * AodParticles.sizeFraction(progress)
        if (radius <= 0f) continue

        drawCircle(
            color = colour.copy(alpha = colour.alpha * alpha),
            radius = radius,
            center = Offset(x = target.x + dx * travelled, y = target.y + dy * travelled),
        )
    }
}

/** Shortest burst any bearing gets, as a fraction of the ring radius, when the canvas is in the way. */
private const val MIN_EDGE_REACH = 0.25f
