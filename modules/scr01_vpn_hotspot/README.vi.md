# SCR01 VPN Hotspot (`v1.1.0`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Module **KernelSU-Next** gọn nhẹ chạy hoàn toàn ở runtime (`skip_mount`), tự động chia sẻ **mọi loại VPN** (**V2Ray/Xray**, **Sing-box**, **Clash/Mihomo**, **WireGuard**, **WARP**, **Tailscale**, **OpenVPN**, **PPP/L2TP**,...) trên **SCR01** qua **Wi-Fi Hotspot** (`swlan0`), **Ethernet Tethering** (`eth*`, ví dụ **D-Link DUB-E135**) và **USB Tethering** (`rndis*` / `usb*`), kèm tối ưu giảm rớt gói an toàn và **WebUI** song ngữ **EN / VI** giao diện One UI AMOLED.

## Tính năng

- **Hỗ trợ mọi cổng VPN (`tun*`, `wg*`, `tailscale*`, `ppp*`, `ipsec*`, `zt*`)**:
  - Chế độ `Auto` ưu tiên thông minh (`tun*` có bảng route Android trước → `wg*` → `tailscale*` → `ppp*` → `ipsec*` → `zt*`), loại trừ tuyệt đối `epdg*`, `sit*`, `ip_vti*`, `ip6_vti*`, `dummy*`, `rmnet*`.
  - Dùng bảng route gốc của Android khi có sẵn (`VpnService`), và tự động fallback sang bảng tách biệt **`table 5120`** (`default dev <vpn_if>`) cho VPN root/CLI (`wg0`, `tailscale0`...) mà không đụng `/data/misc/net/rt_tables`.
  - Hỗ trợ ghim tay cổng VPN trong **WebUI** hoặc qua `ctl.sh set vpn <auto|iface>`.
- **Đa cổng phát mạng (`swlan0` / `eth*` / `rndis*` / `usb*`)**: chạy độc lập từng cổng (hoạt động ngay cả khi tắt Wi-Fi Hotspot để máy mát hơn) hoặc chạy song song nhiều cổng cùng lúc.
- **Công tắc riêng (lưu bền vững)**: bật/tắt riêng Wi-Fi, Ethernet, USB và chống giết app VPN trong **WebUI** hoặc qua `ctl.sh set <wifi|eth|usb|boost> <0|1>`. Lưu ở `/data/adb/scr01_vpn_hotspot.conf`, không mất khi cập nhật module.
- **Chống nhầm cổng WAN đầu vào**: chỉ định tuyến `eth*` / `rndis*` / `usb*` khi interface nằm trong bảng `local_network` của Android, tự bỏ qua và ghi log nếu cắm cáp LAN làm nguồn Internet đầu vào.
- **`TCPMSS` động theo MTU thực tế**: tự tính `TCPMSS = min(VPN_MTU - 40, 1360)` (khóa `1200..1360`) — ví dụ `1360` cho Neko v2ray (`MTU 1400`), tự hạ **`1240`** cho WireGuard/WARP/Tailscale (`MTU 1280`) để tránh phân mảnh/đứt kết nối TCP.
- **Tự động chống giết mọi app VPN (có công tắc tắt/bật)**: quét `/dev/tun` + tiến trình cha và các core phổ biến (`hev-socks5-tunnel`, `xray`, `sing-box`, `mihomo`, `wireguard-go`, `openvpn`, `tailscaled`, `pppd`, `charon`) để đặt `oom_score_adj=-900` và `renice -5`, tuyệt đối không đụng `system_server`, `netd`, `SystemUI`, `MHSHome` hay app đồng hành SCR01.
- **Siêu nhẹ & ổn định**: cache snapshot mạng mỗi nhịp, khóa nguyên tử (`/dev/.scr01_vpn_hs.lock`), `iptables -w 2`, vòng lặp dọn rule có giới hạn, không gọi Binder/`dumpsys`, quét boost 30 giây/lần.
- **Tối ưu mạng an toàn ở runtime**:
  - Chặn QUIC (`UDP 443`), IPv4 kill-switch (`<iface> → rmnet0`), chỉ tắt IPv6 trên cổng phát active (giữ nguyên `rmnet0`/IMS) + `icmp6-no-route`.
  - TCP `cubic`, `tcp_slow_start_after_idle=0`, `tcp_fastopen=3`, `tcp_mtu_probing=1`, `tcp_notsent_lowat=16384`, keepalive `60/10/6`, `netdev_max_backlog=2000`, socket buffer `4 MB`, `nf_conntrack_max=65536`, UDP timeout `60/180`.
  - `txqueuelen=500` (`swlan0`) / `300` (cổng VPN), giữ nguyên **`1000`** cho Ethernet & USB để không bóp băng thông Gigabit LAN; **RPS** (`3f`), `rp_filter=2` (`all`/`default`/cổng phát) & `0` (cổng VPN).
  - Phối hợp `tether_offload_disabled` thông minh qua marker `/dev/.scr01_vpn_hotspot_active` & `/dev/.scr01_doh_active`.
  - Giữ nguyên `SCR01_DOH_PRE` (`:5353`), giữ `SCR01_DOH_FWD` ở `FORWARD 1` (chặn DoT `853`) và định tuyến phản hồi dịch vụ local qua `ip rule pref 5105`.
  - Khuyến nghị trong **Neko v2ray**: bật `hev-socks5-tunnel`, `VPN MTU = 1400`, `HEV RW Timeout = 300,120`, tắt `Mux`.
- **Quản lý trực quan**: công tắc tổng, nút **`Action`** tiếng Anh và **`WebUI`** song ngữ **EN / VI** kèm **One UI Bottom-Sheet chọn nguồn VPN** (tương thích hoàn toàn WebView Android 11).

## Cài đặt

1. Tải `scr01_vpn_hotspot-v1.1.0.zip` tại [Releases](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_vpn_hotspot-v1.1.0).
2. Mở **KernelSU-Next → Module → Install**, chọn file `.zip` rồi reboot.
3. Giữ **Run at boot** bật trong **SCRoot** và kết nối app VPN của bạn.

## Rollback / Gỡ cài đặt

```sh
su -c "/system/bin/sh /data/adb/modules/scr01_vpn_hotspot/rollback.sh"
```

Hoặc bấm **Uninstall** trong **KernelSU-Next → Module → `SCR01 VPN Hotspot`**.
