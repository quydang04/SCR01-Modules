# SCR01 Samsung Keyboard (Full One UI 3.1) (`v1.0.0`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Systemless KernelSU-Next module unlocking the full native **One UI 3.1 Samsung Keyboard** (`com.samsung.android.honeyboard` `5.3.00.55`) already bundled inside **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware **`SCR01KDU1AVK2`**).

Author: **`quydang04`**

## What It Unlocks

SCR01 ships the full 79.5 MB Samsung Keyboard APK (with SwiftKey, XT9, EmojiCore, Vietnamese UI strings, and Vietnamese Telex/VNI/Ease layouts), but `/vendor/etc/floating_feature.xml` sets `SEC_FLOATING_FEATURE_COMMON_SUPPORT_MHS_DONGLE=TRUE`, causing `HoneyBoard` to self-restrict into a stripped-down router mode.

Without modifying `/vendor/etc/floating_feature.xml` (which `/system/framework/services.jar` also reads), this module patches `HoneyBoard.apk` in-place via a tiny `BSDIFF40` delta and bind-mounts it systemlessly at boot:

- Restores hidden **One UI 3.1 Settings**: Themes, High Contrast Keyboard, Size & Transparency, Mode (Standard / One-handed / Floating), Custom Symbols, Style & Layout, and Smart Typing options.
- Restores the **standard Samsung Galaxy phone layout** (`base/j/b->K()` → `"VN"`, isolated inside HoneyBoard only): clean bottom row without Japanese `< >` cursor arrows, standard `(` `)` alternate symbols on `o`/`p`, no `Tùy chọn nhập Japanese` clutter, and the **full international One UI Toolbar preset** (migrating cached MHS/Japanese toolbar prefs once while preserving learned words and user preferences).
- Re-enables **language pack downloads** (`SUPPORT_BLOCK_NETWORK=false`), including **Tiếng Việt** (`Telex`, `VNI`, `Ease`).
- Disables `CommonSettingsFragmentCompat.queryNonIndexableKeys()` to prevent crashes when exiting Keyboard Settings (SCR01 ships AOSP `SettingsIntelligence` instead of Samsung's `SettingSearchProvider`).
- Preserves platform signature (`b378e95c`), `seinfo=platform`, and `android.uid.honeyboard`.

## Requirements

- Samsung SCR01 (`SM-H412J`) on exact firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next with `scr01_scroot_menu` or `scr01_overview_bridge` active (provides `scbspatch`).
- `/system/bin/bzip2` and `/data/adb/ksu/bin/busybox`.

## Safety Guarantees

- Zero Samsung APKs distributed — ships only a compact `BSDIFF40` delta (`patch/HoneyBoard.bsdiff`).
- Never modifies `/system`, `/vendor`, `/optics`, `/prism`, `floating_feature.xml`, or `cscfeature.xml`.
- Fail-closed SHA-256 verification before and after bind-mounting, plus automatic rollback on health-check failure.

## Manual Commands (as root)

```sh
# Apply immediately
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/apply.sh

# Roll back (module stays installed)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh

# Roll back and disable across reboots
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh --disable

# Roll back and remove on next reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh --remove

# Inspect log
cat /data/adb/modules/scr01_samsung_keyboard/service.log
```
