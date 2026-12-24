# SCR01 Hardware & System Survey (Read-Only)

- **Ngày khảo sát:** `2026-12-24`
- **Phương pháp:** 100% **Chỉ đọc (Read-Only)** — đọc mã nguồn local tại `E:\Project\SCR01\SCR01-Modules` và chạy lệnh khảo sát qua `adb shell "su -c sh"` trên thiết bị thật. **Không ghi vào bất kỳ node `/sys`, `/proc`, `/config` hay phân vùng hệ thống nào.**
- **Thiết bị:** Samsung Galaxy 5G Mobile Wi-Fi **SCR01** (`SM-H412J`), serial `***REDACTED***`
- **Firmware:** `KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys`
- **Ghi chú bảo mật:** Đã che mật khẩu Wi-Fi (`***REDACTED***`), SSID thực tế (`***REDACTED_SSID***`), ICCID/IMSI đầy đủ và serial number.

---

## Phần 1A — Khảo sát mã nguồn local trong repo (`E:\Project\SCR01\SCR01-Modules`)

### 1. `apps/scr01-nettool`

#### Tech Stack & Build Config
| Mục | Giá trị thực tế |
| --- | --- |
| `applicationId` / `namespace` | `com.scr01.nettool` |
| Gradle / AGP / Kotlin | AGP `8.5.2`, Kotlin `1.9.24`, Java/Kotlin target `17` |
| SDK | `compileSdk 34`, `minSdk 26`, `targetSdk 30` |
| NDK / CMake | `ndkVersion '25.1.8937393'`, CMake `3.22.1`, `ANDROID_PLATFORM=android-26` |
| ABI Filters | `arm64-v8a`, `armeabi-v7a` (`useLegacyPackaging true`) |
| Build Features | `viewBinding true`, `buildConfig true` (không Compose) |
| Thư viện chính | `app.netmonster:core:1.3.0`, `androidx.core:core-ktx:1.13.1`, `activity-ktx:1.9.2`, `appcompat:1.7.0`, `material:1.12.0`, `constraintlayout:2.1.4`, `recyclerview:1.3.2`, `lifecycle-{runtime,viewmodel}-ktx:2.8.6`, `kotlinx-coroutines-android:1.8.1` |

#### Giao diện Calm One UI 3.1 (Tokens kế thừa)
- **Light (`res/values/colors.xml`):** `oneui_bg=#F2F2F2`, `oneui_card=#FFFFFF`, `oneui_surface_variant=#EAEAEA`, `oneui_accent=#0381FE`, `oneui_master_on=#DCEBFF`, `oneui_master_off=#E4E4E4`, `oneui_master_text_on=#0066CC`, `oneui_master_text_off=#111111`, `oneui_text_primary=#111111`, `oneui_text_secondary=#737373`, `oneui_divider=#E8E8E8`, `oneui_warning_bg=#FFF4E5`, `oneui_warning_text=#B25E00`, `oneui_error_text=#C62828`.
- **Dark AMOLED (`res/values-night/colors.xml`):** `oneui_bg=#000000`, `oneui_card=#171717`, `oneui_surface_variant=#242424`, `oneui_accent=#3E91FF`, `oneui_master_on=#1A2B42`, `oneui_master_off=#242424`, `oneui_master_text_on=#5FA8FF`, `oneui_master_text_off=#F5F5F5`, `oneui_text_primary=#F5F5F5`, `oneui_text_secondary=#8E8E8E`, `oneui_divider=#262626`, `oneui_warning_bg=#2A2115`, `oneui_warning_text=#E5B567`, `oneui_error_text=#E57373`.
- **Signal colors:** Light (`#2E7D32` / `#558B2F` / `#C67C00` / `#C62828` / `#8E8E8E`), Dark (`#6DD58C` / `#A5D675` / `#E5B567` / `#E57373` / `#7A7A7A`).
- **Theme & Component:** `Theme.Material3.DayNight.NoActionBar`, `OneUiSwitch` kế thừa `Widget.Material3.CompoundButton.MaterialSwitch` (thumb trắng, `trackDecorationTint=@android:color/transparent`), cardbo góc `26dp` (`bg_oneui_card.xml`), chip bo góc `14dp` (`bg_oneui_chip*.xml`).
- **Layout:** `MainActivity` `launchMode="singleTop"`, hỗ trợ intent extra `open_tab` (`"signal"` / `"ttl"`). Top bar `52dp` (portrait) / `44dp` (landscape); `BottomNavigationView` phẳng `elevation="0dp"`, `60dp` (portrait) / `54dp` (landscape), `itemActiveIndicatorStyle="@null"`. Có `layout-land/` và `values-vi/`.
- **Signal Monitor:** dùng `NetMonsterFactory.get(appContext).getCells()` (`app.netmonster:core:1.3.0`) + `TelephonyManager` (`serviceState`, `cellBandwidths`, `duplexMode`, `TrafficStats.getMobileRxBytes()/TxBytes()`). Lưu ý trong `SignalRepository.kt` có sẵn quét IPv4 theo thứ tự `rmnet*`, `v4-rmnet*`, `ccmni*`, `seth_lte*` (WAN) và `swlan*`, `ap*`, `softap*`, `rndis*` (Hotspot).

