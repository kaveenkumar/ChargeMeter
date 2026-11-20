package com.chargemeter.app.ui.aod

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.chargemeter.app.data.settings.AodRingType
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * A circular charge gauge that fills to the battery level, with an orbiting highlight while energy
 * is flowing in either direction.
 *
 * Hand-rolled on [Canvas] for the same reason as the line chart: the requirement is narrow, and a
 * general-purpose progress component cannot express the things that make this readable -- four
 * selectable gauge styles, a sweep gradient keyed to charge direction, and a comet whose *speed
 * encodes the current* and whose *travel direction encodes the sign*. See [AodMotion.orbitPeriodMs];
 * the animation is a second readout of the same measurement, not decoration on top of it.
 *
 * Power discipline, since this lives on a screen that may stay lit all night:
 *  - The comet is the only thing that animates, and it stops whenever [direction] is
 *    [FlowDirection.NONE] -- a full battery on a charger, or a measured current below the noise
 *    floor. A static ring costs nothing per frame.
 *  - The fill is a single [animateFloatAsState] that settles and stops, rather than an infinite
 *    transition, so a stable battery level means a stable frame.
 *  - Three of the four gauge types are stroke-only. A filled disc lights every pixel inside the
 *    ring; an arc lights a thin annulus. On OLED that is a real difference, not a
 *    micro-optimisation, which is why [AodRingType.FILLED] draws its interior at reduced alpha and
 *    is documented in settings as the expensive one.
 *
 * Accessibility: a Canvas is invisible to screen readers, so [contentDescription] is required and
 * the surrounding screen also renders the level as text. The ring is never the only representation.
 *
 * @param levelPct battery percentage, 0..100. Values outside that are clamped rather than rejected;
 *   some fuel gauges briefly report above 100 near the end of the CV stage.
 * @param direction which way energy is moving. Drives whether the comet runs at all and which way
 *   round it goes; see [AodMotion.flowDirection].
 * @param charging selects the colour ramp. Kept separate from [direction] because a phone that is
 *   plugged in and full should still look like it is on a charger even though nothing is moving.
 * @param currentMa signed current in milliamps, or null on devices that do not report it. Drives
 *   orbit speed only. Null yields a neutral mid-range speed rather than a stalled comet, because a
 *   stalled comet would read as "nothing is flowing" on a device that simply cannot measure.
 * @param animate false disables the comet entirely; pass the system animation preference through
 *   here. See [AodMotion.shouldAnimate].
 */
