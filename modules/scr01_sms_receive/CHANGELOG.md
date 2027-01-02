## 0.2.3 (2027-01-02)

- **Permanent kernel workaround for MediaTek `ccci_ccmni` `NETDEV_TX_BUSY` / `rtnl_lock` deadlock**:
  - Added `apply_rmnet_noqueue()` in `common.sh` setting `tx_queue_len=0` and attaching `noqueue_qdisc` (`tc qdisc replace dev <if> root noqueue`) on `rmnet0..rmnet7` so dormant/closing bearers drop excess TX packets instead of raising `NET_TX_SOFTIRQ` infinitely and deadlocking `rild` `dev_close()` on `rtnl_lock`.
  - Applied in `apply.sh` fast-path, right after `lock`, after radio power-down, and after `rmnet0` recovery.
  - Increased settle wait after `radio_and_rmnet_down` to `3s` (and cellular radio cycle wait to `4s`) for clean carrier EPC/IMS teardown, and extended post-restart `rmnet0` stability check from `2s` to `8s`.

## 0.2.2 (2027-01-02)

- **Fixed `rmnet0` `tx_busy` / `rild` `rtnl_lock` deadlock on `com.android.phone` restart**:
  - Added lock-free `all_rmnet_down()`, `radio_is_off()`, `radio_is_on()`, and `set_cell_radio_power()` (`ITelephony.setRadioPower` transaction `18`) in `common.sh`.
  - Powers down cellular radio cleanly before `kill -TERM com.android.phone` so both `rmnet0` (default) and `rmnet1` (IMS) detach before Samsung `RILC` restarts `rild`, without touching Wi-Fi/Hotspot (`swlan0`) or Bluetooth.
  - Waits for `rild` PID rollover and removes the stale `gsm.sim.state=LOADED` race from `phone_up()`; replaces `airplane-mode` fallback recovery with cellular-only `set_cell_radio_power 0/1`.
  - Guards activation-time `open_cs` (`isemtelephony 27`) until `rmnet0` is up and settled (`sleep 2`) so it does not collide with initial IMS PDN negotiation.

## 0.2.1 (2027-01-02)

- **Fixed boot-time lock starvation and `com.android.phone` / SystemUI / locale race**:
  - Split single-instance run lock (`.scr01_sms_receive.run.lock` on FD `5`) from cross-module coordination lock (`.scr01_sms_receive.lock` on FD `9`), and closed FD `5` in `run()`, `ensure_fossify()`, and `nsenter` mount/umount helpers.
  - `apply.sh` no longer holds `.scr01_sms_receive.lock` during `boot_ready` wait or post-commit `open_cs` / `pref_ok` waits; `unlock()` releases the coordination lock right after committing `transaction=committed` and `active_boot`.
  - Moved SMS role bootstrap to run **after** `com.android.phone` reloads `config_sms_capable=true` so non-destructive `cmd role add-role-holder` succeeds without falling back to `pm disable-user/enable` (which previously killed `com.scr01.utilities` services and extended lock hold time).

## 0.2.0 (2027-01-02)

- Added **Hybrid IMS + CS (`CS + PS`) layer** adapted from `storevani/SmartRouterScr01-Community` (MIT):
  - Uses Samsung OEM RIL (`isemtelephony` transaction `27`, payload `02 04 00 05 00`) wrapped in `run` (`timeout -k 1s 15s` with lock FDs `6..9` closed).
  - Parses `domain=CS` and `domain=PS` `registrationState=`, `accessNetworkTechnology=`, `nrState=`, plus top-level `PsOnly=` and `MobileVoice=` directly from `mServiceState` (never hardcodes `gsm.network.type != LTE`, so `LTE_CA`, 5G NSA, and 3G are supported; only true 5G SA `NR`/`NR_SA` skips CS open).
  - Handles the real SCR01KDU1AVK2 quirk where `domain=CS` already reports `registrationState=HOME` while top-level `PsOnly=true` / `MobileVoice=OUT_OF_SERVICE`: sending `CS + PS` flips `PsOnly=false` and `MobileVoice=IN_SERVICE` without dropping `rmnet0` or 5G NSA.
  - Added battery-optimized `watch_cs_domain` background daemon (own lock FD `6` `.scr01_sms_cs_watch.lock`, fast 15s `getprop`/`pidof` poll with 90s periodic `dumpsys` when CS is open, exponential backoff 30m -> 60m -> max 6h for data-only SIMs after 3 failures, clean stop on `disable`/`remove`/`rollback_boot` and `rollback.sh`).
- Added read-only **`action.sh`** (`0755`) for KernelSU-Next Action button showing carrier, PS/CS/tech/`PsOnly`/`MobileVoice`, `rmnet0`, IMS switches (`volte`/`smsip`), `isSmsCapable`, default SMS app, Viettel bind-mount, Surfing bypass, CS watcher status, and last 10 lines of `run.log`.
- Added **conflicting module guard** in `customize.sh` blocking install if `scr01_sms`, `scr01_viettel_sms`, `scr01_cs_domain`, or `SCR01_SMS_Enable` is installed without `remove`.
- **Freeze-prevention hardening** in `apply.sh`:
  - Retries non-destructive `cmd role add-role-holder` 3x before falling back to `pm disable-user/enable`.
  - Gracefully disables mobile data (`svc data disable`) before `kill -TERM com.android.phone` and re-enables it afterwards.
  - Replaces `ip -4 addr show dev rmnet0` polling with lock-free `/proc/net/route` + `/proc/net/if_inet6` checks (`rmnet_has_ip()`).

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
