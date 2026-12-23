# Changelog

## v1.0.0 (2026-12-23)
- Initial release for Samsung SCR01 (`SM-H412J`, Android 11, firmware `SCR01KDU1AVK2`).
- Unlocks the built-in full One UI 3.1 Samsung Keyboard (`com.samsung.android.honeyboard` `5.3.00.55`) without modifying `/system`, `/vendor`, `/optics`, or `/prism` (and without touching `SEC_FLOATING_FEATURE_COMMON_SUPPORT_MHS_DONGLE` globally, leaving `services.jar` router behavior intact).
- Patches `HoneyBoard.apk` `classes.dex` in-place via a compact `BSDIFF40` delta (generated locally via `scbspatch`) to:
  - Set `ay/a->aY` (`HONEY_SUPPORT_MHS_MODEL`) to `false`, restoring hidden One UI 3.1 settings (Themes, High Contrast, Size & Transparency, Mode/Floating/One-handed, Custom Symbols, Style & Layout, Smart Typing) and the full One UI toolbar preset.
  - Set `ay/a->eH` (`SUPPORT_BLOCK_NETWORK`) to `false` (both `CscFeature_Sip_SupportBlockNetwork` and the reused `MHS_DONGLE` branch), restoring language pack downloads (Vietnamese Telex/VNI/Ease and other languages) from Samsung's HTTPS endpoint.
  - Guard `CommonSettingsFragmentCompat.queryNonIndexableKeys()` (`classes2.dex`) with `return-void` to prevent crashes on `onPause()` caused by Samsung's `SettingSearchProvider` being absent on SCR01 (which ships AOSP `SettingsIntelligence`).
  - Switch HoneyBoard's internal country code (`base/j/b->K()` in `classes.dex`) from `JP` to `VN` (isolated inside HoneyBoard only, zero OS impact) to restore the standard Samsung Galaxy phone QWERTY layout (bottom row `[!#1] [globe] [,] [Space] [.] [Enter]` without Japanese `< >` arrows, standard `(` `)` alternate symbols on `o`/`p`, international One UI toolbar without Japanese `Kaomoji`/`Full-Half width`, and removes `Tùy chọn nhập Japanese` clutter).
- Performs a safe one-time migration of cached MHS (4-item) or Japanese toolbar preferences (`bee_user_set_main` / `bee_user_set_main_primary_count`), preserving ownership, mode, SELinux context, and all other preferences/learned words.
- Runtime bind-mount across distinct mount namespaces (`init`, `zygote`, `zygote64`, `system_server`, `com.samsung.android.honeyboard`) with fail-closed SHA-256 verification, automatic health check/rollback, and `rollback.sh` (supporting `--disable` and `--remove`).
