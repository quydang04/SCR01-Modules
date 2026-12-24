# Changelog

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