#### Cơ chế TTL / Hop Limit (`TtlEngine.kt`, `TtlCoordinator.kt`, `TtlKeepAliveService.kt`, `TtlPreferences.kt`, `ttl_nfq.c`)
- **Kiến trúc 3 tầng:** Kernel gốc `4.14.186` của SCR01 **không có** `xt_TTL`/`xt_HL` target (`# CONFIG_IP_NF_TARGET_TTL is not set`, `# CONFIG_IP6_NF_TARGET_HL is not set`) nhưng **có** `CONFIG_NETFILTER_NETLINK_QUEUE=y` và matcher `CONFIG_NETFILTER_XT_MATCH_HL=y` (`ttl`/`hl`).
  1. **Tier 1 (`sysctl`):** ghi `/proc/sys/net/ipv4/ip_default_ttl` và `/proc/sys/net/ipv6/conf/*/hop_limit`.
  2. **Tier 2 (`iptables -j TTL` / `ip6tables -j HL`):** không khả dụng trên kernel gốc SCR01.
  3. **Tier 3 (C `NFQUEUE` daemon — đang dùng thực tế trên SCR01):**
     - Binary: `libttl_nfq.so` (chạy double-fork daemon, `PPID=1`), tham số:
       `"<nativeLibraryDir>/libttl_nfq.so" --daemon --queue 64 --ttl <TTL> --ipv6 <0|1> --pidfile /data/local/tmp/scr01_ttl_nfq.pid --logfile /data/local/tmp/scr01_ttl_nfq.log`
     - `iptables`/`ip6tables -w 2 -t mangle`: tạo chain riêng **`SCR01_TTL_POST`**, chèn `POSTROUTING 1 -j SCR01_TTL_POST`, lặp qua các interface `rmnet+`, `v4-rmnet+`, `ccmni+`, `seth_lte+` với rule:
       - IPv4: `-o <iface> -m ttl ! --ttl-eq <TTL> -j NFQUEUE --queue-num 64 --queue-bypass`
       - IPv6: `-o <iface> -m hl ! --hl-eq <TTL> -j NFQUEUE --queue-num 64 --queue-bypass`
     - Tùy chọn mặc định: `settings put global tether_offload_disabled 1` (lưu giá trị gốc vào `orig_tether_offload` trong SharedPreferences để khôi phục khi tắt).
- **File cấu hình trạng thái (`TtlPreferences.kt`):**
  - Đường dẫn trên máy: `/data/data/com.scr01.nettool/shared_prefs/scr01_nettool_prefs.xml`
  - Các key hiện tại trên máy: `ttl_enabled=false`, `ttl_value=64`, `ttl_mode=AUTO`, `apply_ipv6=true`, `apply_on_boot=true`, `keep_alive=true`, `disable_tether_offload=true`, `theme_mode=SYSTEM`.
- **Giao diện IPC hiện có của `scr01-nettool`:**
  - `TtlToggleReceiver` (exported): `com.scr01.nettool.ACTION_TOGGLE_TTL` (chỉ đảo bật/tắt master switch, **chưa có** action set giá trị TTL cụ thể như `ACTION_SET_TTL`).
- **CẢNH BÁO XUNG ĐỘT QUAN TRỌNG:**
  - `TtlKeepAliveService` đăng ký `NetworkCallback` + **watchdog 60s** gọi `TtlCoordinator.verifyAndRepair()`. Nếu `SCR01 Utilities` tự ý sửa `SCR01_TTL_POST` hoặc giết `libttl_nfq.so` mà không cập nhật trạng thái/prefs của `com.scr01.nettool` (hoặc không đi qua IPC của `nettool`), watchdog của `nettool` sẽ **ghi đè ngược lại cấu hình cũ** sau tối đa 60 giây.

---

### 2. `modules/scr01_sms_receive` (`v0.1.6`)

