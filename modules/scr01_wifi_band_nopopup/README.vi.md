# SCR01 Wi-Fi 2.4GHz/5GHz Direct Switch (No Popup) (`v1.0.2`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Module **KernelSU-Next** chạy dạng systemless cho **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, firmware `SCR01KDU1AVK2`).

Tác giả: **`quydang04`**

## Những popup được gỡ bỏ

Khi chuyển băng tần hotspot Wi-Fi giữa **2.4 GHz** và **5 GHz** hoặc bật Wi-Fi AP ở chế độ 5 GHz, `MHSHome` gốc luôn hiện hộp thoại cảnh báo Indoor/Outdoor, bộ đếm ngược 30 giây và popup xác nhận OK. Module này bỏ qua trực tiếp cả 3 điểm hiển thị popup:

1. `WifiFrequencyBandActivity.saveBandConfiguration()` — áp dụng ngay **2.4 GHz** hoặc **5 GHz** khi bấm Lưu mà không hiện `showDialogDeviceUsage()` hay hộp thoại OK.
2. `WifiApWarning.onCreate()` — bỏ qua `DIALOG_WIFI_AP_INDOOR_WARNING` và bật phát hotspot ngay lập tức.
3. `WifiApDongleSwitchEnabler` — bỏ qua `SHOW_INDOOR_WARNING_DIALOG` và popup thông báo sau khi đổi băng tần, nhưng vẫn giữ lại các thông báo lỗi thực sự (ví dụ: không có SIM).

## Yêu cầu

- Samsung SCR01 (`SM-H412J`) đúng firmware **`SCR01KDU1AVK2`**.
- [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next đã bật **`scr01_scroot_menu` `1.7.28`** (cung cấp `scbspatch` và `MHSHome.apk` nền có menu SCRoot Home & cử chỉ vuốt lên mở Apps).

## Lệnh thủ công (quyền root)

```sh
# Áp dụng ngay
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/apply.sh

# Rollback (giữ lại module)
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh

# Rollback và tắt tự chạy qua các lần reboot
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh --disable

# Rollback và gỡ ở lần reboot tiếp theo
/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_wifi_band_nopopup/rollback.sh --remove

# Xem log
cat /data/adb/modules/scr01_wifi_band_nopopup/service.log
```