@Composable
fun ChargingRing(
    levelPct: Int,
    direction: FlowDirection,
    charging: Boolean,
    currentMa: Float?,
    ringType: AodRingType,
    palette: AodPalette,
    contentDescription: String,
    modifier: Modifier = Modifier,
    diameter: Dp = 220.dp,
    strokeWidth: Dp = 10.dp,
    animate: Boolean = true,
    content: @Composable () -> Unit = {},
) {
    // The fill settles and stops -- a stable battery level is a stable frame -- and its value is
    // read *inside* the Canvas draw lambda rather than unwrapped with `by` here. A state read in a
    // draw lambda invalidates only the draw phase, so the ring redraws without re-running
    // composition or layout; unwrapping it here would recompose the whole ring every frame. The
    // orbit below follows the same rule.
    val fill = animateFloatAsState(
        targetValue = AodMotion.fillFraction(levelPct),
        animationSpec = tween(durationMillis = AodMotion.FILL_TWEEN_MS, easing = LinearEasing),
        label = "ringFill",
    )

    val animating = AodMotion.shouldAnimate(direction, animate)

    // The comet's orbit, advanced by hand rather than by an InfiniteTransition, for two reasons that
    // both trace back to this screen's power budget:
    //
    //  - An InfiniteTransition installs a withInfiniteAnimationFrameNanos loop for as long as it is
    //    *composed*, whether or not its value is read -- unreading a value skips recomposition, not
    //    the frame loop. Gating the loop on [animating] via LaunchedEffect is what actually lets an
    //    idle ring cost nothing per frame; a transition merely read inside the Canvas would still
    //    pump every frame all night.
    //  - The lap time is a live function of [currentMa], which jitters constantly. Feeding it to a
    //    tween spec restarted the animation from phase 0 on every jitter, snapping the comet back to
    //    twelve o'clock about twice a second. Accumulating dt/period instead changes only the *rate*
    //    of advance, so a rising current speeds the comet up smoothly and never resets it.
    //
    // [orbit] is read inside the Canvas draw lambda, so a moving comet redraws without recomposing.
    val orbit = remember { mutableFloatStateOf(0f) }
    val orbitPeriodMs = rememberUpdatedState(AodMotion.orbitPeriodMs(currentMa))
    LaunchedEffect(animating) {
        if (!animating) return@LaunchedEffect
        var lastFrameMs = -1L
        while (true) {
            withInfiniteAnimationFrameMillis { frameTimeMs ->
                if (lastFrameMs >= 0L) {
                    orbit.floatValue = advanceLoopedPhase(
                        current = orbit.floatValue,
                        dtMs = (frameTimeMs - lastFrameMs).toFloat(),
                        periodMs = orbitPeriodMs.value.toFloat(),
                    )
                }
                lastFrameMs = frameTimeMs
            }
        }
    }

    // Discharging uses the palette's cooler, dimmer pair, so the direction of energy flow is legible
    // from the ring alone without reading the sign of a number. Colour is never the only cue: the
    // comet's travel direction carries the same information for a colour-blind user, and the numbers
    // are right there underneath.
    val fillBrush = when {
        ringType == AodRingType.SOLID || ringType == AodRingType.BARS ->
            SolidColor(palette.dim(if (charging) palette.ringEnd else palette.secondary))

        charging -> Brush.sweepGradient(
            0f to palette.dim(palette.ringStart),
            1f to palette.dim(palette.ringEnd),
        )

        else -> Brush.sweepGradient(
            0f to palette.dim(palette.tertiary),
            1f to palette.dim(palette.secondary),
        )
    }

    Box(
        modifier = modifier
            .size(diameter)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(diameter)) {
            val stroke = strokeWidth.toPx()
            // Bars draw thinner than the continuous styles so each tick stays longer than it is
            // thick; see AodMotion.BAR_STROKE_SCALE. The geometry below is still derived from the
            // full stroke, so the bar ring sits on the same centreline as every other style and
            // switching between them does not move the gauge.
            val segmentStroke = stroke * AodMotion.BAR_STROKE_SCALE
            // Inset by half the stroke so the band's outer edge lands on the bounds rather than
            // being clipped -- arcs are stroked centred on the path.
            val inset = stroke / 2f
            val side = min(size.width, size.height) - stroke
            val arcSize = Size(side, side)
            val topLeft = Offset(inset, inset)
            val centre = Offset(size.width / 2f, size.height / 2f)
            val radius = side / 2f
            val trackColour = palette.dim(palette.ringTrack)

            if (ringType == AodRingType.BARS) {
                drawSegments(
                    topLeft = topLeft,
                    arcSize = arcSize,
                    stroke = segmentStroke,
                    from = 0,
                    to = AodMotion.BAR_SEGMENTS,
                    brush = SolidColor(trackColour),
                )
            } else {
                drawRing(topLeft = topLeft, arcSize = arcSize, stroke = stroke, color = trackColour)
            }

            val fraction = fill.value
            if (fraction > 0f) {
                when (ringType) {
                    AodRingType.GRADIENT, AodRingType.SOLID -> drawProgressArc(
                        topLeft = topLeft,
                        arcSize = arcSize,
                        stroke = stroke,
                        fraction = fraction,
                        brush = fillBrush,
                    )

                    AodRingType.BARS -> drawSegments(
                        topLeft = topLeft,
                        arcSize = arcSize,
                        stroke = segmentStroke,
                        from = 0,
                        to = AodMotion.litSegmentCount(fraction),
                        brush = fillBrush,
                    )

                    AodRingType.FILLED -> {
                        drawLiquid(
                            centre = centre,
                            radius = radius - stroke / 2f,
                            fraction = fraction,
                            color = palette.dim(
                                if (charging) palette.ringEnd else palette.secondary,
                            ),
                        )
                        // The band on top of the fill: without it the gauge has no defined edge, and
                        // at low charge it reads as a stray puddle rather than as a level.
                        drawProgressArc(
                            topLeft = topLeft,
                            arcSize = arcSize,
                            stroke = stroke,
                            fraction = fraction,
                            brush = fillBrush,
                        )
                    }
                }
            }

            if (animating) {
                drawComet(
                    centre = centre,
                    radius = radius,
                    stroke = stroke,
                    phase = orbit.floatValue,
                    direction = direction,
                    color = palette.dim(palette.accent),
                )
            }
        }

        content()
    }
}

