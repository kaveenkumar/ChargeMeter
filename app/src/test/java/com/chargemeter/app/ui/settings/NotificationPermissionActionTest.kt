package com.chargemeter.app.ui.settings

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The notifications-permission routing decision.
 *
 * The dead end this prevents already shipped: on API 33+ a permanently-denied POST_NOTIFICATIONS is
 * auto-denied by the platform with no dialog, so a button that keeps re-firing the runtime request
 * simply does nothing forever. Every assertion here is really one claim -- the app fires the request
 * only while the system will still act on it, and otherwise sends the user somewhere that works.
 */
class NotificationPermissionActionTest {

    private val tiramisu = Build.VERSION_CODES.TIRAMISU
    private val legacy = Build.VERSION_CODES.P

    @Test
    fun `below Tiramisu there is no runtime prompt, so it always routes to settings`() {
        // Pre-13 notifications are only blocked at the channel or app level, undone in settings; the
        // flags are irrelevant because there is no runtime permission to request in the first place.
        listOf(true, false).forEach { requested ->
            listOf(true, false).forEach { rationale ->
                assertEquals(
                    NotificationPermissionAction.OPEN_SETTINGS,
                    notificationPermissionAction(legacy, requested, rationale),
                )
            }
        }
    }

    @Test
    fun `a never-asked user gets the runtime request`() {
        assertEquals(
            NotificationPermissionAction.REQUEST_RUNTIME,
            notificationPermissionAction(tiramisu, alreadyRequested = false, shouldShowRationale = false),
        )
    }

    @Test
    fun `after one denial the request is fired again while a rationale can still be shown`() {
        // First denial leaves the platform willing to show the dialog once more; that is exactly the
        // window where re-requesting is the right move rather than bouncing to settings.
        assertEquals(
            NotificationPermissionAction.REQUEST_RUNTIME,
            notificationPermissionAction(tiramisu, alreadyRequested = true, shouldShowRationale = true),
        )
    }

    @Test
    fun `once permanently denied it routes to settings instead of a silent no-op`() {
        // Asked before, and the platform will no longer show a dialog: the request would be auto-
        // denied without any UI, so the only working path is the app's notification settings.
        assertEquals(
            NotificationPermissionAction.OPEN_SETTINGS,
            notificationPermissionAction(tiramisu, alreadyRequested = true, shouldShowRationale = false),
        )
    }
}
