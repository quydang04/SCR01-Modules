# SCR01 Wi-Fi 2.4GHz/5GHz Direct Switch (No Popup) (`v1.0.2`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Systemless KernelSU-Next module for **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware `SCR01KDU1AVK2`).

Author: **`quydang04`**

## What It Removes

When switching hotspot Wi-Fi frequency between **2.4 GHz** and **5 GHz** or turning Wi-Fi AP on in 5 GHz mode, stock `MHSHome` displays Indoor/Outdoor regulatory warning dialogs, a 30-second countdown timer, and post-change OK confirmation dialogs. This module bypasses all three popup paths directly:

1. `WifiFrequencyBandActivity.saveBandConfiguration()` — applies **2.4 GHz** or **5 GHz** immediately on Save without showing `showDialogDeviceUsage()` or OK dialogs.
2. `WifiApWarning.onCreate()` — skips `DIALOG_WIFI_AP_INDOOR_WARNING` and enables hotspot tethering immediately.
3. `WifiApDongleSwitchEnabler` — skips `SHOW_INDOOR_WARNING_DIALOG` and post-change info dialogs while keeping real error dialogs (e.g., No SIM).

## Requirements

- Samsung SCR01 (`SM-H412J`) on exact firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next with **`scr01_scroot_menu` `1.7.28`** active (provides `scbspatch` and the base `MHSHome.apk` with SCRoot Home menu & swipe-up Apps gesture).

## Manual Commands (as root)

```sh
# Apply immediately
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/apply.sh

# Roll back (module stays installed)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh

# Roll back and disable across reboots
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh --disable

# Roll back and remove on next reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh --remove

# Inspect log
cat /data/adb/modules/scr01_wifi_band_nopopup/service.log
```
