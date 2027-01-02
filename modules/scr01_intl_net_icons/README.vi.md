# SCR01 International 5G & 4G+ Status Icons (`v1.0.2`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Module **KernelSU-Next** chạy dạng systemless cho **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware `SCR01KDU1AVK2`).

Tác giả: **`quydang04`**

## Tính năng

1. **Biểu tượng 5G đóng khung chuẩn quốc tế 2 trạng thái** (dùng sẵn drawable gốc trong `SystemUI.apk`):
   - `5G_CONNECTED` (`stat_sys_data_connected_5g_connected`, khung đặc) khi đang kết nối 5G (`networkType=1000`).
   - `5G_AVAILABLE` (`stat_sys_data_connected_5g_available`, khung rỗng) khi đang ở 4G LTE trong vùng phủ 5G NSA (`networkType=1001`).
2. **Hiển thị `4G` / `4G+` (Carrier Aggregation)**:
   - `4G` (`stat_sys_data_connected_4g`) khi dùng LTE thường.
   - `4G+` (`stat_sys_data_connected_4g_plus`) khi đang gộp sóng CA (`NETWORK_TYPE_LTE_CA`, `OVERRIDE_NETWORK_TYPE_LTE_CA` hoặc `OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO`).

## Yêu cầu

- Samsung SCR01 (`SM-H412J`) đúng firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next đã bật **`scr01_overview_bridge` `0.4.38`** (cung cấp `scbspatch` và `SystemUI.apk` nền đã khôi phục Apps/Recents).
- `/system/bin/bzip2` và `/data/adb/ksu/bin/busybox` (có sẵn trên SCRoot).

## Cơ chế hoạt động (Không chứa binary gốc)

Module **chỉ** đi kèm 2 file vá `BSDIFF40` siêu gọn (tổng ~290 KB):
- `patch/SystemUI.bsdiff` (vá `classes2.dex` của `scr01_overview_bridge/generated/SystemUI.apk` để bật `5G_CONNECTED`, `5G_AVAILABLE` và `4G_PLUS`).
- `patch/cscfeature.bsdiff` (gỡ `UseOneShapedIcon` khỏi `CscFeature_SystemUI_ConfigOpBranding5GIcon` và đặt `CscFeature_SystemUI_ConfigOpBrandingLTEWideBandIcon=4G+` trong `cscfeature.xml` mã hóa OMC).

Khi boot (sau khi `scr01_overview_bridge` kích hoạt xong), `apply.sh` tự tạo file đã vá vào `$MODDIR/generated/`, kiểm tra đúng SHA-256, bind-mount vào namespace của `init` (`nsenter -t 1 -m`), chỉ khởi động lại `com.android.systemui` và chạy health check (tự rollback nếu có lỗi).

## Cam kết an toàn

- Không bao giờ ghi vào `/system`, `/optics`, `/prism` hay `SystemUI.apk` gốc.
- Không đụng tới `scr01_sms_receive` hay overlay `com.android.theme.color.cinnamon`.
- Không khởi động lại `com.android.phone`.
- Mọi thay đổi đều là bind-mount runtime 100%; reboot khi tắt module hoặc chạy `rollback.sh` là về nguyên bản.

## Lệnh thủ công (quyền root)

```sh
# Áp dụng ngay
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/apply.sh

# Rollback (giữ lại module)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh

# Rollback và tắt tự chạy qua các lần reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh --disable

# Rollback và gỡ ở lần reboot tiếp theo
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_intl_net_icons/rollback.sh --remove

# Xem log
cat /data/adb/modules/scr01_intl_net_icons/service.log
```
