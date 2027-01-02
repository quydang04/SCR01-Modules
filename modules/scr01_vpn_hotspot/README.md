# SCR01 VPN Hotspot (`v1.1.0`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

A lightweight, runtime-only **KernelSU-Next** module (`skip_mount`) that transparently shares any active VPN (**V2Ray/Xray**, **Sing-box**, **Clash/Mihomo**, **WireGuard**, **WARP**, **Tailscale**, **OpenVPN**, **PPP/L2TP**, etc.) across **SCR01** **Wi-Fi Hotspot** (`swlan0`), **Ethernet Tethering** (`eth*`, e.g. **D-Link DUB-E135**), and **USB Tethering** (`rndis*` / `usb*`) with safe low-loss tuning and a bilingual **EN / VI** AMOLED One UI **WebUI**.

## Features

- **Universal VPN upstream (`tun*`, `wg*`, `tailscale*`, `ppp*`, `ipsec*`, `zt*`)**:
  - Smart `Auto` priority (`tun*` with native `rt_tables` first → `wg*` → `tailscale*` → `ppp*` → `ipsec*` → `zt*`), strictly excluding `epdg*`, `sit*`, `ip_vti*`, `ip6_vti*`, `dummy*`, and `rmnet*`.
  - Uses Android's native `netd` routing table when available, and automatically falls back to isolated numeric `table 5120` (`default dev <vpn_if>`) for root/CLI VPNs (`wg0`, `tailscale0`, etc.) without modifying `/data/misc/net/rt_tables`.
  - Optional manual pinning in **WebUI** or via `ctl.sh set vpn <auto|iface>`.
- **Multi-interface downstream (`swlan0` / `eth*` / `rndis*` / `usb*`)**: works independently on any single interface (even with Wi-Fi Hotspot turned off to keep SCR01 cooler) or simultaneously across multiple active interfaces.
- **Per-interface toggles (persistent)**: enable/disable Wi-Fi, Ethernet, USB sharing, and VPN App Boost independently in the **WebUI** or via `ctl.sh set <wifi|eth|usb|boost> <0|1>`. Stored in `/data/adb/scr01_vpn_hotspot.conf` across updates.
- **Safe WAN upstream guard**: Ethernet and USB interfaces are only routed when present in Android's `local_network` table (exact token match), so plugging an Ethernet adapter as an upstream WAN source is safely skipped and logged.
- **Dynamic MTU-based `TCPMSS`**: automatically clamps `TCPMSS = min(VPN_MTU - 40, 1360)` (`1200..1360`) — e.g. `1360` for Neko v2ray (`MTU 1400`) and `1240` for WireGuard/WARP/Tailscale (`MTU 1280`).
- **Universal VPN App Boost (toggleable)**: detects any app holding `/dev/tun` (+ parent process and common core binaries like `hev-socks5-tunnel`, `xray`, `sing-box`, `mihomo`, `wireguard-go`, `openvpn`, `tailscaled`, `pppd`, `charon`) to apply `oom_score_adj=-900` and `renice -5`, while strictly excluding `system_server`, `netd`, `SystemUI`, `MHSHome`, and SCR01 companion apps.
- **Low-overhead stability guards**: cached per-tick net snapshot, atomic lock (`/dev/.scr01_vpn_hs.lock`), `iptables -w 2`, bounded cleanup loops, zero Binder/`dumpsys` polling, and ~30s boost refresh.
- **Safe runtime tuning**:
  - QUIC (`UDP 443`) reject, IPv4 kill-switch (`<iface> → rmnet0`), IPv6 disable on active downstream interfaces only (`rmnet0`/IMS untouched) + `icmp6-no-route`.
  - TCP `cubic`, `tcp_slow_start_after_idle=0`, `tcp_fastopen=3`, `tcp_mtu_probing=1`, `tcp_notsent_lowat=16384`, keepalive `60/10/6`, `netdev_max_backlog=2000`, `4 MB` socket buffers, `nf_conntrack_max=65536`, UDP timeout `60/180`.
  - `txqueuelen=500` (`swlan0`) / `300` (VPN interface), keeping Ethernet & USB at default `1000` for Gigabit LAN throughput; RPS (`3f`), `rp_filter=2` (`all`/`default`/downstreams) & `0` (VPN interface).
  - Smart `tether_offload_disabled` coordination via `/dev/.scr01_vpn_hotspot_active` and `/dev/.scr01_doh_active` markers.
  - Preserves `SCR01_DOH_PRE` (`:5353`), keeps `SCR01_DOH_FWD` at `FORWARD 1` (DoT `853` block), and routes local replies via `ip rule pref 5105`.
  - Recommended **Neko v2ray** settings: `hev-socks5-tunnel` **ON**, `VPN MTU = 1400`, `HEV RW Timeout = 300,120`, and `Mux` **OFF**.
- **Built-in management**: KernelSU-Next toggle switch, English **`Action`** button, and bilingual **EN / VI `WebUI`** with an Android 11 WebView-safe **One UI Bottom-Sheet VPN upstream picker**.

## Install

1. Download `scr01_vpn_hotspot-v1.1.0.zip` from [Releases](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_vpn_hotspot-v1.1.0).
2. Open **KernelSU-Next → Module → Install**, pick the `.zip`, and reboot.
3. Keep **Run at boot** enabled in **SCRoot** and connect your VPN app.

## Rollback / Uninstall

```sh
su -c "/system/bin/sh /data/adb/modules/scr01_vpn_hotspot/rollback.sh"
```

Or tap **Uninstall** in **KernelSU-Next → Module → `SCR01 VPN Hotspot`**.
