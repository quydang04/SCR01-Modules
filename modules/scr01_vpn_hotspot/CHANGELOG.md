# Changelog

## v1.1.0 (2027-01-02)
- **Universal VPN support**: auto-detects any active VPN interface (`tun*`, `wg*`, `tailscale*`, `ppp*`, `ipsec*`, `zt*`) while strictly excluding system/modem interfaces (`epdg*`, `sit*`, `ip_vti*`, `ip6_vti*`, `dummy*`, `rmnet*`). Supports smart `Auto` priority (`tun*` with native `rt_tables` first → `wg*` → `tailscale*` → `ppp*` → `ipsec*` → `zt*`) plus manual upstream pinning via `ctl.sh set vpn <auto|iface>` and a One UI Bottom-Sheet picker (Android 11 / KernelSU-Next WebView safe, replacing native `<select>`).
- **Fallback routing table `5120`**: automatically uses Android's native `netd` routing table when present (`VpnService` `tun0`/`tun1`), and falls back cleanly to isolated numeric `table 5120` (`default dev <vpn_if>`) for root/CLI VPNs (`wg0`, `tailscale0`, etc.) without editing `/data/misc/net/rt_tables`.
- **Dynamic MTU-based `TCPMSS`**: computes `TCPMSS = min(VPN_MTU - 40, 1360)` clamped to `1200..1360` (e.g. `1360` for Neko v2ray `MTU 1400`, `1240` for WireGuard/WARP/Tailscale `MTU 1280`) to prevent fragmentation and stalled TCP connections.
- **Universal `/dev/tun` VPN App Boost**: scans `/proc/[0-9]*/fd` in a single lightweight pass (+ common core tunnel binaries like `hev-socks5-tunnel`, `xray`, `sing-box`, `mihomo`, `wireguard-go`, `openvpn`, `tailscaled`, `pppd`, `charon`) to apply `oom_score_adj=-900` and `renice -5` only to VPN apps (`uid >= 10000`) & allowlisted cores — never touching `system_server`, `netd`, `SystemUI`, `MHSHome`, or SCR01 companion apps. Toggleable via `ctl.sh set boost <0|1>` and WebUI; runs on apply and every ~30s for minimal CPU overhead.
- Added multi-interface VPN sharing: **Wi-Fi Hotspot** (`swlan0`), **Ethernet Tethering** (`eth*`, e.g. USB-C LAN adapters like D-Link DUB-E135), and **USB Tethering** (`rndis*` / `usb*`). Works even when Wi-Fi Hotspot is turned off to keep SCR01 cooler.
- Added strict **WAN upstream guard**: `eth*`, `rndis*`, and `usb*` are only routed when present in Android's `local_network` routing table (exact token match), preventing hijacking when Ethernet is plugged in as an upstream WAN source.
- Added per-interface persistent toggles (`/data/adb/scr01_vpn_hotspot.conf`, preserved across module updates) via `ctl.sh set <wifi|eth|usb> <0|1>` and the new **Sharing Interfaces & Tuning** card in WebUI. Turning off one interface cleanly restores only that interface back to direct SIM (`rmnet0`) and re-enables IPv6 on it while keeping other active interfaces routed through VPN.
- Kept default `txqueuelen=1000` on Ethernet/USB adapters to avoid throttling Gigabit LAN throughput while keeping `swlan0=500` and VPN interface `300`.
- Hardened concurrency & lightweight polling: per-tick cached `ip -4 -o addr` & `local_network` snapshot (cuts forks ~70%), atomic lock directory (`/dev/.scr01_vpn_hs.lock`) with stale-PID recovery, `iptables -w 2`, bounded cleanup loops, skipped redundant `settings put` writes, tracked managed interfaces in `/dev/.scr01_vpn_hs_ifaces`, and fixed `ctl.sh` `ROUTE_OK` loop so all routed interfaces are always inspected.
- Upgraded WebUI to bilingual **EN / VI** (auto-detect + manual `EN / VI` toggle pill), dynamic hero title (`swlan0 + eth0 → wg0`), VPN upstream selector, VPN App Boost toggle with boosted app/PID count, live per-interface IP/status rows, live VPN MTU & dynamic `TCP / MSS` readout, and aggregated RX/TX/QUIC metrics.
- Switched `action.sh` status output to English matching `module.prop`.

