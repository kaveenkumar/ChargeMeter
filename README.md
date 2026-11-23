# ChargeMeter

A local-only battery and charging monitor for Android. It samples charging current, voltage and
temperature, records every plug-to-unplug session, and shows you what your charger is actually
delivering in milliamps and watts rather than a percentage.

No network. No accounts. No analytics. The app does not declare `INTERNET`, so it physically cannot
transmit your data — see [Privacy](#privacy).

**Original work.** Every line of code, string and asset in this repository was written for this
project. No code, layouts, icons, copy or trademarks were taken from any other app.

---

## Contents

- [Build and run](#build-and-run)
- [Architecture](#architecture)
- [The battery math](#the-battery-math)
- [Always-on display: what is and is not possible](#always-on-display-what-is-and-is-not-possible)
- [Self-drain](#self-drain)
- [Permissions](#permissions)
- [Privacy](#privacy)
- [OEM caveats hit during development](#oem-caveats-hit-during-development)
- [Testing](#testing)
- [Not implemented](#not-implemented)
- [Changelog](CHANGELOG.md) — what changed and when, with the reversals kept in

---

## Build and run

### Requirements

| | |
|---|---|
| JDK | 17 |
| Android Gradle Plugin | 9.2.1 |
| Gradle | 9.4.1 (via the wrapper) |
| Kotlin | 2.4.10 |
| `compileSdk` / `targetSdk` | 37 |
| `minSdk` | 26 (Android 8.0) |

`compileSdk 37` is not optional: `androidx.lifecycle 2.11.0` requires it. Hilt 2.60.1 in turn
requires AGP ≥ 9.0.0.

### Build

```bash
# Point the build at your SDK (or set ANDROID_HOME).
echo "sdk.dir=/path/to/android-sdk" > local.properties

./gradlew :app:assembleDebug          # debug APK
./gradlew :app:assembleRelease        # minified + resource-shrunk release APK
./gradlew :app:installDebug           # install to a connected device
```

Every `assemble` finishes by dropping a version-stamped copy of the APK in the repo root, so the file to
sideload is always right there and never needs renaming:

| Variant | Stamped copy | Installable |
| --- | --- | --- |
| `assembleDebug` | `ChargeMeter-v0.12.3.apk` | Yes |
| `assembleRelease` | `ChargeMeter-v0.12.3-release-unsigned.apk` | **No** — no keystore exists yet |

The name comes from a single `appVersionName` in `app/build.gradle.kts`, which also feeds
`versionName`, so the two cannot drift. Versioning is `0.x` until the first signed release — big changes
take the minor number, small ones the patch; see [`CHANGELOG.md`](CHANGELOG.md). The copy task declares the one destination file as its output
rather than using `Copy` with `into(rootDir)` — a `Copy` into the project directory declares the whole
directory as an output and trips Gradle's implicit-dependency validation against AGP's own tasks.

The release build runs R8 with `proguard-android-optimize.txt` plus `app/proguard-rules.pro`, and
`lintVital` runs as part of it — a lint error fails the release build rather than shipping.

### Test

```bash
./gradlew :app:testDebugUnitTest      # 220 JVM unit tests
./gradlew :app:connectedDebugAndroidTest   # instrumentation; needs a device or emulator
```

> **Note on Kotlin plugin.** AGP 9.x has built-in Kotlin support. Do **not** add
> `org.jetbrains.kotlin.android` to the plugins block — applying it alongside AGP 9 is a hard error.

---

## Architecture

Single-activity Compose app, MVVM, clean data/domain/ui separation, Hilt for DI throughout.

```
┌─────────────────────────────────────────────────────────────────┐
│ ui/          Compose screens + ViewModels (one per screen)      │
│              dashboard · history · insights · settings          │
│              onboarding · aod · overlay · components · theme    │
├─────────────────────────────────────────────────────────────────┤
│ domain/      Framework-free logic — the part worth testing      │
│              battery/  CurrentNormalizer, EnergyAccumulator,    │
│                        BatteryEstimator                         │
│              session/  ChargingSessionTracker                   │
│              model/    BatterySnapshot                          │
│              repository/ BatteryRepository (the single funnel)  │
├─────────────────────────────────────────────────────────────────┤
│ data/        battery/  BatteryDataSource, DesignCapacityProvider│
│              db/       Room: 4 entities, 4 DAOs                 │
│              settings/ DataStore Preferences                    │
│              usage/    UsageStatsDataSource (opt-in)            │
│              export/   DataExporter (CSV/JSON via FileProvider) │
├─────────────────────────────────────────────────────────────────┤
│ service/     MonitoringService (foreground, specialUse)         │
│              PowerConnectionReceiver (plug/unplug/boot)         │
│ work/        DataMaintenanceWorker (daily rollup + downsample)  │
│ widget/      5 Glance widgets + WidgetUpdater/WidgetStateStore  │
│ notification/ NotificationChannels, AlertManager               │
└─────────────────────────────────────────────────────────────────┘
```

### Data flow

```
ACTION_BATTERY_CHANGED (sticky) ─┐
                                 ├─► BatteryDataSource ─► BatterySnapshot
BatteryManager properties (poll) ─┘        │
                                           ▼
                              MonitoringService (foreground)
                                           │
        ┌──────────────┬───────────────┬────┴────────┬──────────────┐
        ▼              ▼               ▼             ▼              ▼
  BatteryRepository  SessionTracker  AlertManager  Notification  WidgetUpdater
   .latest (Flow)     ─► Room                        (throttled)
        │
        ▼
   ViewModels ─► Compose
```

Everything the UI reads flows through `BatteryRepository`, so there is exactly one place where a
snapshot becomes canonical. Screens never touch `BatteryManager`.

### Persistence

Room, schema version 1, `exportSchema = true` (schemas land in `app/schemas/`). No destructive
migration fallback is configured — silently wiping a user's months of charging history on a schema
change is a data-loss bug, not a convenience.

| Entity | Purpose |
|---|---|
| `ChargingSessionEntity` | One plug-to-unplug session. `endTs == null` **is** the "in progress" marker. |
| `BatterySampleEntity` | Time series. Fastest-growing table; downsampled by the worker. `ON DELETE CASCADE` from session. |
| `HealthEstimateEntity` | Point-in-time capacity/health estimate, traceable to its source session. |
| `DailySummaryEntity` | Per-day rollup keyed by ISO date string, so the PK order *is* the display order and no timezone math is needed. |

Settings live in DataStore Preferences, not Room — they're a flat key-value set with no relational
component.

### Background work

`DataMaintenanceWorker` runs daily, constrained to charging. It closes stale open sessions,
downsamples session time series older than 24 h toward ~120 rows (keeping level/current inflection
points rather than uniformly decimating), computes daily summaries, and enforces the retention
window.

WorkManager's default initializer is **removed in the manifest** so the app can supply a Hilt-aware
`WorkerFactory` via `Configuration.Provider`. Without that removal WorkManager self-initializes
first and every constructor-injected worker fails at runtime.

---

## The battery math

This is the part that matters, so it's the part with the most tests (220 JVM tests, all in
`app/src/test/`).

### Current normalization — `CurrentNormalizer`

`BATTERY_PROPERTY_CURRENT_NOW` is documented as **microamps, positive into the battery**. Neither
half of that is reliably true, and neither deviation is discoverable from any API. Two independent
quirks have to be untangled:

**Unit.** A meaningful minority of devices report milliamps, so a phone pulling 1.5 A reads `1500`
instead of `1500000`. These are separated by magnitude: real phone currents span roughly 1 mA to
15 A, i.e. 1 000–15 000 000 µA. A reading whose magnitude stays under 20 000 cannot plausibly be
microamps — 3 000 µA would be 3 mA, which no powered-on phone sustains.

**Sign.** Several vendors invert the convention and report negative while charging. This is settled
by correlating the sign against the framework's own charge state from `EXTRA_STATUS`, which is
independently trustworthy.

Both inferences are **majority votes over many samples**, not snap judgements on one reading,
because a single sample near a boundary (the instant a charger is unplugged, say) is genuinely
ambiguous. Until enough evidence accumulates the documented defaults apply, so a well-behaved
device is correct from the very first sample and never visibly "settles". Near-zero readings are
excluded from sign voting — a topped-off battery oscillates around zero and those samples are pure
noise. Both inferences can be overridden manually in Settings, and the settings screen shows the
current verdict and vote tallies.

Everything downstream — power, energy, session totals, health — derives from the normalized value,
so a factor of 1000 or a flipped sign here doesn't produce a slightly wrong reading. It produces a
confidently wrong app.

### Power

`P(W) = V(volts) × I(amps)`, derived rather than measured. Null whenever either input is missing,
which keeps a missing current from silently rendering as `0 W` — which a user would read as "this
charger is delivering nothing".

### Energy — `EnergyAccumulator`

Trapezoidal integration: each interval contributes the mean of its two endpoint readings times its
duration. That is exact for a linearly ramping current and far better than rectangular sampling
during the CV taper at the end of a charge, where current falls steeply and left-edge sampling
overestimates delivered charge badly. On a halving taper (1600 → 800 → 400 → 200 mA) the trapezoidal
result is 35 mAh against 46.7 mAh for left-edge rectangles — a 33 % overestimate avoided.

Integration is skipped across gaps wider than 120 s. If the service was killed or the device dozed,
the interval says nothing about what the current did in between, and attributing the whole gap to
its endpoints would invent energy that never flowed.

Averages are weighted by interval duration, not sample count, so a burst of closely-spaced samples
doesn't distort the session mean. Peaks are tracked from the raw stream so a brief spike survives.

Session energy prefers a `CHARGE_COUNTER` delta when the counter is available and trustworthy, and
falls back to the integrated figure. The integration also yields watt-hours, which the coulomb
counter alone cannot — it carries no voltage information.

### Design capacity — `DesignCapacityProvider`

There is no public API. The value lives in `com.android.internal.os.PowerProfile`, hidden platform
internals, reached here by reflection with every step treated as failure-prone: the catch is
deliberately broad because reflection into hidden internals can throw essentially anything, the
result is cached so the lookup and any failure are paid for once, and failure falls back to a
user-entered override. Without either, capacity-dependent features (mAh totals, health, ETA in mAh
terms) degrade to percentage-based reasoning instead of showing wrong numbers.

### Health

`healthPct = measuredCapacity / designCapacity × 100`, clamped to 1–100. Measured capacity is
extrapolated from a partial charge: 900 mAh delivered from 40 % → 80 % implies 900 / 0.40 = 2250 mAh
full-charge capacity. Spans narrower than 20 percentage points return **null** rather than a number,
because the reported level moves in whole points and over a few points the quantization error swamps
the result.

The clamp isn't cosmetic. Measuring above design capacity is physically ordinary for a new cell —
manufacturers under-rate — but it's also exactly what a bad extrapolation looks like, and neither
"115 % health" nor "3 % health" is information anyone can act on.

### Sub-percent level without contradicting the OS

**Android exposes no fractional-percentage API.** `EXTRA_LEVEL`/`EXTRA_SCALE` and
`BATTERY_PROPERTY_CAPACITY` are all integers, so the only sensor that moves faster than 1 % is
`CHARGE_COUNTER` — the charge actually in the cell.

The obvious use of it, `CHARGE_COUNTER / designCapacity`, is *physically* correct and was **the wrong
thing to display**. The fuel gauge reports state of charge against the capacity it has **learned** the
cell can currently hold; design capacity is what the cell held leaving the factory. On an aged battery
those differ by however much it has degraded — so a phone whose status bar read 80 % showed 75 % in the
gauge. Both numbers are right, they answer different questions, and none of that matters: two
disagreeing battery percentages on one screen is a bug to the person reading it.

`LevelInterpolator` takes the OS percentage as the integer truth and uses the counter only to
interpolate *within* it. The result is always in `[levelPct, levelPct + 1)`, so it can never contradict
the status bar, and the digits after the point are measured charge movement rather than decoration.
Each time the OS percentage changes the counter is anchored and the band's origin is set from the
direction of flow — **entering a band while charging means starting at its bottom, entering while
discharging means starting at its top**, because dropping 81 → 80 on the way down means the true charge
is just under 81. Getting that backwards would run the decimals the wrong way for a whole percent at a
time. A direction reversal part-way through a band re-anchors *at the current position* rather than at
either end, which would otherwise either freeze the reading for the rest of the band or jump it by a
full percent.

Design capacity is a good enough divisor here because only its **slope** is used — how many mAh make up
one percent — never the absolute ratio. A divisor wrong by a few percent makes the fraction advance a
few percent of one percent too fast; it cannot move the integer, because the integer isn't computed
here.

Where there's no usable coulomb counter the whole thing returns null and the display falls back to the
plain integer rather than padding `84` into `84.00%`, which would claim two digits no sensor produced.
The fraction is also capped at `.99`: at two decimals anything from `.995` up formats as the *next*
integer, which is the exact contradiction the class exists to prevent.

Stateful by necessity — the anchor is the previous reading — so it lives in `BatteryDataSource`
alongside `CurrentNormalizer`, one instance per process, and synchronises internally because snapshots
are built both from the battery broadcast callback and from the polling coroutine.

### ETAs

Remaining charge over present current. The UI does not pretend this is better than it is, and two
caveats are stated honestly rather than hidden:

- Li-ion charging is constant-current then constant-voltage. During the CV taper (very roughly the
  last 15–20 %) current decays, so extrapolating the present current **underestimates** remaining
  time, often badly near 100 %.
- It needs a capacity figure. Without one, the fallback reasons in percentage points against the
  observed rate — less accurate, but no extra prerequisites.

Currents under 10 mA yield no ETA at all; extrapolating from noise produces absurd numbers.

---

## Always-on display: what is and is not possible

**ChargeMeter cannot replace your phone's native always-on display.** No third-party app can. The
panel's true low-power AOD mode is privileged firmware/system functionality with no public API — it
is not a permission you can request. Any app claiming otherwise is doing what this one does.

What it does instead, via two paths with different trade-offs:

**`AlwaysOnActivity`** (the reliable path) — a full-screen activity that holds the screen on at very
low brightness with a true-black background, shows over the lock screen (`setShowWhenLocked` /
`setTurnScreenOn`), hides the system bars, and drifts the layout slowly on two axes with different
periods (a Lissajous path, ~90 s and ~140 s) to spread OLED wear rather than sweeping a single line.
The clock ticks on boundary-aligned delays — `delay(period - now % period)` — so an overnight session
wakes ~480 times instead of ~28 800.

Screen-on is a **window flag** (`FLAG_KEEP_SCREEN_ON`), never a wake lock. The flag is scoped to
window visibility, so it cannot leak and hold the display on after the screen goes away — the classic
way an app like this drains the battery it claims to measure.

**`OverlayService`** (`TYPE_APPLICATION_OVERLAY`) — a small floating readout for watching current
while using other apps. It uses `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` so it never steals focus
or swallows screen-wide input, is draggable, and dismisses on long-press. It does **not** keep the
screen on, and the system hides it over settings and permission dialogs — that's deliberate platform
anti-tapjacking behaviour, not a bug to work around.

The overlay is built with Views rather than Compose on purpose: hosting a `ComposeView` in a
`WindowManager` overlay requires manually driving `ViewTreeLifecycleOwner` and
`SavedStateRegistryOwner`, and for two lines of text that machinery is pure liability.

Both paths auto-dismiss on unplug, and both can open themselves on charge start — which turns out to be
the single hardest thing in this whole feature to actually make work.

### Opening the readout by itself: the BAL problem

`startActivity` from a manifest `BroadcastReceiver` has been blocked since API 29 by the
**background-activity-launch** rules, and the failure mode is the worst kind: the call returns
normally, the system logs a line, and *nothing happens*. No exception — so the obvious
`runCatching { AlwaysOnActivity.launch(context) }.onFailure { ... }` reports success for a screen the
user never saw. Declaring `showWhenLocked`/`turnScreenOn` doesn't help either; those govern how a
window behaves once it exists, not permission to create one.

There is no way around BAL, so `AodLauncher` picks whichever documented exemption the user has actually
granted and **returns which one it used**:

| Route | Requires | Behaviour |
| --- | --- | --- |
| `DIRECT` | `SYSTEM_ALERT_WINDOW` granted (or API < 29) | Launches immediately, locked screen or not |
| `FULL_SCREEN_INTENT` | Notifications enabled, plus the per-app grant on API 34+ | The system performs the launch, so BAL never applies |
| `BLOCKED` | — | Nothing was shown, and Settings says so |

The overlay grant is the better route and is why the same feature appears to work in one app and not
another **on the same phone** — the difference is a granted permission, not a cleverer API. The
full-screen-intent fallback is honest about its own caveat: on a locked or dark screen it opens the
activity directly, but on a phone the user is actively holding the platform deliberately degrades it to
a heads-up notification. That's correct behaviour — a nightstand clock hijacking the screen mid-task
would be obnoxious — and one tap gets there. `AlwaysOnActivity.onCreate` cancels that notification, so
a screen already in front of you doesn't leave a "tap to open" entry behind in the shade.

Its channel is separate from `POWER_EVENTS` for two hard reasons, not tidiness: a full-screen intent is
only honoured from a **high-importance** channel and importance is immutable after creation, and
silencing plug chimes shouldn't also cost you the nightstand screen. The channel is silent — this fires
whenever a charger goes in, which is usually at night, next to someone asleep. The screen *is* the
notification.

When neither exemption is available, Settings says which permission would fix it and offers the buttons
to grant it, rather than leaving a switch that stays on and does nothing.

### AOD layout

Top to bottom: a 24-hour clock, the gauge with the battery percentage inside it, then the electrical
readout as four equal columns separated by pipes — **voltage | current | power | temperature** — and
the charging elapsed time if there is a session. The block sits above the optical centre, which puts
the clock in the upper third where it's readable at a glance and leaves the lower screen to the
particle field.

All four columns are always present, showing `—` where the device doesn't report that quantity.
Hiding the missing ones would be tidier but would move the remaining columns, and a readout whose
layout depends on what the hardware supports is one you have to re-find every time you look at it.
The em dash also says something true and useful: *this phone can't measure that*.

The percentage is the one place in the app that shows decimals, and getting that right took two
attempts — see [Sub-percent level](#sub-percent-level-without-contradicting-the-os).

The readout samples from its own `snapshotStream` rather than from `BatteryRepository.latest`. `latest`
is written only by the monitoring service, which this screen doesn't start and which the user may have
switched off entirely — in which case the AOD would confidently display `0%` forever. Even with the
service running, its idle cadence is 60 s by default — set for logging a curve that takes hours, not for
a screen you're looking straight at — so the discharge readout would be up to a minute stale. A sysfs read is orders of magnitude cheaper than
the panel it's being read for, so this is the one place in the app where a dedicated poller is the right
call.

**Cadence** is a setting, `AodRefreshRate`, defaulting to **500 ms** and applying identically while
charging and while on battery:

| Option | Sensor read | Percentage re-projected | Metric columns |
| --- | --- | --- | --- |
| `FAST` (default) | 500 ms | 100 ms | 1 s |
| `NORMAL` | 1 s | 250 ms | 2 s |
| `ECONOMY` | 2 s | never | 2 s |

**Resolution** is a second, independent setting — `AodLevelPrecision`, defaulting to **two
decimals**. Cadence decides how often the projection is recomputed; resolution decides how much of it
you can see. Details in the section below.

The four columns are deliberately held to `metricIntervalMs`, derived as `min(intervalMs * 2, 2000)`
rather than separately configurable. The percentage benefits from every sample it can get; a current
reading that flickers twice a second is simply unreadable, and four numbers redrawing at that rate on a
screen lit all night is cost with negative value. The cap exists because doubling 2 s would give 4 s,
which reads as a stalled display rather than a calm one.

The throttle is a held-back **real past snapshot** (`AlwaysOnUiState.metricsSnapshot`) — never blended
or smoothed — gated on the reading's own timestamp rather than on a wall clock, so the cadence is a
property of the data and can't drift with recomposition. `MetricColumns` takes that snapshot and the
temperature unit as separate parameters rather than the whole UI state: both are structurally equal
between metric ticks, so Compose skips the subtree entirely on the samples in between. That skip *is*
the saving; handing it the full state object would recompose four `Text`s twice a second to redraw the
same four strings. The interval reaches the poller as a `Flow`, so changing the setting takes effect on
the next tick instead of tearing the stream down and restarting it.

### Why polling faster didn't make the percentage smooth — and what did

Many fuel gauges refresh `CHARGE_COUNTER` only every 10–30 s. Polling at 500 ms on one of those returns
*the same number* twenty times in a row, so the decimals sit frozen and then jump. No sampling interval
fixes that, because the interval was never the limiter.

**`LevelExtrapolator` dead-reckons the gap.** Charge is the integral of current over time, and
`CURRENT_NOW` *is* reported continuously — so between gauge refreshes the charge that has moved since
the last real reading is `I·Δt`. That is not a tween or an easing curve: it's the same physical
quantity the gauge measures, computed from a different sensor, and every gauge refresh re-anchors on
the truth so error can't accumulate.

Four rules keep it honest, and each of them exists because breaking it looks like a bug:

- **Never crosses the OS integer.** The result stays in `[levelPct, levelPct + 0.99]`, exactly like
  `LevelInterpolator`. The OS percentage stays the authority; this only moves the decimals. At a
  reported 100% there's no band above to project into, so it reads 100% flat — a trickling phone must
  not display 100.99%.
- **Never runs backwards.** When a stalled gauge finally refreshes, the truth can land *behind* what
  dead reckoning had projected. A charging percentage that ticks downward reads as broken even when it's
  more accurate, so the projection holds until reality catches up. Monotonic within a band, per
  direction.
- **Bounded** — at most 0.6% per projection and at most 30 s past a reading. A wrong capacity or a dead
  gauge therefore can't produce a percentage that climbs forever on its own, and the invented motion
  can never span a whole band.
- **Direction from the charge state, not the current's sign.** A minority of devices report the sign
  inverted; magnitude comes from the sensor, direction from `isCharging`.

Under 5 mA it doesn't project at all — that's noise around zero, not a rate, and projecting from it
would make an idle battery's decimals wander.

The projection ticker lives in a **`LevelReadout` composable of its own**, not in the ViewModel state.
A non-inline composable is a restart scope, so the ticking value is read inside the smallest function
that needs it: one text re-measure per tick, instead of recomposing clock + gauge + four metric columns
+ particle field at 10 Hz. Emitting it through `AlwaysOnUiState` would have made the smooth readout
cost more power than the entire rest of the screen.

**Resolution is a separate knob from cadence, and it's the one that governs digit rate.** At 2 A into a
5000 mAh cell the level climbs ~0.011%/s, so 0.01% of charge takes ~0.9 s: at *two* decimals the last
digit can only change about once per second no matter how fast the projection ticks, because the value
hasn't moved a hundredth yet. **Percentage decimals** (`AodLevelPrecision`, default **two**) can
resolve a finer slice of the same projection — a third decimal is ~10 changes/s at that current.
Nothing about the arithmetic changes; the extra digit is measured charge, not invented motion, which is
exactly why it's allowed to exist. There's deliberately no fourth decimal: 0.0001% of a 5000 mAh pack is
5 µAh, below both the projection's error and anything the gauge could corroborate.

The two knobs don't substitute for each other — the tick rate sets how often the projection is
*recomputed*, the decimal count sets how much of it is *resolvable*. And neither beats physics: at
200 mA the third decimal moves about as often as the second does at 2 A, because digit rate follows
current. That's the hardware showing through, and it's the correct behaviour.

**The projected value is quantised to the displayed resolution before it reaches state**
(`quantiseLevel`), and that's the fix that makes the fast cadence affordable. `produceState` holds a
`mutableStateOf` with `structuralEqualityPolicy()`, so writing an *equal* value doesn't invalidate — but
a continuous projection produces a different `Float` on every one of its ten ticks a second even when
nine of them format to the identical string. Unquantised, `FAST` bought ten text re-measures per second
to redraw the same glyphs. Rounded to the decimal count first, the equal ticks *are* equal and Compose
drops them: the tick rate costs arithmetic, and the redraw costs only what actually changed. It rounds
rather than truncates so it agrees with `formatLevel` instead of reading systematically low, and it
can't carry a level over its own integer for the same reason the band ceiling is `x.99`.

Honest note on the default: at two decimals, `FAST` and `NORMAL` are indistinguishable *in the digits* —
both show roughly one change a second at a typical charging current, because that's how long a hundredth
of a percent takes to accumulate. What the setting still buys at two decimals is the sensor cadence
itself (this screen's own poll, which works with monitoring switched off entirely), the metric-column
rate derived from it, and `ECONOMY` as a genuine opt-out of projection for people who want the readout to
show nothing but what the gauge last reported. The setting is not vestigial; it's just that its most
visible effect only appears at three decimals.

The elapsed time is the **charge cycle's**, read from the open `ChargingSessionEntity` via
`observeOpenSession()` — not a timer started when the screen opened. The cycle begins when the cable
goes in; a per-screen clock reports the wrong number for every charge it didn't personally witness the
start of, and restarts every time you re-open the display. Where monitoring is switched off there's no
session to read, and only then does it fall back to "since this screen first saw a charger".

There's no on-screen "long-press to exit" hint. It's a display you look at, not a screen you operate,
and a line of instructions is a line of lit pixels that says nothing about the battery. Long-press
still exits; so does the back gesture.

### The charging ring

`ChargingRing` is a hand-rolled Canvas gauge: an arc that fills to the battery level, with an
orbiting comet highlight while energy flows. Three things make it more than decoration.

**The animation is a readout.** The comet's lap time is derived from the measured current —
`AodMotion.orbitPeriodMs()` maps magnitude onto 900 ms (at 3 A or above) through 5 000 ms (at zero).
The mapping is `sqrt`, not linear, because a linear map bunches every real-world trickle rate into
the slowest few percent of the range; the square root makes the difference between 300 mA and 900 mA
visible at a glance. On devices that don't report current at all the ring falls back to a neutral
mid-range speed rather than stalling — a frozen comet would read as "nothing is charging" on a device
that simply can't measure. `NaN`/infinity fall back the same way, since a non-finite value would
otherwise propagate into an animation duration and throw.

**Direction is depicted, not just coloured.** `AodMotion.flowDirection()` resolves to `IN`, `OUT` or
`NONE`, and the comet runs backwards for `OUT` — tail flipping to the other side of the head with it,
because a leading tail reads as motion the other way and would say precisely the wrong thing about
where the energy is going. Charging uses the palette's warm/bright pair, discharging its cooler dim
pair, and the content description spells out both level and direction, because colour alone is
unavailable to a screen reader and unreliable for colour vision deficiency.

A null current is *not* treated as "no current": an unplugged phone is definitionally discharging, so
direction falls back to the plug state. `NONE` is reserved for the two cases where nothing meaningful
is moving — full on a charger, and measured current under a 5 mA noise floor.

**It is draw-phase only.** Both animation values are held as `State` and read *inside* the `Canvas`
lambda instead of being unwrapped with `by` at the composable level. A state read in a draw lambda
invalidates only the draw phase, so the comet re-issues draw commands at 60 fps without re-running
composition or layout. Unwrapping them one level up would recompose the whole ring every frame,
which on a screen that stays lit all night is the difference between a feature and a defect. The same
discipline applies to the burn-in drift, which uses `Modifier.offset { }` (layout phase) rather than
the `Dp` overload, so a one-pixel drift step doesn't recompose the screen — see
[Burn-in protection](#burn-in-protection).

The comet stops when nothing is flowing, or when the user has animations off system-wide
(`Settings.Global.ANIMATOR_DURATION_SCALE` — read, not assumed). The whole ring can also be switched
off in Settings, falling back to the plain numeric layout.

Four gauge styles, selectable:

| Gauge | Drawn as | Notes |
|---|---|---|
| **Gradient** (default) | Sweep-gradient arc | Hue shifts around the arc, so the sweep direction is visible even at a standstill |
| **Solid** | Flat single-colour arc | The quietest option |
| **Bars** | 50 discrete ticks | 50, not 30, so one tick is exactly 2% and the gauge stops disagreeing with the number inside it (see below). Butt caps, not round — round caps swell until the gaps close. Any non-zero charge lights at least one tick, so "nearly flat" and "no data" can't look the same |
| **Filled** | Interior flooded to the level, like a tank | The only non-stroke style, so the only one that lights interior pixels. Drawn at 30% alpha so the percentage on top stays legible, and labelled in Settings as the expensive one |

**On the 50 ticks.** 30 segments made each tick worth 3.33%, so the lit boundary could sit up to 1.67%
away from the level printed inside the ring, and the gauge would hold still through several percent of
charge before jumping a whole tick — decoration, not a readout. 50 divides 100 evenly, which halves the
worst case to 1% and makes a tick a whole number of percent. It is *not* 100: at 220 dp diameter and a
10 dp stroke the stroke centreline is only ~660 dp around, so 100 pitches leave each tick shorter than
the stroke is thick and the style collapses into a dotted-looking solid ring. 50 is where the geometry
runs out. Two constants follow from the count rather than being hand-tuned: the inter-tick gap is a
*share* of the pitch (`BAR_GAP_RATIO`, floored at 1.2° so it can't round away to a solid ring), and the
bar ring draws at `BAR_STROKE_SCALE` = 0.7× the stroke so a tick stays longer than it is thick. The
radius is deliberately unchanged, so switching styles doesn't move the gauge.

The other three are stroke-only for a reason: a filled disc lights every pixel inside the ring, an
arc lights a thin annulus, and on OLED that's a real power difference rather than a
micro-optimisation. The filled style gets its interior via a rectangular clip over a full circle
rather than a constructed `Path` — same circular-segment shape, but nothing allocated inside a draw
lambda that runs all night. The comet is drawn as discrete tapering dots rather than a stroked arc
with a gradient, because a sweep gradient is anchored to its shape's bounds and can't be rotated — a
moving gradient tail would mean rebuilding the brush every frame.

### The particle field

`ParticleField` gives each direction its own **shape**, because the two events aren't one event viewed
backwards:

| | Geometry | Why |
|---|---|---|
| Charging | A **cone**: apex at the charge port (bottom-centre — where the USB-C connector is on effectively every phone), opening out into a mouth that meets the gauge | One source, one destination. The gauge sits on the cone like a scoop on a wafer, and the widening reads as *being poured in* |
| Discharging | A **radial burst** out of the ring in every direction, thinning as it goes | A cell under load feeds the screen, the radios and the SoC at once. There's no single destination, and a stream running back down to the cable would depict current flowing *to the charger* |

It's a peripheral-vision readout of something the numbers already say, for a screen you glance at from
across a room — and because the cue is shape as well as colour, it survives a colour vision
deficiency. Density and speed both scale with measured current on the same `sqrt` curve as the ring, so
the field's density and its speed always agree about the rate. Toggleable in Settings.

**It's closed-form, not simulated.** The obvious implementation is a mutable list of particles
stepped once per frame. `AodParticles` instead makes every particle's position a pure function of one
animation phase and its own index, which buys three things: no per-frame allocation (nothing for the
GC to wake up for, all night), no accumulated floating-point drift (a stepped simulation looks subtly
different after eight hours), and testability on the JVM without rendering anything.

The scatter comes from a deterministic `fract(sin(i·12.9898 + salt) · 43758.5453)` hash rather than
`Random`. An unseeded random would reshuffle the entire field on every recomposition — a strobe, not
a flow — and a stored seed would be state. Particle 7 always gets lane 7. Computed in `Double`
because the same expression in `Float` loses enough precision in the multiply that adjacent indices
start correlating, which is visible as particles pairing up. Spawn times are evenly spaced *then*
jittered by half a slot: pure even spacing reads as a conveyor belt, pure noise clumps.

The cone's mouth is keyed to the **ring's radius**, not to a fraction of the journey length. A
fixed-angle wedge would be too wide on a tall phone and too narrow on a short one; keying it to the
gauge makes the cone terminate on the circle at every screen size. Its half-width scales linearly from
zero at the apex, and the sway scales with it rather than being constant — a mote just leaving the port
travels straight and only starts to meander once it has room to. Particles stop at the ring's outer
edge, not its centre, so they meet the gauge instead of landing on the percentage.

The burst clips each mote's reach against the canvas **along its own bearing** rather than against the
narrowest direction. A single global limit would shrink the whole cloud to whatever fits sideways,
wasting the tall empty space above and below the gauge that's the entire reason the layout sits
off-centre. Reach also varies per mote and the travel is eased out (fast off the ring, slowing as it
disperses): without both, every mote in a lap sits on the same expanding circle and the burst reads as
a pulsing ring — a shape the gauge itself already occupies.

**Honest cost:** while discharging, this animation is paid for by the very battery it's measuring.
It's a couple of dozen small circles per frame — cheap, but not free — which is why it has its own
switch, why it stops dead when nothing is flowing, and why the system animation preference is
respected rather than assumed. The alternative, a dead-still discharge view, reads as a frozen app;
that's a UX judgement, and the setting exists because it's the user's call, not ours.

### AOD styles

Six presets, selectable in Settings. They differ in properties that matter for a screen left lit
for hours, not merely in hue — hence a separate setting from the app's light/dark `ThemeMode`, which
does not apply here (the AOD is always dark).

| Style | Character | Why it exists |
|---|---|---|
| **Minimal** (default) | Neutral grey + teal accent on true black | Least opinionated, cheapest to display |
| **Amber** | Warm, deliberately low blue | Blue light suppresses melatonin — the nightstand choice, a physiological rationale rather than a stylistic one |
| **Mono** | High-contrast white | Accessibility: maximum legibility across a room or for low vision, at the honest cost of the highest power draw and burn-in risk of the six |
| **Nocturne** | Cool cyan at ~62% opacity | Lowest power; the pick for an all-night AOD. Hard to read in daylight |
| **Violet** | Violet into magenta, ~88% opacity | The one purely aesthetic entry. Dimmed because saturated blue-violet subpixels are the least efficient on OLED — blue emitters are the dimmest per unit of current and age fastest |
| **Ice** | Cold blue-white | Reads as "electrical", and the most legible tinted style in daylight. Also the most blue-heavy here, so the wrong pick at 3 a.m. — that trade-off is stated in Settings rather than buried |

Every palette sits on `Color.Black` (an off pixel on OLED) and applies its `dimAlpha` through a
single `palette.dim()` helper, so no call site can forget it. Each `primary` clears WCAG AA against
black at the AOD's text sizes *after* dimming.

### Burn-in protection

An OLED subpixel dims permanently as it's driven, so a pixel held bright for eight hours ages faster
than its neighbours and the difference stays visible afterwards. That gives exactly two levers — move
the bright thing, and drive it less hard — and `AodBurnInLevel` picks how much of each to spend:

| Level | Layout drift | Extra gauge motion | Brightness cycle |
| --- | --- | --- | --- |
| `OFF` | — | — | — |
| `STANDARD` (default) | ±8 dp, 2 axes | — | — |
| `STRONG` | ±14 dp, 2 axes | ±6 dp diagonal, own period | 100% → 75% → 100% over 8 min |

`OFF` is a real answer, not a token one: an LCD panel doesn't age this way, and some people find any
drift distracting.

**The drift is a Lissajous figure**, not a sweep. Periods of 90 s / 140 s / 55 s share no small common
factor, so the combined path takes hours to retrace and wear spreads over an *area*. A single-axis
sweep would smear a glyph into a bar — better than a static glyph, but it still leaves an edge, and the
edge is what you notice. The gauge gets that third period to itself because it's the only element that
draws a fixed bright arc in a fixed place, i.e. the most burn-in-shaped thing on the screen. Its extra
`offset` sits *before* `onGloballyPositioned`, so the centre it reports includes the motion and the
particle field keeps aiming at where the ring actually is.

**Two costs are deliberately engineered away.** Both were the reason a stronger level didn't exist
earlier:

- *The dimming isn't a `graphicsLayer` alpha.* A layer alpha below 1 forces Compose to render the
  subtree offscreen and composite it every frame, on a display that's lit for hours. It's folded into
  `AodPalette.dimAlpha` instead (`scaledBy`), which every lit element already routes through — one
  field, no plumbing, no layer. The opaque background isn't routed through `dim()`, so it stays fully
  black; dimming an OLED's *off* pixels isn't a thing. The two multipliers compose, so the result is
  clamped at an absolute `0.5` floor — Nocturne's 0.62 × 0.75 would be 0.46, readable in a dark room and
  genuinely not readable across one. A style the user has already chosen below that floor is left where
  it is; the clamp stops the *cycle* going further, it doesn't override a deliberate setting.
- *The brightness factor is quantised* to 3% steps and read through `derivedStateOf`, so the palette
  recomposes ~9 times per cycle instead of ~14,000. A 3% luminance step on a dim OLED is invisible;
  60 fps recomposition all night is not affordable. This is the entire reason the feature is cheap
  enough to ship.

The drift amplitudes are normalised to −1..1 in the animation and scaled at the point of use, so
switching level takes effect immediately rather than restarting a running animation from a new spec.
Every animation is created unconditionally (a composable hook can't be conditional) but only *read*
when the profile calls for it, and Compose invalidates only on values that are read — so `OFF`
genuinely costs nothing per frame rather than animating into a multiplication by zero. Drift stays
under 1 dp/s at the widest setting, which is asserted in tests rather than eyeballed.

The setting migrates in place from the boolean it used to be: an installation that explicitly turned
protection off keeps `OFF`, everything else lands on `STANDARD`, which is what the old `true` did. The
legacy key is read but never written again.

---

## Self-drain

Measured overhead is dominated by one thing: the sampling interval. So the interval adapts.

| State | Default interval | Wake lock |
|---|---|---|
| Plugged in | 1 s | Partial, 10-minute timeout, re-acquired while still plugged |
| On battery | 60 s | **None** |

**1 s while charging** is the window the whole app exists to measure, and the samples are paid for by
the charger: a 1 s curve resolves the CC-to-CV knee and the taper steps that a 2 s one smears, and the
wake lock is already held so the ticks actually happen.

**60 s on battery** — 60× the charging interval, and the asymmetry is the point. On battery every sample
is paid for by the thing being measured, which is the one cost this app has no excuse for. A 2 s idle
default was tried and reverted: the argument for it was that the *live readout* shouldn't lag, but the
readout doesn't use this loop at all. The AOD polls the sensor itself and projects between reads
(`AodRefreshRate`), and the dashboard is only on screen while the app is in the foreground. So the coarse
cadence costs resolution in the *logged* discharge curve and nothing the user can see — and a minute is
ample for a curve that takes hours. Both intervals are user-adjustable from 1 s to 5 minutes.

Two properties of the code are worth knowing before changing either default:

1. **No wake lock is ever taken on battery.** The loop only advances while the device is already awake,
   so the idle interval is a *ceiling*, not a promise — a dozing phone is never woken up to be measured.
   Anyone who raises the idle cadence is buying less than the number suggests, which is the safe
   direction for that surprise.
2. **Persistence is downsampled independently of sampling.** `ChargingSessionTracker` enforces a 2 s
   minimum and 60 s maximum gap between writes plus a significance test, so raising the sample rate does
   not multiply database writes.

Notification updates are throttled independently of sampling (5 s charging / 60 s idle), because
rebuilding and posting a notification is a Binder round-trip to the system UI and doing it once a
second would cost more than the sampling itself. Widget updates go through `WidgetUpdater`, which coalesces
and honours a user-configurable refresh floor (default 60 s, minimum 30 s).

Every wake lock is time-bounded. An unbounded lock that leaked past a crash would pin the CPU awake
indefinitely; the sampling loop simply re-acquires while still plugged in.

**Honest measurement caveat:** the figures quoted in the onboarding copy ("a fraction of a percent
per hour") are the design target from the sampling budget above, not a number measured on your
hardware. Actual on-device overhead has not been measured on physical hardware for this build — no
device or emulator was available in the build environment (see [Testing](#testing)). To measure it
yourself:

```bash
adb shell dumpsys batterystats --reset
# ... leave the device idle, unplugged, monitoring enabled, for a few hours ...
adb shell dumpsys batterystats | grep -A 20 "com.chargemeter.app"
```

Compare `Wake lock` durations and computed power against a control run with monitoring disabled.
Don't take the design target on faith; the whole point of this app is measuring instead of guessing.

---

## Permissions

Nothing is requested that a disabled feature doesn't need, and every request is preceded by a
plain-language reason at the point of use.

| Permission | When | Why |
|---|---|---|
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` | Manifest | Continuous sampling. `specialUse` is the correct subtype: no external device (`connectedDevice`), no sync (`dataSync`), no media. The required justification is declared as service metadata. |
| `POST_NOTIFICATIONS` | Runtime, API 33+ | The ongoing service notification and optional alerts. Denying it leaves monitoring working, minus alerts. |
| `WAKE_LOCK` | Manifest | Held only while plugged in, always with a timeout. Never on battery. |
| `RECEIVE_BOOT_COMPLETED` | Manifest | Restarts monitoring after reboot — only if the user had it enabled. |
| `SYSTEM_ALERT_WINDOW` | Special access, opt-in | The floating overlay, and — because it exempts the app from background-activity-launch restrictions — the better of the two routes for opening the AOD on charge. Off by default; the overlay setting refuses to turn on without the grant, so the UI can't show "on" while nothing is on screen. |
| `USE_FULL_SCREEN_INTENT` | Manifest; per-app grant on API 34+ | The fallback route for opening the AOD when a charger is connected, used only if the overlay permission isn't held. Never assumed — `canUseFullScreenIntent()` is checked, and the app reports `BLOCKED` rather than posting into the void. |
| `PACKAGE_USAGE_STATS` | Special access, opt-in | The optional per-app breakdown only. The app is fully functional without it. |
| `ACCESS_NETWORK_STATE` | Merged in from WorkManager | Not declared by this app. WorkManager reads connectivity state for its network constraints and registers a default network callback while building its constraint trackers, so stripping it with `tools:node="remove"` risks a `SecurityException` at init even though our only worker constraint is `requiresCharging`. Grants no network access. |
| — | — | **`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is deliberately not declared.** See below. |

**No `INTERNET` permission.** Deliberate and load-bearing. `ACCESS_NETWORK_STATE` in the merged manifest is a read-only connectivity check pulled in by a library and is not a way around that.

**No `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` either**, and that one is a deliberate trade of UX for a
clean Play policy position. Holding it would allow `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` — a
one-tap per-app dialog. But Play treats it as a restricted permission and limits it to apps that
genuinely *cannot function* without the exemption, and a battery monitor gets less accurate without it,
which is not the same claim. So both call sites (settings and onboarding) open
`ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, which requires no permission at all, and the copy tells
the user to find ChargeMeter in the list rather than dumping them on an unexplained system screen.
Reading the current state via `PowerManager.isIgnoringBatteryOptimizations()` needs no permission, so
the app can still show whether the exemption is held.

Onboarding is **one screen**. It was five paged ones, and the page count was the problem: a carousel
implies the steps are sequential and that the user is working through something mandatory, when in
fact the three requests are independent, all three are optional, and two of them are resolved in
system UI anyway. Paging that content bought a step indicator, a back/next/skip bar and four extra
taps to say nothing the rows don't. Now it's the pitch, three grant rows actionable in any order or
ignorable entirely, and one button out — which is also the more honest presentation, since the full
set of what the app wants is visible at once rather than revealed a page at a time.

Nothing gates the exit: the finish button is enabled from the first frame, and declining all three
leads to a working app with fewer alerts and occasional gaps in the history. The overlay and
usage-access grants are deliberately **absent** from onboarding — those features are off by default,
so asking for them up front would be asking for permissions a disabled feature doesn't need; they're
requested at their point of use in Settings and Insights instead.

---

## Privacy

- **No network access.** `INTERNET` is not declared. This is a stronger guarantee than a promise:
  the app cannot upload anything even if it wanted to.
- **No analytics, telemetry, crash reporting, ads or third-party SDKs.**
- **No accounts.** There is nothing to sign into.
- All data lives in the app's private storage. Uninstalling removes it.
- Backup rules include **only** DataStore settings. Charging history is deliberately excluded:
  it describes a different physical battery and would corrupt health estimates on a new device.
- Export writes CSV or JSON into `cacheDir/exports` and shares it through a `FileProvider` with a
  narrow path root, so a share target receives exactly one file and nothing else. The export
  directory is cleared before each write.
- The optional per-app section reports **screen time, not battery consumption**. Android exposes no
  per-app energy figure to third-party apps; presenting foreground time as "battery used by app"
  would be a lie, and the UI says so.

---

## OEM caveats hit during development

Documented as encountered, since the whole point of clean-room battery work is that the platform
contract and reality differ:

1. **`CURRENT_NOW` unit is not guaranteed.** Documented as microamps; some devices report
   milliamps. Handled by magnitude-based auto-detection plus a manual override.
2. **`CURRENT_NOW` sign is not guaranteed.** Some vendors report negative while charging. Handled by
   correlating against framework charge state, plus a manual override.
3. **`CURRENT_NOW` may be absent entirely.** Reliable support starts at API 28, and even above it a
   device may stub it out — returning `Integer.MIN_VALUE` or a constant. Unsupported reads return
   **null**, never 0, and the UI hides the affected cards instead of showing zeros or em-dashes.
4. **`CHARGE_COUNTER` is frequently missing or frozen.** Session energy therefore integrates current
   as its primary method and treats the counter delta as a cross-check.
5. **Design capacity has no public API.** `PowerProfile` reflection with a broad catch and a
   user-entered fallback. Every capacity-dependent figure degrades gracefully to null.
6. **`ENERGY_COUNTER` is nanowatt-hours and even less widely implemented** than the charge counter.
   It is **not read at all** in this build — watt-hours come from integrating V × I instead, which
   works on every device that reports current, rather than adding a code path that would be dead on
   most hardware. Noted here so the omission is a decision rather than an oversight.
7. **Aggressive OEM background management** can pause monitoring regardless of a foreground service.
   Stale open sessions are detected and closed by the maintenance worker and on the next session
   open — never in `onDestroy`, which may run while the process is already being torn down and a
   suspending database write cannot be relied on to complete.
8. **Some OEM fast-boot implementations** send `QUICKBOOT_POWERON` instead of `BOOT_COMPLETED`; both
   plus `LOCKED_BOOT_COMPLETED` are handled.
9. **Overlays are hidden over system settings and permission dialogs.** Platform anti-tapjacking
   behaviour, by design, not a bug.
10. **A denied `queryUsageStats` returns an empty list, not an error.** So the grant is checked via
    `AppOpsManager` rather than inferred from results — otherwise "permission denied" and "you used
    no apps" are indistinguishable.
11. **API 37 deprecated the `unsafeCheckOp*` family again**, after API 29 introduced them as the
    replacement for `checkOp*`. `checkOpNoThrow(String, int, String)` is the current form and has
    been present since API 19.
12. **XML comments cannot contain `--`.** The manifest's prose avoids the em-dashes used elsewhere in
    the codebase; a double hyphen there is a hard parse failure in the manifest merger with a
    thoroughly unhelpful error message.

---

## Testing

### Unit tests — 220, all passing

```bash
./gradlew :app:testDebugUnitTest
```

| Suite | Tests | Covers |
|---|---|---|
| `CurrentNormalizerTest` | 16 | Unit detection, sign detection, vote margins, noise exclusion, overrides, unusable input |
| `EnergyAccumulatorTest` | 15 | Trapezoidal exactness, taper accuracy vs rectangular, gap guard, time-weighted averages, peaks, reset |
| `BatteryEstimatorTest` | 30 | ETAs both directions, capacity extrapolation, health clamps, charging speed, derived power |
| `AodMotionTest` | 31 | Ring orbit-speed monotonicity and clamping, unreported/non-finite current fallback, fill clamping, tail falloff, segment count floor and ceiling, bar geometry (one tick is a whole percent, the boundary never sits more than half a tick from the true level anywhere in 2..100, every tick keeps a positive sweep after its gap, the gap floor, the stroke scale inside `(0, 1]`), flow-direction resolution in both directions, animation gating |
| `AodParticlesTest` | 31 | Hash determinism/range/decorrelation, density and speed monotonicity and clamping, spawn distribution, phase wrapping, alpha envelope bounds, cone apex/wedge bounds and monotonic widening, burst bearing coverage with no empty wedge, eased outward travel, per-mote reach variance, degenerate geometry |
| `AodBurnInTest` | 16 | Profile monotonicity across levels, off means genuinely inert, non-harmonic drift periods, drift speed under 1 dp/s, brightness floor legibility, quantisation bounds/grid/monotonicity/step count, palette scaling floor across all six styles |
| `AodLevelPrecisionTest` | 5 | Decimal counts, no option finer than the projection can justify or coarser than the coulomb-counter path is for, declaration order matching the rendered radio group, the 10x digit-rate gap that justifies the setting existing |
| `AodRefreshRateTest` | 11 | Cadence values, ordering, the data source's polling floor, metric-column derivation and its 2 s cap, projection tick faster than the sample rate but never faster than a frame, `ECONOMY` opting out |
| `LevelExtrapolatorTest` | 27 | `I·Δt` arithmetic against hand-computed values, direction taken from the charge state and not the sign, band containment in both directions, the flat 100% case, forward-only holding when a stalled gauge refreshes behind the projection, monotonicity across a whole simulated band, band-change and reversal resets, the 30 s and 0.6% ceilings, negative elapsed time, and every unusable-input guard (no anchor, non-finite, sub-noise current, zero capacity) |
| `AodLauncherTest` | 8 | The BAL routing table, overlay grant preferred over the notification fallback, `BLOCKED` reported rather than swallowed, the API 29 boundary, monotonicity of the route under an added grant |
| `PreciseLevelTest` | 30 | The never-contradict-the-status-bar invariant across every level/counter pair, band entry direction, mid-band reversal, re-anchoring on percent crossings, stalled-counter stability, anchor loss on missing inputs, full-battery and out-of-range clamping, no `.00` padding, locale-aware formatting, the third decimal as a real digit rather than padding, rounding at three places, decimals clamped at both ends, precision never changing the integer displayed, and quantisation for recomposition (ticks that format alike collapse to an identical `Float` while a tick that moves a digit does not, agreement with `formatLevel` rather than truncation, never carrying a level over its own integer, resolution clamped at both ends, null/NaN/infinity passthrough) |

The recurring theme in the assertions is that **"no answer" is a valid and preferred answer**. Every
estimate has prerequisites, and returning null when they're absent is what keeps the UI from showing
a confident number assembled out of noise.

### Instrumentation tests — build clean, not executed

```bash
./gradlew :app:connectedDebugAndroidTest
```

| Suite | Tests | Covers |
|---|---|---|
| `ChargeMeterDaoTest` | 29 | Open-session convention, cascade deletes, retention cutoff boundaries, downsampling keep-lists, FK enforcement, ISO-date ordering |
| `MonitoringServiceTest` | 5 | Startup + Hilt injection, foreground promotion, notification identity and stop action, start idempotency, teardown |

**These have not been executed.** `./gradlew :app:assembleDebugAndroidTest` succeeds, so they
compile and package, but the build environment has no attached device and no KVM (`/dev/kvm` absent,
`modprobe kvm_amd` denied), so no emulator can run. Run them on real hardware before trusting them.

Sampling cadence and wake-lock behaviour are deliberately **not** asserted in the service test: both
depend on the physical charge state of the test device, which a test can't control, so pinning them
would produce a suite that passes on a plugged-in emulator and fails on a laptop on battery. That
arithmetic is unit-tested instead, where the inputs can be dictated.

---

## Not implemented

Stated plainly rather than left for you to discover:

- **Google Play Billing / Pro tier.** Spec'd as optional and not requested; no billing code exists.
- **Measured self-drain figures.** The sampling budget is documented above and the measurement
  procedure is given, but no numbers from physical hardware are in this README because none were
  taken. See [Self-drain](#self-drain).
- **Instrumentation test execution.** See [Testing](#testing).
- **Translations.** All strings are externalized in `res/values/strings.xml` and the app is
  `supportsRtl="true"`, but only English (`values/`) is shipped. Adding a locale is a
  `values-xx/strings.xml` drop-in with no code changes.
