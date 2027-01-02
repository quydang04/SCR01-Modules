# SCR01 NetTool (`v1.1.2`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Ứng dụng Android độc lập cho **Samsung Galaxy 5G Mobile Wi-Fi SCR01** đã root (`SM-H412J`, Android 11, KernelSU-Next), kết hợp **Theo dõi sóng 4G/5G (SA & NSA)**, **Public IPv4/IPv6/GeoIP** và **Đổi TTL / Hop Limit 3 tầng bằng quyền Root** với daemon C `NFQUEUE` siêu nhẹ thiết kế riêng cho kernel gốc `4.14.186` của SCR01.

Tác giả: **`quydang04`**

## Tính năng

### 1. Đo sóng (`Signal Monitor`)
- Sử dụng thư viện [`mroczis/netmonster-core`](https://github.com/mroczis/netmonster-core) (`1.3.0`).
- Giao diện **Samsung One UI 3.1** gọn gàng (chế độ Tối / Sáng / Theo hệ thống, song ngữ Việt & Anh, kèm hộp thoại **Giới thiệu** One UI tại `⋮ → Giới thiệu`).
- **Thước đo sóng 4 vạch** kèm nhãn chất lượng (`Rất tốt` / `Tốt` / `Trung bình` / `Yếu`), `RSRP`, `RSRQ`, `SINR` và `RSSI`.
- **Hiển thị gộp tất cả các trạm (All-Cells)**: **4G LTE**, **5G NR (SA & NSA)**, **3G** và **2G** (cả cell chính & lân cận) với đầy đủ `PCI`/`PSC`/`BSIC`, `eNB`/`ECI`/`NCI`, `TAC`/`LAC`, `CQI` và ước tính khoảng cách `TA`.
- **Giải mã tần số & băng tần 3GPP**: tự quy đổi LTE `EARFCN` và 5G `NR-ARFCN` sang băng tần, tần số downlink (MHz) và chế độ duplex (`FDD`/`TDD`).
- **Chi tiết mạng**: chế độ (`5G NSA`, `5G SA`, `4G+ CA`, `4G LTE`), PLMN, nhà mạng SIM, tổng băng thông gộp, tốc độ DL/UL thời gian thực, **Public IPv4 / IPv6 / GeoIP**, Mobile IP (`rmnet0`) và Hotspot IP (`swlan0` / `rndis*`).
- **Biểu đồ lịch sử RSRP tối giản** (tối ưu shader cached, không cấp phát lại mỗi khung hình).
- **Cơ sở dữ liệu TAC/eNB cục bộ**: nhập/xuất JSON/CSV offline, gắn thẻ nhanh trong app và mở thẳng **CellMapper** (tự chép `eNB` và mở bản đồ trạm Việt Nam khi MCC là 452).

### 2. Đổi TTL / Hop Limit bằng Root (`TTL Changer`)
- Cơ chế 3 tầng an toàn cho kernel gốc SCR01 (`4.14.186` — không có target `xt_TTL`/`xt_HL` nhưng hỗ trợ `CONFIG_NETFILTER_NETLINK_QUEUE` + matcher `ttl`/`hl`):
  1. **Tầng 1 (`sysctl`)**: ghi `/proc/sys/net/ipv4/ip_default_ttl` và `/proc/sys/net/ipv6/conf/*/hop_limit`.
  2. **Tầng 2 (`iptables`/`ip6tables` gốc)**: tự dùng `-j TTL` / `-j HL` trên kernel hỗ trợ.
  3. **Tầng 3 (daemon C `NFQUEUE` — `libttl_nfq.so`)**: double-fork (`PPID=1`), buffer netlink 128 KB / 4 MB, `maxlen = 8192`, `NFQA_CFG_F_FAIL_OPEN`, `--queue-bypass`, lọc `-m ttl ! --ttl-eq` / `-m hl ! --hl-eq` ngay trong kernel, tính lại checksum IPv4 đầy đủ, ghi lại Hop Limit IPv6 và `recv()` blocking không tốn CPU khi rảnh.
- Mức chọn nhanh **`64`**, **`65`**, **`128`** hoặc tùy chỉnh `1–255` (mặc định **`64`** cho TTL di động trên `POSTROUTING` cho Windows, iOS, Android và macOS).
- Chain riêng `SCR01_TTL_POST` phủ `rmnet+`, `v4-rmnet+`, `ccmni+` và `seth_lte+`.
- **Công tắc BẬT/TẮT tổng**: khôi phục sạch `TTL = 64`, gỡ chain, dừng daemon và trả lại thiết lập `tether_offload_disabled` ban đầu.
- Hỗ trợ **công tắc Tether Offload**, **tự áp dụng khi khởi động** (`BOOT_COMPLETED` + hook `service.d` chạy ngay sau khi root), **dịch vụ Keep-Alive** (`NetworkCallback` + watchdog `60s`), **Widget màn hình chính**, **ô Cài đặt nhanh (Quick Settings)** và `TtlToggleReceiver` (`com.scr01.nettool.ACTION_TOGGLE_TTL`).

### 3. Tích hợp ngăn kéo `MHSHome`
Hỗ trợ mở thẳng tab qua Intent extra `open_tab` (`"signal"` / `"ttl"`) với `launchMode="singleTop"`, đi kèm **[`scr01_vietnamese v1.2.1`](../../modules/scr01_vietnamese/README.vi.md)**:
- **Tiện ích → Đo sóng** mở thẳng tab Đo sóng.
- **Tiện ích → Thay đổi TTL** mở thẳng tab Đổi TTL.

## Cấp quyền Root trong KernelSU-Next

Mặc định KernelSU-Next ẩn quyền `su` với app mới cài:
1. Cài `SCR01-NetTool-v1.1.2.apk` từ [SCR01-Modules Releases (`scr01_nettool-v1.1.2`)](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_nettool-v1.1.2).
2. Mở **KernelSU-Next Manager → Superuser**.
3. Bật quyền root cho **SCR01 NetTool**.
4. Mở **SCR01 NetTool** và bấm **Làm mới** (hoặc cấp quyền vị trí/điện thoại nhanh bằng nút **Tự cấp quyền qua Root** trong app).

> **Lưu ý**: App không bao giờ chạm vào phân vùng modem/firmware hay node `/dev/ccci_*` của MediaTek.

## Build từ source

Yêu cầu: **JDK 17**, **Android SDK** (`compileSdk 34`, `minSdk 26`, `targetSdk 30`), **NDK `25.1.8937393`** & **CMake `3.22.1`**.

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew testDebugUnitTest assembleDebug --no-daemon
```

APK đầu ra: `app/build/outputs/apk/debug/app-debug.apk` (gồm cả `arm64-v8a` và `armeabi-v7a` của `libttl_nfq.so`).

## Giấy phép & Ghi nhận

- Phát hành theo **MIT License** — xem [LICENSE](LICENSE).
- Tính năng đo sóng dùng [`mroczis/netmonster-core`](https://github.com/mroczis/netmonster-core) (Apache-2.0).
- Kiến trúc đổi TTL được viết mới hoàn toàn (tham khảo ý tưởng từ [`aleksey-saenko/TTLChanger`](https://github.com/aleksey-saenko/TTLChanger)).
