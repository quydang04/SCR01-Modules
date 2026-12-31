# SCR01 Vietnamese Language Pack (`v1.2.0`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Systemless KernelSU-Next module adding natural **Samsung One UI-standard Vietnamese (`Tiếng Việt`, `vi-VN`)** localization to **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware **`SCR01KDU1AVK2`**).

Author: **`quydang04`**

## What Is Localized

1. **`MHSHome` (Router Settings & Dashboard)** — *via compact `BSDIFF40` deltas, zero proprietary APKs distributed*:
   - **Native 5th language option `Tiếng Việt`** inside **Settings → Language** (`LanguageActivity` / `LanguageSettings`).
   - **Tiện ích (`Shortcuts`) drawer group** right below **Root** ordered with **SCR01 NetTool** first (**Đo sóng / `Signal`** → `open_tab="signal"`, **Thay đổi TTL / `Change TTL`** → `open_tab="ttl"`), followed by individual **SCR01 Utilities** tabs (**Phần cứng / `Hardware`** → `open_tab="hardware"`, **Tin nhắn / `Messages`** → active default SMS app / `com.scr01.utilities` `open_tab="sms"` with fallback to `org.fossify.messages` / `CATEGORY_APP_MESSAGING`, **Tệp tin / `Files`** → `open_tab="files"`, **Tinh chỉnh / `Tweaks`** → `open_tab="tweaks"`); automatically switches labels between Vietnamese and English.
   - **602 strings**, **11 label arrays**, and **12 plurals** translated using Samsung One UI Vietnamese terminology (informed by official Samsung strings bundled in SCR01's `MHSWebUI`, `SetupWizardMHS`, and `MHSRestore`).
   - Fixes Samsung's `DecimalFormat` comma-decimal crash (`NumberFormatException`) in `MainActivity` / `ArcProgress` / `DataUsage` under `vi-VN` by pinning `Locale.Category.FORMAT` to `Locale.US` via `CoreComponentFactory` while keeping display & resources in `vi-VN`.
   - **Ephemeral runtime `vi-VN` boot locale**: keeps `persist.sys.locale` and `Settings.System.system_locales` pinned to `en-US` on disk so every cold boot starts stock `MHSHome` cleanly without early-boot `NumberFormatException` crashes, then applies `vi-VN` in RAM after patched `MHSHome.apk` and both Vietnamese RRO overlays are verified (paired with `SCR01 Utilities`).
   - **Persists custom Data Usage settings across reboots** (prevents `MHSHome` from resetting 30-day/3-day max, warning/limit thresholds, billing cycle start day, and toggles back to `15.0 GB` default) by suppressing `resetDataUsageSettingsToDefault()`, pinning `mhs_ap_version=SCR01_KEEP_DATA_USAGE`, snapshotting changes to `scr01_bak_*` via `DataUsagePersist`, and restoring once per boot in `apply.sh`.
   - **Fixes system-wide landscape rotation** across all `MHSHome` sub-activities and rotation-capable apps by syncing `Settings.System.user_rotation` and `accelerometer_rotation=0` alongside `mhs_requested_orientation` in `MainActivity.applySystemRotation()` (`onCreate`/`toggleOrientation`) and `apply.sh`.
   - **Fixes 3-day/1-month Data Usage warning colors and `ArcProgress` clamping** (uses the displayed `getUntilTodayData` window instead of `getUntilYesterdayData`, re-evaluates `mhs_warning_reached`/`mhs_limit_reached` via `DataUsageUtils.syncMonthWarningLimitFlags()`, and clamps arc progress to `[0, max]`).
   - Full support for both **`scr01_wifi_band_nopopup`** (`MHSHome_nopopup.bsdiff`) and **`scr01_scroot_menu`** (`MHSHome_scroot.bsdiff`) bases.
2. **`SystemUI` (Quick Settings, Notifications, Keyguard, Battery, Recents)** — *clean `values-vi`-only RRO overlay (`payload/SystemUIViOverlay.apk`, 236 strings)*:
   - Bind-mounted over `/product/overlay/IconPackRoundedSystemUI/IconPackRoundedSystemUIOverlay.apk` (zero icons/colors/drawables modified; zero conflict with `scr01_overview_bridge` or `scr01_intl_net_icons`).
3. **`framework-res` (Common Buttons, Power Menu, USB/Tethering/SIM/Storage)** — *clean `values-vi`-only RRO overlay (`payload/FrameworkViOverlay.apk`, 64 strings)*:
   - Bind-mounted over `/product/overlay/IconPackRoundedAndroid/IconPackRoundedAndroidOverlay.apk` (zero conflict with `scr01_sms_receive`'s `AccentColorCinnamon`).

## Requirements

- Samsung SCR01 (`SM-H412J`) on exact firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next with **`scr01_scroot_menu`** active (provides `scbspatch` and the base `MHSHome.apk`).
- `/system/bin/bzip2` and `/data/adb/ksu/bin/busybox`.

## Usage

1. Install `scr01_vietnamese-v1.2.0.zip` in **KernelSU-Next → Modules → Install** and reboot.
2. Open **Settings → System settings → Language** and select **Tiếng Việt**, then save.

## Manual Commands (as root)

```sh
# Apply immediately
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/apply.sh

# Roll back (module stays installed)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh

# Roll back and disable across reboots
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh --disable

# Roll back and remove on next reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh --remove

# Inspect log
cat /data/adb/modules/scr01_vietnamese/service.log
```
