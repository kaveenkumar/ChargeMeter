package com.chargemeter.app.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt

/**
 * Settings row primitives.
 *
 * Accessibility drives the structure here. Each row is a single semantics node with the correct
 * role, so TalkBack announces "Enable monitoring, switch, on" and the whole row is the touch
 * target -- rather than the label and the control being separate, and the switch being a 48 dp
 * target at the far edge of the screen.
 */

@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA),
            )
            summary?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            // Null: the row owns the toggle semantics, so the switch itself must not also be
            // focusable or TalkBack would announce the same control twice.
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

/**
 * A titled group of mutually exclusive options.
 *
 * When [enabled] is false the whole group is dimmed and unselectable, but still rendered and still
 * announced -- a group that vanished when its parent switch was turned off would make the parent's
 * effect impossible to understand before flipping it.
 *
 * [summary] sits between the title and the options rather than below them, so an explanation of what
 * the choice costs is read before the choice is made rather than after.
 */
@Composable
fun <T> RadioGroupRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    summary: String? = null,
) {
    val contentColour = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
    }
    Column(modifier = modifier.padding(vertical = 8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = contentColour,
        )
        summary?.let {
            Spacer(Modifier.height(2.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA)
                },
            )
        }
        Spacer(Modifier.height(4.dp))
        Column(Modifier.selectableGroup()) {
            options.forEach { (value, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = value == selected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { onSelect(value) },
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = value == selected,
                        onClick = null,
                        enabled = enabled,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColour,
                    )
                }
            }
        }
    }
}

/**
 * A slider with a live value readout.
 *
 * The thumb is driven by local state, and [onValueChange] fires once per gesture -- on release --
 * rather than on every drag frame. Two problems, one fix.
 *
 * A DataStore commit is not cheap and, crucially, is *not* coalesced: each one serialises the whole
 * preferences object to a temp file, fsyncs it and renames it. Writing on every frame turned a
 * single drag into dozens of full-file rewrites. And because the thumb was rendered straight from
 * that round-trip, it lagged and rubber-banded behind the finger. Holding the position locally and
 * committing only on [Slider]'s `onValueChangeFinished` kills the write storm and the lag together.
 *
 * [valueLabel] is a function of the live thumb value rather than a pre-rendered string, so the
 * readout still tracks the drag frame-by-frame even though nothing is persisted until release.
 * [value] stays the source of truth whenever no gesture is in flight -- an external change (a reset,
 * another surface writing the same setting) re-syncs the thumb -- but it is deliberately *not*
 * adopted mid-gesture or the just-committed thumb would snap back to the pre-write value for the one
 * frame before DataStore echoes the new one.
 */
@Composable
fun SliderRow(
    title: String,
    valueLabel: @Composable (Float) -> String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    summary: String? = null,
    contentDescription: String? = null,
) {
    // Local thumb position. Seeded from [value] and re-synced only when [value] itself emits a new
    // reading -- including our own committed write landing back through DataStore -- never on the
    // per-frame drag, which is what keeps a released thumb from bouncing back to the old value.
    var localValue by remember { mutableStateOf(value) }
    LaunchedEffect(value) { localValue = value }
    val displayed = localValue.coerceIn(valueRange)
    val label = valueLabel(displayed)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = displayed,
            // Cheap, local, per-frame: just move the thumb.
            onValueChange = { localValue = it },
            // The single point of persistence. One DataStore write per gesture, not per frame.
            onValueChangeFinished = { onValueChange(localValue) },
            valueRange = valueRange,
            steps = steps,
            modifier = Modifier.semantics {
                // Sliders announce a bare 0..1 fraction by default, which is meaningless for a
                // value like "2 seconds"; state description replaces it with the real reading.
                stateDescription = label
                contentDescription?.let { this.contentDescription = it }
            },
        )
        summary?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A plain informational paragraph inside a settings section. */
@Composable
fun InfoText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(vertical = 6.dp),
    )
}

/** Read-only status line, merged into one semantics node. */
@Composable
fun StatusText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .padding(vertical = 4.dp)
            .clearAndSetSemantics { contentDescription = text },
    )
}

/** Snaps a slider position to the nearest whole step, for integer-valued settings. */
fun Float.snapToInt(): Int = roundToInt()

/** How a "turn notifications on" tap should behave. */
enum class NotificationPermissionAction {
    /** Fire the runtime POST_NOTIFICATIONS request; the system shows a dialog. */
    REQUEST_RUNTIME,

    /** Send the user to the app's notification settings; a runtime request would do nothing. */
    OPEN_SETTINGS,
}

/**
 * Decides whether tapping "allow notifications" should fire the runtime request or bounce to the
 * app's notification-settings screen.
 *
 * The trap this defuses: on API 33+ POST_NOTIFICATIONS is a runtime permission, but once the user
 * has denied it to permanent denial the platform *auto-denies* every further request without ever
 * showing a dialog -- so re-firing the request is a silent dead end where the button appears to do
 * nothing. [shouldShowRationale] is false in two different states, never-asked and permanently
 * denied, so it cannot separate them on its own; pairing it with [alreadyRequested] does, and only
 * in the permanently-denied state is the notification-settings screen the one route left that works.
 *
 * Pure on purpose: the whole decision is unit-testable without a live Activity or permission grant.
 */
fun notificationPermissionAction(
    sdkInt: Int,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): NotificationPermissionAction = when {
    // No runtime permission below Tiramisu: notifications are (un)blocked only in system settings.
    sdkInt < Build.VERSION_CODES.TIRAMISU -> NotificationPermissionAction.OPEN_SETTINGS
    // Asked before and the platform will no longer show a dialog -> permanently denied.
    alreadyRequested && !shouldShowRationale -> NotificationPermissionAction.OPEN_SETTINGS
    else -> NotificationPermissionAction.REQUEST_RUNTIME
}

private const val DISABLED_ALPHA = 0.38f
