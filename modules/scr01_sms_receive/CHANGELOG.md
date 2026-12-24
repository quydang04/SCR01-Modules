## 0.1.7 (2026-12-24)

- Added support for **SCR01 Utilities** (`com.scr01.utilities`) as the default SMS app: `common.sh`/`apply.sh`/`rollback.sh` now resolve a `target_app` (Utilities first, Fossify fallback), skip downloading Fossify when Utilities is the target, and keep the SMS role, Doze whitelist, IMS APN (VinaPhone `45202` IPv4-only) and Surfing UID 1000 bypass logic unchanged.
- Rollback behaviour is preserved and works for either target app.

## 0.1.6 (2026-12-23)

- Automatic SIM-swap migration: when a different SIM card (e.g., VinaPhone `45202` ↔ Viettel `45204` ↔ MobiFone `45201`) is inserted, `apply.sh` now automatically removes the old owned IMS APN, inserts a fresh IMS APN with the new SIM's `numeric`/`mcc`/`mnc`/`protocol` (`IP` for VinaPhone `45202`, `IPV4V6` for others), refreshes `com.android.phone`, and re-enables `volte`/`smsip` without requiring manual `rollback.sh`.
- Also reconciles any mismatched owned IMS APN row (e.g., left over from an interrupted migration) automatically.

## 0.1.5 (2026-12-22)

- Dynamic default-`HOME` launcher detection in `home_ready()` so third-party launchers (e.g., Nova Launcher) do not stall boot for 90 seconds before refreshing inbound SMS capability.

## 0.1.4

- Imported into the `quydang04/SCR01-Modules` monorepo with `updateJson` support for KernelSU-Next in-app updates.
- Original module by **Earrmouth / Aaron** unchanged (`payload/AccentColorCinnamonOverlay.apk` SHA-256 preserved).
- Brings SMS send & receive back to SCR01 (`SCR01KDU1AVK2`) using Fossify Messages and Samsung's Cinnamon theme overlay channel, with Surfing TPROXY UID-1000 bypass watcher and full `rollback.sh`.
