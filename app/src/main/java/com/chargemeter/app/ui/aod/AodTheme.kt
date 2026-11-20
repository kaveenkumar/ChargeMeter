package com.chargemeter.app.ui.aod

import androidx.compose.ui.graphics.Color
import com.chargemeter.app.R
import com.chargemeter.app.data.settings.AodLevelPrecision
import com.chargemeter.app.data.settings.AodRefreshRate
import com.chargemeter.app.data.settings.AodRingType
import com.chargemeter.app.data.settings.AodStyle

/**
 * The palette for one always-on style.
 *
 * Every colour is explicit rather than inherited from [androidx.compose.material3.MaterialTheme],
 * because the AOD is the one surface where the theme's `onSurface` would be actively wrong: it
 * resolves to near-white, and on a screen that stays lit for eight hours that is both the
 * brightest possible power draw and the fastest possible route to OLED burn-in.
 *
 * @property background always fully opaque. On an OLED panel a black pixel is an *off* pixel, so
 *   the darker this is, the less the screen costs to display. Styles that use a tint keep it very
 *   near black for that reason rather than for taste.
 * @property ringTrack the unfilled part of the ring. Dim by design; it is a reference mark, not
 *   information.
 * @property dimAlpha a global multiplier the screen applies to *every* colour here. This is what
 *   makes an OLED-friendly style genuinely dimmer rather than merely darker-looking, and it stacks
 *   with the window brightness setting.
 */
data class AodPalette(
    val background: Color,
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val accent: Color,
    val ringTrack: Color,
    val ringStart: Color,
    val ringEnd: Color,
    val dimAlpha: Float = 1f,
)

/**
 * Resolves a stored [AodStyle] to its colours.
 *
 * Kept as a `when` over an enum rather than a field on the enum itself so that the persistence
 * layer (`AodStyle` lives in the settings module) carries no dependency on Compose's `Color`.
 *
 * Contrast note: every `primary` here clears WCAG AA against its own background at the AOD's text
 * sizes *after* [AodPalette.dimAlpha] is applied. The dim styles get away with lower absolute
 * luminance because they also sit on pure black, which is the maximum available contrast ratio.
 */
fun AodStyle.palette(): AodPalette = when (this) {

    /**
     * The default. Neutral greys with the app's teal accent, on true black.
     * Chosen as the default because it is the least opinionated and the cheapest to display.
     */
    AodStyle.MINIMAL -> AodPalette(
        background = Color.Black,
        primary = Color(0xFFD8D8D8),
        secondary = Color(0xFF9A9A9A),
        tertiary = Color(0xFF6A6A6A),
        accent = Color(0xFF63C9C4),
        ringTrack = Color(0xFF1E2626),
        ringStart = Color(0xFF2E7D7A),
        ringEnd = Color(0xFF7FE3DE),
    )

    /**
     * Warm amber, deliberately low in blue. Blue light suppresses melatonin, so this is the style
     * to pick for a phone that sits on a nightstand -- the reason it exists is physiological, not
     * decorative.
     */
    AodStyle.AMBER -> AodPalette(
        background = Color.Black,
        primary = Color(0xFFE8C48A),
        secondary = Color(0xFFB38A52),
        tertiary = Color(0xFF7A5C34),
        accent = Color(0xFFFFB868),
        ringTrack = Color(0xFF261C10),
        ringStart = Color(0xFF8A5A1E),
        ringEnd = Color(0xFFFFC98A),
    )

    /**
     * High-contrast white. The accessibility choice: maximum legibility across the room or for
     * low-vision users, at the honest cost of the highest power draw and burn-in risk of the four.
     * Burn-in protection is worth leaving on with this one.
     */
    AodStyle.MONO -> AodPalette(
        background = Color.Black,
        primary = Color(0xFFFFFFFF),
        secondary = Color(0xFFD4D4D4),
        tertiary = Color(0xFF9E9E9E),
        accent = Color(0xFFFFFFFF),
        ringTrack = Color(0xFF2A2A2A),
        ringStart = Color(0xFF8A8A8A),
        ringEnd = Color(0xFFFFFFFF),
    )

    /**
     * The lowest-power style: cool cyan at roughly 60% opacity over black. Dim enough to be
     * genuinely comfortable in a dark room, and the one to pick if the AOD is going to be lit all
     * night. Not recommended in daylight, where it will be hard to read.
     */
    AodStyle.NOCTURNE -> AodPalette(
        background = Color.Black,
        primary = Color(0xFF9EC4C8),
        secondary = Color(0xFF6E8E92),
        tertiary = Color(0xFF4A6265),
        accent = Color(0xFF7FD4DA),
        ringTrack = Color(0xFF141C1E),
        ringStart = Color(0xFF255A60),
        ringEnd = Color(0xFF7FD4DA),
        dimAlpha = 0.62f,
    )

    /**
     * Violet-into-magenta. The one purely aesthetic entry, and the only style whose ring gradient
     * shifts hue rather than brightness, so the sweep direction is visible even at a standstill.
     * Slightly dimmed, because saturated blue-violet subpixels are the least efficient on an OLED
     * panel -- blue emitters are the dimmest per unit of current and the fastest to age.
     */
    AodStyle.VIOLET -> AodPalette(
        background = Color.Black,
        primary = Color(0xFFD6C2EE),
        secondary = Color(0xFF9E86BE),
        tertiary = Color(0xFF6B5885),
        accent = Color(0xFFC08CFF),
        ringTrack = Color(0xFF201830),
        ringStart = Color(0xFF5B2E9A),
        ringEnd = Color(0xFFE38AF0),
        dimAlpha = 0.88f,
    )

    /**
     * Cold blue-white. Reads as "electrical" more than any of the others, which is the point, and it
     * is the most legible of the tinted styles in daylight. The trade-off is honest: it is the most
     * blue-heavy palette here, so it is the wrong choice for a bedside table at 3 a.m. -- pick
     * [AodStyle.AMBER] for that.
     */
    AodStyle.ICE -> AodPalette(
        background = Color.Black,
        primary = Color(0xFFD2E6F5),
        secondary = Color(0xFF93B4CC),
        tertiary = Color(0xFF5F7A8C),
        accent = Color(0xFF8AD4FF),
        ringTrack = Color(0xFF141F28),
        ringStart = Color(0xFF1F5C82),
        ringEnd = Color(0xFFA8E4FF),
    )
}

