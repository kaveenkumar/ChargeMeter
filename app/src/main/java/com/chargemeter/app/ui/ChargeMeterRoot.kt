package com.chargemeter.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.chargemeter.app.R
import com.chargemeter.app.ui.dashboard.DashboardScreen
import com.chargemeter.app.ui.history.HistoryDetailScreen
import com.chargemeter.app.ui.history.HistoryScreen
import com.chargemeter.app.ui.insights.InsightsScreen
import com.chargemeter.app.ui.onboarding.OnboardingScreen
import com.chargemeter.app.ui.settings.SettingsScreen

/** Route constants. Kept as plain strings for readability in a graph this small. */
object Routes {
    const val DASHBOARD = "dashboard"
    const val HISTORY = "history"
    const val HISTORY_DETAIL = "history/{sessionId}"
    const val INSIGHTS = "insights"
    const val SETTINGS = "settings"

    fun historyDetail(sessionId: Long) = "history/$sessionId"
}

private data class TopLevelDestination(
    val route: String,
    val icon: ImageVector,
    val labelRes: Int,
)

private val topLevelDestinations = listOf(
    TopLevelDestination(Routes.DASHBOARD, Icons.Filled.Home, R.string.nav_dashboard),
    TopLevelDestination(Routes.HISTORY, Icons.Filled.DateRange, R.string.nav_history),
    TopLevelDestination(Routes.INSIGHTS, Icons.Filled.Info, R.string.nav_insights),
    TopLevelDestination(Routes.SETTINGS, Icons.Filled.Settings, R.string.nav_settings),
)

/**
 * Root composable: hosts the navigation graph and the bottom bar.
 *
 * Onboarding is not part of the navigation graph at all. While it is incomplete this composable
 * renders [OnboardingScreen] directly and returns before the [NavHost] is ever built, so onboarding
 * has no route and cannot be reached from the back stack once completed. The graph is therefore only
 * ever entered post-onboarding and its start destination is always the dashboard.
 */
@Composable
fun ChargeMeterRoot(onboardingComplete: Boolean) {
    val navController = rememberNavController()

    if (!onboardingComplete) {
        OnboardingScreen()
        return
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination

    // The bar is hidden on detail screens, which are not top-level destinations.
    val showBottomBar = topLevelDestinations.any { dest ->
        currentRoute?.hierarchy?.any { it.route == dest.route } == true
    }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    topLevelDestinations.forEach { destination ->
                        val selected = currentRoute?.hierarchy?.any { it.route == destination.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navController.navigateTopLevel(destination.route) },
                            icon = {
                                Icon(
                                    imageVector = destination.icon,
                                    // Null: the adjacent label already names the destination, so a
                                    // description here would make screen readers announce it twice.
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(destination.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            NavHost(
                navController = navController,
                startDestination = Routes.DASHBOARD,
            ) {
                composable(Routes.DASHBOARD) { DashboardScreen() }
                composable(Routes.HISTORY) {
                    HistoryScreen(
                        onSessionClick = { id -> navController.navigate(Routes.historyDetail(id)) },
                    )
                }
                composable(Routes.HISTORY_DETAIL) {
                    // The session id reaches HistoryDetailViewModel through its SavedStateHandle,
                    // so it is not threaded through the composable. A malformed or missing id
                    // resolves to "session not found" there rather than crashing here.
                    HistoryDetailScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.INSIGHTS) { InsightsScreen() }
                composable(Routes.SETTINGS) { SettingsScreen() }
            }
        }
    }
}

/**
 * Standard bottom-nav semantics: single top, pop back to the graph's start, and restore the
 * destination's saved state so switching tabs preserves scroll position.
 */
private fun NavHostController.navigateTopLevel(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
