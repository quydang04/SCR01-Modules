## 0.1.8 (2026-12-25)

- Merged upstream `27Aaron/SCR01-SMS-Receive` (`v0.2.2`) reliability and security fixes:
  - Fast-path at the start of `apply.sh` when `active_boot == boot_id` and `transaction == committed`, gated on matching `apn_numeric` and Viettel `45204` bind-mount status.
  - Closed lock FDs (`7>&- 8>&- 9>&-`) inside `run()` and `pm install` to prevent child processes from holding `flock`.
  - Dedicated `.scr01_sms_surf.lock` for Surfing bypass operations and `rollback_boot` gate so `watch_surfing_bypass` exits cleanly after rollback.
  - `lift_overlay()` disables the overlay before re-enabling after clearing `idmap` and caps multi-PID `idmap2d` restarts; `apply.sh` backfills `volte`/`smsip` baselines if initially `unknown`.
  - Fixed `rollback.sh` to disable overlay before purging a `null`-baseline SMS role (with `pm disable-user` + enable-state restore, plus restoring non-`null` baselines like `org.fossify.messages`), remove `/data/local/tmp` scratch files, delete owned IMS APN rows even if edited/duplicated, and clear `installed`/`active_boot`/`phone_restart_boot` on success.
  - Uses `${KSU_BUSYBOX:-/data/adb/ksu/bin/busybox}` in `boot-completed.sh`, `uninstall.sh`, and `ensure_fossify()`; adds `mkdir -m 0700 "$STATE"` in `log()`; verifies the Fossify APK SHA-256 **after** `pm install`.
  - Fixed BusyBox `ASH_STANDALONE=1` `awk` role parsing (including braced empty SMS role entries) and distinguished foreign role holders (`exit 2`) from transient `dumpsys` errors (`exit 1`).
- Added **Viettel (`45204`) IMS SMS (`smsip`) runtime fix** (ported from `SCR01-SMS-Vietnam`, verified against stock `/prism/etc/carriers/KDI/imsupdate.json` which only holds `KDDI_JP`):
  - Adds `imsupdate_viettel.json` (`0644`) enabling `"smsip"` on `lte` and `wifi` for `VIETTEL VOLTE` (`Viettel_VN`) while preserving `KDDI_JP`.
  - When `gsm.sim.operator.numeric = 45204`, `apply.sh` bind-mounts `imsupdate_viettel.json` (`u:object_r:system_file:s0`) onto `/prism/etc/carriers/KDI/imsupdate.json` across deduplicated namespaces of `1`, `system_server`, `zygote64`, `zygote`, and `com.sec.imsservice` before enabling `volte`/`smsip` and restarting `com.android.phone`.
  - Adds `drop_viettel_ims()` for clean `umount -l` + `com.sec.imsservice` restart during both `rollback.sh` and SIM swaps away from `45204`.
- Preserved 100% of `v0.1.7` features: `resolve_target_app()` (`com.scr01.utilities` priority with `org.fossify.messages` fallback), VinaPhone `45202` IPv4-only (`IP`) IMS APN, automatic SIM-swap APN migration/reconciliation, Doze whitelist with clean rollback, dynamic default `HOME` launcher detection, and `updateJson`.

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
