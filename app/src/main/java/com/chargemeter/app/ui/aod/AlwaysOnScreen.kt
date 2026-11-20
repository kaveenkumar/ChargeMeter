package com.chargemeter.app.ui.aod

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.chargemeter.app.R
import com.chargemeter.app.data.settings.AodLevelPrecision
import com.chargemeter.app.data.settings.AodRefreshRate
import com.chargemeter.app.data.settings.TemperatureUnit
import com.chargemeter.app.domain.battery.LevelExtrapolator
import com.chargemeter.app.domain.model.BatterySnapshot
import com.chargemeter.app.ui.theme.AodClockStyle
import com.chargemeter.app.ui.theme.MetricRingStyle
import com.chargemeter.app.ui.theme.MetricSmallStyle
import com.chargemeter.app.util.formatCurrent
import com.chargemeter.app.util.formatDuration
import com.chargemeter.app.util.formatLevel
import com.chargemeter.app.util.formatPower
import com.chargemeter.app.util.formatTemperature
import com.chargemeter.app.util.formatVoltage
import com.chargemeter.app.util.quantiseLevel
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The always-on layout.
 *
 * Deliberately austere. Every design decision here trades visual richness for lit pixels:
 *  - Pure black background, not the theme surface. On OLED a black pixel is an *off* pixel, so the
 *    background genuinely costs nothing to display.
 *  - Dimmed colours instead of full white text, and no cards, dividers, or filled shapes. The
 *    palette comes from the user's chosen [com.chargemeter.app.data.settings.AodStyle]; see
 *    [AodPalette] for why each preset exists.
 *  - Monospace digits, so a changing current reading does not reflow the layout every tick.
 *
 * The content sits above the vertical centre rather than on it. Two reasons: the clock is the thing
 * you read from across the room and it wants to clear the pillow/nightstand edge, and the lower half
 * of the screen is where the particle field runs, so leaving it empty gives the motion somewhere to
 * happen.
 *
 * Motion is [ChargingRing] and [ParticleField], and both are direction-aware: they run one way while
 * charge flows in and the other way while it flows out, and stop dead when nothing meaningful is
 * moving. The ring's speed encodes the current, so it is a readout rather than an ornament.
 *
 * Burn-in mitigation is [AodBurnIn], and how much of it runs is the user's choice. At every level
 * above off the whole stage translates along both axes over a multi-minute Lissajous cycle, far too
 * slowly to notice while reading and fast enough that no pixel displays the same bright glyph all
 * night. The strong level adds a wider drift, a third period applied to the gauge alone -- it draws a
 * fixed bright arc in one place, which is exactly the shape that marks a panel -- and a slow
 * brightness cycle down to 75% and back.
 */
