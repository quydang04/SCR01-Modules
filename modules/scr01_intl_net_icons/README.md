# SCR01 International 5G & 4G+ Status Icons (`v1.0.2`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Systemless KernelSU-Next module for **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware `SCR01KDU1AVK2`).

Author: **`quydang04`**

## Features

1. **2-state boxed international 5G icons** (using stock drawables already bundled in `SystemUI.apk`):
   - `5G_CONNECTED` (`stat_sys_data_connected_5g_connected`, solid box) when connected to 5G (`networkType=1000`).
   - `5G_AVAILABLE` (`stat_sys_data_connected_5g_available`, hollow box) when on 4G LTE inside 5G NSA coverage (`networkType=1001`).
2. **4G / 4G+ (Carrier Aggregation)** display:
   - `4G` (`stat_sys_data_connected_4g`) on standard LTE.
   - `4G+` (`stat_sys_data_connected_4g_plus`) when CA is active (`NETWORK_TYPE_LTE_CA`, `OVERRIDE_NETWORK_TYPE_LTE_CA`, or `OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO`).

## Requirements

- Samsung SCR01 (`SM-H412J`) on exact firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next with **`scr01_overview_bridge` `0.4.38`** active (provides `scbspatch` and the base `SystemUI.apk` with Apps/Recents restored).
- `/system/bin/bzip2` and `/data/adb/ksu/bin/busybox` (present on stock SCRoot).

## How It Works (Zero Proprietary Binaries)

This module ships **only** two compact `BSDIFF40` deltas (~290 KB total):
- `patch/SystemUI.bsdiff` (patches `scr01_overview_bridge/generated/SystemUI.apk` `classes2.dex` to enable `5G_CONNECTED`, `5G_AVAILABLE`, and `4G_PLUS`).
- `patch/cscfeature.bsdiff` (removes `UseOneShapedIcon` from `CscFeature_SystemUI_ConfigOpBranding5GIcon` and sets `CscFeature_SystemUI_ConfigOpBrandingLTEWideBandIcon=4G+` inside OMC-encoded `cscfeature.xml`).

On boot (after `scr01_overview_bridge` completes activation), `apply.sh` generates the patched files locally into `$MODDIR/generated/`, verifies exact SHA-256 hashes, bind-mounts them in the init mount namespace (`nsenter -t 1 -m`), restarts only `com.android.systemui`, and performs an automatic health check (auto-rolling back on any failure).

## Safety Guarantees

- Never writes to `/system`, `/optics`, `/prism`, or stock `SystemUI.apk`.
- Never touches `scr01_sms_receive` or its `com.android.theme.color.cinnamon` overlay.
- Never restarts `com.android.phone`.
- All changes are 100% runtime bind-mounts; rebooting without the module or running `rollback.sh` restores everything cleanly.

## Manual Commands (as root)

```sh
# Apply immediately
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/apply.sh

# Roll back (module stays installed)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh

# Roll back and disable across reboots
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh --disable

# Roll back and remove on next reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh --remove

# Inspect log
cat /data/adb/modules/scr01_intl_net_icons/service.log
```
