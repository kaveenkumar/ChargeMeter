# Repository preparation verification — 27 November 2026

Scope: documentation, screenshots, licensing material and GitHub handoff for the existing **0.15.2 / versionCode 23** application. No application logic, dependency versions, app IDs, database schema or signing configuration were changed by this preparation.

## Build checks

Using the existing JDK 17 and SDK on Yantra, from the application repository:

```bash
JAVA_HOME=/home/k1ba/tools/jdk17 ./gradlew --offline --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest
```

This is the local verification command, not a portable JDK path for other computers. The [README](../README.md#build-from-source) has portable setup instructions. Gradle completed successfully in nine seconds, reusing valid existing task output where up to date: 151 actionable tasks, five executed and 146 up to date. Results were read from the test/lint XML reports rather than inferred solely from the build exit status.

| Check | Result |
| --- | --- |
| JVM unit tests | 284; zero failures, errors or skips |
| Android lint | Zero errors; 48 warnings and one hint remain |
| Debug APK | Built; development signature verifies |
| Release APK | Built; unsigned as expected |
| Device test APK | Built; tests not executed in this session |
| Packaged app metadata | Both builds report 0.15.2 / 23; debug ID has `.debug`, release does not |
| Network permission | `INTERNET` absent from both packaged APKs |

The previous 25 November verification, retained in the [technical guide](TECHNICAL-GUIDE.md), reports all 35 instrumentation tests passing on a Pixel 4. This is historical evidence, not a new device-test run.

## APK fingerprints

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| `ChargeMeter-v0.15.2-debug.apk` | 16,767,179 | `b25ff7527e3c9aab736af6227ea766783338bc15a0dcf9444b3a83b2b747a8ef` |
| `ChargeMeter-v0.15.2-release-unsigned.apk` | 2,569,897 | `87d91b9512535b4364e7925faf26cfce94ab10ad5c4c11f41e8f386e481a6278` |

These match the retained 25 November artifacts. Checksums establish byte identity, not software safety or charger-measurement accuracy. APKs remain ignored; no release key was generated and no APK was installed or published during preparation.

## Screenshots and phone state

The [gallery](../screenshots/README.md) contains direct, unedited PNG captures from the already-installed debug app on the connected Pixel 4 / Android 13. The user unlocked the phone and authorized temporary theme/settings changes. Captures include display palettes/gauges and wallpaper-coloured and teal dashboard/settings examples; they do not contain private exports or session-detail history.

Monitoring remained off. AOD style/gauge and dashboard theme were temporarily changed using existing app controls, then returned to their original values. The stopped app's original preferences were restored byte-for-byte before reopening it; monitoring remains off. The system screen timeout was temporarily extended from 30 seconds to ten minutes for capture, then restored to 30 seconds. No battery simulation, new grants, phone installation, data clear or history deletion was used. The phone's charge limiting, Android-reported health status, cached dashboard readings while monitoring is stopped and tiny signed current/power readings are visible interface states, not diagnostic conclusions or performance benchmarks.

## Publication checks

- The complete earlier README was preserved in `TECHNICAL-GUIDE.md`, with local glossary links adapted and the original-work wording clarified for third-party libraries.
- The repository includes a local glossary, so documentation links do not require the parent Mandala workspace.
- Relative documentation/image links and local anchors were checked; gallery PNGs were visually reviewed.
- Git's source selection contains no APK/XAPK, signing keys, local SDK settings or phone databases. No tracked file is accidentally covered by the current ignore rules.
- Targeted credential-pattern checks found no private-key blocks, GitHub token patterns, AWS access-key IDs or Slack token patterns in the selected working tree. Historical filenames were also checked for signing keys, APKs and local settings. These checks are bounded checks, not a universal secret audit.
- Runtime dependency coordinates were resolved offline without changing versions. Available POM license metadata and embedded upstream license/notice texts were preserved; see [third-party notices](../THIRD_PARTY_NOTICES.md).

The user made their own commits while preparation was underway. Those were left intact. The assistant did not stage, commit, push, change remotes, create tags, alter repository visibility or publish a release. Repository preparation is distinct from final acceptance of the development app.
