# SCR01-Modules

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Bộ sưu tập module **KernelSU-Next** chạy dạng systemless dành cho **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware **`SCR01KDU1AVK2`**).

Tất cả module đều không chỉnh sửa trực tiếp `/system`, `/optics` hay `/prism`, nên cơ chế kiểm tra hash gốc của **SCRoot** vẫn giữ nguyên qua các lần reboot.

## Danh sách Module

| Module ID | Tên | Phiên bản | Tác giả | Tải về | Ghi chú |
| --- | --- | --- | --- | --- | --- |
| `scr01_vietnamese` | [SCR01 Vietnamese Language Pack (Samsung One UI)](modules/scr01_vietnamese/README.vi.md) | `v1.2.2` | `quydang04` | [Tải `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_vietnamese-v1.2.2/scr01_vietnamese-v1.2.2.zip) | Tích hợp sẵn `Tiếng Việt` (`vi-VN`) trong Cài đặt → Ngôn ngữ + cơ chế locale runtime `vi-VN` tạm thời / giữ `en-US` an toàn trên bộ nhớ máy (chấm dứt crash `MHSHome` lúc khởi động) + chờ khóa SMS `90s` & đồng bộ locale `vi-VN` tạm thời có kiểm soát + Việt hóa 602 chuỗi / 11 array / 12 plural trong `MHSHome` + lưu lại giới hạn Data Usage qua các lần reboot (không bị reset về mặc định 15GB) + sửa màu cảnh báo 3 ngày / 1 tháng & lỗi tràn `ArcProgress` + đồng bộ xoay ngang toàn hệ thống + mục `Tiện ích` (`Tin nhắn`, `Đo sóng`, `Thay đổi TTL` mở thẳng [SCR01 NetTool](apps/scr01-nettool/README.md)) + RRO overlay `values-vi` sạch cho `SystemUI` & `framework-res`. |
| `scr01_samsung_keyboard` | [SCR01 Samsung Keyboard (Full One UI 3.1)](modules/scr01_samsung_keyboard/README.vi.md) | `v1.0.0` | `quydang04` | [Tải `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_samsung_keyboard-v1.0.0/scr01_samsung_keyboard-v1.0.0.zip) | Mở khóa bàn phím Samsung One UI 3.1 bản đầy đủ có sẵn trong máy (`HoneyBoard` `5.3.00.55`) với layout điện thoại Samsung Galaxy chuẩn (vùng `VN`: hàng dưới gọn, không có phím `< >` kiểu Nhật; đầy đủ thanh công cụ, Themes/Mode/Resize/Settings, gõ tiếng Việt Telex/VNI, sửa crash `SettingSearchProvider`). Bản vá `BSDIFF40` thuần (~415 bytes). |
| `scr01_wifi_band_nopopup` | [SCR01 Wi-Fi 2.4GHz/5GHz Direct Switch (No Popup)](modules/scr01_wifi_band_nopopup/README.vi.md) | `v1.0.2` | `quydang04` | [Tải `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_wifi_band_nopopup-v1.0.2/scr01_wifi_band_nopopup-v1.0.2.zip) | Chuyển nhanh Wi-Fi hotspot giữa 2.4GHz/5GHz, bỏ hết popup cảnh báo Indoor/Outdoor và hộp thoại xác nhận OK. Bản vá `bsdiff` thuần (~68 KB). |
| `scr01_intl_net_icons` | [SCR01 International 5G & 4G+ Status Icons](modules/scr01_intl_net_icons/README.vi.md) | `v1.0.4` | `quydang04` | [Tải `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_intl_net_icons-v1.0.4/scr01_intl_net_icons-v1.0.4.zip) | Biểu tượng 5G đóng khung 2 trạng thái (`5G_CONNECTED` / `5G_AVAILABLE`) & `4G`/`4G+` (CA), đồng bộ trên nền `scr01_overview_bridge` `0.4.38` kèm bản sửa lỗi nút Home `NAVBAR_SHOOTING`, chờ khóa SMS `90s` & chờ biên lai `SCRoot` tối đa `45s`, và giảm tải poll SELinux lúc boot. Bản vá `bsdiff` thuần (~290 KB), không phân phối APK gốc của Samsung. |
| `scr01_sms_receive` | [SCR01 SMS Receive](modules/scr01_sms_receive/README.vi.md) | `0.2.3` | `quydang04 (gốc: Earrmouth / 27Aaron; ghi nhận: DUY NGUYEN, storevani)` | [Tải `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_sms_receive-v0.2.3/scr01_sms_receive-v0.2.3.zip) | Hybrid IMS + CS (`CS + PS` qua `isemtelephony` transaction `27`, tham khảo `storevani`, MIT) gửi/nhận SMS trên SCR01 kèm sửa triệt để deadlock kernel `rmnet0..7` (`noqueue` + `tx_queue_len=0`), tắt/bật sóng di động `setRadioPower(0/1)` an toàn khi restart phone, tách khóa run/coordination, cấp lại SMS role sau khi restart, `action.sh`, kiểm tra module xung đột, kiểm tra `rmnet0` không khóa, hỗ trợ SCR01 Utilities / Fossify Messages, tự đổi IMS APN (VinaPhone `45202` IPv4-only), sửa `smsip` IMS Viettel `45204` (DUY NGUYEN) và bản vá `27Aaron v0.2.2`. |
| `scr01_vpn_hotspot` | [SCR01 VPN Hotspot](modules/scr01_vpn_hotspot/README.vi.md) | `v1.1.0` | `quydang04` | [Tải `.zip`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_vpn_hotspot-v1.1.0/scr01_vpn_hotspot-v1.1.0.zip) | Định tuyến đa VPN ở runtime (hỗ trợ `tun*`/`wg*`/`tailscale*`/`ppp*`/`ipsec*`/`zt*`, fallback `table 5120`, `TCPMSS` động theo MTU, tự chống giết app VPN giữ `/dev/tun`) qua **Wi-Fi** (`swlan0`), **Ethernet** (`eth*`) & **USB** (`rndis*`/`usb*`), kèm công tắc riêng, chống nhầm WAN, chặn QUIC, kill-switch, tắt IPv6 cổng phát, `pref 5105` & ưu tiên `SCR01_DOH_FWD`, nút `Action` tiếng Anh và `WebUI` song ngữ **EN/VI**. |

## Ứng dụng đi kèm

| App ID | Tên | Phiên bản | Tác giả | Tải về | Ghi chú |
| --- | --- | --- | --- | --- | --- |
| `scr01_nettool` | [SCR01 NetTool](apps/scr01-nettool/README.vi.md) | `v1.1.2` | `quydang04` | [Tải `.apk`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_nettool-v1.1.2/SCR01-NetTool-v1.1.2.apk) | Theo dõi sóng 4G/5G (SA & NSA) bằng `netmonster-core` + xem Public IPv4/IPv6/GeoIP + đổi TTL/Hop Limit 3 tầng bằng quyền Root (`libttl_nfq.so`) + hộp thoại Giới thiệu One UI (`⋮ → Giới thiệu`) + tự chạy ngay sau khi root xong (`service.d`). Liên kết trực tiếp với mục **Tiện ích** của `scr01_vietnamese` (`Đo sóng` / `Thay đổi TTL`). |
| `scr01_utilities` | [SCR01 Utilities](apps/scr01-utilities/README.vi.md) | `v1.2.6` | `quydang04` | [Tải `.apk`](https://github.com/quydang04/SCR01-Modules/releases/download/scr01_utilities-v1.2.6/SCR01-Utilities-v1.2.6.apk) | Xem thông số phần cứng, nhắn tin SMS, trình quản lý file Root (`lib7zz`), hộp thoại Giới thiệu One UI (`⋮ → Giới thiệu`), bot Telegram phản hồi nhanh (pool riêng, xử lý lệnh bất đồng bộ, ACK callback tức thì), tắt máy nhanh ~2.4s (receiver không chặn & dọn root nhanh), DoH AdBlock proxy đa cổng ổn định hơn (`swlan0`/`eth+`/`rndis+`/`usb+`, marker phối hợp offload, backoff timeout watchdog, timeout `4.5s` thân thiện VPN / serve-stale `30p` / fallback 3 IP, tự khôi phục khi đổi băng tần SoftAP), hỗ trợ locale boot tạm thời `vi-VN`, bot Telegram gọn nhẹ chống spam (`/wifi`, `/signal`, `/data`, `/send`), ghi log kiểm toán qua RAM, tự khởi chạy sau root và tinh chỉnh sạc/nhiệt độ. |

## Yêu cầu

- **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`) đang chạy đúng firmware **`SCR01KDU1AVK2`**.
- Đã root bằng **[SCRoot](https://github.com/hackintoanetwork/SCRoot)** / **KernelSU-Next** (có sẵn `/data/adb/ksu/bin/busybox`).
- Với `scr01_intl_net_icons`: cần bật `scr01_overview_bridge` (`0.4.38`, có sẵn trong SCRoot `1.1.4-fixed`).
- Với `scr01_wifi_band_nopopup`: cần bật `scr01_scroot_menu` (`1.7.29`, có sẵn trong SCRoot `1.1.4-fixed`).
- Với `scr01_vietnamese`: cần bật `scr01_scroot_menu` (nếu có bật `scr01_wifi_band_nopopup` thì module sẽ tự chồng lên đúng thứ tự).

## Cài đặt nhanh

### Cách 1: KernelSU-Next Manager (Khuyên dùng)
1. Tải file `.zip` của module cần dùng ở bảng trên.
2. Mở **KernelSU-Next → Modules → Install**, chọn file `.zip` vừa tải rồi reboot.
3. Các bản cập nhật sau này sẽ hiện thẳng trong **KernelSU-Next → Modules** nhờ `updateJson` của từng module.

### Cách 2: ADB (Windows PowerShell)
```powershell
.\tools\install-adb.ps1
```

## Đóng gói module từ source

```powershell
# Đóng gói toàn bộ module vào thư mục dist/ và tạo file dist/SHA256SUMS
python tools/pack.py

# Hoặc chỉ đóng gói riêng một module
python tools/pack.py scr01_intl_net_icons
```

## An toàn & Rollback

Mỗi module đều có sẵn script `rollback.sh` để hoàn tác sạch sẽ mọi thay đổi ở runtime mà không đụng tới phân vùng hệ thống:

```sh
# Rollback gói tiếng Việt
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh"

# Rollback bỏ popup chuyển băng tần Wi-Fi
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh"

# Rollback icon sóng trên thanh trạng thái
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh"

# Rollback bàn phím Samsung
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh"

# Rollback module SMS
su -c "/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_sms_receive/rollback.sh"

# Rollback VPN Hotspot
su -c "/system/bin/sh /data/adb/modules/scr01_vpn_hotspot/rollback.sh"
```

## Không chứa binary gốc của firmware

Các module `scr01_vietnamese`, `scr01_samsung_keyboard`, `scr01_intl_net_icons` và `scr01_wifi_band_nopopup` **chỉ** phân phối các bản vá nhị phân `BSDIFF40` siêu gọn (`patch/MHSHome_nopopup.bsdiff`, `patch/MHSHome_scroot.bsdiff`, `patch/HoneyBoard.bsdiff`, `patch/SystemUI.bsdiff`, `patch/cscfeature.bsdiff`, `patch/MHSHome.bsdiff`) cùng các RRO overlay mã nguồn mở chỉ chứa `values-vi` (`payload/SystemUIViOverlay.apk`, `payload/FrameworkViOverlay.apk`). File sau khi vá sẽ được tạo trực tiếp trên máy bằng `scbspatch`. Kho mã nguồn và các bản release không chứa bất kỳ file gốc nào như `SystemUI.apk`, `MHSHome.apk`, `HoneyBoard.apk` hay `cscfeature.xml`.

## Ghi nhận & Tham khảo

- [SCRoot](https://github.com/hackintoanetwork/SCRoot) & KernelSU-Next (công cụ vá runtime `scbspatch` & môi trường root)
- [Earrmouth](https://github.com/earrmouth) / Aaron (`scr01_sms_receive`)
- **DUY NGUYEN** (`SCR01-SMS-Vietnam` — bản vá `smsip` trong `imsupdate.json` cho Viettel `45204` trong `scr01_sms_receive`)
- [storevani/SmartRouterScr01-Community](https://github.com/storevani/SmartRouterScr01-Community) (giấy phép MIT — kỹ thuật `CS + PS` OEM RIL `isemtelephony` áp dụng trong `scr01_sms_receive`)
- [FossifyOrg/Messages](https://github.com/FossifyOrg/Messages) (ứng dụng SMS chính thức được `scr01_sms_receive` tải về khi cần)
- [OmcTextDecoder](https://github.com/fei-ke/OmcTextDecoder) (định dạng mã hóa XML OMC của Samsung)
- [bsdiff4](https://github.com/ilanschnell/bsdiff4) (công cụ tạo bản vá nhị phân delta)
- [topjohnwu/libsu](https://github.com/topjohnwu/libsu) (thư viện root IPC Apache-2.0 dùng trong `SCR01 Utilities`)
- [Square OkHttp](https://github.com/square/okhttp) (HTTP/DoH client Apache-2.0 dùng trong `SCR01 Utilities`)
- [7-Zip](https://www.7-zip.org/) của Igor Pavlov (engine giải nén `lib7zz`, LGPL / BSD dùng trong `SCR01 Utilities`)
- [mroczis/netmonster-core](https://github.com/mroczis/netmonster-core) (thư viện đọc thông số sóng di động Apache-2.0 dùng trong `SCR01 NetTool`)
- [aleksey-saenko/TTLChanger](https://github.com/aleksey-saenko/TTLChanger) (nguồn tham khảo thiết kế cho engine đổi TTL trong `SCR01 NetTool`)
