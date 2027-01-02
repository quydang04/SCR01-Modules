# Changelog

## v1.2.2 (2027-01-02)
- Increased `wait_lock_free "$SMS_LOCK"` timeout from `30s` to `90s` in `apply.sh`.
- Guarded ephemeral `vi-VN` locale broadcast in `sync_ephemeral_vietnamese_locale()` to wait up to `15s` for `.scr01_sms_receive.lock` to be free and `com.android.phone` to be running, preventing `LOCALE_CHANGED` ANR cascades during telephony restart.

## v1.2.1 (2027-01-02)
- Increased polling interval from `1s` to `2s` in `wait_lock_free()` and `reset_idmap2d()` to cut boot-time SELinux audit overhead.

## v1.2.0 (2026-12-31)
- **Eliminated early-boot stock `MHSHome` `NumberFormatException` crashes across ALL reboots/shutdowns (Power Menu, ADB, KernelSU, battery pull, or unexpected reset)**:
  - Replaced the shutdown-only locale handoff with an **ephemeral runtime `vi-VN` + always-safe persisted `en-US` disk locale** architecture (paired with `SCR01 Utilities v1.2.3`).
  - While Vietnamese mode is active (`scr01_vi_ephemeral_mode=1`), `persist.sys.locale` and `Settings.System.system_locales` remain pinned to `en-US` on disk so every cold boot starts stock `MHSHome` cleanly with zero crashes during the unrooted SCRoot boot window.
  - After patched `MHSHome.apk` and both Vietnamese RRO overlays are verified, `sync_ephemeral_vietnamese_locale()` applies `vi-VN` in RAM via `IActivityManager.updateConfiguration()` while keeping disk `en-US`, guarded by `/dev/.scr01_vi_active`.
  - Uses `ksud resetprop -n -p` (direct userspace mmap + atomic persistent property update, avoiding `init`'s `u:r:shell:s0` SELinux property denial), `settings`, and `IActivityManager.updateConfiguration()`, while preserving backward-compatible fallbacks for standalone users.
  - `rollback.sh --disable`/`--remove` now clears ephemeral flags and ensures disk boot locale is safe (`en-US`).

## v1.1.9 (2026-12-30)
- Added initial shutdown/boot locale handoff and guarded overlay disable in `apply.sh`.

## v1.1.8 (2026-12-25)
- **Removed the carrier name from the Signal Strength (Cường độ tín hiệu) arc on MHSHome.MainActivity** (Portrait and Landscape). All v1.1.7 fixes (system-wide rotation sync, 3-day/1-month Data Usage warning colors, ArcProgress clamping) are preserved.

## v1.1.7 (2026-12-25)
- **Synced `SystemUI.apk` SHA compatibility for `scr01_overview_bridge 0.4.38` & `scr01_intl_net_icons v1.0.1`** (with the Home button `BasicRune.NAVBAR_SHOOTING` fix), while preserving backward-compatible `*_PREV` fallback hashes for `0.4.36` / `v1.0.0`.
- **Fixed `MHSHome` staying stopped on cold reboot when `MHSHome` is the Default Home launcher**: updated `reload_mhshome()` in `common.sh` to auto-start `MHSHome` (`--activity-no-animation`) if it is still stopped 1s after `am force-stop`, allowing `SCRoot` auto-root live health verification (`attempt_status=success`) to pass cleanly on every reboot.
- **Fixed system-wide landscape rotation reverting to portrait outside `MHSHome.MainActivity`**:
  - SCR01 has no accelerometer sensor, so `DisplayRotation` runs in `USER_ROTATION_LOCKED` (`accelerometer_rotation=0`) and returns `Settings.System.user_rotation` for every Activity with `SCREEN_ORIENTATION_UNSPECIFIED`. Previously, `MainActivity.toggleOrientation()` only called `setRequestedOrientation()` on `MainActivity` and wrote `mhs_requested_orientation`, causing all 60 `MHSHome` sub-activities and other apps to snap back to portrait.
  - Added `MainActivity.applySystemRotation(int)` and wired both `MainActivity.onCreate()` and `MainActivity.toggleOrientation()` to sync `accelerometer_rotation=0`, `user_rotation` (`1` / `ROTATION_90` for landscape, `0` / `ROTATION_0` for portrait), and `mhs_requested_orientation` together (safe for translucent dialog activities such as `DataUsageWarningDialogActivity`).
  - Added `sync_rotation_setting()` in `common.sh` / `apply.sh` to keep `user_rotation` and `accelerometer_rotation` aligned with `mhs_requested_orientation` on boot/apply.
- **Fixed false red 3-day Data Usage bar, stale 1-month warning/limit color flags, and `ArcProgress` >100% clamping**:
  - `MainActivity.updateDataUsage()` and `DataUsageFragmentNew.updateDaysWarningAndExceed()` previously evaluated `mhs_data_days_max_reached` / `days_warning_reached` using `getDataUsage(2, 2)` (yesterday's 3-day window `22/12~24/12`) instead of `getDataUsage(3, 2)` (today's displayed window `23/12~25/12`), turning the bar red even when displayed usage was well under max (e.g., `4.17GB / 15.00GB`).
  - Added `DataUsageUtils.syncMonthWarningLimitFlags(float)` and called it in both `updateDataUsage()` and `updateDaysWarningAndExceed()` so `mhs_warning_reached` and `mhs_limit_reached` stay accurate when thresholds, toggles, or billing cycles change.
  - Fixed `ArcProgress.setProgress(float)` and `setProgress2(float)` to clamp incoming values to `[0, getMax()]` instead of checking the previous field value.
- **Displayed active carrier name in the Signal Strength card on `MHSHome.MainActivity`**:
  - Added a theme-adaptive `TextView` (`carrierNameTextView`) anchored at the bottom opening of the Signal Strength arc in both Portrait and Landscape (`12.5sp`, single-line, ellipsized, 70% alpha matching light/dark text color).
  - Resolves operator name via `getNetworkOperatorName()` → `getSimOperatorName()` → `SubscriptionInfo.getDisplayName()` (blank when `SIM_STATE_ABSENT`) and refreshes in `onCreate()`, `onResume()`, `MyPhoneStateListener`, and `SubscriptionChangedListener`.

## v1.1.6 (2026-12-24)
- Reorganized **Tiện ích** (`Shortcuts`) in `MHSHome`'s navigation drawer with **SCR01 NetTool** shortcuts first and individual **SCR01 Utilities** tab shortcuts below (6 items total, auto-switching VI/EN labels):
  1. **Đo sóng** (`Signal`) → `com.scr01.nettool` (`open_tab="signal"`)
  2. **Thay đổi TTL** (`Change TTL`) → `com.scr01.nettool` (`open_tab="ttl"`)
  3. **Phần cứng** (`Hardware`) → `com.scr01.utilities` (`open_tab="hardware"`)
  4. **Tin nhắn** (`Messages`) → checks `Telephony.Sms.getDefaultSmsPackage()` first (opening `com.scr01.utilities` directly to `open_tab="sms"` when it is the default SMS app or installed), with fallback to `org.fossify.messages` and `CATEGORY_APP_MESSAGING`
  5. **Tệp tin** (`Files`) → `com.scr01.utilities` (`open_tab="files"`)
  6. **Tinh chỉnh** (`Tweaks`) → `com.scr01.utilities` (`open_tab="tweaks"`)
- Standardized date display in `MHSHome`:
  - `DataUsageUtils` circular gauges (`getDaysTitle()` / `getMonthTitle()`): `MM.dd` → `dd/MM` (e.g. `(01/12~31/12)`, `(22/12~24/12)`).
  - `FirewallWifiConnectedDevicePreference.getDate()`: `dd/MM/yy` → `dd/MM/yyyy` (timestamps show `dd/MM/yyyy HH:mm`).

## v1.1.5 (2026-12-23)
- **Fixed `MHSHome` resetting Data Usage settings (e.g., 150 GB 30-day / 30 GB 3-day limits, warnings, billing cycle day, toggles) back to `15.0 GB` on reboot**:
  - Suppressed `DataUsageUtils.resetDataUsageSettingsToDefault()` (previously triggered by `SubscriptionChangedListener` whenever SIM slot 0 temporarily reported `null` during cold boot, `com.android.phone` restarts, or Airplane Mode).
  - Changed both `SubscriptionChangedListener` classes to persist `mhs_ap_version=SCR01_KEEP_DATA_USAGE` instead of `Build.DISPLAY`, blocking stock `MHSHome` from matching and resetting settings during early pre-root cold boot.
  - Added `DataUsagePersist.saveSnapshot(Context)` hooked into `DataUsageFragmentNew.onEditTextDialogChange()`, `DataUsageFragmentNew.onPause()` (with null guard on `timer`), and `DataUsageStartDateDialog.onDialogClosed()` to mirror all 11 `mhs_data_usage_*` settings to `scr01_bak_*`.
  - Updated `customize.sh` to seed the initial `scr01_bak_*` snapshot from existing values on install and updated `apply.sh`/`common.sh` to pin `mhs_ap_version=SCR01_KEEP_DATA_USAGE` and restore from `scr01_bak_*` once per boot if any value was overwritten.
  - Added automatic `service.log` trimming (keeps last 80 lines once above 120) and stale temp-file cleanup in `generated/` to prevent storage/log growth.

## v1.1.4 (2026-12-23)
- Renamed the second **Tiện ích** (`Shortcuts`) drawer item in `MHSHome` from **Công cụ mạng** (`NetTool`) to **Đo sóng** (`Signal`) and the third item from **Bật/tắt TTL** (`Toggle TTL`) to **Thay đổi TTL** (`Change TTL`).
- Changed both NetTool shortcuts to launch **SCR01 NetTool** directly to the matching tab via `open_tab` intent extra (`"signal"` for **Đo sóng**, `"ttl"` for **Thay đổi TTL**) instead of firing a background broadcast.

## v1.1.3 (2026-12-23)
- Added two new shortcuts under **Tiện ích** (`Shortcuts`) in `MHSHome`'s navigation drawer (below **Tin nhắn** / `Messages`):
  - **Công cụ mạng** (`NetTool`): launches **SCR01 NetTool** (`com.scr01.nettool`) with localized Toast if not installed.
  - **Bật/tắt TTL** (`Toggle TTL`): sends explicit broadcast `com.scr01.nettool.ACTION_TOGGLE_TTL` to `com.scr01.nettool.receiver.TtlToggleReceiver` (with `FLAG_INCLUDE_STOPPED_PACKAGES`) for 1-tap TTL toggle directly from `MHSHome`.

## v1.1.2 (2026-12-23)
- **Fixed SystemUI crash loop / black screen / `reboot,rescueparty` on reboot**:
  - Previously, when `SystemUIViOverlay` / `FrameworkViOverlay` remained `STATE_ENABLED` across reboots, Android regenerated **stock** `@idmap` files on cold boot. `apply.sh` bind-mounted the Vietnamese overlay APKs over the stock paths and skipped regenerating the idmaps because both overlays already looked enabled — causing `com.android.systemui:drawable/ic_settings` to resolve to string `"Bật"` and crash-loop SystemUI into RescueParty when restarted.
  - `apply.sh` now waits for `scr01_overview_bridge` and `scr01_intl_net_icons` before touching RRO overlays, verifies exact `idmap2` overlay header CRC values (`ce12ee62` / `e8caf5bb`), disables overlays **before** bind-mounting, waits gracefully for Android 11's `idmap2d` 10s idle exit instead of force-killing it (preventing `IdmapDaemon` `DeadObjectException` / `STATE_NO_IDMAP`), deletes stale stock `@idmap` files before enabling, and runs a post-enable drawable lookup sanity check + SystemUI stability watchdog with automatic safe rollback on failure.
- Guarded namespace bind/unmount loops against transient exited non-init PIDs (fixes `unexpected overlay hash ()` when a watched process exits mid-loop).
- Added `com.android.phone` to `watched_pids()` and reused `reset_idmap2d` / `unmount_across_namespaces` in `rollback.sh`.
- Early-exit from the `scr01_scroot_menu` wait loop if its log reports `watchdog:` / `fail closed:` with lock free (prevents 90s stall when `MHSHome` crashes under `vi-VN`).
- Only `am force-stop` `MHSHome` when a new bind-mount actually occurred (`HOME_DID_MOUNT=1`).

## v1.1.1 (2026-12-22)
- Added early **fast-mount** of the crash-fixed Vietnamese `MHSHome.apk` directly over stock `MHSHome.apk` at boot when cached payload or verified base exists on disk, preventing `scr01_scroot_menu`'s stability watchdog from rolling back due to Samsung's `vi-VN` comma-decimal `NumberFormatException` (`exit=58`).
- Added stock `MHSHome.apk` fallback handling in Section 1 using verified cached base files (`nopopup` or `scroot`).
- Bind-mounts and reloads `MHSHome.apk` before waiting on `scr01_intl_net_icons` / `scr01_sms_receive` overlay locks.
- Fixed `SMS_LOCK` path to `/data/adb/.scr01_sms_receive.lock`.

## v1.1.0 (2026-12-22)
- Added expandable **Tiện ích** (`Shortcuts`) group right below **Root** in `MHSHome`'s navigation drawer with a matching One UI vector icon, switching automatically between Vietnamese (`Tiện ích` → `Tin nhắn`) and English (`Shortcuts` → `Messages`).
- Added **Tin nhắn** (`Messages`) shortcut launching Fossify Messages (`org.fossify.messages`) with fallback to the default `CATEGORY_APP_MESSAGING` app and localized Toast messages if unavailable.
- Improved `apply.sh` overlay enable reliability on back-to-back `rollback.sh` → `apply.sh` runs by trying `disable` → `enable` before restarting `idmap2d` (avoids `STATE_NO_IDMAP` race).

## v1.0.0 (2026-12-22)
- Initial release of `scr01_vietnamese` for Samsung SCR01 (`SCR01KDU1AVK2`).
- Added native `Tiếng Việt` (`vi-VN`) option in `MHSHome` Language settings.
- Injected lossless `vi` locale resources into `MHSHome` (`602` strings, `11` arrays, `12` plurals) via pure `BSDIFF40` deltas supporting both `scr01_wifi_band_nopopup` and `scr01_scroot_menu`.
- Added clean `values-vi`-only RRO overlays for `SystemUI` (`236` strings) and `android` framework (`64` strings) with zero conflict with `scr01_intl_net_icons` and `scr01_sms_receive`.
- Fixed Samsung's `DecimalFormat` comma-decimal `NumberFormatException` crash in `MHSHome` (`MainActivity`, `ArcProgress`, `DataUsage*`) under `vi-VN` by pinning `Locale.Category.FORMAT` to `Locale.US` inside `CoreComponentFactory` (display & resources remain 100% `vi-VN`).
