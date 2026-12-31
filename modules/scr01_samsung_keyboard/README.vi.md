# SCR01 Samsung Keyboard (Full One UI 3.1) (`v1.0.0`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Module **KernelSU-Next** chạy dạng systemless giúp mở khóa toàn bộ **bàn phím Samsung One UI 3.1** bản đầy đủ (`com.samsung.android.honeyboard` `5.3.00.55`) có sẵn trong **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware **`SCR01KDU1AVK2`**).

Tác giả: **`quydang04`**

## Những gì được mở khóa

Trên SCR01 đã cài sẵn APK bàn phím Samsung đầy đủ 79.5 MB (có SwiftKey, XT9, EmojiCore, giao diện tiếng Việt và kiểu gõ Telex/VNI/Ease), nhưng `/vendor/etc/floating_feature.xml` bật `SEC_FLOATING_FEATURE_COMMON_SUPPORT_MHS_DONGLE=TRUE` nên `HoneyBoard` tự giới hạn về chế độ rút gọn của bộ phát Wi-Fi.

Thay vì sửa `/vendor/etc/floating_feature.xml` (vì `/system/framework/services.jar` cũng đọc file này), module chỉ vá riêng `HoneyBoard.apk` bằng một file delta `BSDIFF40` siêu nhỏ và bind-mount dạng systemless khi boot:

- Khôi phục đầy đủ **Cài đặt One UI 3.1** bị ẩn: Giao diện (Themes), Bàn phím tương phản cao, Kích thước & độ trong suốt, Chế độ (Tiêu chuẩn / Một tay / Nổi), Ký hiệu tùy chỉnh, Kiểu & bố cục và Nhập thông minh.
- Khôi phục **layout điện thoại Samsung Galaxy chuẩn** (`base/j/b->K()` → `"VN"`, cô lập riêng trong HoneyBoard): hàng phím dưới gọn gàng không có mũi tên `< >` kiểu Nhật, ký hiệu phụ `(` `)` chuẩn trên phím `o`/`p`, bỏ mục `Tùy chọn nhập Japanese` rườm rà và khôi phục **thanh công cụ One UI quốc tế đầy đủ** (tự chuyển đổi preference toolbar MHS/Nhật cũ đúng 1 lần mà vẫn giữ nguyên từ vựng đã học và cài đặt người dùng).
- Mở lại tính năng **tải gói ngôn ngữ** (`SUPPORT_BLOCK_NETWORK=false`), bao gồm **Tiếng Việt** (`Telex`, `VNI`, `Ease`).
- Vô hiệu hóa `CommonSettingsFragmentCompat.queryNonIndexableKeys()` để hết crash khi thoát Cài đặt bàn phím (vì SCR01 dùng `SettingsIntelligence` của AOSP thay cho `SettingSearchProvider` của Samsung).
- Giữ nguyên chữ ký platform (`b378e95c`), `seinfo=platform` và `android.uid.honeyboard`.

## Yêu cầu

- Samsung SCR01 (`SM-H412J`) đúng firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next đã bật `scr01_scroot_menu` hoặc `scr01_overview_bridge` (cung cấp `scbspatch`).
- `/system/bin/bzip2` và `/data/adb/ksu/bin/busybox`.

## Cam kết an toàn

- Không phân phối APK của Samsung — chỉ gồm file delta `BSDIFF40` nhỏ gọn (`patch/HoneyBoard.bsdiff`).
- Không bao giờ chỉnh sửa `/system`, `/vendor`, `/optics`, `/prism`, `floating_feature.xml` hay `cscfeature.xml`.
- Kiểm tra SHA-256 trước và sau khi bind-mount theo cơ chế fail-closed, tự rollback nếu health check lỗi.

## Lệnh thủ công (quyền root)

```sh
# Áp dụng ngay
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/apply.sh

# Rollback (giữ lại module)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh

# Rollback và tắt tự chạy qua các lần reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh --disable

# Rollback và gỡ ở lần reboot tiếp theo
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_samsung_keyboard/rollback.sh --remove

# Xem log
cat /data/adb/modules/scr01_samsung_keyboard/service.log
```