- **Thư mục trạng thái:** `/data/adb/scr01_sms_receive_state/` (`run.log`, journal: `installed`, `firmware`, `role`, `role_changed`, `enabled`, `doze_whitelisted`, `apn_numeric`, `apn_id`, `apn_requested`, `volte`, `volte_changed`, `smsip`, `smsip_changed`, `preferred`, `phone_restart_boot`, `active_boot`, `transaction`).
- **Cơ chế hoạt động:**
  1. Kiểm tra `ro.build.fingerprint == KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys`.
  2. Chờ `sys.boot_completed=1`, `gsm.sim.state=LOADED`, và service của `com.scr01.scroot` (`AutoRootService` / `ManualFlowGuardService`) hoàn tất.
  3. Bind-mount `AccentColorCinnamonOverlay.apk` (`bool/config_sms_capable=true`, SHA-256 `be3101f4...`) đè lên `/product/overlay/AccentColorCinnamon/AccentColorCinnamonOverlay.apk` trong mount namespace của PID `1`, `system_server`, `zygote64`, `zygote`, `com.android.phone`, và `com.google.android.permissioncontroller` (nếu đang chạy).
  4. Reset `idmap2d` và bật overlay `com.android.theme.color.cinnamon`.
  5. Bootstrap `android.app.role.SMS` bằng cách `pm disable-user` → `pm enable` (fallback `cmd role add-role-holder --user 0 android.app.role.SMS "$APP"`).
  6. Thêm `$APP` vào Doze whitelist (`dumpsys deviceidle whitelist "+$APP"`), ghi journal `doze_whitelisted`.
  7. Tạo IMS APN riêng (`name='SCR01 SMS module v1 IMS'`, `apn=ims`, `type=ims`, `carrier_enabled=1`). **Rule VinaPhone `45202`:** hàm `ims_protocol_for_numeric()` ép `protocol=IP` & `roaming_protocol=IP` (IPv4-only) vì VinaPhone từ chối `IPV4V6` với `cause=14 (NAS_SIGNALLING)`; các nhà mạng khác dùng `IPV4V6`. Tự migrate khi đổi SIM.
  8. Bật switch `volte` và `smsip` qua `content://com.sec.ims.settings/imsswitch`.
  9. Khởi động lại `com.android.phone` đúng 1 lần mỗi boot (`phone_restart_boot`) để làm mới cache `isSmsCapable`.
  10. **Surfing UID 1000 bypass:** nếu `/data/adb/modules/Surfing` đang bật, chèn `-m owner --uid-owner 1000 -m comment --comment scr01-sms-module-v1 -j RETURN` vào đầu 4 chain (`iptables mangle BOX_LOCAL`, `iptables nat CLASH_DNS_LOCAL`, `ip6tables mangle BOX_LOCAL`, `ip6tables mangle CLASH_DNS_LOCAL`) và chạy `watch_surfing_bypass` kiểm tra định kỳ (5s/15s).
- **Mọi chỗ hard-code `org.fossify.messages`:**
  1. `common.sh:7` — `APP=org.fossify.messages`
  2. `common.sh:46` — trong `role()` awk script: `else if(value=="org.fossify.messages") print value; else exit 1` *(sẽ báo lỗi từ chối nếu bất kỳ app nào khác, kể cả `com.scr01.utilities`, đang giữ SMS role)*
  3. `common.sh:51,56` — `app_enabled()` và `doze_whitelisted()` dùng `$APP`
  4. `common.sh:134-150` — `ensure_fossify()` tải và cài `FossifyOrg/Messages` `1.10.1` nếu thiếu `$APP`
  5. `apply.sh:144-166` và `rollback.sh:25-39,65-73` — thao tác role, Doze whitelist, enable state theo `$APP`.
- **Lưu ý Android 11 thực tế:** `cmd role get-role-holders --user 0 android.app.role.SMS` trả về **`Unknown command: get-role-holders`**. Phải đọc qua `dumpsys role` (giống hàm `role()` trong `common.sh`).

### 3. Các module liên quan khác trong repo
- **`scr01_vietnamese v1.1.5`:** thêm nhóm **Tiện ích** trong drawer `MHSHome` (`Tin nhắn` → `org.fossify.messages`, `Đo sóng` → `com.scr01.nettool` `open_tab=signal`, `Thay đổi TTL` → `com.scr01.nettool` `open_tab=ttl`); đồng thời giữ bền vững giới hạn Data Usage của `MHSHome` qua reboot bằng `mhs_ap_version=SCR01_KEEP_DATA_USAGE` và các khóa `scr01_bak_mhs_data_usage_*` trong `settings system`. Bind-mount RRO tiếng Việt lên `IconPackRoundedSystemUI` và `IconPackRoundedAndroid` (không xung đột `AccentColorCinnamon`).
- **`scr01_wifi_band_nopopup v1.0.1`:** chỉ patch bytecode UI `MHSHome.apk` để bỏ popup cảnh báo 2.4/5GHz Indoor/Outdoor & OK; **không** can thiệp `WifiService`, `WifiConfigStoreSoftAp.xml` hay `hostapd`.
- **`SCRoot/docs/rooted-wifi-fix.md`:** kernel KSU của SCRoot bỏ qua refresh credential đối với tiến trình trong init domain để `wpa_supplicant`/`hostapd` giữ đúng SELinux exec transition. Tuyệt đối không đụng chạm bind-mount `MHSHome.apk` hay các init domain Wi-Fi.

---

## Phần 1B — Khảo sát trực tiếp thiết bị SCR01 qua ADB (Chỉ đọc)

### 1. Hệ thống, Firmware, Kernel, SELinux & Root/Modules
- **Kernel:** `Linux localhost 4.14.186-24165939 #1 SMP PREEMPT Thu Nov 10 15:23:33 KST 2022 aarch64` (Android clang 11.0.1)
- **SELinux:** `Permissive`
- **Root:** `su -v` → `3.3.0:KernelSU`
- **Thuộc tính hệ thống chính (`getprop`):**
  - `ro.product.model=SCR01`, `ro.product.device=SCR01`, `ro.product.name=SCR01_jp_kdi`
  - `ro.product.board=k6853v1_64_titan_mhs`, `ro.board.platform=mt6853`, `ro.hardware=mt6853`
  - `ro.build.display.id=RP1A.200720.012.SCR01KDU1AVK2`
  - `ro.build.version.release=11`, `ro.build.version.sdk=30`, `ro.build.version.security_patch=2021-12-01`
  - `gsm.version.baseband=SCR01KDU1AVK2`, `ro.bootloader=SCR01KDU1AVK2`
  - `ro.csc.sales_code=KDI`, `ro.csc.country_code=JP`
  - `ro.product.cpu.abilist=arm64-v8a,armeabi-v7a,armeabi`
  - `ro.treble.enabled=true`, `ro.vndk.version=30`
  - `ro.boot.verifiedbootstate=green`, `ro.boot.vbmeta.device_state=locked`, `ro.boot.veritymode=enforcing`
