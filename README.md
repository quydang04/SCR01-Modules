# SCR01-Modules

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Collection of systemless **KernelSU-Next** modules for **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware **`SCR01KDU1AVK2`**).

All modules avoid modifying `/system`, `/optics`, or `/prism` directly so **SCRoot** stock hash verification remains intact across reboots.

## Modules

| Module ID | Name | Version | Author | Download | Notes |
| --- | --- | --- | --- | --- | --- |
| `scr01_vietnamese` | [SCR01 Vietnamese Language Pack (Samsung One UI)](modules/scr01_vietnamese/README.md) | `v1.2.0` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_vietnamese-v1.2.0/scr01_vietnamese-v1.2.0.zip) | Native `Tiếng Việt` (`vi-VN`) in Settings → Language + ephemeral runtime `vi-VN` / always-safe `en-US` disk boot locale (eliminates early-boot `MHSHome` crashes) + 602 strings/11 arrays/12 plurals in `MHSHome` + persistent Data Usage limits across reboots (fixes reset to 15GB default) + 3-day/1-month warning color & `ArcProgress` clamp fixes + system-wide landscape rotation fix + `Tiện ích` (`Tin nhắn`, `Đo sóng`, `Thay đổi TTL` linking to [SCR01 NetTool](apps/scr01-nettool/README.md)) + clean `values-vi` RRO overlays for `SystemUI` & `framework-res`. |
| `scr01_samsung_keyboard` | [SCR01 Samsung Keyboard (Full One UI 3.1)](modules/scr01_samsung_keyboard/README.md) | `v1.0.0` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_samsung_keyboard-v1.0.0/scr01_samsung_keyboard-v1.0.0.zip) | Unlocks the built-in full One UI 3.1 Samsung Keyboard (`HoneyBoard` `5.3.00.55`) with standard Samsung Galaxy phone layout (`VN` region: clean bottom row without Japanese `< >` arrows, full toolbar, Themes/Mode/Resize/Settings, Vietnamese Telex/VNI, `SettingSearchProvider` crash fix). Pure `BSDIFF40` delta (~415 bytes). |
| `scr01_wifi_band_nopopup` | [SCR01 Wi-Fi 2.4GHz/5GHz Direct Switch (No Popup)](modules/scr01_wifi_band_nopopup/README.md) | `v1.0.2` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_wifi_band_nopopup-v1.0.2/scr01_wifi_band_nopopup-v1.0.2.zip) | Switches Wi-Fi hotspot 2.4GHz/5GHz directly without Indoor/Outdoor or OK popups. Pure `bsdiff` delta (~68 KB). |
| `scr01_intl_net_icons` | [SCR01 International 5G & 4G+ Status Icons](modules/scr01_intl_net_icons/README.md) | `v1.0.1` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_intl_net_icons-v1.0.1/scr01_intl_net_icons-v1.0.1.zip) | 2-state boxed 5G (`5G_CONNECTED` / `5G_AVAILABLE`) & `4G`/`4G+` (CA), rebased onto `scr01_overview_bridge` `0.4.38` with the Home button `NAVBAR_SHOOTING` fix. Pure `bsdiff` delta (~290 KB), zero Samsung APKs distributed. |
| `scr01_sms_receive` | [SCR01 SMS Receive](modules/scr01_sms_receive/README.md) | `0.1.9` | `quydang04 (origin by Earrmouth / Aaron)` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_sms_receive-v0.1.9/scr01_sms_receive-v0.1.9.zip) | Re-enables SMS send/receive on SCR01 with SCR01 Utilities / Fossify Messages support, auto SIM-swap IMS APN (VinaPhone `45202` IPv4-only), Viettel `45204` IMS `smsip` runtime bind-mount fix (adapted from DUY NGUYEN), and upstream `27Aaron v0.2.2` hardening. Origin by Earrmouth / Aaron. |
| `scr01_vpn_hotspot` | [SCR01 VPN Hotspot](modules/scr01_vpn_hotspot/README.md) | `v1.0.2` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_vpn_hotspot-v1.0.2/scr01_vpn_hotspot-v1.0.2.zip) | Runtime-only `swlan0 → tun0` VPN Hotspot router with QUIC block, IPv4 kill-switch, IPv6 off on `swlan0`, TCP `cubic`/`MSS 1440`, local-service reply routing (`pref 5105`) & DoH/DoT `FORWARD 1` priority, auto-fallback to SIM when VPN stops, one-tap `Action` toggle, and One UI AMOLED `WebUI` matching `SCR01 Utilities` & `SCR01 NetTool`. |

## Companion Apps

