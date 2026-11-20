package com.chargemeter.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chargemeter.app.data.settings.ThemeMode
import com.chargemeter.app.ui.ChargeMeterRoot
import com.chargemeter.app.ui.aod.AlwaysOnActivity
import com.chargemeter.app.ui.theme.ChargeMeterTheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * The single activity. Everything else is a composable destination.
 *
 * Theme state is read here rather than inside the navigation graph so that a theme change
 * recomposes the whole tree, including anything drawing outside the nav host.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Edge-to-edge before setContent so insets are correct on the first frame.
        enableEdgeToEdge()

        // Only on a genuine cold start, never on a configuration-change recreation: rotating the
        // phone must not re-throw the user into the readout they just left.
        val coldStart = savedInstanceState == null

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            // Backup path for the always-on auto-launch. When the user has opted in, opening the app
            // routes straight to the readout, on top of the dashboard -- so a phone automation that
            // opens the app on charge lands on the AOD, sidestepping the background-launch rules that
            // make the automatic route unreliable on some OEMs. Runs once, on cold start only; the
            // one-shot LaunchedEffect does not re-fire when the user long-presses back out of the
            // readout, so it cannot loop.
            LaunchedEffect(Unit) {
                if (coldStart && viewModel.shouldLaunchAodOnOpen()) {
                    AlwaysOnActivity.launch(this@MainActivity)
                }
            }

            // Resolve the same light/dark decision ChargeMeterTheme makes. Mirrored here (rather
            // than shared) because the boolean lives inside the theme composable and drives the
            // colour scheme there; the system bars need the identical result to tint their icons.
            val darkTheme = when (state.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            // Keep the status/nav bar icon appearance in step with the resolved theme, reactively.
            // enableEdgeToEdge() runs once in onCreate, before any theme state is known, and the
            // activity is not recreated on an OS dark-mode toggle (configChanges includes uiMode),
            // so a one-shot setup would leave the bars stale -- dark icons on a dark bar read as
            // invisible. Driving it from a SideEffect keyed on `darkTheme` means both an in-app
            // theme switch and a system dark-mode flip (via isSystemInDarkTheme() recomposing)
            // re-tint the bars without an activity restart.
            SideEffect {
                val controller = WindowInsetsControllerCompat(window, window.decorView)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }

            ChargeMeterTheme(
                themeMode = state.themeMode,
                dynamicColor = state.dynamicColor,
            ) {
                ChargeMeterRoot(
                    onboardingComplete = state.onboardingComplete,
                )
            }
        }
    }
}
