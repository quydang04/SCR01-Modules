# SCR01 Vietnamese Language Pack (`v1.2.1`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Module **KernelSU-Next** chạy dạng systemless giúp bổ sung ngôn ngữ **Tiếng Việt (`vi-VN`)** theo đúng chuẩn thuật ngữ **Samsung One UI** cho **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware **`SCR01KDU1AVK2`**).

Tác giả: **`quydang04`**

## Những gì được Việt hóa

1. **`MHSHome` (Giao diện chính & Cài đặt bộ phát)** — *chỉ dùng bản vá `BSDIFF40` siêu gọn, không phân phối APK gốc của Samsung*:
   - **Tùy chọn ngôn ngữ thứ 5 `Tiếng Việt`** ngay trong **Cài đặt → Ngôn ngữ** (`LanguageActivity` / `LanguageSettings`).
   - **Nhóm lối tắt `Tiện ích` (`Shortcuts`)** ngay dưới mục **Root** theo thứ tự ưu tiên **SCR01 NetTool** trước (**Đo sóng / `Signal`** → `open_tab="signal"`, **Thay đổi TTL / `Change TTL`** → `open_tab="ttl"`), sau đó đến từng tab của **SCR01 Utilities** (**Phần cứng / `Hardware`** → `open_tab="hardware"`, **Tin nhắn / `Messages`** → app SMS mặc định / `com.scr01.utilities` `open_tab="sms"`, fallback về `org.fossify.messages` / `CATEGORY_APP_MESSAGING`, **Tệp tin / `Files`** → `open_tab="files"`, **Tinh chỉnh / `Tweaks`** → `open_tab="tweaks"`); nhãn tự đổi theo ngôn ngữ đang chọn (Anh/Việt).
   - **602 chuỗi**, **11 array nhãn** và **12 plural** dịch chuẩn phong cách Samsung One UI (tham khảo từ chuỗi Samsung chính thức có sẵn trong `MHSWebUI`, `SetupWizardMHS`, `MHSRestore` của SCR01).
   - Sửa lỗi crash `DecimalFormat` do dấu phẩy thập phân (`NumberFormatException`) trong `MainActivity` / `ArcProgress` / `DataUsage` khi chạy `vi-VN` bằng cách ghim `Locale.Category.FORMAT` về `Locale.US` qua `CoreComponentFactory`, trong khi giao diện & resource vẫn hiển thị `vi-VN`.
   - **Cơ chế locale runtime `vi-VN` tạm thời khi boot**: luôn giữ `persist.sys.locale` và `Settings.System.system_locales` ở `en-US` trên bộ nhớ máy để mỗi lần cold boot `MHSHome` gốc khởi chạy sạch sẽ, không còn crash `NumberFormatException`; sau khi xác minh xong `MHSHome.apk` đã vá và 2 overlay tiếng Việt mới áp `vi-VN` trong RAM (đi kèm `SCR01 Utilities`).
   - **Lưu lại giới hạn Data Usage qua các lần reboot** (ngăn `MHSHome` reset dung lượng 30 ngày / 3 ngày, ngưỡng cảnh báo/giới hạn, ngày bắt đầu chu kỳ và các công tắc về mặc định `15.0 GB`) bằng cách chặn `resetDataUsageSettingsToDefault()`, ghim `mhs_ap_version=SCR01_KEEP_DATA_USAGE`, sao lưu thay đổi vào `scr01_bak_*` qua `DataUsagePersist` và khôi phục 1 lần mỗi boot trong `apply.sh`.
   - **Sửa lỗi xoay ngang toàn hệ thống** cho mọi màn hình con của `MHSHome` và các app hỗ trợ xoay bằng cách đồng bộ `Settings.System.user_rotation` và `accelerometer_rotation=0` cùng `mhs_requested_orientation` trong `MainActivity.applySystemRotation()` (`onCreate`/`toggleOrientation`) và `apply.sh`.
   - **Sửa màu cảnh báo Data Usage 3 ngày / 1 tháng & lỗi tràn `ArcProgress` >100%** (dùng cửa sổ `getUntilTodayData` đang hiển thị thay vì `getUntilYesterdayData`, tính lại cờ `mhs_warning_reached`/`mhs_limit_reached` qua `DataUsageUtils.syncMonthWarningLimitFlags()` và kẹp giá trị vòng cung trong khoảng `[0, max]`).
   - Hỗ trợ đầy đủ cả nền **`scr01_wifi_band_nopopup`** (`MHSHome_nopopup.bsdiff`) lẫn **`scr01_scroot_menu`** (`MHSHome_scroot.bsdiff`).
2. **`SystemUI` (Quick Settings, Thông báo, Màn hình khóa, Pin, Recents)** — *RRO overlay sạch chỉ chứa `values-vi` (`payload/SystemUIViOverlay.apk`, 236 chuỗi)*:
   - Bind-mount đè lên `/product/overlay/IconPackRoundedSystemUI/IconPackRoundedSystemUIOverlay.apk` (không đụng tới icon/màu sắc/drawable; không xung đột với `scr01_overview_bridge` hay `scr01_intl_net_icons`).
3. **`framework-res` (Nút hệ thống, Menu nguồn, USB/Tethering/SIM/Bộ nhớ)** — *RRO overlay sạch chỉ chứa `values-vi` (`payload/FrameworkViOverlay.apk`, 64 chuỗi)*:
   - Bind-mount đè lên `/product/overlay/IconPackRoundedAndroid/IconPackRoundedAndroidOverlay.apk` (không xung đột với `AccentColorCinnamon` của `scr01_sms_receive`).

## Yêu cầu

- Samsung SCR01 (`SM-H412J`) đúng firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next đã bật **`scr01_scroot_menu`** (cung cấp `scbspatch` và `MHSHome.apk` gốc).
- `/system/bin/bzip2` và `/data/adb/ksu/bin/busybox`.

## Cách sử dụng

1. Cài `scr01_vietnamese-v1.2.1.zip` trong **KernelSU-Next → Modules → Install** rồi reboot.
2. Mở **Cài đặt → Cài đặt hệ thống → Ngôn ngữ**, chọn **Tiếng Việt** rồi lưu lại.

## Lệnh thủ công (quyền root)

```sh
# Áp dụng ngay
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/apply.sh

# Rollback (giữ lại module)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh

# Rollback và tắt tự chạy qua các lần reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh --disable

# Rollback và gỡ ở lần reboot tiếp theo
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_vietnamese/rollback.sh --remove

# Xem log
cat /data/adb/modules/scr01_vietnamese/service.log
```