- **Cmdline nổi bật:** `androidboot.fstab_suffix=emmc`, `androidboot.dram_info=01,07,00,3G`, `lcdtype=10146337`, `androidboot.warranty_bit=0`, `has_battery_removed=0`.
- **Kernel config (`/proc/config.gz`, quyền `-r--r--r--`):**
  - `CONFIG_NETFILTER_NETLINK_QUEUE=y`
  - `CONFIG_NETFILTER_XT_MATCH_HL=y`
  - `CONFIG_NETFILTER_XT_MATCH_MAC=y` *(quan trọng cho `SCR01_BLOCK`)*
  - `# CONFIG_NETFILTER_XT_TARGET_HL is not set`
  - `# CONFIG_IP_NF_TARGET_TTL is not set`
  - `# CONFIG_IP6_NF_TARGET_HL is not set`
  - `CONFIG_ZRAM=y`, `# CONFIG_ZRAM_WRITEBACK is not set`
  - `CONFIG_INPUT_TOUCHSCREEN=y`, `CONFIG_TOUCHSCREEN_SYNAPTICS_TCM=y`
- **Các module đang cài trong `/data/adb/modules/` (8 module, tất cả `disable=0`, `remove=0`):**
  1. `meta-overlayfs` (`1.3.1-scr01.3`, metamodule)
  2. `scr01_intl_net_icons` (`v1.0.0`)
  3. `scr01_overview_bridge` (`0.4.36`)
  4. `scr01_samsung_keyboard` (`v1.0.0`)
  5. `scr01_scroot_menu` (`1.7.28`)
  6. `scr01_sms_receive` (`0.1.6`)
  7. `scr01_vietnamese` (`v1.1.5`)
  8. `scr01_wifi_band_nopopup` (`v1.0.1`)
  - *Ghi chú:* Hiện **chưa có** module "Auto-5GHz" riêng nào cài trên máy (chỉ có `scr01_wifi_band_nopopup`).

### 2. CPU, SoC MT6853V/NZA, Topology & Power
- **SoC:** `MT6853V/NZA` (8 nhân ARMv8 big.LITTLE, hỗ trợ `aes`, `pmull`, `sha1`, `sha2`, `crc32`, `atomics`, `lrcpc`, `asimddp`).
- **Topology & Xung nhịp (`mt-cpufreq`, governor mặc định `schedutil`):**
  - `policy0` (`cpu0..5`, LITTLE, `pkg=0`, `part=0xd05` Cortex-A55, `cpu_capacity=366`): `500–2000 MHz` (16 mức: `2000000` ... `500000` kHz).
  - `policy6` (`cpu6..7`, BIG, `pkg=1`, `part=0xd0b` Cortex-A76, `cpu_capacity=1024`): `725–2000 MHz`.
  - Governors khả dụng: `ondemand userspace powersave performance schedutil`.
- **CPUIDLE:** có đến `state4` (`s2idle`).
- **Node MediaTek:** `/proc/ppm/` (`policy_status`, `dump_cluster_{0,1}_dvfs_table`, `enabled`), `/sys/devices/system/cpu/eas/`, `/proc/mtk_lpm/`, `/proc/mtk_battery_cmd/`, `/proc/mtkcooler/`.

### 3. GPU (Mali-G57), Màn hình, Cảm ứng & Kiểm tra `aot_enable`
- **GPU:**
  - `/sys/class/misc/mali0/device/gpuinfo` → `Mali-G57 3 cores r0p0 0x9093`
  - `/proc/gpufreq/gpufreq_opp_dump` → 19 OPP (`[00] 730000 kHz` đến `[18] 390000 kHz`)
  - `/proc/gpufreq/gpufreq_var_dump` → đọc được `freq`, `gpu_loading`, `g_max_upper_limited_idx`, `g_min_lower_limited_idx`
  - `ro.opengles.version=196610` (OpenGL ES 3.2), `ro.hardware.egl=meow`, `ro.hwui.use_vulkan=` (trống).
- **Màn hình & Backlight:**
  - Panel: `/sys/class/lcd/panel/lcd_type` → `BOE_9AD221` (`window_type=9a d2 21`)
  - Độ phân giải: `720 x 1480`, `60.0 fps`, `320 dpi` (`density=2.0`)
  - Backlight IC: `lm36274` (I2C `0-0011`), node `/sys/class/backlight/panel/`: `brightness` (`0..306`), `max_brightness=306`, `actual_brightness`, `bl_power`.
