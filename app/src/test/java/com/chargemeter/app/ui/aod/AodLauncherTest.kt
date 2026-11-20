package com.chargemeter.app.ui.aod

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The background-launch routing table.
 *
 * The bug this exists to prevent already shipped once: a `startActivity` from a receiver that the
 * platform refuses *silently*, so the app reported success for a screen the user never saw. Every
 * assertion here is really the same assertion -- that the app knows which of the two exemptions it
 * holds, and admits it when it holds neither.
 */
class AodLauncherTest {

    private val modern = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    private val legacy = Build.VERSION_CODES.P

    @Test
    fun `the overlay grant is the preferred route`() {
        assertEquals(
            AodLauncher.Route.DIRECT,
            AodLauncher.resolveRoute(modern, overlayGranted = true, fullScreenIntentAllowed = true),
        )
    }

    @Test
    fun `without the overlay grant it falls back to a full-screen intent`() {
        assertEquals(
            AodLauncher.Route.FULL_SCREEN_INTENT,
            AodLauncher.resolveRoute(modern, overlayGranted = false, fullScreenIntentAllowed = true),
        )
    }

    @Test
    fun `with neither exemption it admits it is blocked`() {
        // The whole point. Anything other than BLOCKED here is the app lying to itself, and the user
        // gets a toggle that stays on and never does anything.
        assertEquals(
            AodLauncher.Route.BLOCKED,
            AodLauncher.resolveRoute(modern, overlayGranted = false, fullScreenIntentAllowed = false),
        )
    }

    @Test
    fun `before the background-launch restrictions existed the direct start always works`() {
        // API 28 and below had no BAL, so refusing to launch there would be inventing a limitation.
        listOf(true, false).forEach { fsi ->
            assertEquals(
                AodLauncher.Route.DIRECT,
                AodLauncher.resolveRoute(legacy, overlayGranted = false, fullScreenIntentAllowed = fsi),
            )
        }
    }

    @Test
    fun `the restriction starts at the API that introduced it`() {
        // Off-by-one here would either block a platform that permits the launch or attempt one on the
        // first platform that does not.
        assertEquals(
            AodLauncher.Route.DIRECT,
            AodLauncher.resolveRoute(Build.VERSION_CODES.P, false, false),
        )
        assertEquals(
            AodLauncher.Route.BLOCKED,
            AodLauncher.resolveRoute(Build.VERSION_CODES.Q, false, false),
        )
    }

    @Test
    fun `every route except blocked reports that it can launch`() {
        AodLauncher.Route.entries.forEach { route ->
            assertEquals(route != AodLauncher.Route.BLOCKED, route.canLaunch)
        }
    }

    @Test
    fun `only blocked is a failure`() {
        assertTrue(AodLauncher.Route.DIRECT.canLaunch)
        assertTrue(AodLauncher.Route.FULL_SCREEN_INTENT.canLaunch)
        assertFalse(AodLauncher.Route.BLOCKED.canLaunch)
    }

    @Test
    fun `granting the overlay permission never makes things worse`() {
        // Monotonicity: an additional grant must only ever upgrade the route, never change it for a
        // worse one. Cheap to assert, and the kind of thing a later refactor of the `when` order
        // could quietly break.
        listOf(legacy, Build.VERSION_CODES.Q, modern).forEach { sdk ->
            listOf(true, false).forEach { fsi ->
                val without = AodLauncher.resolveRoute(sdk, overlayGranted = false, fullScreenIntentAllowed = fsi)
                val with = AodLauncher.resolveRoute(sdk, overlayGranted = true, fullScreenIntentAllowed = fsi)
                assertTrue("sdk=$sdk fsi=$fsi regressed to $with", with.ordinal <= without.ordinal)
            }
        }
    }
}
