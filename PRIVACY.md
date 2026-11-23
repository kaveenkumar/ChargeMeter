# ChargeMeter Privacy Policy

**Last updated: 10 August 2026**

## The short version

ChargeMeter collects nothing, sends nothing, and has no way to send anything. Everything the app
records stays on your device until you delete it or uninstall the app.

## Why that isn't just a promise

ChargeMeter does not declare the `INTERNET` permission in its manifest. Android enforces this at the
OS level: an app without that permission cannot open a network connection at all. The app is
therefore incapable of transmitting your data, not merely unwilling to. You can verify this yourself
— the manifest is in the source, and any APK analyzer will list the declared permissions.

There are no analytics SDKs, no crash reporting services, no advertising libraries, and no
third-party tracking of any kind in the app or its dependencies.

## What the app stores on your device

All of the following lives in ChargeMeter's private app storage, readable only by ChargeMeter:

- **Battery readings** — charge level, current, voltage, temperature, battery health status,
  technology and design capacity, sampled at your configured interval.
- **Charging sessions** — start and end times, start and end levels, charge type, energy delivered,
  average and peak current, average and peak power, maximum temperature.
- **Battery health estimates** — derived capacity measurements and the sessions they came from.
- **Daily summaries** — per-day drain rates, equivalent charge cycles, temperature and session
  counts.
- **Your settings** — units, intervals, thresholds, theme, calibration overrides and feature toggles.

None of this identifies you. It describes a battery.

## Optional per-app usage

If — and only if — you explicitly enable the per-app section and grant Usage Access in system
settings, ChargeMeter reads app foreground times from Android's `UsageStatsManager` to show which
apps you have been using. This data is read on demand, displayed, and never stored or transmitted.
You can revoke the grant in system settings at any time, and the app remains fully functional
without it.

One honest clarification: this is **screen time, not battery consumption**. Android does not expose
a per-app energy figure to third-party apps. Any app presenting foreground time as "battery used by
this app" is guessing; ChargeMeter labels it as what it actually is.

## Permissions and what each one is for

| Permission | Purpose |
|---|---|
| Foreground service (special use) | Runs the sampling service so readings continue while the app isn't open. |
| Notifications | The ongoing service notification Android requires, plus any alerts you enable. |
| Wake lock | Keeps the CPU awake to sample while plugged in. Always time-limited, never used on battery. |
| Receive boot completed | Restarts monitoring after a reboot, only if you had it enabled. |
| Display over other apps | The optional floating readout only. Off by default. |
| Usage access | The optional per-app breakdown only. Off by default. |
| Ignore battery optimizations | Requested only when you tap the button for it, to stop Android pausing monitoring. |

**No internet permission.** See above.

## Backups

If you use Android's backup or device-transfer features, only your ChargeMeter *settings* are
included. Charging history, samples and health estimates are deliberately excluded, because they
describe a specific physical battery and restoring them onto different hardware would produce
misleading health figures.

Any backup that does occur is handled by Android and your chosen backup provider under their
policies, not by ChargeMeter.

## Export and sharing

You can export your data as CSV or JSON. Exported files are written to ChargeMeter's private cache
directory and shared through Android's file provider, which grants the app you choose access to that
one file and nothing else. Where the file goes after that is entirely your decision — if you share
it to a cloud service or messaging app, that service's privacy policy applies to it.

## Deleting your data

- Delete an individual charging session from its detail screen.
- Set a shorter retention window in Settings; older data is removed automatically.
- Uninstall ChargeMeter. All of its data is removed with it.

## Children

ChargeMeter collects no personal information from anyone, of any age.

## Changes to this policy

Any future change will be reflected in this document with an updated date. Since the app has no
network access, a policy change cannot retroactively affect data already on your device.

## Contact

Questions about this policy belong in the project's issue tracker, alongside the source code that
implements it.
