package com.chargemeter.app.ui.aod

/**
 * Decides whether the screen going dark should bring the always-on readout up.
 *
 * ### Why this trigger exists at all
 *
 * The plug-in event is the wrong moment for a nightstand screen, and it took a working reference
 * implementation to see it: when the cable goes in the user is usually still *holding* the phone,
 * so a launch right then is either degraded to a heads-up (the full-screen-intent route while the
 * device is in use) or an interruption (the direct route). The moment the readout is actually
 * wanted is when the screen goes off *while still plugged in* -- the phone has been put down for
 * the night. Apps whose "open on charge" feature has a reputation for just working (AmpereFlow
 * among them) trigger on exactly this: their monitoring service listens for ACTION_SCREEN_OFF and
 * starts the charging screen when it arrives while charging.
 *
 * ACTION_SCREEN_OFF cannot be declared in the manifest, so this only fires while the monitoring
 * service is running -- the same contract the reference apps have, where the whole feature rides on
 * their foreground service. The plug-in trigger in
 * [com.chargemeter.app.service.PowerConnectionReceiver] stays: it covers plugging into a phone
 * that is already dark or locked, which the screen-off trigger by definition cannot see.
 *
 * The decision is a pure function of state the caller already holds, kept separate from the
 * receiver for the same reason [AodLauncher.resolveRoute] is: every input is a grant or a toggle
 * that cannot be faked in a unit test while entangled with a Context.
 */
object AodAutoTrigger {

    /**
     * @param plugged whether external power is attached. Plugged rather than charging on purpose:
     *   a full battery still trickling at 100% is exactly the nightstand case, and the readout
     *   already closes itself on unplug, so plugged-ness is the boundary that matches its lifetime.
     * @param aodEnabled the master readout toggle.
     * @param autoLaunchEnabled the user's opt-in to launches they did not ask for by hand.
     * @param alreadyShowing true while the readout is on screen. SCREEN_OFF also fires when the
     *   readout itself is up (the panel dims under it); relaunching then would post a fresh
     *   full-screen-intent notification on the fallback route every time the display blinks.
     */
    fun shouldLaunchOnScreenOff(
        plugged: Boolean,
        aodEnabled: Boolean,
        autoLaunchEnabled: Boolean,
        alreadyShowing: Boolean,
    ): Boolean = plugged && aodEnabled && autoLaunchEnabled && !alreadyShowing
}