@Composable
fun AlwaysOnScreen(
    state: AlwaysOnUiState,
    onExit: () -> Unit,
) {
    val snapshot = state.snapshot
    val profile = remember(state.burnInLevel) { AodBurnIn.profile(state.burnInLevel) }

    // Burn-in drift and the brightness cycle, composed only when the chosen level actually uses
    // them. A rememberInfiniteTransition installs a withInfiniteAnimationFrameNanos loop that wakes
    // the UI thread every frame for as long as it is *composed* -- unreading its value skips
    // recomposition, not the frame loop -- so on this always-on display OFF must compose no
    // transition at all rather than one animating into a multiplication by zero. See
    // [rememberBurnInState]; the accessors it returns are read in the layout and palette phases below.
    val burnIn = rememberBurnInState(profile)

    val palette = if (profile.dims) {
        state.style.palette().scaledBy(burnIn.dimFactor())
    } else {
        state.style.palette()
    }

    val clock = rememberClock(showSeconds = state.showSeconds)
    val motionAllowed = rememberMotionAllowed()
    val direction = AodMotion.flowDirection(
        charging = snapshot.isCharging,
        currentMa = snapshot.currentMa,
        levelPct = snapshot.levelPct,
    )

    // Where the particle field should aim. Reported by the ring rather than assumed, because the
    // ring's vertical position depends on which optional rows are present. Written by the placement
    // callback below and read only inside the field's own draw phase (through the target lambda),
    // never here in composition: burn-in drift moves the ring several pixels a second on STRONG, so
    // reading this Offset in the parent scope would invalidate the whole screen -- clock, ring,
    // metric columns and field -- at that rate all night, defeating the layout-phase .offset{}
    // lambdas written precisely to avoid it.
    val ringCentre = remember { mutableStateOf(Offset.Unspecified) }

    // Whether the ring has been placed yet, derived so this scope recomposes once (Unspecified ->
    // specified) rather than on every drift frame. A bare `ringCentre.value.isSpecified` read here
    // would invalidate composition on every Offset change, which is exactly the cost being removed.
    val ringPlaced = remember { derivedStateOf { ringCentre.value.isSpecified } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            // Long-press to exit rather than a plain tap: a phone on a nightstand catches stray
            // touches, and dismissing the display by accident defeats the purpose. Intentionally
            // undiscoverable-by-accident and therefore unlabelled; the back gesture also works.
            .pointerInput(Unit) {
                detectTapGestures(onLongPress = { onExit() })
            },
    ) {
        // Requires the ring: the field aims at it, and the remembered centre would otherwise go
        // stale the moment the ring were switched off mid-session, leaving motes converging on a
        // point with nothing at it.
        if (state.particles && state.chargingRing && ringPlaced.value) {
            ParticleField(
                direction = direction,
                currentMa = snapshot.currentMa,
                palette = palette,
                // Deferred read: the field samples the centre inside its Canvas draw lambda, so a
                // drifting ring re-aims the field without recomposing this screen.
                target = { ringCentre.value },
                targetRadius = RING_DIAMETER_DP.dp / 2,
                modifier = Modifier.fillMaxSize(),
                animate = motionAllowed,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                // The lambda form reads the drift inside the layout phase, so a frame of drift skips
                // recomposition entirely and only re-places the subtree. The Dp overload would
                // recompose this whole screen sixty times a second for a one-pixel move.
                .offset {
                    if (profile.stageShiftDp <= 0f) {
                        IntOffset.Zero
                    } else {
                        IntOffset(
                            x = ((burnIn.driftX() * profile.stageShiftDp).dp.toPx()).roundToInt(),
                            y = ((burnIn.driftY() * profile.stageShiftDp).dp.toPx()).roundToInt(),
                        )
                    }
                }
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Unequal weights above and below: the block lands above the optical centre, and the
            // clock ends up in the upper third where it is readable at a glance.
            Spacer(Modifier.weight(TOP_WEIGHT))

            AodText(
                text = clock,
                style = AodClockStyle,
                color = palette.dim(palette.primary),
            )

            Spacer(Modifier.height(28.dp))

            if (state.chargingRing) {
                ChargingRing(
                    levelPct = snapshot.levelPct,
                    direction = direction,
                    charging = snapshot.isCharging,
                    currentMa = snapshot.currentMa,
                    ringType = state.ringType,
                    palette = palette,
                    contentDescription = ringDescription(state),
                    animate = motionAllowed,
                    diameter = RING_DIAMETER_DP.dp,
                    modifier = Modifier
                        // Diagonal, and on its own period, so the gauge traces a path across the
                        // layout's drift rather than riding along with it. Lambda offset again: this
                        // is a layout-phase read, so the gauge moves without recomposing anything.
                        // Placed before onGloballyPositioned so the reported centre includes it and
                        // the particle field keeps aiming at where the ring actually is.
                        .offset {
                            if (profile.ringShiftDp <= 0f) {
                                IntOffset.Zero
                            } else {
                                val shift = (burnIn.ringDrift() * profile.ringShiftDp).dp.toPx()
                                IntOffset(x = shift.roundToInt(), y = (-shift).roundToInt())
                            }
                        }
                        .onGloballyPositioned { coords ->
                            // positionInRoot is in the same space as the full-screen particle
                            // canvas, which is what the field needs to aim at.
                            val position = coords.positionInRoot()
                            ringCentre.value = Offset(
                                x = position.x + coords.size.width / 2f,
                                y = position.y + coords.size.height / 2f,
                            )
                        },
                ) {
                    // The level lives inside the ring rather than beside it: the number and the arc
                    // are the same fact, and splitting them invites the eye to read them twice.
                    LevelReadout(
                        snapshot = snapshot,
                        refreshRate = state.refreshRate,
                        precision = state.levelPrecision,
                        style = MetricRingStyle,
                        color = palette.dim(
                            if (snapshot.isCharging) palette.accent else palette.primary,
                        ),
                    )
                }
            } else {
                LevelReadout(
                    snapshot = snapshot,
                    refreshRate = state.refreshRate,
                    precision = state.levelPrecision,
                    style = AodClockStyle,
                    color = palette.dim(
                        if (snapshot.isCharging) palette.accent else palette.primary,
                    ),
                )
            }

            Spacer(Modifier.height(28.dp))

            // Passed the held-back snapshot and the unit as separate stable parameters rather than
            // the whole ui state. Both are structurally equal between metric ticks, so Compose skips
            // this subtree entirely on the samples in between -- which is the actual saving. Handing
            // it the full state object would recompose four Texts twice a second to redraw the same
            // four strings.
            MetricColumns(
                snapshot = state.metricsSnapshot,
                temperatureUnit = state.temperatureUnit,
                palette = palette,
            )

            state.chargingDurationMs?.let { duration ->
                Spacer(Modifier.height(20.dp))
                AodText(
                    text = stringResource(R.string.aod_charging_since, formatDuration(duration)),
                    style = MetricSmallStyle,
                    color = palette.dim(palette.tertiary),
                )
            }

            Spacer(Modifier.weight(BOTTOM_WEIGHT))
        }
    }
}

/**
 * The burn-in drift and brightness-cycle values, handed back as `() -> Float` accessors.
 *
 * Lambdas rather than raw floats so each value is read in the phase that uses it: the drift
 * accessors are called inside layout-phase `.offset{}` lambdas and the dim accessor inside the
 * palette calculation, so a frame of drift re-places or re-tints without recomposing the screen.
 */
private class BurnInState(
    val driftX: () -> Float,
    val driftY: () -> Float,
    val ringDrift: () -> Float,
    val dimFactor: () -> Float,
)

/** The no-motion case: constant accessors and, crucially, no InfiniteTransition composed at all. */
private val StaticBurnInState = BurnInState(
    driftX = { 0f },
    driftY = { 0f },
    ringDrift = { 0f },
    dimFactor = { 1f },
)

/**
 * Composes the burn-in animations only when the chosen level actually uses them.
 *
 * A [rememberInfiniteTransition] runs a withInfiniteAnimationFrameNanos loop for as long as it is
 * composed -- the loop is tied to composition, not to whether the value is read, so an unread
 * infinite animation still wakes the UI thread every frame all night. On an always-on display that
 * is the cost that matters, so OFF returns [StaticBurnInState], which composes nothing.
 */
@Composable
private fun rememberBurnInState(profile: AodBurnIn.BurnInProfile): BurnInState =
    if (profile.drifts || profile.dims) {
        activeBurnInState(profile)
    } else {
        StaticBurnInState
    }

@Composable
private fun activeBurnInState(profile: AodBurnIn.BurnInProfile): BurnInState {
    val transition = rememberInfiniteTransition(label = "burn-in")

    // Normalised to -1..1 and scaled by the amplitude at the point of use, rather than animating
    // between the dp bounds directly. Changing the level then takes effect immediately instead of
    // restarting a running animation from a new spec, and the drift never jumps.
    val driftX = transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(AodBurnIn.STAGE_PERIOD_X_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "driftX",
    )
    val driftY = transition.animateFloat(
        initialValue = 1f,
        targetValue = -1f,
        animationSpec = infiniteRepeatable(
            animation = tween(AodBurnIn.STAGE_PERIOD_Y_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "driftY",
    )

    // The gauge's own motion, on a third period so it does not simply travel with the layout. It is
    // the brightest fixed shape on the screen, so it is the one element worth moving twice.
    val ringDrift = transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(AodBurnIn.RING_PERIOD_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ringDrift",
    )

    val rawDim = transition.animateFloat(
        initialValue = 1f,
        targetValue = profile.minDimFactor,
        animationSpec = infiniteRepeatable(
            animation = tween(AodBurnIn.DIM_PERIOD_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "burnInDim",
    )

    // Read through derivedStateOf so the palette recomposes only when the *snapped* factor changes --
    // a couple of dozen times per four-minute cycle instead of on every frame. Reading rawDim.value
    // in composition would recompose the whole screen at 60 fps all night, costing far more power
    // than the dimming saves.
    val dimFactor = remember(profile) {
        derivedStateOf { AodBurnIn.quantiseDim(rawDim.value, profile.minDimFactor) }
    }

    return remember(profile) {
        BurnInState(
            driftX = { driftX.value },
            driftY = { driftY.value },
            ringDrift = { ringDrift.value },
            dimFactor = { dimFactor.value },
        )
    }
}

/**
 * The battery percentage, projected forward between sensor readings so it actually moves.
 *
 * A separate composable rather than an inline `AodText`, and that is the whole point of it: the
 * ticking state is read *inside this function*, so a projection tick invalidates this scope and
 * nothing else. Reading it up in [AlwaysOnScreen] would recompose the clock, the gauge, the metric
 * columns and the particle field ten times a second to redraw one string. The cost here is one text
 * re-measure per tick, which is what a changing-width monospace number costs and no more.
 *
 * The value itself is dead reckoning, not a tween: see [LevelExtrapolator] for why that distinction
 * matters and for the rules that stop it lying. When the device gives no fractional level at all, or
 * the user picked the economy cadence, this degrades to exactly what it was before -- the reading as
 * reported, changing when the sensor changes.
 *
 * [precision] is what decides how often the last digit visibly moves, and it is worth being precise
 * about why: the projection is continuous, so the tick rate sets how often it is *recomputed* while
 * the decimal count sets how much of it is *resolvable*. Ten ticks a second at two decimals still
 * shows one change a second at a typical charging current, because the value has not moved a
 * hundredth yet. Neither knob substitutes for the other.
 */
@Composable
private fun LevelReadout(
    snapshot: BatterySnapshot,
    refreshRate: AodRefreshRate,
    precision: AodLevelPrecision,
    style: androidx.compose.ui.text.TextStyle,
    color: Color,
) {
    // Survives the produceState restarts below on purpose: the monotonicity guarantee is stateful,
    // and rebuilding the extrapolator on every sample would throw away the projection it protects.
    val extrapolator = remember { LevelExtrapolator() }
    val tickMs = refreshRate.projectionTickMs

    // [precision] is a key, not just a captured value: the loop below quantises to it, so a change
    // that did not restart the producer would leave the readout formatting a value rounded to the old
    // resolution -- a third decimal frozen on whatever the second one rounded to until the next sample.
    val level = produceState(
        initialValue = snapshot.preciseLevelPct,
        snapshot,
        tickMs,
        precision,
    ) {
        if (tickMs == null) {
            extrapolator.forget()
            value = snapshot.preciseLevelPct
            return@produceState
        }
        while (true) {
            // One clock read per tick, shared by both time arguments: the reading's age and the
            // glide's band timer must not disagree about what "now" is.
            val now = System.currentTimeMillis()
            // Quantised to the displayed resolution before it reaches state, so a tick that has not
            // moved a visible digit writes the same Float and Compose drops it. Without this the
            // 100 ms cadence would re-measure the text ten times a second to draw the same string;
            // with it, the tick rate costs arithmetic and the redraw costs only what changed.
            value = quantiseLevel(
                extrapolator.project(
                    levelPct = snapshot.levelPct,
                    baseLevelPct = snapshot.preciseLevelPct,
                    currentMa = snapshot.currentMa,
                    capacityMah = snapshot.designCapacityMah,
                    charging = snapshot.isCharging,
                    // Age of this reading on the same clock that stamped it, so a projection is always
                    // measured from when the sensor was actually read rather than from when this ticker
                    // happened to start.
                    elapsedMs = now - snapshot.timestamp,
                    nowMs = now,
                ),
                precision.decimals,
            )
            delay(tickMs)
        }
    }

    AodText(
        text = formatLevel(level.value, snapshot.levelPct, precision.decimals),
        style = style,
        color = color,
    )
}

/**
 * The electrical readout: voltage, current, power and temperature as four equal columns.
 *
 * All four are always present, showing an em dash where the device does not report that quantity.
 * Hiding the missing ones would be tidier but would move the remaining columns, and a readout whose
 * layout depends on what the hardware supports is a readout you have to re-find every time you look
 * at it. The em dash also says something true and useful -- *this phone cannot measure that* -- which
 * a hidden column does not.
 *
 * Weighted columns rather than a spaced row: equal widths keep every value in the same place as it
 * changes width, which together with the monospace digits is what stops the row jittering on each
 * sample.
 *
 * Fed from [AlwaysOnUiState.metricsSnapshot], which lags the percentage on purpose. A current reading
 * that changes twice a second is unreadable -- the eye cannot land on a number that has already been
 * replaced -- and four figures redrawing at that rate on a screen left lit all night is cost with
 * negative value. The percentage is the one number worth every sample, so it gets the full cadence
 * and these get half of it.
 */
@Composable
private fun MetricColumns(
    snapshot: BatterySnapshot,
    temperatureUnit: TemperatureUnit,
    palette: AodPalette,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        MetricCell(formatVoltage(snapshot.voltageMv), palette)
        Pipe(palette)
        MetricCell(formatCurrent(snapshot.currentMa), palette)
        Pipe(palette)
        MetricCell(formatPower(snapshot.powerW), palette)
        Pipe(palette)
        MetricCell(
            text = snapshot.temperatureC
                ?.let { formatTemperature(it, temperatureUnit, decimals = 0) }
                ?: "—",
            palette = palette,
        )
    }
}

@Composable
private fun RowScope.MetricCell(text: String, palette: AodPalette) {
    AodText(
        text = text,
        style = MetricSmallStyle,
        color = palette.dim(palette.secondary),
        textAlign = TextAlign.Center,
        modifier = Modifier.weight(1f),
    )
}

/**
 * The column separator.
 *
 * Drawn at the palette's dimmest level: it is punctuation, not data, and on an always-on display
 * every glyph that is not information is a pixel that should be as close to off as it can be while
 * still doing its job.
 */
@Composable
private fun Pipe(palette: AodPalette) {
    AodText(
        text = "|",
        style = MetricSmallStyle,
        color = palette.dim(palette.tertiary),
    )
}

/**
 * The ring's screen-reader text.
 *
 * Spells out both the level and the direction of flow, because the ring conveys direction through
 * colour and motion, and neither is available to a screen reader -- nor is the colour distinction
 * reliable for a user with a colour vision deficiency.
 */
@Composable
private fun ringDescription(state: AlwaysOnUiState): String {
    val level = state.snapshot.levelPct
    return if (state.snapshot.isCharging) {
        stringResource(R.string.aod_ring_desc_charging, level)
    } else {
        stringResource(R.string.aod_ring_desc_idle, level)
    }
}

/**
 * Whether the user has animations enabled system-wide.
 *
 * Read from [Settings.Global.ANIMATOR_DURATION_SCALE] rather than assumed. A user who has turned
 * animations off has asked for exactly that, and on this screen the request is likely deliberate --
 * either for vestibular comfort or to stop things moving on a phone left on a bedside table all
 * night. Failing closed to "allowed" on a read error keeps a missing settings row from silently
 * disabling the feature.
 */
@Composable
private fun rememberMotionAllowed(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f
        }.getOrDefault(true)
    }
}

/**
 * Plain text with the AOD's colour discipline applied.
 *
 * Wraps [androidx.compose.material3.Text] only so every call site is forced to pass an explicit
 * colour -- inheriting the theme's `onSurface` here would produce full-brightness white.
 */
@Composable
private fun AodText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
) {
    androidx.compose.material3.Text(
        text = text,
        style = style,
        color = color,
        textAlign = textAlign,
        modifier = modifier,
    )
}

/**
 * A ticking wall-clock string, in 24-hour form.
 *
 * `HH` is 24-hour regardless of locale, which is deliberate: this is a glance-from-across-the-room
 * readout, and "07:14" cannot be misread the way "7:14" can. The locale is still passed so that
 * locales with their own digit forms render them.
 *
 * When seconds are hidden the coroutine sleeps until the next minute boundary instead of polling,
 * so an overnight AOD session wakes this ~480 times rather than ~28,800. That difference is
 * measurable on an idle-but-lit device.
 */
@Composable
private fun rememberClock(showSeconds: Boolean): String {
    val pattern = if (showSeconds) "HH:mm:ss" else "HH:mm"
    val formatter = remember(pattern) { SimpleDateFormat(pattern, Locale.getDefault()) }

    val state = produceState(initialValue = formatter.format(Date()), pattern) {
        while (true) {
            val now = System.currentTimeMillis()
            value = formatter.format(Date(now))
            val period = if (showSeconds) 1_000L else 60_000L
            // Align to the boundary so the displayed value never lags by most of a period.
            delay(period - (now % period))
        }
    }
    return state.value
}

/**
 * Vertical bias. The free space above the content gets a smaller share than the space below it, so
 * the block sits above centre and the particle field has the lower screen to travel through.
 */
private const val TOP_WEIGHT = 0.62f
private const val BOTTOM_WEIGHT = 1f

/** Passed to [ChargingRing] and reused by the particle field, which aims at the ring's edge. */
private const val RING_DIAMETER_DP = 220