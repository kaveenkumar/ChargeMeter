# ChargeMeter

**See what your battery is doing. Keep the data on your phone.**

A local battery and charging monitor for Android 8.0 and newer: current, voltage, calculated power, temperature, observed charging sessions, a customizable charging display, widgets and local exports.

No accounts, ads or analytics. The app does not declare `INTERNET` and cannot open its own network connections. Exports shared through another app and Android-managed settings backups are separate routes explained in the [privacy policy](PRIVACY.md).

**Development version 0.15.2 · version code 23.** The debug APK is installable; the optimized release APK is unsigned. No app-store availability or published GitHub release is implied.

## Screenshots

Real Pixel 4 / Android 13 captures of the installed 0.15.2 debug build, with temporarily selected display styles. These are interface examples, not charging benchmarks. See the [full gallery and capture notes](screenshots/README.md).

| Violet · segmented gauge | Ice · gradient gauge | Monitoring settings |
| :---: | :---: | :---: |
| <img src="screenshots/aod-violet-bars.png" width="240" alt="Violet charging display with segmented circular battery gauge"> | <img src="screenshots/aod-ice-gradient.png" width="240" alt="Ice charging display with blue-white gradient battery gauge"> | <img src="screenshots/settings-monitoring.png" width="240" alt="Monitoring settings and sampling intervals"> |

## Features

- **Battery dashboard:** level, power source, current in mA, calculated power in W, voltage, temperature and Android-reported health status.
- **Charging history:** observed charging segments, current/power charts, duration and temperature; charge and energy totals where measurements are sufficiently complete.
- **Charging display:** six palettes—Minimal, Amber, Mono, Nocturne, Violet and Ice—and gradient, solid, segmented or filled gauges. Includes refresh, precision, particle and burn-in protection controls.
- **Widgets and optional floating readout:** selected readings outside the dashboard; the floating overlay needs Android's display-over-other-apps grant.
- **Optional alerts:** target charge and temperature thresholds, subject to Android notification and background restrictions.
- **Local insights and exports:** daily summaries and capacity estimates, CSV/JSON sharing, and optional per-app foreground time. Foreground time is not measured per-app battery consumption.
- **Configurable monitoring:** separate sampling intervals on external power and battery, plus retention controls and an explicit stop.

Measurements describe the **battery side**, not wall-socket power. A plugged-in phone can be charge-limited or discharging. Capacity and health estimates are not laboratory measurements; sensors can be missing or unreliable. Missing prerequisites produce unavailable values rather than invented zeroes.

## Build from source

Install a **JDK 17** (Java Development Kit) and an Android SDK with **platform 37** and the build tools selected by the Android plugin. The SDK supplies Android platform libraries and packaging tools; Android Studio or the command-line SDK can manage it.

| Setting | Declared value |
| --- | --- |
| Minimum Android version | Android 8.0 / API 26 |
| Compile / target API | 37 / 37 |
| Android Gradle Plugin | 9.2.1 |
| Gradle wrapper | 9.4.1 |
| Kotlin | 2.4.10 |

Use the versions in [`gradle/libs.versions.toml`](gradle/libs.versions.toml). AGP 9 supplies Kotlin support: do not additionally apply `org.jetbrains.kotlin.android`.

From the cloned repository directory, create an untracked `local.properties` with your SDK path:

```properties
sdk.dir=/absolute/path/to/android-sdk
```

Set `JAVA_HOME` to your JDK 17 installation if needed, then run:

```bash
./gradlew --no-daemon :app:assembleDebug
```

On Windows use `gradlew.bat`. The wrapper selects this project's Gradle version. The first build may download Gradle and libraries using the **build computer's** internet connection; that does not give the phone app network access. `--no-daemon` avoids leaving a persistent Gradle process. Add `--offline` only when required tools and dependencies are cached.

| Task | Root-level output | Installation |
| --- | --- | --- |
| `:app:assembleDebug` | `ChargeMeter-v0.15.2-debug.apk` | Signed with your development key |
| `:app:assembleRelease` | `ChargeMeter-v0.15.2-release-unsigned.apk` | Must be signed before installation |

