# Changelog

All notable changes to ChargeMeter.

Format loosely follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versioning is
[SemVer](https://semver.org/spec/v2.0.0.html).

**Versioning rule.** A big change — a new feature, a new screen, a rewritten pipeline — takes the
**minor** number. A small change — a bug fix, a default, a copy edit, build plumbing — takes the
**patch** number. `versionCode` increments by one on every entry regardless, because Android requires
it to be monotonic and never reused.

**Why this is still `0.x`.** Nothing has been published. The release [APK](docs/GLOSSARY.md#apk) is unsigned (no [keystore](docs/GLOSSARY.md#keystore)
exists yet), and self-drain has not been measured
on hardware — so calling it `1.0.0` would claim a stable, shipped release that does not exist. `1.0.0`
is reserved for the first signed build that goes to Play; see [Known gaps](#known-gaps) for what stands
in the way. The original rationale also listed unexecuted instrumentation tests; that part was superseded by the 24–25 November Pixel runs (35 tests pass in 0.15.2).

Dates appear only where one is actually known. The earlier entries are pre-release milestones from a
continuous development run, never published, so there is no ship date to record and inventing one
would be fiction.

Reasoning for most decisions here lives in the retained [technical guide](docs/TECHNICAL-GUIDE.md); this file records *what* changed
and *when*, and links out for *why*.

---

## Repository preparation — 2026-11-27 (no app version change)

- Prepare a self-contained GitHub README, portable setup, contribution guide, MIT project license,
  third-party notices and resolved runtime inventory. Preserve the complete previous README in
  `docs/TECHNICAL-GUIDE.md` and bundle referenced glossary definitions locally.
- Add nine real Pixel 4 screenshots covering four AOD palette/gauge combinations, two dashboard
  palettes and three settings views; restore original phone preferences after capture.
- Recheck existing offline build/test/lint tasks: 284 unit tests pass; lint zero errors,
  48 warnings and one hint; debug, unsigned release and instrumentation packages build.
- Prepare release notes and a user-managed GitHub handoff. No app logic, dependency, signing or
  app-ID change; no assistant staging, commit, push, tag or publication.

## [0.15.2] — 2026-11-25 · `versionCode 23`

- Keep automatic current units in Android's documented microamps. Small readings while charging
  no longer trigger a sticky milliamp classification and 1,000× inflation. Explicit unit and sign
  overrides remain available; existing settings and historical measurements are preserved.
- Hide the dashboard's live session card immediately when monitoring is disabled, even before
  asynchronous tracker cleanup finishes.
- Add near-idle/current-unit regression cases and an Android test of the dashboard stop race.
- Reuse Udyam review ticket #190 for these approved corrections and Pixel verification.
- Verified 284 JVM tests, 35 Android tests on Pixel 4/API 33, lint with zero errors, and debug/unsigned
  release builds. In-place Pixel update and interactive current/AOD/stop-card checks passed.
  Historical incorrectly scaled records are preserved, not silently rewritten.

### Device verification follow-up — 2026-11-24 (0.15.1)

- Installed the debug build fresh on Pixel 4 / Android 13 and ran the Android tests.
- Corrected test-only service startup (no binder expected) and per-test DataStore/database cleanup.
- All 34 instrumentation tests passed. No production-code change or version bump for this test-only
  correction. Interactive acceptance is recorded separately in the review task.

## [0.15.1] — 2026-11-23 · `versionCode 22`

- Serialize [session](docs/GLOSSARY.md#session) mutations and stop sampling before finalizing an explicit stop. Reset tracking
  for a service restart. Close abandoned records at their last sample and start a new observed
  segment rather than assuming the cable remained connected during an interruption. This supersedes
  the adoption behavior described in 0.14.0; no automatic screen restart is introduced.
- Track current and power coverage separately. Missing readings or gaps beyond two minutes prevent
  partial integrals being presented as full totals or used for capacity estimates. A charge-counter
  delta can supply mAh, never missing Wh. Retain user-selected polling intervals.
- Attribute completed charges to their completion date, including overnight charges. Calculate drain
  from adjacent original samples, and backfill [retained](docs/GLOSSARY.md#retained-message) daily summaries after delayed maintenance.
- Serialize exports, use unique filenames and [atomic](docs/GLOSSARY.md#atomic-replacement) publication, preserve recent shared files, and
  clean up exports older than seven days only after a successful write.
- Check notification permission explicitly and handle revocation. Guard special-use foreground types
  at [API](docs/GLOSSARY.md#api) 34 and runtime notification prompts at API 33 without raising the minimum Android version.
- Make `gradlew` executable and label debug APK copies `-debug.apk`. Preserve the unsigned release
  suffix and app identities. Expand the learning guide and add a debug/release comparison table.
- Add [regression](docs/GLOSSARY.md#regression-test) coverage for service restarts, energy gaps, overnight/daylight-saving boundaries,
  screen-state pairing, and export concurrency/failure. Verification results are retained in the [technical guide](docs/TECHNICAL-GUIDE.md).

---

## [0.15.0] — 2026-08-15 · `versionCode 21`

### Always-on display

- **"Open on app launch" (`aodLaunchOnOpen`, default off).** A backup route to the [always-on](docs/GLOSSARY.md#aod)
  display for devices whose background management blocks the automatic launch. With it on, opening
  the app goes straight to the readout, on top of the dashboard; long-press exits back to the app.
  Paired with a phone automation that opens the app when the charger connects (e.g. Samsung Modes
  and Routines), it gives a launch that always works — a user-initiated foreground start is exempt
  from the background-activity-launch rules that make the automatic route unreliable on some OEMs,
  Samsung especially. Fires once, on a cold start only, so it never loops or fights a rotation.

  Why a backup was needed: the automatic launch depends on the overlay grant (the direct,
  screen-on-capable route), the "Open automatically" toggle, and a running monitoring service — all
  off by default, and even with all three set, aggressive OEM background limits can still refuse the
  start. This path needs none of that.

---

## [0.14.0] — 2026-08-15 · `versionCode 20`

A code-review remediation pass: ~30 findings from a two-pass review, fixed at root cause. Test
count rose from 231 to 267. Grouped by what breaks if they are left alone.

(Numbered a minor rather than a patch by explicit request, despite being fix-only — a deviation
from the versioning rule above, recorded here rather than silently.)

### Fixed — correctness

- **Energy integration is now signed.** `EnergyAccumulator` took the magnitude of current, so a
  stretch of net *discharge* while plugged (weak charger under load) was added to "energy
  delivered". It now integrates the signed value, so a drain interval subtracts — matching the
  coulomb-counter delta the tracker prefers. Peaks and averages stay magnitude-based.
- **Adopted sessions no longer produce a halved health estimate.** When the service restarted
  mid-charge it adopted the open row (correct `startPct`) but reset the energy integral, so a
  partial integral was divided by the full percentage span. The integral is now flagged incomplete
  on adoption and only feeds the health estimate when the counter can supply a full-span delta
  instead; otherwise no energy/health is recorded rather than a wrong one.
- **Current sign-detection now fires on milliamp devices.** The sign-vote magnitude gate compared a
  microamp threshold against the raw pre-conversion value, so inverted-gauge mA phones never voted
  and showed negative current while charging. The gate is now unit-correct.
- **Unit detection no longer flips mid-session.** It committed on the first non-zero sample and
  could flip on a single idle reading (injecting a 1000× step). It now accumulates evidence from
  informative (higher-magnitude / charging) samples before latching, and stays latched.
- **Usage stats stop double-counting.** A rolling 24 h window over midnight-aligned [buckets](docs/GLOSSARY.md#kanban) summed
  each straddling bucket's full total; foreground time is now computed from in-window usage events.
- **`BatteryEstimator` capacity-span** KDoc corrected to match the real 20-point minimum.

### Fixed — battery drain

- **The charging wake [lock](docs/GLOSSARY.md#mutex-and-lock) is renewed before it expires.** It was acquired with a 10-minute bound
  and only re-acquired once already lapsed — but the sampling loop that would notice only advances
  while awake, so overnight the lock could expire, the device doze, and the charge curve be lost.
  It now re-arms at half-life while plugged, so it can never outrun its own keep-alive.
- **The always-on display idles the UI thread again.** `rememberInfiniteTransition` runs a
  per-frame loop for as long as it is composed, not only when read, so burn-in/ring/particles OFF
  still woke the thread ~60×/s all night. Each transition is now composed only when its feature is
  active.
- **The bar/comet no longer restart on current jitter.** Feeding a jitter-derived `tween` period
  into `infiniteRepeatable` restarted the animation from zero ~twice a second; replaced with a
  rotation accumulator whose *rate* tracks current without ever resetting the phase.
- **[Calibration](docs/GLOSSARY.md#calibration) votes survive a service restart.** `refreshCalibration` rebuilt the normaliser on
  every start, discarding learned unit/sign inference; an unchanged re-apply is now a no-op.
- **Widget refresh honours the user's interval** instead of the hardcoded 60 s, and the throttle no
  longer fires a Binder round-trip per sample.

### Fixed — data integrity

- **Maintenance can no longer permanently brick itself.** `deleteForSessionExcept` bound one [SQLite](docs/GLOSSARY.md#sqlite)
  variable per kept id and blew the 999-var limit on long sessions, failing every subsequent run;
  deletion is now chunked.
- **The live session is no longer force-closed.** The 24 h stale-session sweep (which runs while
  charging) judged staleness by start time alone, zeroing an in-progress multi-day charge.
  Staleness now keys on the newest sample, so a session still receiving data is never closed.
- **Discharge-rate rollup excludes charging samples** — flat-while-charging pairs were dragging the
  screen-on drain rate toward zero.
- **Export streams to disk** instead of holding the table plus three serialized copies in memory.

### Fixed — UI / UX

- **Notification ID collision (1007).** The overlay service and the AOD launcher shared an id, so
  opening the readout cancelled the overlay's foreground notification; the overlay id moved into the
  shared [registry](docs/GLOSSARY.md#registry) (1008).
- **Foreground-start-from-background** (`ACTION_POWER_CONNECTED` on API 31+) no longer fails
  silently — a tap-to-start notification is offered when the platform refuses the automatic start.
- **Concurrency:** the dashboard's live-session read is now torn-read-safe (`EnergyAccumulator`
  synchronised, tracker fields volatile).
- **Permission flows:** the full-screen-intent button no longer appears when the real blocker is
  disabled notifications; a permanently-denied notification permission now routes to system
  settings; the duplicate overlay-grant button is deduplicated; the design-capacity field no longer
  wipes the override on an empty Save; Settings shows a loading state instead of a blank screen.
- **System bars follow the theme** — they were left with stale icon appearance after an in-app or
  OS dark-mode switch.
- **History delete** can no longer double-pop past the History screen; the graph widget renders
  real data; the overlay panel can no longer be dragged off-screen and lost; several per-frame
  reductions were hoisted out of draw scopes.
- **Bar ring label** corrected from "30 separate ticks" to **50** — the renderer was raised to 50
  segments but the Settings label was never updated.

### Known — deliberately not addressed

- **The project is still not under version control.** Recommended before the next change.

---

## [0.13.0] — 2026-08-15 · `versionCode 19`

Two behaviour gaps against the reference nightstand apps, both found by decompiling one
(AmpereFlow 2.1.0) and reading what it actually does rather than guessing.

### Always-on display

- **Screen-off is now an auto-launch trigger.** The plug-in trigger alone missed the moment the
  readout is actually wanted: plugging in while *using* the phone correctly does nothing dramatic
  (the full-screen-intent route degrades to a heads-up by design), and then nothing ever fired when
  the phone was put down and the screen went dark. The reference implementation launches from its
  foreground service on `ACTION_SCREEN_OFF` while charging; the monitoring service now does the
  same, through the existing `AodLauncher` routes. The decision is a pure function
  (`AodAutoTrigger`) with its own tests. `ACTION_SCREEN_OFF` cannot be declared in the manifest, so
  the trigger lives exactly as long as monitoring does — the same contract the reference apps have.
- **The readout closes itself on unlock.** `ACTION_USER_PRESENT` finishes the activity: a
  showWhenLocked screen that survives the unlock leaves the user on a nightstand clock instead of
  their launcher. Fires only on keyguard dismissal, so opening the readout by hand while unlocked
  is unaffected.
- **The readout gets its own task** (`taskAffinity`). singleTask alone rooted it in the app's main
  task, so a background launch dragged the whole stack forward — dismissing the readout over the
  lock screen could expose the dashboard. Also how the reference app ships it.
- **A readout already on screen suppresses the screen-off relaunch** (`AlwaysOnActivity.isShowing`):
  the display blinking off under an open readout is not a fresh reason to post a launch
  notification.

### Percentage smoothness

- **`LevelExtrapolator` gained a learned-rate glide.** The decompile found the reference app's
  "super smooth" decimals are not measurement at all: it times the gap between OS integer steps and
  walks +0.01% at that rate, asymptotically braking near `.99` — no coulomb counter in the display
  path whatsoever. Our measured pipeline was more honest but visibly worse on stalling gauges: the
  current integral gives up 30 s / 0.6% past a reading, so on hardware that refreshes
  `CHARGE_COUNTER` every 10–30 s the decimals crawled, froze, then jumped. The glide now takes over
  where the integral runs out: time-based motion at the observed ms-per-percent (bootstrap 60 s/%,
  clamped to 10 s–30 min per percent), braked exponentially below the band ceiling. Measured motion
  still wins whenever it is ahead — the reading follows `max(physics, glide)` under the existing
  monotonic hold, so the switchover can never step backwards, and the integer still only ever
  changes because the OS said so.
- **Devices with no coulomb counter now show decimals too, while charging.** The old contract
  (null anchor → integer only) was honest but strictly worse than the reference for the user
  staring at the screen; such devices now glide from `x.00` at the learned rate. Discharge is
  unchanged: no anchor, no invented downward motion.

### Fixed

- **Notification id collision (1007).** `OverlayService` privately picked 1007 for its
  foreground-service notification; `NotificationIds.AOD_LAUNCH` later took the same value, and the
  AOD's launch-notification cleanup cancelled the overlay's notification every time the readout
  opened. The overlay id now lives in `NotificationIds` (1008) with the [rest](docs/GLOSSARY.md#rest) — the registry whose
  entire point is that ids cannot collide privately.

---

## [0.12.3] — 2026-08-12 · `versionCode 18`

### Build tooling

- Every `assemble` now drops a version-stamped copy of the APK in the [repo](docs/GLOSSARY.md#repository) root, so the [artifact](docs/GLOSSARY.md#artifact) to
  [sideload](docs/GLOSSARY.md#sideloading) is `ChargeMeter-v<version>.apk` and never a hunt through `app/build/outputs/apk/…` followed by
  a rename. Release builds get a `-release-unsigned` suffix — labelled, because an unsigned APK that
  looks like the shippable one is a trap.
- `versionName` and the stamped filename now come from a single `appVersionName` in
  `app/build.gradle.kts`, so they cannot drift.
- Not a [Gradle](docs/GLOSSARY.md#gradle) `Copy` task, deliberately: `Copy` with `into(rootDir)` declares the entire project
  directory as an output, which overlaps AGP's own task locations and fails Gradle's
  implicit-dependency validation. The replacement declares the single destination file, and is marked
  never-up-to-date because the destination lives outside `build/` where Gradle cannot see it being
  deleted by hand.

### Documentation

- This changelog. Reversals are kept in rather than tidied away — a changelog that hides its own
  mistakes is marketing.

---

## [0.12.2] — 2026-08-12 · `versionCode 17`

### Performance

- **Projected level is now quantised to the displayed resolution before it reaches state**
  (`quantiseLevel`). `produceState` holds a `mutableStateOf` with `structuralEqualityPolicy()`, so
  writing an *equal* value does not invalidate — but a continuous projection produced a different
  `Float` on all ten of its ticks per second even when nine formatted to the identical string.
  Unquantised, the fast cadence bought ten text re-measures per second to redraw the same glyphs.
  Rounds rather than truncates so it agrees with `formatLevel`, in double precision, and cannot carry
  `x.99` over to `x + 1`.

### Fixed

- `precision` is now a `produceState` key in `LevelReadout`. Without it, changing the decimal setting
  while the always-on display was open left the readout formatting a value rounded to the *old*
  resolution — a third decimal frozen on whatever the second one rounded to until the next sample.

### Tests

- 214 → **220**: quantisation gets ticks that format alike collapsing to an identical `Float` while a
  tick that moves a digit does not, agreement with `formatLevel` rather than truncation, never carrying a
  level over its own integer, resolution clamped at both ends, and null/NaN/infinity passthrough.

---

## [0.12.1] — 2026-08-12 · `versionCode 16`

Defaults only; no new behaviour.

### Changed

- **Charging sample interval: 2 s → 1 s.** This is the window the app exists to measure, the samples are
  paid for by the charger, and the wake lock is already held so the ticks actually happen. A 1 s curve
  resolves the CC-to-CV knee and the taper steps that a 2 s one smears.
- **On-battery sample interval: 60 s → 2 s → back to 60 s.** The 2 s step is recorded rather than quietly
  erased, because the reasoning matters: it was raised so the *live readout* would stop lagging, and that
  turned out to be the wrong lever. The readout does not use the monitoring loop at all — the always-on
  display polls the sensor itself and projects between reads, and the dashboard is only on screen while
  the app is in the foreground. So the coarse cadence costs resolution in the *logged* discharge curve and
  nothing the user can see, while on battery every sample is paid for by the thing being measured.
  Reverted to 60 s. Both intervals remain user-adjustable from 1 s to 5 minutes.
- **Default percentage precision: three decimals → two.**
- Refresh-rate setting copy rewritten to describe what it actually controls (this screen's own sensor
  poll, the metric-column rate derived from it, and `ECONOMY` as an opt-out of projection) instead of
  implying that the two faster options differ visibly at two decimals. They do not: at 2 A into a
  5000 mAh cell a hundredth of a percent takes ~0.9 s to accumulate, so both show roughly one change a
  second regardless of tick rate.

---

## [0.12.0] — 2026-08-12 · `versionCode 15`

### Changed

- **Bar gauge: 30 ticks → 50.** At 30, each tick was worth 3.33%, so the lit boundary could sit up to
  1.67% away from the number printed inside the ring and the gauge would hold still through several
  percent of charge before jumping a whole tick. 50 divides 100 evenly — one tick is exactly 2% — which
  halves the worst-case disagreement to 1%. Deliberately **not** 100: at 220 dp diameter with a 10 dp
  stroke, 100 pitches leave each tick shorter than the stroke is thick and the style collapses into a
  dotted-looking solid ring. The inter-tick gap is now a *share* of the pitch rather than a fixed angle
  (floored so it cannot round away to a solid ring), and bars draw at 0.7× the stroke so a tick stays
  longer than it is thick. The radius is unchanged, so switching styles does not move the gauge.

### Tests

- 209 → **214**: a tick is a whole number of percent; the boundary never sits more than half a tick from
  the true level anywhere in 2..100; every tick keeps a positive sweep after its gap; the gap floor; the
  stroke scale inside `(0, 1]`.

---

## [0.11.1] — 2026-08-12 · `versionCode 14`

### Removed

- **`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.** Google Play treats it as a restricted permission limited to
  apps whose core function is genuinely impossible without the exemption. A battery monitor loses sampling
  *accuracy* without it, which is a different claim, so declaring it invited a policy rejection in exchange
  for a convenience. Both call sites now open `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (the system
  list), which needs no permission at all; `PowerManager.isIgnoringBatteryOptimizations()` also needs none,
  so the app can still tell the user whether the exemption is held.

### Documented

- `ACCESS_NETWORK_STATE` appears in the merged manifest, contributed by WorkManager, and is deliberately
  *not* stripped with `tools:node="remove"`: WorkManager registers a default network callback while
  building its constraint trackers regardless of whether any worker uses a network constraint, and that
  call throws `SecurityException` without the permission. It grants no network access; `INTERNET` remains
  absent, so the app is physically unable to transmit anything.
- Merged release [permissions](docs/GLOSSARY.md#permissions) are now exactly: `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_SPECIAL_USE`, `PACKAGE_USAGE_STATS`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`,
  `SYSTEM_ALERT_WINDOW`, `USE_FULL_SCREEN_INTENT`, `WAKE_LOCK`.

---

## [0.11.0] — 2026-08-12 · `versionCode 13`

### Added

- **Percentage decimals** as a user setting (`AodLevelPrecision`): two or three. Resolution is a separate
  knob from cadence and it is the one that governs digit rate — at 2 A into a 5000 mAh cell the level
  climbs ~0.011%/s, so a second decimal changes about once a second and a third about ten times a second,
  however fast the projection ticks. No fourth decimal: 0.0001% of a 5000 mAh pack is ~5 µAh, below both
  the projection's error and anything the fuel gauge could corroborate.

### Tests

- 198 → **209**: decimal counts, no option finer than the projection can justify or coarser than the
  coulomb-counter path is for, declaration order matching the rendered radio group, the 10× digit-rate
  gap, and the third decimal as a real digit rather than padding.

---

## [0.10.0] — 2026-08-12 · `versionCode 12`

### Changed

- **Onboarding: five paged screens collapsed to one.** The page count was the problem — three of the five
  existed only to explain a permission the user could grant from the same place they read about it. Now
  one scrolling screen with an "Optional setup" section (three rows, each with its own action button that
  flips to a "done" state) plus a non-scrolling finish button that is always reachable.
- Battery-optimisation copy rewritten to describe the system list, since that is where the button goes.

### Fixed

- Avoided a latent `%`-in-strings bug while rewriting: the old notification copy contained `85%%`, which
  `getString(id)` (no formatting applied) renders literally as `85%%`. The replacement copy avoids `%`
  entirely rather than reproducing the escape.

---

## [0.9.1] — unreleased pre-release milestone · `versionCode 11`

### Fixed

- **Auto-open did not work** where a competing app's did. `AodLauncher` now routes through the overlay
  permission when granted (the reliable path) and falls back to a full-screen-intent notification
  otherwise, which is one of the few documented exemptions from the background-activity-launch block. The
  API 34+ per-app full-screen-intent grant is checked rather than assumed, and the resolved route is
  reported to the user instead of failing silently.

---

## [0.9.0] — unreleased pre-release milestone · `versionCode 10`

### Added

- **`LevelExtrapolator` — the fix that actually made the percentage smooth.** Polling faster never could:
  many fuel gauges refresh `CHARGE_COUNTER` only every 10–30 s, so faster reads return the *same number*
  repeatedly and the decimals sit frozen and then jump. This is dead reckoning instead — projected forward
  from the last real reading using measured current and capacity, monotonic, never crossing the next
  integer, and refusing to project at all under 5 mA because that is noise around zero rather than a rate.
- The projection ticker lives in a **`LevelReadout` composable of its own**, so a tick invalidates one
  text node instead of recomposing clock, gauge, four [metric](docs/GLOSSARY.md#metric) columns, and particle field at 10 Hz.
  Emitting it through the UI state would have made the smooth readout cost more power than the rest of
  the screen combined.

---

## [0.8.0] — unreleased pre-release milestone · `versionCode 9`

### Added

- **Refresh-rate setting** (`AodRefreshRate`), applying to both charging and discharging: sensor poll at
  500 ms / 1 s / 2 s, with the projection ticking at 100 ms / 250 ms / never.

### Changed

- Metric columns are throttled to half the sensor rate and fed a **held-back real past [snapshot](docs/GLOSSARY.md#snapshot)**, never
  a blended or smoothed one, gated on the reading's own timestamp rather than a wall clock so the cadence
  is a property of the data and cannot drift with recomposition.
- The always-on readout samples from its own poller rather than the monitoring service's `latest`, which
  is written only by a service this screen does not start and the user may have switched off entirely —
  in which case the display would have confidently shown `0%` forever.

---

## [0.7.0] — unreleased pre-release milestone · `versionCode 8`

### Added

- **Direction-specific particle shapes.** Charging draws a diverging cone from the charge [port](docs/GLOSSARY.md#port) up toward
  the ring; discharging emits radially outward from the ring in all directions. The two events are not one
  event viewed backwards, so they do not share a shape.

---

## [0.6.1] — unreleased pre-release milestone · `versionCode 7`

### Fixed

- **"Charging for XX secs" restarted every time the always-on display was opened.** It was a per-screen
  timer. It now reads the open `ChargingSessionEntity`, so it belongs to the *charge cycle*: it starts
  when the cable goes in and resets only on disconnect. Falls back to "since this screen first saw a
  charger" only where monitoring is off and there is no session to read.

---

## [0.6.0] — unreleased pre-release milestone · `versionCode 6`

### Fixed

- **The ring showed 75% while the status bar showed 80%.** The old formula divided charge counter by
  *design* capacity, so an aged cell holding 4300 mAh against a 5000 mAh rating read as 86% under a status
  bar showing 100%. Replaced with `LevelInterpolator`, which anchors to the OS integer and interpolates
  *within* the percent band, capped below the next integer, and tracks band entry direction so a band
  entered while discharging starts at its top rather than its bottom. The invariant — the displayed value
  never leaves `[levelPct, levelPct + 1)` — is asserted across every level/counter pair in the test suite.

---

## [0.5.0] — unreleased pre-release milestone · `versionCode 5`

### Added

- **Burn-in protection with selectable strength**, replacing the boolean it used to be. Every level above
  off translates the whole stage on a multi-minute Lissajous cycle; the strong level adds a wider drift, a
  third period applied to the gauge alone (a fixed bright arc is exactly the shape that marks a panel),
  and a slow brightness cycle down to 75%. Migrates in place: an installation that explicitly turned
  protection off keeps `OFF`, everything else lands on the equivalent of the old `true`.
- The dimming is folded into the palette rather than applied as a `graphicsLayer` alpha (which would force
  an offscreen composite every frame, all night) and quantised to 3% steps behind `derivedStateOf`, so the
  palette recomposes ~9 times per cycle instead of ~14,000.

---

## [0.4.0] — unreleased pre-release milestone · `versionCode 4`

### Added

- **Charge/discharge parity.** Every animation on the always-on display is now direction-aware
  (`FlowDirection`) and runs in both states: one way while charge flows in, the other way while it flows
  out, and stopped dead when nothing meaningful is moving — including a full battery on a charger, because
  a comet still circling a completed ring is a lie about what the hardware is doing.

---

## [0.3.0] — unreleased pre-release milestone · `versionCode 3`

The always-on layout overhaul.

### Added

- **Four-column metric readout** below the gauge — voltage, current, power, temperature — pipe-separated.
  All four columns are always present, showing `—` where the device does not report that quantity: hiding
  the missing ones would move the remaining columns, and the em dash says something true, namely *this
  phone cannot measure that*.
- **Particle field** (`ParticleField`) flowing from the charge port toward the ring, with its own on/off
  switch because on battery the motion is paid for by the thing being measured.
- **Four gauge styles** — gradient (default), solid, bars, filled — and **four colour themes**. Three
  styles are stroke-only on purpose: a filled disc lights every pixel inside the ring, and on OLED that is
  a real power difference, so the filled style is labelled in Settings as the expensive one.
- Battery percentage shown to two decimals, sourced from the coulomb counter rather than invented.

### Changed

- **24-hour clock moved into the upper third**, leaving the lower screen to the particle field.
- Removed the "tap and hold anywhere to edit" hint line. It is a display you look at, not a screen you
  operate.

---

## [0.2.0] — unreleased pre-release milestone · `versionCode 2`

### Added

- **Charging ring** (`ChargingRing`): a progress arc for the battery level with an orbiting comet
  highlight whose lap time encodes the measured current, so the animation is a readout rather than
  decoration. Square-root mapped, because a linear map bunches every real trickle-charge rate into the
  slowest few percent of the range. The comet is drawn as discrete tapering dots rather than a stroked arc
  with a gradient, because a sweep gradient is anchored to its shape's bounds and cannot be rotated.
- Selectable ring colour themes.

---

## [0.1.0] — unreleased pre-release milestone · `versionCode 1`

The first working build, from the original spec.

### Added

- **Battery math**, which the spec named as the priority over feature count:
  - `CurrentNormalizer` — resolves the sign convention and unit scale per device, because OEMs disagree on
    both and a wrong sign turns charging into discharging.
  - `EnergyAccumulator` — integrates power over time for real Wh, rather than multiplying a spot reading.
  - `DesignCapacityProvider` — reads the design capacity where exposed and degrades honestly where not.
  - `BatteryEstimator` — ETAs, health, and charge/discharge rates.
- **Monitoring foreground service** (`specialUse`, with an explicit justification in the manifest),
  adaptive sampling interval, and a wake lock held *only* while charging, always with a timeout.
- **Session logging** to Room, with independent downsampling (significance test plus a 2 s floor and 60 s
  ceiling between rows) so sample rate and write rate are decoupled.
- **History and per-session detail** with graphs.
- **Five home-screen widgets** — level, current, power, voltage/temperature, and a graph — coalesced
  through `WidgetUpdater` with a user-configurable refresh floor.
- **Alerts**, every one defaulting to off, so the app is silent until asked.
- **Floating overlay** readout for live current, gated on `SYSTEM_ALERT_WINDOW` and off by default.
- **CSV/JSON export** via a `FileProvider` with a narrow path root, forcing `Locale.US` in the machine-
  readable output so decimal commas cannot corrupt the file.
- **Optional per-app usage attribution**, gated on `PACKAGE_USAGE_STATS`.
- **Data [retention](docs/GLOSSARY.md#retention) policy** with a configurable window.
- **Boot restore** — monitoring restarts after a reboot, but only if the user had enabled it.
- **Always-on display**, initially as a plain numeric layout.
- 100% original work: no code, assets, icons, layouts, strings, or names taken from any existing app.
  The reference APK kept in this directory was never decompiled or extracted from.

---

## Known gaps

**Historical checklist, updated 27 November 2026:** the unexecuted-test item below describes the original build environment and is superseded by the successful 24–25 November Pixel instrumentation runs. Release signing, measured self-drain, translations and optional billing remain separate work.

Carried forward until closed. These are what stands between `0.12.3` and `1.0.0`.

- **Release APK is unsigned.** No keystore exists yet, so the `-release-unsigned` artifact cannot be
  installed or uploaded as-is. This is the single hard blocker for `1.0.0`.
- **34 instrumentation tests compile but have never run.** No device was attached and no `/dev/kvm` was
  available in the build environment, so no emulator either.
- **Self-drain is unmeasured on physical hardware.** The figures in the onboarding copy are the design
  target from the sampling budget, not a measurement. the [technical guide](docs/TECHNICAL-GUIDE.md#self-drain) includes the `batterystats` procedure to
  check it.
- **`USE_FULL_SCREEN_INTENT` is a live Play-policy risk.** It is restricted to calling and alarm apps and
  needs a declaration form. Dropping it would collapse auto-open to overlay-permission-or-nothing.
- **No Play Billing / Pro tier.**
- Visual work through the 50-segment bar geometry was reasoned from arithmetic and platform behaviour
  rather than observed on a screen; on-device verification is in progress.

---

## Test suite

| Version | JVM unit tests |
| --- | --- |
| 0.1.0 – 0.10.0 | 198 |
| 0.11.0 | 209 |
| 0.12.0 | 214 |
| **0.12.2** | **220** |

All passing, zero skipped. Coverage detail per class is tabulated in
[`README.md` § Testing](docs/TECHNICAL-GUIDE.md#testing).
