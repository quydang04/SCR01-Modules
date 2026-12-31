# SCR01 VPN Hotspot

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Module **KernelSU-Next** gọn nhẹ chạy hoàn toàn ở runtime (`skip_mount`), tự động chia sẻ mọi `VpnService` đang bật (`tun0`, ví dụ **Neko v2ray**) qua Wi-Fi Hotspot (`swlan0`) của **SCR01**, kèm các tối ưu mạng an toàn và **WebUI** giao diện One UI AMOLED đồng bộ với **SCR01 Utilities** & **SCR01 NetTool**.

## Tính năng

- **Tự động định tuyến `swlan0 → tun0`**: tự nhận diện Hotspot (`swlan0`) và VPN (`tun0`) khi đổi profile VPN, đổi subnet Hotspot hoặc reboot (khi bật **SCRoot Run at boot**).
- **Tự trả về mạng SIM sạch sẽ**: khi tắt VPN, module tự xóa toàn bộ rule `VPN_HS_*`, `ip rule 5010/5020` và bật lại IPv6 trên `swlan0` trong vòng ≤3 giây để Hotspot đi thẳng qua `rmnet0`.
- **Tối ưu mạng an toàn ở runtime**:
  - Chặn QUIC (`UDP 443`) để thiết bị chuyển ngay sang HTTP/2 qua TCP ổn định hơn.
  - Chỉ tắt IPv6 trên `swlan0` (giữ nguyên `rmnet0`/IMS) + `icmp6-no-route`.
  - IPv4 kill-switch chặn `swlan0 → rmnet0` khi VPN đang hoạt động.
  - TCP `cubic`, `tcp_slow_start_after_idle=0`, `tcp_fastopen=3`, `tcp_mtu_probing=1`, socket buffer `16 MB`, `txqueuelen=2000`, `TCPMSS 1440`, `tether_offload_disabled=1`.
  - Giữ nguyên DNS cache local `SCR01_DOH_PRE` (`:5353`), giữ `SCR01_DOH_FWD` ở `FORWARD 1` (chặn DoT `853`) và định tuyến phản hồi dịch vụ local qua `ip rule pref 5105` để `DohProxyServer`/`MHSWebUI` luôn truy cập được qua Hotspot khi đang bật VPN.
- **Quản lý trực quan**:
  - Trong **KernelSU-Next → Module → `SCR01 VPN Hotspot`**: công tắc bật/tắt, nút **`Action`** (chạm 1 lần để bật/tắt nhanh) và **`WebUI`** (xem thông số trực tiếp, trạng thái, reload/toggle và xem log).
- **Không đụng phân vùng hệ thống**: dùng `skip_mount` và các chain `VPN_HS_*` tách biệt hoàn toàn.

## Cài đặt

1. Tải `scr01_vpn_hotspot-v1.0.2.zip` tại [Releases](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_vpn_hotspot-v1.0.2).
2. Mở **KernelSU-Next → Module → Install**, chọn file `.zip` rồi reboot.
3. Giữ **Run at boot** bật trong **SCRoot** và kết nối app VPN (hoặc bật *Always-on VPN* của Android).

## Rollback / Gỡ cài đặt

```sh
# Dừng ngay và khôi phục định tuyến Hotspot gốc
su -c "/system/bin/sh /data/adb/modules/scr01_vpn_hotspot/rollback.sh"
```

Hoặc bấm **Uninstall** trong **KernelSU-Next → Module → `SCR01 VPN Hotspot`**.
