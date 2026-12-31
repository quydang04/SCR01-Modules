# SCR01 VPN Hotspot

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

A lightweight, runtime-only **KernelSU-Next** module (`skip_mount`) that transparently shares any active Android `VpnService` (`tun0`, e.g. **Neko v2ray**) over the **SCR01** Wi-Fi Hotspot (`swlan0`) with safe network optimizations and an AMOLED One UI **WebUI** matching **SCR01 Utilities** & **SCR01 NetTool**.

## Features

- **Automatic `swlan0 → tun0` routing**: detects both Hotspot (`swlan0`) and VPN (`tun0`) across profile switches, Hotspot IP subnet changes, and reboots (with **SCRoot Run at boot** enabled).
- **Clean fallback to SIM**: turning off VPN automatically clears all `VPN_HS_*` rules, `ip rule 5010/5020`, and restores IPv6 on `swlan0` within ≤3 seconds so Hotspot routes directly via `rmnet0`.
- **Safe runtime optimizations**:
  - Rejects QUIC (`UDP 443`) so clients switch immediately to HTTP/2 over TCP.
  - Disables IPv6 on `swlan0` only (keeps `rmnet0`/IMS untouched) + `icmp6-no-route`.
  - IPv4 kill-switch rejecting `swlan0 → rmnet0` while VPN is active.
  - TCP `cubic`, `tcp_slow_start_after_idle=0`, `tcp_fastopen=3`, `tcp_mtu_probing=1`, `16 MB` socket buffers, `txqueuelen=2000`, `TCPMSS 1440`, `tether_offload_disabled=1`.
  - Preserves `SCR01_DOH_PRE` (`:5353`) local DNS cache, keeps `SCR01_DOH_FWD` at `FORWARD 1` (DoT `853` blocking), and routes local service replies via `ip rule pref 5105` so `DohProxyServer`/`MHSWebUI` stay reachable over Hotspot while VPN is active.
- **Built-in management**:
  - **KernelSU-Next → Module → `SCR01 VPN Hotspot`**: toggle switch, one-tap **`Action`** button (toggle ON/OFF), and **`WebUI`** dashboard (live metrics, status rows, reload/toggle controls, and log viewer).
- **Zero system edits**: uses `skip_mount` and isolated `VPN_HS_*` chains only.

## Install

1. Download `scr01_vpn_hotspot-v1.0.2.zip` from [Releases](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_vpn_hotspot-v1.0.2).
2. Open **KernelSU-Next → Module → Install**, pick the `.zip`, and reboot.
3. Keep **Run at boot** enabled in **SCRoot** and connect your VPN app (or enable Android *Always-on VPN*).

## Rollback / Uninstall

```sh
# Stop immediately and restore stock Hotspot routing
su -c "/system/bin/sh /data/adb/modules/scr01_vpn_hotspot/rollback.sh"
```

Or tap **Uninstall** in **KernelSU-Next → Module → `SCR01 VPN Hotspot`**.