- **Cảm ứng & KẾT QUẢ `aot_enable` (QUAN TRỌNG):**
  - IC cảm ứng: `synaptics_tcm` trên SPI (`spi1.0`, `sec_touchscreen`, `/dev/input/event1`, `EV=b`, `KEY=420` — **không có `KEY_WAKEUP`**).
  - `/sys/class/sec/tsp/cmd_list` **KHÔNG CÓ `aot_enable`**, không có lệnh Double-Tap to Wake / LPWG / wake gesture nào. Chỉ có đúng 19 lệnh factory/grip:
    `fw_update`, `get_fw_ver_bin`, `get_fw_ver_ic`, `get_threshold`, `get_x_num`, `get_y_num`, `run_dynamic_range_test_read`, `run_dynamic_range_test_read_all`, `run_open_short_test_read`, `run_open_short_test_read_all`, `run_noise_test_read`, `run_noise_test_read_all`, `get_gap_data_x_all`, `get_gap_data_y_all`, `factory_cmd_result_all`, `check_connection`, `get_crc_check`, `set_grip_data`, `dead_zone_enable`.
  - **Kết luận:** **Double-Tap to Wake (`aot_enable`) không được driver cảm ứng SCR01 hỗ trợ.** Không được ghi `aot_enable` vào `/sys/class/sec/tsp/cmd`.

### 4. RAM, ZRAM, PSI & Storage (**ĐÍNH CHÍNH: eMMC 5.1, KHÔNG PHẢI UFS 2.1**)
- **RAM:** Phần cứng **3GB LPDDR4X** (`androidboot.dram_info=01,07,00,3G`), Linux báo `MemTotal: 2,428,292 kB` (~2.31 GiB khả dụng cho OS), `MemAvailable: 840,112 kB` (~820 MB lúc idle).
- **ZRAM:** `/dev/block/zram0`, `disksize=2684354560` (2.5 GiB), `comp_algorithm=[lz4]` (`lzo lzo-rle [lz4] deflate`), `mm_stat` đọc tốt (`463732736 134683787 149786624 ...`).
- **PSI:** Đủ 3 file đọc được: `/proc/pressure/cpu`, `/proc/pressure/io`, `/proc/pressure/memory`.
- **Storage thực tế (ĐÍNH CHÍNH LỚN):**
  - **KHÔNG có `/sys/block/sda`** (không phải UFS 2.1).
  - SCR01 dùng **Samsung eMMC 5.1** tại `/dev/block/mmcblk0` (`scheduler=noop deadline [cfq]`).
  - Thông tin sức khỏe eMMC tại `/sys/devices/platform/bootdevice/mmc_host/mmc0/mmc0:0001/`:
    - `name=DX68MB`, `manfid=0x000015` (Samsung), `oemid=0x0100`, `date=09/2022`, `fwrev=0x0000000000000004`, `serial=***REDACTED***`
    - `pre_eol_info=0x01` (Normal)
    - `life_time=0x01 0x01` (0–10% SLC/MLC wear)
- **Phân vùng & Mã hóa (`df -h`):**
  - `/data` (`/dev/block/dm-10`, `f2fs`, `rw`): **23G total / 2.2G used / 21G free** (`10%`), mã hóa FBE (`ro.crypto.type=file`, `ro.crypto.volume.filenames_mode=aes-256-cts`).
  - Phân vùng chỉ đọc (`ext4`, `ro`): `/` (`dm-4`, 1.8G, 99%), `/vendor` (`dm-5`, 429M, 99%), `/product` (`dm-6`, 163M, 100%), `/odm` (`dm-7`, 3.9M), `/prism` (`dm-8`, 775M), `/optics` (`dm-9`, 23M).
  - `/cache` (`mmcblk0p53`, 976M), `/efs` (`mmcblk0p3`, 3.8M), `/mnt/vendor/efs` (`mmcblk0p2`, 3.8M), `/mnt/vendor/nvdata` (`mmcblk0p30`, 59M), `/mnt/vendor/nvcfg` (`mmcblk0p29`, 27M).

### 5. Pin, PMIC (`MT6360` + `sec-battery`), Thermal & USB Gadget

#### Danh sách power supply
`ac`, `battery`, `charger`, `mtk-ac`, `mtk-charger`, `mtk-fg-battery`, `mtk-usb`, `otg`, `usb`, `wireless`.

#### Charger IC & Fuel Gauge (đã xác minh qua `dmesg` & `sysfs`)
- Charger IC: **MediaTek `MT6360`** (`mt6360_pmu_chg`, PDIC hỗ trợ tới `15000 mW`, `ICC=3000mA`, `FCC=2400mA`, `FV: VOTER_AGING_STEP=4270mV`, `CHGEN=2`).
- Pin: `batt_type=GH43-05049A+AA1TA21GS+XXXXXXX`, `technology=Li-ion`, `charging_type=PDIC`, `hv_charger_status=1`.

