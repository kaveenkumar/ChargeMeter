# ChargeMeter screenshot gallery

Nine direct PNG captures from the **installed 0.15.2 debug app**, version code **23**, on a **Pixel 4 / Android 13**, captured **27 November 2026**. Original resolution: **1080 × 2280**. Images are unedited: no generated UI, compositing, fabricated readings, crops or added branding. The README only changes their displayed width.

## Charging display

| Violet · Bars | Ice · Gradient |
| :---: | :---: |
| <img src="aod-violet-bars.png" width="300" alt="Violet charging screen with 50 segmented gauge ticks"> | <img src="aod-ice-gradient.png" width="300" alt="Ice charging screen with a blue-white circular gradient gauge"> |

| Amber · Filled | Minimal · Gradient |
| :---: | :---: |
| <img src="aod-amber-filled.png" width="300" alt="Amber charging display with a filled battery gauge"> | <img src="aod-minimal.png" width="300" alt="Minimal neutral-grey charging display on black"> |

The AOD is an app-owned always-on charging screen with its own polling, separate from background history monitoring. Palettes and gauge options were temporarily selected using the app's existing settings. The filled style lights more of the display; choosing it for a screenshot does not establish its battery efficiency or suitability for long unattended use.

## Dashboard palettes

| Wallpaper colours · light | App teal palette · light |
| :---: | :---: |
| <img src="dashboard-light.png" width="300" alt="Dashboard with wallpaper-derived colours and stopped monitoring"> | <img src="dashboard-teal.png" width="300" alt="Dashboard with the app's teal and amber palette and stopped monitoring"> |

Monitoring was deliberately left off to preserve the user's state; dashboard measurements can therefore include previously held readings. The phone was connected but charge-limited, so tiny positive/negative current and power values do not represent a fast-charging demonstration. Android's reported health label is a device status field, not a diagnosis derived from the displayed temperature. History and personal export screens were not included.

## Settings

| Monitoring · wallpaper colours | Monitoring · teal palette | AOD style and gauge selection |
| :---: | :---: | :---: |
| <img src="settings-monitoring.png" width="240" alt="Monitoring settings showing notification and sample interval controls"> | <img src="settings-teal.png" width="240" alt="Monitoring settings using the app's teal palette"> | <img src="settings-aod-violet.png" width="240" alt="Settings showing Violet and Bars selected with other palette and gauge choices"> |

## Capture and restoration

The user unlocked the phone and authorized temporary display-setting changes. No permission grants, app installation, battery simulation, data clear or history deletion was performed. Monitoring stayed off. Original app preferences were restored byte-for-byte after capture, and the temporary screen-timeout extension was returned from ten minutes to its original 30 seconds.

Captures were taken with Android Debug Bridge (ADB), the SDK tool for communicating with an authorized test phone:

```bash
adb exec-out screencap -p > screenshot.png
```

This reads the current screen as PNG; it does not generate a mockup. Check the image locally before copying it into the repository, because a screenshot can contain notifications or personal information. Gallery checksums are in [`SHA256SUMS`](SHA256SUMS); from this directory, `sha256sum -c SHA256SUMS` verifies their byte identity.

The gallery illustrates the interface; it does not establish calibrated charger readings, long-term power use, burn-in safety or compatibility with every phone. See [verification](../docs/VERIFICATION.md) for build and test evidence.
