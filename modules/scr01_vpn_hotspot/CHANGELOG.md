# Changelog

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
