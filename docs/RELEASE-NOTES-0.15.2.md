# ChargeMeter 0.15.2 — development release notes

Version code **23**. Prepared copy for user-managed publication; this document does not mean a release is already published.

## Changes

- Automatic current units remain in microamps, avoiding false milliamp detection for small readings on nearly full or charge-limited batteries. Manual milliamp override remains available.
- Stopping monitoring immediately removes the live session card, including while asynchronous database cleanup finishes.
- Includes the earlier November corrections to monitoring interruptions, incomplete energy totals, daily summaries, export files and Android notification/launch behavior. The [changelog](../CHANGELOG.md) preserves the full history.

The patch preserves application IDs, history and settings. Earlier incorrectly scaled records are retained rather than rewritten. No scheduled restart or automatic screen-reopen timer was added.

## Build status

`ChargeMeter-v0.15.2-debug.apk` uses `com.chargemeter.app.debug` and the build machine's development key. It updates an installed debug app only when the certificate matches.

`ChargeMeter-v0.15.2-release-unsigned.apk` uses `com.chargemeter.app` and **cannot be installed until signed**. Do not describe it as an installable production release. Signing, distribution and final acceptance remain user decisions.

## Verification

27 November: 284 unit tests passed with zero failures/errors/skips; lint zero errors, 48 warnings and one hint; debug, release and device-test APKs built. The earlier 25 November record reports 35 passing device tests; they were not rerun for this documentation work.

Screenshots show the installed 0.15.2 debug app on a Pixel 4 / Android 13, including temporarily selected display styles. They are not charger-efficiency measurements or evidence of support for every device. See [verification](VERIFICATION.md), [privacy](../PRIVACY.md) and [the technical guide](TECHNICAL-GUIDE.md).
