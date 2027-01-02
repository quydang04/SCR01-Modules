# SCR01 Utilities (`v1.2.5`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Ứng dụng đồng hành cho **Samsung Galaxy 5G Mobile Wi-Fi SCR01** đã root (`SM-H412J`, Android 11, KernelSU-Next), tích hợp theo dõi phần cứng, nhắn tin SMS, quản lý file Root, DoH AdBlock proxy đa cổng, tinh chỉnh sạc/nhiệt độ và bot điều khiển Telegram trong giao diện **Samsung One UI 3.1**.

Tác giả: **`quydang04`**

## Tính năng

1. **Thông số phần cứng**: theo dõi nhiệt độ/điện áp/dòng sạc pin, CPU/SoC, RAM/bộ nhớ và các cổng mạng đang hoạt động.
2. **Nhắn tin SMS**: kết hợp mượt mà với [`scr01_sms_receive` (`0.2.0`)](../../modules/scr01_sms_receive/README.vi.md) để gửi/nhận tin nhắn, ghim hội thoại và kiểm tra trạng thái SIM/IMS.
3. **Trình quản lý file Root**: duyệt hệ thống file Root đầy đủ, tích hợp **`7-Zip` (`lib7zz`)** để nén và giải nén file lưu trữ.
4. **DoH AdBlock Proxy đa cổng (tăng cường ổn định)**:
   - Hỗ trợ đầy đủ **`swlan0`** (Wi-Fi Hotspot), **`eth+`** (Ethernet Tethering), **`rndis+`** & **`usb+`** (USB Tethering).
   - Phối hợp thông minh `tether_offload_disabled` qua marker `/dev/.scr01_doh_active` cùng `scr01_vpn_hotspot`.
   - `DohBootstrapDns` với IPv4 Anycast gán sẵn (**AdGuard**, **Cloudflare**, **Control D**, **Mullvad**, **NextDNS**) và bootstrap UDP/53 trực tiếp cho tên miền riêng.
   - Timeout **`4.5s` thân thiện với VPN**, **`30p` serve-stale**, fallback 3 IP, circuit breaker, chặn DoT (`853` — `SCR01_DOH_FWD`), rule `ip rule pref 5104` cho phản hồi local và tự khôi phục ngay khi nhận **`WIFI_AP_STATE_CHANGED`**.
5. **Tinh chỉnh sạc & nhiệt độ**:
   - Giới hạn ngắt sạc theo % pin và tự tạm dừng/tiếp tục sạc theo ngưỡng nhiệt độ.
   - Hỗ trợ cơ chế locale boot tạm thời `vi-VN` (giữ `persist.sys.locale=en-US` an toàn trên bộ nhớ máy khi cold boot, đồng bộ với [`scr01_vietnamese` `v1.2.1`](../../modules/scr01_vietnamese/README.vi.md)).
   - Ghi log kiểm toán qua bộ đệm RAM (an toàn cho eMMC).
   - Tự khởi chạy ngay sau khi root qua `/data/adb/service.d/99-scr01-utilities-boot.sh`.
6. **Bot điều khiển Telegram gọn nhẹ chống spam**:
   - `/wifi` (trạng thái 2.4/5 GHz + mật khẩu ẩn spoiler)
   - `/signal` (thông số sóng 4G/5G và cell lân cận không che nhờ Root)
   - `/data` (đồng bộ chuẩn SI với `MHSHome` + tra gói cước qua SMS `888`/`191`/`9199`)
   - `/send` (gửi SMS từ xa)
7. **Giao diện One UI 3.1**: hỗ trợ Sáng / Tối / Theo hệ thống, song ngữ **EN / VI**, hộp thoại **Giới thiệu** One UI (`⋮ → Giới thiệu`) và liên kết sâu từ mục **Tiện ích** của `MHSHome` (`open_tab`: `"hardware"`, `"sms"`, `"files"`, `"tweaks"`).

## Cài đặt & Cấp quyền Root (KernelSU-Next)

1. Tải **`SCR01-Utilities-v1.2.5.apk`** tại [SCR01-Modules Releases (`scr01_utilities-v1.2.5`)](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_utilities-v1.2.5) và cài đặt.
2. Mở **KernelSU-Next Manager → Superuser**.
3. Bật quyền root cho **SCR01 Utilities**.
4. Mở **SCR01 Utilities** và cấp các quyền được hỏi (để dùng SMS đầy đủ, hãy giữ [`scr01_sms_receive`](../../modules/scr01_sms_receive/README.vi.md) đang bật).

## Build từ source

Yêu cầu: **JDK 17**, **Android SDK** (`compileSdk 34`, `minSdk 26`, `targetSdk 30`).

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew testDebugUnitTest verifyLib7zzSha256 assembleRelease --no-daemon
```

## Ghi nhận & Tham khảo

- Tác giả: **`quydang04`** ([quydang04/SCR01-Modules](https://github.com/quydang04/SCR01-Modules))
- [`topjohnwu/libsu`](https://github.com/topjohnwu/libsu) (Apache-2.0 — thư viện root IPC)
- [`Square OkHttp`](https://github.com/square/okhttp) (Apache-2.0 — HTTP / DoH client)
- [`7-Zip`](https://www.7-zip.org/) của Igor Pavlov (`lib7zz`, LGPL / BSD — engine nén/giải nén)