| App ID | Name | Version | Author | Download | Notes |
| --- | --- | --- | --- | --- | --- |
| `scr01_nettool` | [SCR01 NetTool](apps/scr01-nettool/README.md) | `v1.1.1` | `quydang04` | [Download `.apk`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_nettool-v1.1.1/SCR01-NetTool-v1.1.1.apk) | 4G/5G (SA & NSA) Signal Monitor (`netmonster-core`) + Public IPv4/IPv6/GeoIP + 3-tier Root TTL/Hop Limit Changer (`libttl_nfq.so`) + instant post-root launch hook (`service.d`). Integrates with `scr01_vietnamese` **Tiện ích** shortcuts (`Đo sóng` / `Thay đổi TTL`). |
| `scr01_utilities` | SCR01 Utilities | `v1.2.4` | `quydang04` | [Download `.apk`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_utilities-v1.2.4/SCR01-Utilities-v1.2.4.apk) | Hardware telemetry, SMS, root file manager (`lib7zz`), hardened DoH AdBlock proxy, ephemeral `vi-VN` boot locale handoff support, compact anti-spam Telegram bot (`/wifi` + 2.4/5 GHz + spoiler password, `/signal` 4G/5G unmasked Root + neighbors, `/data` MHSHome SI parity + carrier SMS plan lookup `888`/`191`/`9199`, `/send`), RAM-buffered audit logger (eMMC-safe), instant post-root boot launch, and charging/thermal tweaks. |

## Requirements

- Samsung Galaxy 5G Mobile Wi-Fi **SCR01** (`SM-H412J`) on firmware **`SCR01KDU1AVK2`** (exact match).
- Rooted with **[SCRoot](https://github.com/hackintoanetwork/SCRoot)** / **KernelSU-Next** (`/data/adb/ksu/bin/busybox` available).
- For `scr01_intl_net_icons`: `scr01_overview_bridge` (`0.4.38`, bundled with SCRoot `1.1.4-fixed`) must be active.
- For `scr01_wifi_band_nopopup`: `scr01_scroot_menu` (`1.7.29`, bundled with SCRoot `1.1.4-fixed`) must be active.
- For `scr01_vietnamese`: `scr01_scroot_menu` must be active (automatically layers on top of `scr01_wifi_band_nopopup` if enabled).

## Quick Install

### Option 1: KernelSU-Next Manager (Recommended)
1. Download the `.zip` of the module you want from the table above.
2. Open **KernelSU-Next → Modules → Install**, choose the `.zip`, and reboot.
3. Future updates appear directly inside **KernelSU-Next → Modules** via each module's `updateJson`.

### Option 2: ADB (Windows PowerShell)
```powershell
.\tools\install-adb.ps1
```

## Packing Modules from Source

```powershell
# Pack all modules into dist/ and generate dist/SHA256SUMS
python tools/pack.py

# Or pack a specific module
python tools/pack.py scr01_intl_net_icons
```

## Safety & Rollback

Every module ships its own `rollback.sh` to cleanly undo runtime changes without touching system partitions:

```sh
# Roll back Vietnamese language pack
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh"

# Roll back Wi-Fi band no-popup
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh"

# Roll back status bar icons
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh"

# Roll back Samsung Keyboard
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh"

# Roll back SMS module
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_sms_receive/rollback.sh"

# Roll back VPN Hotspot
su -c "/system/bin/sh /data/adb/modules/scr01_vpn_hotspot/rollback.sh"
```

## No Proprietary Firmware Binaries

`scr01_vietnamese`, `scr01_samsung_keyboard`, `scr01_intl_net_icons`, and `scr01_wifi_band_nopopup` distribute **only** compact `BSDIFF40` binary deltas (`patch/MHSHome_nopopup.bsdiff`, `patch/MHSHome_scroot.bsdiff`, `patch/HoneyBoard.bsdiff`, `patch/SystemUI.bsdiff`, `patch/cscfeature.bsdiff`, `patch/MHSHome.bsdiff`) and clean open-source `values-vi`-only RRO overlays (`payload/SystemUIViOverlay.apk`, `payload/FrameworkViOverlay.apk`), generating the patched runtime files locally on-device using `scbspatch`. No stock `SystemUI.apk`, `MHSHome.apk`, `HoneyBoard.apk`, or `cscfeature.xml` is included in this repository or its release archives.

## Credits

- [SCRoot](https://github.com/hackintoanetwork/SCRoot) & KernelSU-Next (`scbspatch` runtime patcher & root environment)
- [Earrmouth](https://github.com/earrmouth) / Aaron (`scr01_sms_receive`)
- [FossifyOrg/Messages](https://github.com/FossifyOrg/Messages) (official SMS client fetched by `scr01_sms_receive`)
- [OmcTextDecoder](https://github.com/fei-ke/OmcTextDecoder) (Samsung OMC XML encoding format)
- [bsdiff4](https://github.com/ilanschnell/bsdiff4) (binary delta generation)
- [mroczis/netmonster-core](https://github.com/mroczis/netmonster-core) (Apache-2.0 cellular signal library powering `SCR01 NetTool`)
- [aleksey-saenko/TTLChanger](https://github.com/aleksey-saenko/TTLChanger) (design inspiration for the clean-room TTL engine in `SCR01 NetTool`)