/** Applies the palette's global dim, so call sites cannot forget it. */
fun AodPalette.dim(color: Color): Color =
    if (dimAlpha >= 1f) color else color.copy(alpha = color.alpha * dimAlpha)

/**
 * Scales the whole palette's brightness, for the burn-in brightness cycle.
 *
 * Folded into [AodPalette.dimAlpha] rather than applied as a `graphicsLayer` alpha on the screen. Two
 * reasons, both about cost: a layer alpha below 1 forces Compose to render the subtree offscreen and
 * composite it, every frame, on a display that is lit for hours; and every lit element here already
 * goes through [dim], so one field reaches all of them with no plumbing. The opaque background is not
 * routed through [dim] and so stays fully black -- which is correct, since dimming an OLED's *off*
 * pixels is not a thing.
 */
fun AodPalette.scaledBy(factor: Float): AodPalette =
    if (factor >= 1f) {
        this
    } else {
        copy(
            dimAlpha = (dimAlpha * factor.coerceIn(0f, 1f))
                .coerceAtLeast(minOf(dimAlpha, MIN_LEGIBLE_DIM_ALPHA)),
        )
    }

/**
 * The floor the burn-in brightness cycle may not push a palette below.
 *
 * The two multipliers compose, and the dim styles start low: Nocturne's 0.62 times a 0.75 cycle is
 * 0.46, which is legible in a dark room and genuinely not legible from across one. Clamped rather than
 * left to multiply out, because a mitigation that makes the readout unreadable has stopped mitigating
 * anything and started hiding the data. `minOf` in the expression above means a palette that already
 * sits below this floor by the user's own choice of style is left exactly where it is -- the clamp
 * exists to stop the *cycle* dimming things further, not to override a deliberate setting.
 */
private const val MIN_LEGIBLE_DIM_ALPHA = 0.5f

/** Label for the settings picker. */
val AodStyle.labelRes: Int
    get() = when (this) {
        AodStyle.MINIMAL -> R.string.settings_aod_style_minimal
        AodStyle.AMBER -> R.string.settings_aod_style_amber
        AodStyle.MONO -> R.string.settings_aod_style_mono
        AodStyle.NOCTURNE -> R.string.settings_aod_style_nocturne
        AodStyle.VIOLET -> R.string.settings_aod_style_violet
        AodStyle.ICE -> R.string.settings_aod_style_ice
    }

/**
 * Labels for the AOD refresh rate. Each one states the cadence rather than a vague "smooth"/"saver",
 * because the honest trade-off is a number the user can reason about against their own device.
 */
val AodRefreshRate.labelRes: Int
    get() = when (this) {
        AodRefreshRate.FAST -> R.string.settings_aod_refresh_fast
        AodRefreshRate.NORMAL -> R.string.settings_aod_refresh_normal
        AodRefreshRate.ECONOMY -> R.string.settings_aod_refresh_economy
    }

/**
 * Labels for the percentage-precision picker. Each label shows the same example level at its own
 * resolution, because "two decimals" is abstract and `80.42%` next to `80.421%` is not.
 */
val AodLevelPrecision.labelRes: Int
    get() = when (this) {
        AodLevelPrecision.TWO -> R.string.settings_aod_precision_two
        AodLevelPrecision.THREE -> R.string.settings_aod_precision_three
    }

/** Label for the gauge-style picker. */
val AodRingType.labelRes: Int
    get() = when (this) {
        AodRingType.GRADIENT -> R.string.settings_aod_ring_type_gradient
        AodRingType.SOLID -> R.string.settings_aod_ring_type_solid
        AodRingType.BARS -> R.string.settings_aod_ring_type_bars
        AodRingType.FILLED -> R.string.settings_aod_ring_type_filled
    }