#### Đơn vị thực tế (CẢNH BÁO KHÔNG ĐƯỢC ĐOÁN MÒ!)
| Đường dẫn | Giá trị mẫu | Đơn vị thật | Ghi chú |
| --- | --- | --- | --- |
| `/sys/class/power_supply/battery/voltage_now` | `4255000` | **µV** (chia 1,000,000 → `4.255 V`) | khác đơn vị với `mtk-fg-battery` |
| `/sys/class/power_supply/mtk-fg-battery/voltage_now` | `4255` | **mV** | |
| `/sys/class/power_supply/battery/current_now` | `1787` | **mA** (dương = đang sạc) | |
| `/sys/class/power_supply/battery/current_avg` | `1759` | **mA** | |
| `/sys/class/power_supply/battery/batt_current_ua_now` | `1503700` | **µA** | chính xác hơn `current_now` |
| `/sys/class/power_supply/battery/temp` | `347` | **°C × 10** (`34.7°C`) | |
| `/sys/class/power_supply/battery/chg_temp` | `409` | **°C × 10** (`40.9°C`) | IC sạc MT6360 |
| `/sys/class/power_supply/battery/charge_full_design` | `5000000` | **µAh** (`5000 mAh`) | |
| `/sys/class/power_supply/mtk-fg-battery/charge_full` | `2946000` | **µAh** (`2946 mAh`?) | lệch thiết kế; cần kiểm chứng (`cisd_fullcaprep_max=2946`) |
| `/sys/class/power_supply/battery/charge_counter` | `2445180` | **µAh** | |
| `/sys/class/power_supply/battery/fg_asoc` | `100` | **%** (Age State of Charge) | |
| `/sys/class/power_supply/battery/battery_cycle` | `10229` | **0.01 chu kỳ** (`~102.29` chu kỳ?) | đối chiếu `mtk-fg-battery/cycle_count=24` |
| `/sys/class/power_supply/battery/capacity` | `83` | **%** | |
| `/sys/class/power_supply/battery/time_to_full_now` | `2493` | **giây** (~41 phút) | `mtk-fg-battery` báo `106` |

#### Các node ứng viên điều khiển Charging Cutoff / Battery Idle (chỉ đọc, chưa test ghi)
| Node | Quyền & Owner | Giá trị hiện tại | Ghi chú kỹ thuật |
| --- | --- | --- | --- |
| `/sys/class/power_supply/battery/siop_level` | `-rw-rw-r-- system radio` | `100` | Ứng viên chính hạn dòng / giữ mức sạc (cần dry-run kiểm tra có về ~0mA không) |
| `/sys/class/power_supply/battery/store_mode` | `-rw-rw-r-- system sdcard_rw` | `0` | Chế độ trưng bày Samsung (thường giữ 60–70% hoặc ngắt sạc theo firmware) |
| `/sys/class/power_supply/battery/batt_slate_mode` | `-rw-rw-r-- system radio` | `0` | Thường ngắt hoàn toàn VBUS → pin tự xả (không phải Battery Idle) |
| `/sys/class/power_supply/battery/normal_mode_bypass` | `-rw-rw-r-- system radio` | *(trống)* | Node bypass chế độ thường (chưa rõ hành vi trên MT6360) |
| `/proc/mtk_battery_cmd/en_power_path` | `-rw-r----- root root` | `1` | MTK power path enable (`0` có thể ngắt đường sạc/cấp nguồn) |
| `/proc/mtk_battery_cmd/current_cmd` | `-rw-r----- root root` | `0 0` | MTK current limit command |
| `/proc/mtk_battery_cmd/en_safety_timer` | `-rw-r----- root root` | `0` | Safety timer |

> **Quan trọng:** Chưa ghi thử bất kỳ node nào trong Bước 1. Cần làm **dry-run có giám sát `current_now`/`batt_current_ua_now` & `ac/online`** ở giai đoạn kiểm thử để phân biệt chính xác node nào cho **Battery Idle thật (dòng pin ≈ 0 mA, giữ nguồn sạc)** vs **ngắt sạc để pin tự xả**.

#### Kết quả Dry-run Thực nghiệm Điều khiển Sạc (`2026-12-24`, `cap=98%`, `PDIC`)
| Node & giá trị thử | `status` | `ac/online` | `batt_current_ua_now` | Khôi phục về mặc định | Kết luận an toàn |
| --- | --- | --- | --- | --- | --- |
| Baseline | `Charging` | `1` | `+602,500 µA` | — | Bình thường |
| `siop_level = 0` (8s) | `Charging` | `1` | `+590,000 µA` | `100` → OK | **Không ngắt sạc** (`incurr/chgcurr = INT_MAX`) |
| `store_mode = 1` (8s) | `Discharging` | `1` | `-437,900 µA` | **`echo 0` KHÔNG xóa được (`store_mode` kẹt ở `1`!)** | **CẤM DÙNG** (`VOTER_STORE_MODE` kẹt `CHGEN=0`, cần reboot để reset!) |
| `batt_slate_mode = 1` (8s) | `Discharging` | `0` | `-322,800 µA` | `0` → **`ac=1` ngay lập tức (OK)** | **Node DUY NHẤT an toàn & đảo ngược được** (Discharge Cutoff, **không** phải Battery Idle → dùng Hysteresis `80%/60%`, fail-safe `<20%`) |

