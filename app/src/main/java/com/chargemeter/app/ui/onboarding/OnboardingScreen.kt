package com.chargemeter.app.ui.onboarding

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chargemeter.app.R
import com.chargemeter.app.ui.settings.NotificationPermissionAction
import com.chargemeter.app.ui.settings.notificationPermissionAction

/**
 * First-run flow: one screen.
 *
 * It was five paged screens, and the page count was the problem. A carousel implies the steps are
 * sequential and that the user is progressing through something mandatory, when in fact all three
 * requests here are independent, all three are optional, and two of them are resolved in system UI
 * anyway. Paging that content added a step indicator, a back/next/skip bar, and four extra taps to
 * communicate exactly nothing the rows below do not.
 *
 * So: the pitch, three grant rows the user can action in any order or ignore entirely, and one
 * button out. Everything is visible at once, which is also the honest presentation -- the full set of
 * what the app wants is on one screen rather than revealed a page at a time.
 *
 * Two rules still shape it:
 *
 * 1. Nothing is requested that is not needed by something the user is being asked to turn on, and
 *    every request states its reason next to the button. The overlay and usage-access grants are
 *    deliberately *absent*: those features are off by default, so asking here would be asking for
 *    permissions a disabled feature does not need. They are requested at their point of use in
 *    Settings and Insights instead.
 * 2. Nothing gates the exit. Denying notifications, declining the service and declining the
 *    battery-optimisation exemption all lead to a working app; they just narrow what it can do. The
 *    finish button is enabled from the first frame.
 */
@Composable
fun OnboardingScreen(viewModel: OnboardingViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Notification and battery-optimisation grants happen in system UI, outside this process, so
    // the only reliable moment to re-read them is when we come back to the foreground.
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.refresh() }

    // Tracks whether we have already fired the runtime request this session. On API 33+ a
    // permanently-denied POST_NOTIFICATIONS is auto-denied without a dialog, so re-launching the
    // request is a dead end; paired with the rationale flag this is what tells us to fall back to
    // system settings instead. rememberSaveable so a rotation mid-flow does not reset it.
    val activity = context as? Activity
    var notificationRequested by rememberSaveable { mutableStateOf(false) }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 24.dp),
        ) {
            // The rows scroll, the finish button does not. On a small screen or at a large font
            // scale the third row can fall below the fold, and an exit that scrolls out of reach
            // reads as a trap.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                Spacer(Modifier.height(32.dp))
                Text(
                    text = stringResource(R.string.onboarding_welcome_title),
                    style = MaterialTheme.typography.headlineMedium,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.onboarding_welcome_body),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(28.dp))
                Text(
                    text = stringResource(R.string.onboarding_setup_header),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))

                SetupRow(
                    title = stringResource(R.string.onboarding_notifications_title),
                    body = stringResource(R.string.onboarding_notifications_short),
                    done = state.notificationsGranted,
                    doneLabel = stringResource(R.string.onboarding_granted),
                    actionLabel = stringResource(R.string.onboarding_grant),
                    onAction = {
                        // On 13+ this is a runtime prompt, but only while the system will still show
                        // one: once it is permanently denied (or below 13, where there is no prompt
                        // at all -- notifications are only blocked at the channel/app level there),
                        // the sole working route is the app's notification settings. Firing the
                        // request in the denied state just silently does nothing.
                        val shouldShowRationale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity?.let {
                            ActivityCompat.shouldShowRequestPermissionRationale(
                                it,
                                Manifest.permission.POST_NOTIFICATIONS,
                            )
                        } ?: false else false
                        when (
                            notificationPermissionAction(
                                sdkInt = Build.VERSION.SDK_INT,
                                alreadyRequested = notificationRequested,
                                shouldShowRationale = shouldShowRationale,
                            )
                        ) {
                            NotificationPermissionAction.REQUEST_RUNTIME -> {
                                notificationRequested = true
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                            }

                            NotificationPermissionAction.OPEN_SETTINGS ->
                                context.openNotificationSettings()
                        }
                    },
                )
                SetupRow(
                    title = stringResource(R.string.onboarding_monitoring_title),
                    body = stringResource(R.string.onboarding_monitoring_short),
                    done = state.monitoringEnabled,
                    doneLabel = stringResource(R.string.onboarding_monitoring_on),
                    actionLabel = stringResource(R.string.onboarding_enable_monitoring),
                    onAction = viewModel::enableMonitoring,
                )
                SetupRow(
                    title = stringResource(R.string.onboarding_optimization_title),
                    body = stringResource(R.string.onboarding_optimization_short),
                    done = state.batteryOptimizationExempt,
                    doneLabel = stringResource(R.string.onboarding_optimization_exempt),
                    actionLabel = stringResource(R.string.permission_open_settings),
                    onAction = {
                        runCatching {
                            context.startActivity(viewModel.batteryOptimizationIntent())
                        }
                    },
                    showDivider = false,
                )

                Spacer(Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.onboarding_optional_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(24.dp))
            }

            Button(
                onClick = viewModel::complete,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.onboarding_finish)) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * One request: what it is, why, and a single action.
 *
 * Once the grant is held the button collapses to a static confirmation, so a user who has already
 * allowed something is never nudged to allow it again -- and the row still explains what it did,
 * because a screen full of ticks with no text is not a record of consent.
 */
@Composable
private fun SetupRow(
    title: String,
    body: String,
    done: Boolean,
    doneLabel: String,
    actionLabel: String,
    onAction: () -> Unit,
    showDivider: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        if (done) {
            Text(
                text = doneLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 12.dp),
            )
        } else {
            // A text button rather than a filled one, three times over: three filled buttons stacked
            // down a first-run screen reads as three things you must do.
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
    if (showDivider) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun Context.openNotificationSettings() {
    runCatching {
        startActivity(
            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName),
        )
    }
}
