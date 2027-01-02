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
| `scr01_vietnamese` | [SCR01 Vietnamese Language Pack (Samsung One UI)](modules/scr01_vietnamese/README.md) | `v1.2.2` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_vietnamese-v1.2.2/scr01_vietnamese-v1.2.2.zip) | Native `Tiếng Việt` (`vi-VN`) in Settings → Language + ephemeral runtime `vi-VN` / always-safe `en-US` disk boot locale (eliminates early-boot `MHSHome` crashes) + `90s` SMS lock wait & guarded ephemeral `vi-VN` locale sync + 602 strings/11 arrays/12 plurals in `MHSHome` + persistent Data Usage limits across reboots (fixes reset to 15GB default) + 3-day/1-month warning color & `ArcProgress` clamp fixes + system-wide landscape rotation fix + `Tiện ích` (`Tin nhắn`, `Đo sóng`, `Thay đổi TTL` linking to [SCR01 NetTool](apps/scr01-nettool/README.md)) + clean `values-vi` RRO overlays for `SystemUI` & `framework-res`. |
| `scr01_samsung_keyboard` | [SCR01 Samsung Keyboard (Full One UI 3.1)](modules/scr01_samsung_keyboard/README.md) | `v1.0.0` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_samsung_keyboard-v1.0.0/scr01_samsung_keyboard-v1.0.0.zip) | Unlocks the built-in full One UI 3.1 Samsung Keyboard (`HoneyBoard` `5.3.00.55`) with standard Samsung Galaxy phone layout (`VN` region: clean bottom row without Japanese `< >` arrows, full toolbar, Themes/Mode/Resize/Settings, Vietnamese Telex/VNI, `SettingSearchProvider` crash fix). Pure `BSDIFF40` delta (~415 bytes). |
| `scr01_wifi_band_nopopup` | [SCR01 Wi-Fi 2.4GHz/5GHz Direct Switch (No Popup)](modules/scr01_wifi_band_nopopup/README.md) | `v1.0.2` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_wifi_band_nopopup-v1.0.2/scr01_wifi_band_nopopup-v1.0.2.zip) | Switches Wi-Fi hotspot 2.4GHz/5GHz directly without Indoor/Outdoor or OK popups. Pure `bsdiff` delta (~68 KB). |
| `scr01_intl_net_icons` | [SCR01 International 5G & 4G+ Status Icons](modules/scr01_intl_net_icons/README.md) | `v1.0.4` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_intl_net_icons-v1.0.4/scr01_intl_net_icons-v1.0.4.zip) | 2-state boxed 5G (`5G_CONNECTED` / `5G_AVAILABLE`) & `4G`/`4G+` (CA), rebased onto `scr01_overview_bridge` `0.4.38` with the Home button `NAVBAR_SHOOTING` fix, `90s` SMS lock wait & up-to-`45s` SCRoot receipt coordination wait, and reduced boot-time SELinux polling. Pure `bsdiff` delta (~290 KB), zero Samsung APKs distributed. |
| `scr01_sms_receive` | [SCR01 SMS Receive](modules/scr01_sms_receive/README.md) | `0.2.3` | `quydang04 (origin: Earrmouth / 27Aaron; credits: DUY NGUYEN, storevani)` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_sms_receive-v0.2.3/scr01_sms_receive-v0.2.3.zip) | Hybrid IMS + CS (`CS + PS` via `isemtelephony` transaction `27`, adapted from `storevani`, MIT) SMS send/receive on SCR01 with `rmnet0..7` `noqueue` + `tx_queue_len=0` kernel deadlock fix, clean cellular-only `setRadioPower(0/1)` around phone restart, split run/coordination locks, post-restart SMS role bootstrap, `action.sh`, conflicting-module check, lock-free `rmnet0` checks, SCR01 Utilities / Fossify Messages support, auto SIM-swap IMS APN (VinaPhone `45202` IPv4-only), Viettel `45204` IMS `smsip` bind-mount fix (adapted from DUY NGUYEN), and upstream `27Aaron v0.2.2` hardening. |
| `scr01_vpn_hotspot` | [SCR01 VPN Hotspot](modules/scr01_vpn_hotspot/README.md) | `v1.1.0` | `quydang04` | [Download `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_vpn_hotspot-v1.1.0/scr01_vpn_hotspot-v1.1.0.zip) | Runtime-only universal VPN router (any `tun*`/`wg*`/`tailscale*`/`ppp*`/`ipsec*`/`zt*` with fallback `table 5120`, dynamic MTU `TCPMSS`, and toggleable `/dev/tun` OOM boost) across **Wi-Fi** (`swlan0`), **Ethernet** (`eth*`), and **USB** (`rndis*`/`usb*`), with per-interface toggles, WAN upstream guard, QUIC block, kill-switch, IPv6 guard, low-loss tuning, `pref 5105` & DoH/DoT `FORWARD 1` priority, English `Action`, and bilingual **EN/VI** One UI AMOLED `WebUI`. |

## Companion Apps

| App ID | Name | Version | Author | Download | Notes |
| --- | --- | --- | --- | --- | --- |
| `scr01_nettool` | [SCR01 NetTool](apps/scr01-nettool/README.md) | `v1.1.2` | `quydang04` | [Download `.apk`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_nettool-v1.1.2/SCR01-NetTool-v1.1.2.apk) | 4G/5G (SA & NSA) Signal Monitor (`netmonster-core`) + Public IPv4/IPv6/GeoIP + 3-tier Root TTL/Hop Limit Changer (`libttl_nfq.so`) + One UI About dialog (`⋮ → About`) + instant post-root launch hook (`service.d`). Integrates with `scr01_vietnamese` **Tiện ích** shortcuts (`Đo sóng` / `Thay đổi TTL`). |
| `scr01_utilities` | [SCR01 Utilities](apps/scr01-utilities/README.md) | `v1.2.6` | `quydang04` | [Download `.apk`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_utilities-v1.2.6/SCR01-Utilities-v1.2.6.apk) | Hardware telemetry, SMS, root file manager (`lib7zz`), One UI About dialog (`⋮ → About`), fast Telegram bot responsiveness (dedicated pools, async command dispatch, instant callback ACK), ~2.4s fast shutdown (non-blocking shutdown receiver & fast root cleanup), hardened multi-interface DoH AdBlock proxy (`swlan0`/`eth+`/`rndis+`/`usb+`, offload-marker guard, watchdog timeout backoff, VPN-friendly `4.5s` DoH timeout / 30m stale grace / 3-IP fallback, instant SoftAP `WIFI_AP_STATE_CHANGED` recovery), ephemeral `vi-VN` boot locale handoff support, compact anti-spam Telegram bot (`/wifi` + 2.4/5 GHz + spoiler password, `/signal` 4G/5G unmasked Root + neighbors, `/data` MHSHome SI parity + carrier SMS plan lookup `888`/`191`/`9199`, `/send`), RAM-buffered audit logger (eMMC-safe), instant post-root boot launch, and charging/thermal tweaks. |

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
- **DUY NGUYEN** (`SCR01-SMS-Vietnam` — Viettel `45204` `imsupdate.json` `smsip` fix in `scr01_sms_receive`)
- [storevani/SmartRouterScr01-Community](https://github.com/storevani/SmartRouterScr01-Community) (MIT license — `CS + PS` OEM RIL `isemtelephony` technique adapted in `scr01_sms_receive`)
- [FossifyOrg/Messages](https://github.com/FossifyOrg/Messages) (official SMS client fetched by `scr01_sms_receive`)
- [OmcTextDecoder](https://github.com/fei-ke/OmcTextDecoder) (Samsung OMC XML encoding format)
- [bsdiff4](https://github.com/ilanschnell/bsdiff4) (binary delta generation)
- [topjohnwu/libsu](https://github.com/topjohnwu/libsu) (Apache-2.0 root IPC library in `SCR01 Utilities`)
- [Square OkHttp](https://github.com/square/okhttp) (Apache-2.0 HTTP/DoH client in `SCR01 Utilities`)
- [7-Zip](https://www.7-zip.org/) by Igor Pavlov (`lib7zz`, LGPL / BSD archive engine in `SCR01 Utilities`)
- [mroczis/netmonster-core](https://github.com/mroczis/netmonster-core) (Apache-2.0 cellular signal library powering `SCR01 NetTool`)
- [aleksey-saenko/TTLChanger](https://github.com/aleksey-saenko/TTLChanger) (design inspiration for the clean-room TTL engine in `SCR01 NetTool`)