#### Ánh xạ Thermal Zones (đơn vị `°C × 1000`, trừ `sec-*-thermistor` là `°C × 10`)
| Zone / Path | Type | Giá trị mẫu | Ánh xạ thật |
| --- | --- | --- | --- |
| `thermal_zone4` | `mtktscpu` | `41404` | **CPU** (`41.4°C`) |
| `thermal_zone1` | `mtktsAP` | `41000` | **AP / Board** (`41.0°C`) |
| `/sys/class/sec/sec-ap-thermistor/temperature` | — | `393` | **AP Thermistor** (`39.3°C`, ×10) |
| `thermal_zone2` | `mtktsbtsmdpa` | `40000` | **Modem 4G PA** (`40.0°C`) |
| `thermal_zone3` | `mtktsbtsnrpa` | `37000` | **Modem 5G NR PA** (`37.0°C`) |
| `/sys/class/sec/sec-cp-thermistor/temperature` | — | `372` | **CP Modem** (`37.2°C`, ×10) |
| `/sys/class/sec/sec-pa-thermistor/temperature` | — | `397` | **PA** (`39.7°C`, ×10) |
| `thermal_zone7` | `mtktswmt` | `32000` | **Wi-Fi / Connsys** (`32.0°C`) |
| `/sys/class/sec/sec-wf-thermistor/temperature` | — | `385` | **Wi-Fi Thermistor** (`38.5°C`, ×10) |
| `thermal_zone23` | `mtktscharger` | `41000` | **Charger IC MT6360** (`41.0°C`) |
| `thermal_zone6` | `mtktspmic` | `39115` | **PMIC MT6359** (`39.1°C`) |
| `thermal_zone25` | `battery` | `34700` | **Pin (thật)** (`34.7°C`) |
| `thermal_zone8..21` | `tzts1..14` | `38010..42290` | Cảm biến die phụ trên SoC |
| `thermal_zone0` | `mtktsbattery` | `25000` | **BỎ QUA** (giá trị tĩnh giả `25°C`) |
| `thermal_zone22` | `mtk-fg-battery` | `112500` | **BỎ QUA** (raw ADC, không phải °C) |
| `thermal_zone5` | `mtktspa` | `-127000` | **BỎ QUA** (không gắn cảm biến) |

#### USB Gadget & Xác minh `rndis,adb`
- Hiện tại: `sys.usb.config=mtp,adb`, `persist.sys.usb.config=mtp,adb`, `sys.usb.state=mtp,adb`, `sys.usb.configfs=1`, `sys.usb.controller=musb-hdrc`.
- Type-C PD 3.0 (`5-004e`): `power_operation_mode=usb_power_delivery`, `data_role=[device]`, `power_role=[sink]`.
- **Xác minh trực tiếp trong `/vendor/etc/init/hw/init.mt6853.usb.rc:175-186`:**
  ```rc
  on property:sys.usb.config=rndis,adb
      setprop vendor.usb.pid 0x6864

  on property:sys.usb.ffs.ready=1 && property:sys.usb.config=rndis,adb
      setprop vendor.usb.state ${sys.usb.config}
      mkdir /config/usb_gadget/g1/functions/rndis.gs4
      write /config/usb_gadget/g1/configs/b.1/strings/0x409/configuration "rndis_adb"
      write /config/usb_gadget/g1/idProduct ${vendor.usb.pid}
      symlink /config/usb_gadget/g1/functions/rndis.gs4 /config/usb_gadget/g1/configs/b.1/f1
      symlink /config/usb_gadget/g1/functions/ffs.adb /config/usb_gadget/g1/configs/b.1/f2
      write /config/usb_gadget/g1/UDC ${vendor.usb.controller}
      setprop sys.usb.state ${sys.usb.config}
  ```
- **Lệnh hệ thống hỗ trợ:** `svc usb setFunctions rndis` (giữ nguyên `,adb` nếu `adb_enabled=1` và đồng thời kích hoạt Android `Tethering` vì `tetherableUsbRegexs: [usb\d, rndis\d]`).

### 6. Modem 4G/5G, RIL, SIM & Trạng thái SMS/IMS
- **SIM đang cắm:** VinaPhone (`45202`, `subId=8`, `gsm.sim.state=LOADED`), `gsm.version.ril-impl=Samsung RIL v4.0`.
- **Sóng thực tế (`dumpsys telephony.registry`):**
  - LTE B3 (`EARFCN 1300`, `20 MHz`, `RSRP=-69`, `RSRQ=-9`, `SINR=21`, `CQI=14`).
  - 5G NR EN-DC (`nrState=CONNECTED`, `isNrAvailable=true`, `isEnDcAvailable=true`, `mCellBandwidths=[20000, 100000]`, `ssRsrp=-97`, `ssRsrq=-11`, `ssSinr=10`).
- **Node CCCI (`/dev/ccci_*`, `/dev/ttyC0..6`, `/sys/kernel/ccci/`):** hiện diện đầy đủ — **CHỈ ĐỌC / TUYỆT ĐỐI KHÔNG GHI**.
- **SMS / IMS:** `cmd overlay lookup android android:bool/config_sms_capable` = `true`; `com.android.phone` = `true`; `scr01_sms_receive_state/run.log` báo `Active: capability true, role=org.fossify.messages, phone pid=7422`; `rmnet1` UP (IMS IPv4-only `11.5.117.184/24`).

### 7. Mạng Di động, TTL, Wi-Fi Hotspot (`swlan0`), Clients, Data Usage & DNS/Hosts
- **Tên interface thực tế:**
  - Dữ liệu di động (WAN): **`rmnet0`** (IPv4 + IPv6, `UP`, default route)
  - IMS PDN: **`rmnet1`** (IPv4-only, `UP`)
  - Wi-Fi Hotspot (SoftAP): **`swlan0`** (`ro.vendor.wifi.sap.interface=swlan0`, `192.168.77.149/24` + IPv6 link-local/global) — **KHÔNG phải `ap0`**! (mặc dù prop `wifi.tethering.interface` ghi `ap0` nhưng thực tế Tethering & `hostapd` chạy trên `swlan0`).
  - Wi-Fi STA: **`wlan0`** (`ScanOnlyModeState`).
