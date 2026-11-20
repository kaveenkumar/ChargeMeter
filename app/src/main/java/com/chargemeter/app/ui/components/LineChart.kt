package com.chargemeter.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * A hand-rolled Canvas line chart.
 *
 * Written from scratch rather than pulling in a charting library: the requirements here are narrow
 * (one series, no interaction, a signed zero line) and a general-purpose library would add a
 * dependency and a lot of unused surface for no benefit. It also lets the zero baseline be drawn
 * exactly where it needs to be for signed current, which is the one visual detail that matters --
 * charging above the line, discharging below.
 *
 * Accessibility: a Canvas is opaque to screen readers, so the caller supplies a
 * [contentDescription] summarising the trend, and the numeric extremes are also rendered as text
 * by the surrounding card. The chart is never the only representation of its data.
 */
@Composable
fun LineChart(
    values: List<Float>,
    modifier: Modifier = Modifier,
    lineColor: Color = MaterialTheme.colorScheme.primary,
    negativeColor: Color = MaterialTheme.colorScheme.secondary,
    fillAlpha: Float = 0.18f,
    showZeroLine: Boolean = true,
    height: androidx.compose.ui.unit.Dp = 140.dp,
    contentDescription: String? = null,
    emptyLabel: String? = null,
) {
    if (values.size < 2) {
        Box(
            modifier = modifier.fillMaxWidth().height(height),
            contentAlignment = Alignment.Center,
        ) {
            emptyLabel?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val rawMin = values.min()
    val rawMax = values.max()

    // Whether the series is dominantly negative decides the fill colour. It depends only on the data,
    // not on the animated axis, so compute it once per data change -- inside the draw lambda it was
    // re-reduced over every point on every animation frame for no reason.
    val dominantlyNegative = remember(values) { values.average() < 0 }

    // Animate the vertical scale rather than the points. Animating the scale keeps the line's shape
    // stable while the axis grows, which reads as the chart "zooming out" instead of every point
    // sliding independently.
    val animatedMax by animateFloatAsState(
        targetValue = rawMax,
        animationSpec = tween(durationMillis = 400),
        label = "chartMax",
    )
    val animatedMin by animateFloatAsState(
        targetValue = rawMin,
        animationSpec = tween(durationMillis = 400),
        label = "chartMin",
    )

    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                }
            ),
    ) {
        // Include zero in the range whenever the data straddles it, so the baseline is meaningful
        // and a series that is entirely positive still sits above the line rather than filling the
        // whole plot area.
        var minV = minOf(animatedMin, 0f)
        var maxV = maxOf(animatedMax, 0f)
        if (abs(maxV - minV) < EPSILON) {
            // Flat series: synthesise a range so the line lands mid-plot rather than dividing by ~0.
            maxV += 1f
            minV -= 1f
        }
        val range = maxV - minV

        fun yFor(value: Float): Float = size.height * (1f - (value - minV) / range)

        val stepX = size.width / (values.size - 1).toFloat()

        if (showZeroLine && minV < 0f && maxV > 0f) {
            val zeroY = yFor(0f)
            drawLine(
                color = gridColor,
                start = Offset(0f, zeroY),
                end = Offset(size.width, zeroY),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
            )
        }

        // Fill under the curve, closed back along the zero baseline (or the bottom edge if the
        // series never crosses zero) so the shaded area always reads as "area under the signal".
        val baselineY = yFor(0f).coerceIn(0f, size.height)
        val fillPath = Path().apply {
            moveTo(0f, baselineY)
            values.forEachIndexed { index, value ->
                lineTo(index * stepX, yFor(value))
            }
            lineTo((values.size - 1) * stepX, baselineY)
            close()
        }
        val dominantColor = if (dominantlyNegative) negativeColor else lineColor
        drawPath(path = fillPath, color = dominantColor.copy(alpha = fillAlpha))

        // Draw the stroke segment by segment so each side of zero can carry its own colour.
        for (i in 0 until values.lastIndex) {
            val v0 = values[i]
            val v1 = values[i + 1]
            val segmentColor = if (v0 < 0f && v1 < 0f) negativeColor else lineColor
            drawLine(
                color = segmentColor,
                start = Offset(i * stepX, yFor(v0)),
                end = Offset((i + 1) * stepX, yFor(v1)),
                strokeWidth = 2.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }

        // Emphasise the latest reading, which is the value the user is actually watching.
        val lastX = (values.size - 1) * stepX
        val lastY = yFor(values.last())
        drawCircle(
            color = if (values.last() < 0f) negativeColor else lineColor,
            radius = 3.5.dp.toPx(),
            center = Offset(lastX, lastY),
        )
    }
}

/**
 * A compact sparkline: same maths, no fill or baseline, sized for inline use in a list row.
 */
@Composable
fun Sparkline(
    values: List<Float>,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    if (values.size < 2) {
        Box(modifier = modifier.height(28.dp))
        return
    }
    Canvas(modifier = modifier.height(28.dp)) {
        drawSparkline(values, color)
    }
}

private fun DrawScope.drawSparkline(values: List<Float>, color: Color) {
    val minV = values.min()
    val maxV = values.max()
    val range = if (abs(maxV - minV) < EPSILON) 1f else maxV - minV
    val stepX = size.width / (values.size - 1).toFloat()
    val path = Path()
    values.forEachIndexed { index, value ->
        val x = index * stepX
        val y = size.height * (1f - (value - minV) / range)
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = 1.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
    )
}

private const val EPSILON = 0.0001f
