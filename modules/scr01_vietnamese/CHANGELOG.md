# Changelog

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