- **Công cụ có/không:**
  - `iw`: **MISSING (không có trên máy)**
  - `hostapd_cli`: **CÓ** (`/vendor/bin/hostapd_cli`, ctrl socket `/data/vendor/wifi/hostapd/ctrl/swlan0`)
  - `wpa_cli`: `/vendor/bin/wpa_cli`
  - `ip`: `/system/bin/ip`, `iptables`: `/system/bin/iptables`, `ip6tables`: `/system/bin/ip6tables`, `dnsmasq`: `/system/bin/dnsmasq`, `busybox`: `/data/adb/ksu/bin/busybox`.
- **iptables / Netfilter:**
  - Hỗ trợ `mac` match (`CONFIG_NETFILTER_XT_MATCH_MAC=y`) ở cả IPv4 & IPv6 → thiết kế chain riêng **`SCR01_BLOCK`** trong bảng `filter` (`FORWARD`) hoàn toàn khả thi và tách biệt khỏi `mangle` (`SCR01_TTL_POST`) và `nat`.
  - Hiện tại `mangle POSTROUTING` sạch (`ttl_enabled=false`). `ip_default_ttl=64`, `ipv6_hop_limit=64`.
- **Cấu hình SoftAP & khả năng đổi SSID/mật khẩu:**
  - Lưu trữ bền vững: `/data/misc/apexdata/com.android.wifi/WifiConfigStoreSoftAp.xml` (`Version=3`, `ApBand`, `Channel`, `SSID`, `Passphrase`, `HiddenSSID`, `SecurityType`, `MaxNumberOfClients`, `BlockedClientList`, `AllowedClientList`).
  - Runtime: `/data/vendor/wifi/hostapd/hostapd_swlan0.conf` (`interface=swlan0`, `ctrl_interface=/data/vendor/wifi/hostapd/ctrl`).
  - `cmd wifi start-softap` ghi rõ: *"doesn't activate internet tethering"*. Do đó, đổi SSID/mật khẩu an toàn cần đi qua `IWifiManager` / `ISemWifiManager` API (giữ nguyên `ApBand`/`Channel`) và để `Tethering` tự quản lý đường mạng.
- **Data Usage bền vững:**
  - `dumpsys netstats` lưu sẵn lịch sử theo giờ (`bucketDuration=3600`) bền vững qua các lần reboot, phân nhóm theo `subscriberId` của SIM trên `rmnet0` (mẫu: `st=1798077600 rb=12061 rp=22 tb=12544 tp=28`).
  - Ngưỡng gói cước của `MHSHome` nằm ở `settings system mhs_data_usage_month_max`, `mhs_data_usage_days_max` + backup `scr01_bak_*`.
- **DNS Hotspot & Systemless AdBlock:**
  - DHCP (`swlan0:67`) do `system_server` quản lý (`enableLegacyDhcpServer=false`).
  - DNS (`127.0.0.1:53`, `192.168.77.149:53`, IPv6 `swlan0:53`) do `/system/bin/dnsmasq` phục vụ với args:
    `--keep-in-foreground --no-resolv --no-poll --dhcp-authoritative --dhcp-option-force=43,ANDROID_METERED --pid-file --listen-mark 0xf0063 --user root --address=/galaxy.mobilewifi/192.168.1.1`
    → **KHÔNG có cờ `--no-hosts`**, nên `dnsmasq` đọc `/etc/hosts` (`/system/etc/hosts`, `ro`) và reload khi nhận `SIGHUP`.
  - **LƯU Ý QUAN TRỌNG:** Máy hiện đang bật Private DNS hệ thống: `private_dns_mode=hostname`, `private_dns_specifier=54ffe5.dns.nextdns.io`. `/system/etc/hosts` chỉ chặn được truy vấn DNS đi qua `dnsmasq` cục bộ (client Wi-Fi dùng DNS router); không chặn truy vấn DoT/DoH đi thẳng qua cổng 853/443 của thiết bị client hoặc Private DNS của Android.

### 8. Device-Tree, Bus/IC, Cảm biến, Codec, DRM & Âm thanh
- **Device-Tree:** `model=MT6853V/NZA`, `compatible=mediatek,MT6853`.
- **I2C IC nổi bật:** `0-0011 lm36274` (LCD backlight), `5-001a subpmic_pmic`, `5-0034 subpmic` (MT6360), `5-004e usb_type_c`, `5-0064 subpmic_ldo`, `3-0008 nfc`, `6-0034 speaker_amp`.
- **SPI:** `spi1.0` (`synaptics_tcm`).
- **Sensors:** `No Sensors on the device` (`devInitCheck : -19`).
- **DRM:** `Can't find service: media.drm`.
- **Audio:** `--- no soundcards ---`.
- **Media Codecs:** chỉ thấy bộ giải mã âm thanh SEC/Google (`c2.sec.amr*`, `c2.sec.flac`, `c2.sec.aac`, `c2.sec.mp3`, `c2.android.*`, `OMX.google.*`).
