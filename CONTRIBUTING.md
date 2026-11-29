# Contributing

Use JDK 17, Android SDK platform 37 and the checked-in Gradle wrapper. The [README](README.md#build-from-source) explains setup; [`gradle/libs.versions.toml`](gradle/libs.versions.toml) records dependency versions.

Run from the repository directory before proposing a change:

```bash
./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest
```

These tasks write build output and may download missing dependencies. They do not install an app. Device tests need a separate test device and can create/change test data; do not run them casually against someone's retained history.

Battery-calculation fixes should cover missing inputs, units, signs, gaps and interruptions. For UI changes, provide real screenshots with app version, device and theme. Label synthetic data explicitly if used. Do not present screen readings as calibrated charger measurements.

Describe the change, purpose, checks and remaining limitations. Preserve old verification as dated history. Keep the privacy policy aligned with data handling. Database schema changes need an explicit migration and recovery plan rather than destructive resets.

Do not commit APK/XAPK/AAB files, build caches, SDK paths, phone databases, exports, signing keys or secrets. Use GitHub release assets for deliberately distributed APKs after establishing signing and update continuity.

Issue reports should include app version, Android version/device, relevant settings and reproduction steps. Remove personal information from screenshots/logs. Do not post whole exports or private databases. Security reports should describe the issue without publishing credentials or another person's data.