/** The unfilled track: a full circle at low intensity, drawn once and never animated. */
private fun DrawScope.drawRing(
    topLeft: Offset,
    arcSize: Size,
    stroke: Float,
    color: Color,
) {
    drawArc(
        color = color,
        startAngle = 0f,
        sweepAngle = FULL_SWEEP,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
}

/**
 * The filled portion, starting at twelve o'clock and sweeping clockwise.
 *
 * [START_ANGLE] is -90 because Compose measures arc angles from three o'clock; starting at the top
 * is what makes the ring read as a gauge rather than an arbitrary arc.
 */
private fun DrawScope.drawProgressArc(
    topLeft: Offset,
    arcSize: Size,
    stroke: Float,
    fraction: Float,
    brush: Brush,
) {
    drawArc(
        brush = brush,
        startAngle = START_ANGLE,
        sweepAngle = FULL_SWEEP * fraction.coerceIn(0f, 1f),
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
}

/**
 * The segmented gauge: discrete ticks around the circle, [from] until [to] of them drawn.
 *
 * Butt caps rather than round: round caps on a 3.2-degree gap would swell each tick until the gaps
 * closed up and the whole point of the style was lost.
 */
private fun DrawScope.drawSegments(
    topLeft: Offset,
    arcSize: Size,
    stroke: Float,
    from: Int,
    to: Int,
    brush: Brush,
) {
    val step = FULL_SWEEP / AodMotion.BAR_SEGMENTS
    val sweep = step - AodMotion.BAR_GAP_DEG
    for (i in from until to) {
        drawArc(
            brush = brush,
            startAngle = START_ANGLE + i * step + AodMotion.BAR_GAP_DEG / 2f,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
    }
}

/**
 * The filled gauge: the ring's interior flooded from the bottom to the charge level, like a tank.
 *
 * Drawn as a rectangular clip over a full circle rather than as a constructed path, which gets the
 * circular-segment shape for free and, more importantly, allocates nothing -- a `Path` built inside
 * a draw lambda would be a fresh object every frame on a screen that may be lit for eight hours.
 *
 * [FILL_ALPHA] is not a style choice: the battery percentage is drawn on top of this, and at full
 * opacity a bright tinted disc behind light text destroys the contrast that makes the number legible.
 */
private fun DrawScope.drawLiquid(
    centre: Offset,
    radius: Float,
    fraction: Float,
    color: Color,
) {
    if (radius <= 0f) return
    val level = fraction.coerceIn(0f, 1f)
    val waterline = centre.y + radius - 2f * radius * level
    clipRect(
        left = centre.x - radius,
        top = waterline,
        right = centre.x + radius,
        bottom = centre.y + radius,
    ) {
        drawCircle(
            color = color.copy(alpha = color.alpha * FILL_ALPHA),
            radius = radius,
            center = centre,
        )
    }
}

/**
 * The orbiting highlight: a bright head with a fading tail behind it, riding the ring's centreline.
 *
 * Drawn as discrete dots rather than a stroked arc with a gradient, because a sweep gradient is
 * anchored to the shape's bounds and cannot be rotated -- so a moving gradient tail would require
 * re-creating the brush every frame. Eight small circles is cheaper and gives finer control over
 * the falloff.
 *
 * Runs backwards for [FlowDirection.OUT]. That reversal is the mechanism by which a discharging
 * phone looks like it is discharging: the tail flips to the other side of the head with it, because
 * a tail that leads the head reads as the comet moving the other way, which would say precisely the
 * wrong thing about where the energy is going.
 */
private fun DrawScope.drawComet(
    centre: Offset,
    radius: Float,
    stroke: Float,
    phase: Float,
    direction: FlowDirection,
    color: Color,
) {
    val travel = if (direction == FlowDirection.OUT) 1f - phase else phase
    for (i in 0..AodMotion.TAIL_SEGMENTS) {
        val alpha = AodMotion.tailAlpha(i)
        if (alpha <= 0.01f) continue

        val position = travel - i * AodMotion.TAIL_STEP_FRACTION * direction.sign
        val angleRad = Math.toRadians((START_ANGLE + FULL_SWEEP * position).toDouble())
        val point = Offset(
            x = centre.x + radius * cos(angleRad).toFloat(),
            y = centre.y + radius * sin(angleRad).toFloat(),
        )

        // The head is slightly wider than the track so it reads as sitting on top of the arc; the
        // tail tapers to well inside it.
        val dotRadius = stroke * (COMET_HEAD_SCALE - i * COMET_TAPER)

        drawCircle(
            color = color.copy(alpha = color.alpha * alpha),
            radius = dotRadius.coerceAtLeast(stroke * COMET_MIN_SCALE),
            center = point,
        )
    }
}

/**
 * Advances a looped 0..1 phase by one frame, given the elapsed time and the current loop period.
 *
 * Shared by the ring's comet and the particle field, and made [internal] so the wrap and the guards
 * can be unit-tested off-device -- the phase must stay in 0..1 for any frame delta, and a
 * non-positive or non-finite period (or delta) must leave it untouched rather than emit a NaN that
 * would blank the canvas.
 *
 * The reason motion is driven this way -- accumulating dt/period rather than an infinite tween whose
 * duration is the measured current -- is that the current jitters every sample. A tween keyed to it
 * restarts from zero on every spec change, teleporting the comet and the motes back to their start;
 * accumulating changes only the rate, so the loop speeds up and slows down without ever resetting.
 */
internal fun advanceLoopedPhase(current: Float, dtMs: Float, periodMs: Float): Float {
    if (!current.isFinite()) return 0f
    if (!periodMs.isFinite() || periodMs <= 0f) return current
    if (!dtMs.isFinite() || dtMs <= 0f) return current
    val next = current + dtMs / periodMs
    if (!next.isFinite()) return current
    return next - floor(next)
}

private const val FULL_SWEEP = 360f

/** Twelve o'clock. Compose measures arc angles from three o'clock, so the gauge starts at -90. */
private const val START_ANGLE = -90f

private const val COMET_HEAD_SCALE = 0.62f
private const val COMET_TAPER = 0.05f
private const val COMET_MIN_SCALE = 0.12f

/** Opacity of the FILLED style's interior. Low enough to keep the percentage on top readable. */
private const val FILL_ALPHA = 0.30f
