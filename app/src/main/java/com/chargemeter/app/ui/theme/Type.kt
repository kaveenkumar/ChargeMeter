package com.chargemeter.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Typography. Body and label styles use the platform default so the user's font choice and
 * accessibility font scaling are respected.
 *
 * Numeric readouts use a monospace family, which is a functional choice rather than a stylistic
 * one: a proportional font makes digits change width as values update, so a live current readout
 * visibly jitters several times a second. Monospace keeps the numbers still.
 */
val ChargeMeterTypography = Typography()

/** Style for the large primary metric on the dashboard and AOD. */
val MetricLargeStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 40.sp,
    letterSpacing = (-0.5).sp,
)

val MetricMediumStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.SemiBold,
    fontSize = 22.sp,
)

val MetricSmallStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 15.sp,
)

/**
 * The percentage inside the always-on ring.
 *
 * Smaller than [MetricLargeStyle] for a mechanical reason rather than a stylistic one: with a working
 * coulomb counter this reads to two decimals, so it has to fit "100.00%" -- seven monospace glyphs --
 * inside the ring's inner diameter without touching the arc.
 */
val MetricRingStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 30.sp,
    letterSpacing = (-0.5).sp,
)

/** The AOD clock: very large, thin, and monospaced so it does not shimmer as seconds tick. */
val AodClockStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Light,
    fontSize = 64.sp,
)
