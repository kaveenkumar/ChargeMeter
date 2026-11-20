package com.chargemeter.app.ui.aod

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screen-off relaunch decision.
 *
 * The reference behaviour comes from apps whose "open on charge" genuinely works: the moment that
 * matters for a nightstand readout is not the plug-in event -- the user is usually still holding the
 * phone then -- but the screen going dark *while still plugged in*. A launch triggered only by
 * ACTION_POWER_CONNECTED misses that moment entirely, which reads as "auto-launch is broken" even
 * though the plug-in launch ran exactly as coded.
 *
 * Every gate here is a boolean the caller already holds, so the decision is pure and the receiver
 * that acts on it stays one line.
 */
class AodAutoTriggerTest {

    @Test
    fun `screen off while plugged in relaunches the readout`() {
        assertTrue(
            AodAutoTrigger.shouldLaunchOnScreenOff(
                plugged = true,
                aodEnabled = true,
                autoLaunchEnabled = true,
                alreadyShowing = false,
            ),
        )
    }

    @Test
    fun `screen off on battery does nothing`() {
        // The screen going dark on battery is the device going to sleep, which is exactly what it
        // should be allowed to do. Waking it to show a charging readout with no charger attached
        // would be both wrong and a drain.
        assertFalse(
            AodAutoTrigger.shouldLaunchOnScreenOff(
                plugged = false,
                aodEnabled = true,
                autoLaunchEnabled = true,
                alreadyShowing = false,
            ),
        )
    }

    @Test
    fun `the feature toggles both gate the launch`() {
        // aodEnabled off: the user has switched the readout off entirely.
        assertFalse(
            AodAutoTrigger.shouldLaunchOnScreenOff(
                plugged = true,
                aodEnabled = false,
                autoLaunchEnabled = true,
                alreadyShowing = false,
            ),
        )
        // autoLaunch off: the readout exists but only ever by explicit request.
        assertFalse(
            AodAutoTrigger.shouldLaunchOnScreenOff(
                plugged = true,
                aodEnabled = true,
                autoLaunchEnabled = false,
                alreadyShowing = false,
            ),
        )
    }

    @Test
    fun `a readout already on screen is not launched again`() {
        // SCREEN_OFF fires when the readout itself dims the panel too. Relaunching would be a no-op
        // on the direct route but would post a fresh full-screen-intent notification on the
        // fallback route -- litter in the shade every time the display blinks.
        assertFalse(
            AodAutoTrigger.shouldLaunchOnScreenOff(
                plugged = true,
                aodEnabled = true,
                autoLaunchEnabled = true,
                alreadyShowing = true,
            ),
        )
    }
}