An APK is Android's installation package. Builds write generated files but do not install, upload or publish anything. APKs and build directories are ignored by Git.

To install on a connected, authorized test phone with USB debugging enabled:

```bash
./gradlew --no-daemon :app:installDebug
```

This **changes the connected phone** by installing/updating the debug app. Updates require the same application ID and signing key. Do not uninstall just to bypass a signature mismatch: uninstalling deletes local settings and history.

Debug uses `com.chargemeter.app.debug`; release uses `com.chargemeter.app`. They have separate data. This preparation creates no release signing key. Preserve private keys needed for future updates and keep them outside Git.

## Use and configure

Complete onboarding and choose whether to enable monitoring. A foreground service—background work accompanied by Android's system notification—records observations while enabled. Shorter sampling intervals provide more detail but use more resources.

**Settings** contains intervals, alerts, units, theme and the charging display. Open the display manually using **Open always-on display** on the dashboard. AOD means always-on display; this is an app-owned screen, not the manufacturer's native low-power display. Automatic opening depends on Android's background-launch rules and optional grants; see the [technical guide](docs/TECHNICAL-GUIDE.md#always-on-display-what-is-and-is-not-possible).

Grant optional access only for features you choose: notifications for alerts, overlay access for the floating readout or supported automatic opening, and Usage Access for app foreground-time summaries. Core readings do not need Usage Access. Dark colours and screen drift do not eliminate energy use or guarantee against OLED burn-in.

## Architecture and measurement limits

Android broadcasts and `BatteryManager` feed a shared battery repository. The monitoring service distributes observations to the tracker, database, notifications and widgets. ViewModels connect these to Jetpack Compose screens. **Room** stores history in a local SQLite database; **DataStore** stores preferences; **WorkManager** schedules maintenance; **Hilt** supplies dependencies to these components.

Interruptions split history into observed segments: the app cannot prove what happened while stopped. Gaps or missing sensor values can make energy totals unavailable. Automatic current units stay in Android's documented microamps; a manual milliamp override remains for devices requiring it.

The [complete technical guide](docs/TECHNICAL-GUIDE.md) preserves the earlier diagrams, calculations, commands, caveats and dated development history. The [local glossary](docs/GLOSSARY.md) explains technical vocabulary without requiring the surrounding Mandala workspace.

## Testing

From the repository directory:

```bash
./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest
```

Unit tests run on the build computer. Android lint inspects source for possible problems. Building the instrumentation package does not execute device tests. `:app:connectedDebugAndroidTest` installs/runs tests on a connected test device and can create or change test data.

On **27 November 2026**, the command above passed offline: **284 unit tests**, zero failures/errors/skips; lint **zero errors, 48 warnings and one hint**; all requested APKs built. The prior **25 November** record reports **35 passing device tests** on the Pixel 4; device tests were not rerun for this documentation work. See [verification](docs/VERIFICATION.md).

## Data, backup and removal

History stays in private app storage. Android backup/transfer includes settings but excludes hardware-specific history. CSV/JSON exports are reports: there is **no import/restore feature**, and exports are not encrypted database backups. Save shared copies if needed; Android can clear cached exports.

Back up source, machine configuration and private signing keys separately. Git does not preserve the phone database or ignored keys. Disable monitoring to stop collection. Uninstalling removes private settings/history but cannot erase copies previously shared to another app. Deleting a source checkout does not uninstall the phone app.

## Contributing and publication

Read [CONTRIBUTING.md](CONTRIBUTING.md) for development checks and issue reports, [CHANGELOG.md](CHANGELOG.md) for version history, and [release notes](docs/RELEASE-NOTES-0.15.2.md) for prepared copy. The [GitHub handoff](docs/GITHUB-HANDOFF.md) describes what is ready and which publication steps remain yours.

## License

Project code and documentation use the [MIT License](LICENSE), matching DeskClock. Dependencies keep their own licenses; see [third-party notices](THIRD_PARTY_NOTICES.md) and the included upstream notices. The unrelated local `ampereflow-2-1-0.xapk` comparison download is ignored and excluded from the source set.