## v1.0.3 (2027-01-02)
- Coordinated hardware tether offload via `/dev/.scr01_vpn_hotspot_active` and `/dev/.scr01_doh_active` markers so `tether_offload_disabled=1` is no longer forced on boot when `tun0` and DoH are both inactive (prevents boot-time `netd` / `rtnl_lock` contention).
- Packet-loss & bufferbloat optimizations for `neko_v2ray` (`tun0`) over cellular 4G/5G:
  - Lowered `TCPMSS` clamping from `1440` to `1360` (matches `VPN MTU = 1400`, eliminates cellular fragmentation).
  - Set `rp_filter=2` on `all`, `default`, `swlan0` and `rp_filter=0` on `tun0` (prevents Samsung hotspot asymmetric-route drops).
  - Lowered `txqueuelen` from `2000` to `500` (`swlan0`) and `300` (`tun0`) and restored `swlan0` to `1000` when VPN stops; enabled RPS (`3f` across little cores CPU 0–5).
  - Added TCP/Conntrack sysctls: `tcp_notsent_lowat=16384`, `tcp_keepalive_time=60`, `tcp_keepalive_intvl=10`, `tcp_keepalive_probes=6`, `netdev_max_backlog=2000`, `tcp_rmem`/`tcp_wmem` (`4096 131072 4194304`), `nf_conntrack_max=65536`, `nf_conntrack_udp_timeout=60`, `nf_conntrack_udp_timeout_stream=180`.
  - Moved `tun0 -> swlan0 RELATED,ESTABLISHED` right after the QUIC (`UDP 443`) reject rule in `VPN_HS_FWD`.
  - Added `boost_vpn_app()` (`oom_score_adj=-900`, `renice -5`) for `org.nekovpn.v2ray` and `hev-socks5-tunnel`, re-applied when the VPN app PID changes.

## v1.0.2 (2026-12-31)
- Added `ip rule add iif lo lookup local_network pref 5105` (before Android's `pref 12000` VPN UID routing rule) so local replies from SCR01 services (`DohProxyServer` on `:5353`, `MHSWebUI`, `galaxy.mobilewifi`) to `swlan0` clients are never swallowed into `tun0` while VPN is active.
- Re-positions `SCR01_DOH_FWD` at `FORWARD 1` above `VPN_HS_FWD` when DoH AdBlock is active so port `853` DoT blocking stays effective over VPN Hotspot.
- Health-check loop now verifies `HAS_5105` alongside `HAS_5120`.

## v1.0.0 (2026-12-29)
- Initial release of **SCR01 VPN Hotspot** systemless KernelSU-Next module (`skip_mount`, zero `/system` edits).
- Transparent runtime routing from Wi-Fi Hotspot (`swlan0`) to any active VPN (`tun0`) using isolated `VPN_HS_*` chains and `ip rule` `pref 5010`/`5020`.
- Auto-recovers when switching VPN profiles, restarting Hotspot, or after `netd` rule flushes (3s watcher loop, single daemon).
- Auto-clears all `VPN_HS_*` rules and re-enables IPv6 on `swlan0` whenever VPN disconnects so Hotspot falls back cleanly to direct cellular (`rmnet0`).
- Safe runtime optimizations: QUIC (`UDP 443`) reject, IPv4 kill-switch (`swlan0 -> rmnet0`), IPv6 disable on `swlan0` + `icmp6-no-route`, TCP `cubic` / `tcp_slow_start_after_idle=0` / `tcp_fastopen=3` / `16 MB` buffers, `txqueuelen=2000`, `TCPMSS 1440`, `tether_offload_disabled=1`.
- Preserves existing `SCR01_DOH_PRE` (`:5353`) DNS cache chain.
- One UI AMOLED dark **WebUI** matching **SCR01 Utilities** and **SCR01 NetTool**, plus one-tap **Action** toggle button in KernelSU-Next Manager.
