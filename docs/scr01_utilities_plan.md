# SCR01 Utilities — Kế hoạch Kiến trúc Kỹ thuật & Ma trận An toàn

- **Phiên bản tài liệu:** `1.0` (Chờ phê duyệt trước khi tạo project & viết code)
- **Ngày lập:** `2026-12-24`
- **Cơ sở khảo sát:** [scr01_hardware_survey.md](scr01_hardware_survey.md) (100% Read-Only trên `SM-H412J` / `SCR01KDU1AVK2`)
- **Thiết bị mục tiêu:** Samsung Galaxy 5G Mobile Wi-Fi **SCR01** (`SM-H412J`, MediaTek `MT6853V/NZA`, `Mali-G57` 3 cores, `3GB LPDDR4X` / `2.31 GiB` Linux RAM + `2.5 GiB` ZRAM `lz4`, **Samsung eMMC 5.1 `DX68MB`**, Android 11, Kernel `4.14.186`, Root qua `SCRoot` / `KernelSU-Next 3.3.0`)
- **Nguyên tắc tối thượng:** An toàn phần cứng, ổn định 24/7, chống crash, không chạm phân vùng hệ thống gốc, không làm mất đường ADB/mạng, rollback sạch 100%.

---

## 0. Quyết định kiến trúc đã chốt (Grill-Me)

| # | Chủ đề | Quyết định đã khóa |
| --- | --- | --- |
| 1 | `applicationId` & Đồng bộ TTL | `com.scr01.utilities`. Giữ `com.scr01.nettool` làm **single owner** cho `libttl_nfq.so` + watchdog `TtlKeepAliveService`; mở rộng Broadcast IPC `com.scr01.nettool.ACTION_SET_TTL`. `SCR01 Utilities` & Telegram chỉ đọc trạng thái thật và gửi lệnh IPC (kèm nút mở nhanh `scr01-nettool`). |
| 2 | Patch `modules/scr01_sms_receive` | Patch tối thiểu hỗ trợ `target_app` động (ưu tiên `com.scr01.utilities`, fallback `org.fossify.messages`), sửa `role()` nhận `$APP` động; giữ nguyên 100% IMS VinaPhone `45202` IPv4-only, Surfing UID 1000 bypass và journal rollback. |
| 3 | Charging Cutoff & Thermal Guard | Thực nghiệm dry-run có giám sát dòng pin (ưu tiên `siop_level=0` → `store_mode=1` → fallback `batt_slate_mode=1`). Đạt Battery Idle thật dùng Hysteresis `80%/75%`; nếu xả pin dùng `80%/60%`. Thermal Guard: tạm ngắt `≥ 43°C` (hoặc charger IC `≥ 52°C`), sạc lại `≤ 39°C` (và `≤ 46°C`). Fail-safe khôi phục sạc mặc định dưới `20%` hoặc lỗi cảm biến; tự áp lại sau `SCRoot`. |
| 4 | Màn hình & Desk Monitor | **Bỏ `aot_enable`** (`synaptics_tcm` không hỗ trợ) và **bỏ Stay Awake** (bảo vệ đèn nền LCD `BOE_9AD221`). Gồm 3 tính năng: **Tắt màn hình 1 chạm (`KEYCODE_SLEEP`)**, **Telegram `/wake` (`KEYCODE_WAKEUP`)**, và **Telegram `/sleep` (`KEYCODE_SLEEP`)**. |
| 5 | Data Usage & SoftAP (`swlan0`) | Data Usage dùng `NetworkStatsManager` / fallback `dumpsys netstats` (theo `subscriberId`, bền vững qua reboot) + `/proc/net/dev` (`rmnet0`) tốc độ live, đồng bộ ngưỡng `MHSHome` (`mhs_data_usage_*`). SoftAP: M1 chỉ đọc + bật/tắt an toàn; M3 đổi SSID/mật khẩu qua `IWifiManager`/`ISemWifiManager` bảo toàn `ApBand`/`Channel`. |
| 6 | AdBlock, Client Block & Auto USB | AdBlock qua module KSU `scr01_adblock` (`/system/etc/hosts`) + `dnsmasq` `SIGHUP` (giữ nguyên NextDNS Private DNS, hiển thị lưu ý phạm vi chặn rõ ràng). Chặn client qua `/vendor/bin/hostapd_cli` + chain riêng `SCR01_BLOCK` (`filter FORWARD`, `xt_mac` IPv4+IPv6). Auto USB Tethering qua `svc usb setFunctions rndis` (giữ `rndis,adb`, PID `0x6864`). |
| 7 | Telegram Bot | Mặc định **TẮT** đến khi cấu hình Bot Token + `allowed_chat_id`. Hỗ trợ cả **Push-only** và **2 chiều** (long-polling 30s, exponential backoff `5s → 300s`). **Cấm `/sh`**, xác nhận 2 bước Inline Keyboard cho mọi lệnh mạnh, `/reconnect` tự bật lại data sau 10s, cảnh báo OTP/pin/nhiệt/data/MAC lạ, audit log cục bộ. |
| 8 | Binary `lib7zz.so` & File Manager | Dùng `7zz` `arm64-v8a` chính chủ từ `ip7z/7zip`, ghim SHA-256 tại `jniLibs/arm64-v8a/lib7zz.so` (`useLegacyPackaging = true`). Chặn cứng ghi/xóa hệ thống/EFS/NVRAM/dev/proc/sys; giữ trống `≥ 1 GB` `/data`; pre-scan `7zz l -slt` chống Zip Slip; sửa text `≤ 1 MB` (xem read-only `1–2 MB`, chặn `> 2 MB`). |
| 9 | Lối vào trên `MHSHome` | Bổ sung lối vào **SCR01 Utilities** trực tiếp trong nhóm **Tiện ích** của module `scr01_vietnamese` (tái tạo `MHSHome_nopopup.bsdiff` & `MHSHome_scroot.bsdiff`, cập nhật SHA-256 trong `common.sh`, giữ nguyên `Đo sóng`/`Thay đổi TTL` trỏ sang `scr01-nettool`). |
| 10 | Lộ trình triển khai | Chia **3 Milestone độc lập** (M1 / M2 / M3), mỗi milestone kèm kiểm thử read-only/dry-run bắt buộc trên SCR01 thật trước khi sang bước tiếp. |

---

## 1. Kiến trúc tổng thể & Kế thừa 100% Style `apps/scr01-nettool`

### 1.1. Vị trí project & Tech Stack
- **Đường dẫn:** `E:\Project\SCR01\SCR01-Modules\apps\scr01-utilities/`
- **Cấu hình build:**
  - AGP `8.5.2`, Kotlin `1.9.24`, Java/Kotlin target `17`
  - `namespace = "com.scr01.utilities"`, `applicationId = "com.scr01.utilities"`
  - `compileSdk 34`, `minSdk 26`, `targetSdk 30`
  - `ndk { abiFilters 'arm64-v8a' }` *(chỉ build `arm64-v8a` để tối ưu APK và dung lượng `/data`)*
  - `buildFeatures { viewBinding true; aidl true; buildConfig true }` *(không dùng Compose)*
  - `packagingOptions { jniLibs { useLegacyPackaging true } }` *(bắt buộc để chạy trực tiếp `lib7zz.so` từ `nativeLibraryDir`)*
- **Dependencies dự kiến (tối giản để nhẹ RAM 2.31 GiB):**
  - `com.github.topjohnwu.libsu:core` + `:service` + `:nio`
  - `app.netmonster:core:1.3.0` *(tái sử dụng từ `scr01-nettool`)*
  - `androidx.core:core-ktx:1.13.1`, `activity-ktx:1.9.2`, `appcompat:1.7.0`, `material:1.12.0`, `constraintlayout:2.1.4`, `recyclerview:1.3.2`, `lifecycle-runtime-ktx:2.8.6`, `lifecycle-viewmodel-ktx:2.8.6`, `kotlinx-coroutines-android:1.8.1`
  - `androidx.security:security-crypto:1.1.0-alpha06` *(EncryptedSharedPreferences cho Bot Token & `allowed_chat_id`)*
  - `com.squareup.okhttp3:okhttp:4.12.0` *(HTTP client nhẹ, cấu hình read timeout riêng cho Telegram long-polling 30s)*
  - Lưu trữ cục bộ: **SQLite thuần (`SQLiteOpenHelper`) hoặc JSON atomic file** cho danh sách MAC alias / Trusted MAC / audit log / data alert state *(tránh overhead RAM của Room + annotation processing nặng)*.

### 1.2. Giao diện Calm One UI 3.1
Kế thừa nguyên vẹn design system từ `apps/scr01-nettool`:
- **Light Mode (`values/colors.xml`):** BG `#F2F2F2`, Card `#FFFFFF`, Surface Variant `#EAEAEA`, Accent `#0381FE`, Master ON `#DCEBFF` / `#0066CC`, Master OFF `#E4E4E4` / `#111111`, Text `#111111` / `#737373`, Divider `#E8E8E8`, Warning `#FFF4E5` / `#B25E00`, Error `#C62828`.
- **Dark AMOLED (`values-night/colors.xml`):** BG `#000000`, Card `#171717`, Surface Variant `#242424`, Accent `#3E91FF`, Master ON `#1A2B42` / `#5FA8FF`, Master OFF `#242424` / `#F5F5F5`, Text `#F5F5F5` / `#8E8E8E`, Divider `#262626`, Warning `#2A2115` / `#E5B567`, Error `#E57373`.
- **Theme & Controls:** `Theme.Material3.DayNight.NoActionBar`, `OneUiSwitch`, card bo góc `26dp`, chip bo góc `14dp`, màu sóng organic (`signal_excellent`..`signal_unknown`).
- **Layout:**
  - Top Bar `52dp` (portrait) / `44dp` (landscape) + nút Refresh + Overflow menu (Ngôn ngữ VI/EN, Giao diện Sáng/Tối/Hệ thống, Trạng thái Root).
  - Global **Root Status Banner** (ẩn khi `CONNECTED`, hiện Calm One UI warning card khi đang chờ `SCRoot` hoặc `RootService` đang reconnect).
  - `BottomNavigationView` phẳng (`elevation="0dp"`, `60dp` portrait / `54dp` landscape, `itemActiveIndicatorStyle="@null"`), **4 tab:** `Hardware` / `SMS` / `Files` / `Tweaks`.
  - Hỗ trợ đầy đủ `layout-land/` và `values-vi/` + `values/`.

### 1.3. Cấu trúc mã nguồn (Single-Activity, không God-Activity)
```text
com.scr01.utilities/
├── Scr01App.kt
├── MainActivity.kt                  # launchMode=singleTop, deep-link open_tab, host 4 page
├── root/
│   ├── IScr01RootApi.aidl           # AIDL typed API cho RootService
│   ├── Scr01RootService.kt          # libsu RootService (:root process, uid=0)
│   ├── RootBridge.kt                # State machine, auto-reconnect, timeout wrapper
│   ├── SysNodeAllowlist.kt          # Danh sách node được phép ghi + regex validate
│   └── StructuredCommands.kt        # Allowlist command ID -> argv an toàn (không sh -c)
├── hardware/
│   ├── HardwareViewModel.kt
│   ├── HardwarePageController.kt    # page_hardware.xml
│   ├── HardwareRepository.kt        # Đọc tĩnh/động theo mapping đã xác minh
│   └── HardwareModels.kt
├── sms/
│   ├── SmsViewModel.kt
│   ├── SmsPageController.kt         # page_sms.xml
│   ├── SmsRepository.kt             # Engine thuần trích từ FossifyOrg/Messages
│   ├── SmsThreadActivity.kt         # Hội thoại & gửi tin nhắn
│   ├── SmsReceiver.kt               # SMS_DELIVER_ACTION + notif OTP quick-copy
│   ├── SmsStatusReceiver.kt         # Sent / Delivered
│   ├── MmsReceiver.kt               # Stub rỗng bắt buộc cho role SMS
│   ├── HeadlessSmsSendService.kt    # Stub tối thiểu RESPOND_VIA_MESSAGE
│   └── SmsHealthChecker.kt          # overlay lookup + dumpsys role + run.log
├── files/
│   ├── FilesViewModel.kt
│   ├── FilesPageController.kt       # page_files.xml
│   ├── RootFileEngine.kt            # libsu:nio + AIDL Os.lstat/chmod/chown
│   ├── PathSafetyGuard.kt           # Hard blocklist, StatFs >= 1GB, symlink checks
│   ├── ArchiveEngine.kt             # lib7zz.so wrapper, pre-scan Zip Slip, progress/cancel
│   └── TextEditorActivity.kt        # <=1MB edit, 1-2MB read-only, >2MB blocked
├── tweaks/
│   ├── TweaksViewModel.kt
│   ├── TweaksPageController.kt      # page_tweaks.xml
│   ├── NettoolTtlClient.kt          # Đọc TTL thật + gửi ACTION_SET_TTL IPC
│   ├── DataUsageEngine.kt           # NetworkStatsManager / dumpsys netstats + /proc/net/dev
│   ├── HotspotClientManager.kt      # hostapd_cli + ip neigh + SCR01_BLOCK + SoftAP
│   ├── ClientRegistryStore.kt       # MAC -> Alias, Trusted MAC (JSON/SQLite)
│   ├── ChargingThermalEngine.kt     # Dry-run detector, Hysteresis, fail-safe <20%
│   ├── UsbTetheringController.kt    # svc usb setFunctions rndis (giữ rndis,adb)
│   ├── AdblockModuleController.kt   # KSU scr01_adblock + dnsmasq SIGHUP
│   ├── ScreenPowerController.kt     # KEYCODE_SLEEP / KEYCODE_WAKEUP / Reboot / UI restart
│   ├── AdbWifiController.kt         # service.adb.tcp.port 5555
│   └── KsuModuleManager.kt          # /data/adb/modules/* status, disable toggle, log viewer
├── telegram/
│   ├── TelegramBotService.kt        # Foreground service nhẹ (chỉ chạy khi user bật)
│   ├── TelegramApiClient.kt         # OkHttp long-polling 30s + backoff 5s->300s
│   ├── TelegramCommandRouter.kt     # Router lệnh có cấu trúc (cấm /sh)
│   ├── TelegramConfirmStore.kt      # Inline Keyboard 2-step nonce (TTL 60s)
│   ├── TelegramSecurePrefs.kt       # EncryptedSharedPreferences (Token, chat_id)
│   └── TelegramAuditLogger.kt       # Audit log cục bộ (không bao giờ in token)
└── service/
    ├── BootCompletedReceiver.kt     # Chờ SCRoot hoàn tất trước khi áp Charging/Bot
    └── GuardForegroundService.kt    # Dịch vụ nền hợp nhất (nhẹ RAM) cho Charging/Thermal/Data/MAC alert
```

### 1.4. Hợp đồng tích hợp với Repo hiện có
1. **`apps/scr01-nettool` (sửa tối thiểu):**
   - Bổ sung action **`com.scr01.nettool.ACTION_SET_TTL`** vào `TtlToggleReceiver.kt` (giữ nguyên `ACTION_TOGGLE_TTL`):
     - Extras: `enabled: Boolean` (bắt buộc), `ttl_value: Int` (`1..255`, mặc định `64`), `caller: String` (log cục bộ).
     - Gọi `TtlCoordinator.applyConfig(...)` để cập nhật đồng bộ `scr01_nettool_prefs.xml`, `libttl_nfq.so`, `SCR01_TTL_POST`, `TtlKeepAliveService`, Widget và Quick Tile.
     - *(Tùy chọn an toàn)*: kiểm tra `ttl_value in 1..255` trước khi áp; nếu `enabled=false` gọi `TtlEngine.disable()`.
2. **`modules/scr01_sms_receive` (patch tối thiểu, giữ rollback):** xem chi tiết tại **Mục 3 — Module 2**.
3. **`modules/scr01_vietnamese` (bổ sung lối vào `SCR01 Utilities`):**
   - Thêm mục **SCR01 Utilities** vào drawer **Tiện ích** trong `MHSHome` (trỏ `com.scr01.utilities/.MainActivity`), giữ nguyên `Tin nhắn`, `Đo sóng` (`com.scr01.nettool` `open_tab=signal`), `Thay đổi TTL` (`com.scr01.nettool` `open_tab=ttl`).
   - Tái tạo cả 2 delta `patch/MHSHome_nopopup.bsdiff` và `patch/MHSHome_scroot.bsdiff`, cập nhật `DELTA_*_SHA` & `PATCHED_*_SHA` trong `common.sh`, kiểm chứng `scbspatch` và `rollback.sh` trên thiết bị.

---

## 2. Lớp Hybrid Root Engine dùng chung (`topjohnwu/libsu`)

### 2.1. Kiến trúc `Scr01RootService` duy nhất
- Một `RootService` duy nhất chạy dưới `uid=0` trong tiến trình riêng `:root`, giao tiếp qua Binder IPC (`IScr01RootApi.aidl`), dùng chung cho cả 4 module và `GuardForegroundService`/`TelegramBotService`:
  - `String readSysNode(String path)` — đọc 1 lần, giới hạn kích thước buffer (64 KB), xử lý EOF/ENOENT không throw exception sang UI.
  - `boolean writeSysNode(String path, String value)` — kiểm tra `SysNodeAllowlist` (đúng đường dẫn tuyệt đối + regex giá trị hợp lệ, từ chối mọi path ngoài allowlist).
  - `CommandResult execStructured(int cmdId, String[] args, int timeoutMs)` — thực thi `ProcessBuilder(argv)` trực tiếp (không ghép chuỗi `sh -c`), timeout mặc định `5–10s`, hủy được cho tác vụ nén/giải nén.
  - `FileStat statEntry(String path)` / `List<FileStat> listDir(String path)` / `int chmod(String path, int mode)` / `int chown(String path, int uid, int gid)` — gọi trực tiếp **`android.system.Os.lstat()` / `Os.chmod()` / `Os.chown()`** (không parse output `ls`).
  - `IBinder getFileSystemService()` — trả về `FileSystemManager.getService()` (`libsu:nio`) cho I/O stream tốc độ cao.

### 2.2. State Machine & Chịu lỗi (Chưa có Root / LMK Kill)
```mermaid
stateDiagram-v2
    [*] --> CHECKING
    CHECKING --> BINDING: Shell.getShell().isRoot == true
    CHECKING --> NO_ROOT_WAITING: Chưa cấp quyền / SCRoot chưa xong
    NO_ROOT_WAITING --> CHECKING: Auto-retry backoff (5s->15s->30s) hoặc nhấn Thử lại
    BINDING --> CONNECTED: onServiceConnected()
    BINDING --> RECONNECTING: Timeout / lỗi bind
    CONNECTED --> RECONNECTING: onServiceDisconnected() (LMK kill)
    RECONNECTING --> CHECKING: Delay 2s->5s->10s
```
- Khi ở trạng thái `NO_ROOT_WAITING` / `RECONNECTING`:
  - **Không crash, không đóng băng UI.**
  - Hiện banner Calm One UI *"Đang chờ quyền Root (SCRoot / KernelSU-Next)"* kèm nút **Thử lại**.
  - Các chức năng không cần root vẫn hoạt động bình thường: xem hộp thư SMS, đo sóng NetMonster, duyệt `/sdcard`.
- **Quy tắc code bắt buộc:**
  - Luôn dùng `ExtendedFile.newInputStream()` / `newOutputStream()` của `libsu:nio`; **cấm** dùng Kotlin stdlib `File.inputStream()` / `File.readText()` trên `ExtendedFile`/`SuFile`.
  - Mọi `readSysNode`/`execStructured` chạy trên `Dispatchers.IO`, bọc `try/catch` có timeout.

---

## 3. Thiết kế chi tiết 4 Module

### Module 1 — Hardware Info & Live Telemetry (`page_hardware.xml`)

- **Chip lọc ngang (6 nhóm):** `Tổng quan` · `SoC & GPU` · `Pin & Nhiệt` · `RAM & eMMC` · `Mạng & Modem` · `Hệ thống & IC`.
- **Polling policy:** Dữ liệu **Tĩnh** đọc 1 lần khi mở tab hoặc nhấn Refresh. Dữ liệu **Động** polling mỗi **`1500 ms`** (CPU/GPU/Pin/Nhiệt/RAM/Tốc độ mạng) trong `repeatOnLifecycle(Lifecycle.State.STARTED)` và **tự dừng ngay** khi chuyển tab khác hoặc xuống nền.

| Nhóm | Thông số | Nguồn đã xác minh ở Bước 1 | Quy đổi / Đơn vị | Loại |
| --- | --- | --- | --- | --- |
| Tổng quan | Model / Firmware / Baseband | `ro.product.model`, `ro.build.display.id`, `gsm.version.baseband` | Text | Tĩnh |
| Tổng quan | Kernel / Root / SELinux | `/proc/version`, `su -v`, `getenforce` | Text (`4.14.186`, `3.3.0:KernelSU`, `Permissive`) | Tĩnh |
| Tổng quan | Uptime / Loadavg | `/proc/uptime`, `/proc/loadavg` | `HH:mm:ss`, `1m/5m/15m` | Động |
| SoC & GPU | CPU Topology & Governors | `/sys/devices/system/cpu/cpufreq/policy{0,6}/*` | `6×A55` (500–2000 MHz), `2×A76` (725–2000 MHz), `schedutil` | Tĩnh |
| SoC & GPU | CPU Freq & Load per-core | `policy*/scaling_cur_freq`, `/proc/stat` | MHz, `%` | Động |
| SoC & GPU | GPU Info & OPPs | `/sys/class/misc/mali0/device/gpuinfo`, `/proc/gpufreq/gpufreq_opp_dump` | `Mali-G57 3 cores`, `390–730 MHz` | Tĩnh |
| SoC & GPU | GPU Freq / Load | `/proc/gpufreq/gpufreq_var_dump` | kHz→MHz, `%` | Động |
| SoC & GPU | Màn hình & Backlight | `/sys/class/lcd/panel/lcd_type`, `/sys/class/backlight/panel/brightness` | `BOE_9AD221` 720×1480 60Hz, `0..306` | Tĩnh/Động |
| Pin & Nhiệt | Mức pin / Trạng thái / Nguồn | `battery/{capacity,status,charging_type,hv_charger_status}` | `%`, `PDIC` | Động |
| Pin & Nhiệt | Điện áp pin | `battery/voltage_now` | **÷ 1,000,000 → `V`** (`mtk-fg-battery` là mV) | Động |
| Pin & Nhiệt | Dòng sạc / Công suất | `battery/batt_current_ua_now` (fallback `battery/current_now`) | **÷ 1,000 → `mA`** (`W = V × I`) | Động |
| Pin & Nhiệt | Nhiệt pin / IC sạc | `battery/temp`, `battery/chg_temp` | **÷ 10 → `°C`** | Động |
| Pin & Nhiệt | Thiết kế / Sức khỏe / Chu kỳ | `battery/{charge_full_design,fg_asoc,battery_cycle,batt_type}` | `5000 mAh`, `%`, `÷ 100` (ghi chú đối chiếu `mtk-fg-battery/cycle_count`) | Tĩnh |
| Pin & Nhiệt | Thermal Zones (thật) | `tz4` (CPU), `tz1` (AP), `tz2` (4G PA), `tz3` (5G NR PA), `tz7` (Wi-Fi), `tz23` (MT6360), `tz6` (MT6359), `tz25` (Battery) + `sec-{ap,cp,pa,wf}-thermistor` | `tz*`: **÷ 1000 °C**; `sec-*`: **÷ 10 °C** *(loại bỏ `tz0`, `tz5`, `tz22`)* | Động |
| RAM & eMMC | RAM & ZRAM | `/proc/meminfo`, `/sys/block/zram0/{disksize,comp_algorithm,mm_stat}` | `MemTotal 2.31 GiB`, `ZRAM 2.5 GiB [lz4]` | Động |
| RAM & eMMC | PSI Pressure | `/proc/pressure/{cpu,io,memory}` | `avg10/60/300` | Động |
| RAM & eMMC | eMMC 5.1 Health | `/sys/devices/platform/bootdevice/mmc_host/mmc0/mmc0:0001/{name,manfid,date,pre_eol_info,life_time}` | `Samsung DX68MB`, `0x01` (Normal), `0–10%` | Tĩnh |
| RAM & eMMC | Storage & FBE | `StatFs("/data")`, `/sys/block/mmcblk0/queue/scheduler`, `ro.crypto.*` | `23G f2fs`, `[cfq]`, `aes-256-cts` | Tĩnh/Động |
| Mạng & Modem | Sóng 4G/5G/CA/Band | `app.netmonster:core:1.3.0` + `TelephonyManager` | Operator, PLMN, EARFCN/NR-ARFCN, RSRP/RSRQ/SINR | Động |
| Mạng & Modem | IP & TTL live | `NetworkInterface` (`rmnet0`, `rmnet1`, `swlan0`), `/proc/sys/net/ipv4/ip_default_ttl`, `SCR01_TTL_POST`, PID `libttl_nfq.so` | IPv4/IPv6, TTL `64/65/128/Off` | Động |
| Hệ thống & IC | DT / I2C / SPI | `/proc/device-tree/model`, `/sys/bus/i2c/devices/*/name`, `/sys/bus/spi/devices/` | `MT6853V/NZA`, `lm36274`, `MT6360`, `usb_type_c`, `synaptics_tcm` | Tĩnh |
| Hệ thống & IC | Sensors / DRM / Audio | Kiểm tra graceful | Hiện rõ *"Không trang bị phần cứng"* (không lỗi) | Tĩnh |

---

### Module 2 — SMS Messages (`page_sms.xml`)

- **Tách engine SMS thuần từ `FossifyOrg/Messages`:**
  - **Giữ lại:** tầng dữ liệu & telephony thuần (`ContentResolver` đọc `content://sms` và `content://mms-sms/conversations?simple=true`, gửi đơn/multipart bằng `SmsManager`, `SmsReceiver` bắt `SMS_DELIVER_ACTION`, `SmsStatusReceiver` cho sent/delivered, thông báo SMS mới có nút **Sao chép OTP** nhanh và hook chuyển tiếp Telegram).
  - **Loại bỏ:** toàn bộ UI `FossifyOrg/Commons` và thư viện nặng `android-smsmms` (tiết kiệm APK và RAM).
  - **Stub bắt buộc chuẩn Default SMS App (Android 11):** giữ `MmsReceiver` rỗng (`WAP_PUSH_DELIVER_ACTION`), `HeadlessSmsSendService` (`RESPOND_VIA_MESSAGE`) và intent filter `SENDTO` (`sms:`, `smsto:`).
- **Giao diện Calm One UI 3.1:**
  - Danh sách hội thoại (`RecyclerView`), màn hình đọc/trả lời (`SmsThreadActivity`), nút soạn tin mới, tìm kiếm số/nội dung.
  - **Card trạng thái SMS/IMS ở đầu trang:** kiểm tra `cmd overlay lookup android android:bool/config_sms_capable`, parse **`dumpsys role`** *(không dùng `cmd role get-role-holders` vì lỗi trên Android 11)*, kiểm tra `rmnet1` UP & IMS APN hiện hành, nút xem `/data/adb/scr01_sms_receive_state/run.log`.
- **Thiết kế patch tối thiểu cho `modules/scr01_sms_receive`:**
  1. Trong `common.sh`, thêm hàm `resolve_target_app()`:
     - Nếu tồn tại `/data/adb/scr01_sms_receive_state/target_app` hợp lệ và package đã cài → dùng giá trị đó.
     - Else nếu `pm path com.scr01.utilities` tồn tại → dùng `com.scr01.utilities`.
     - Else fallback về `org.fossify.messages` (và **chỉ** gọi `ensure_fossify()` khi `APP=org.fossify.messages`).
  2. Sửa `role()` (`common.sh:46`) nhận biến động:
     `awk -v app="$APP" '... else if(value==app) print value; else exit 1'`
  3. Trong `apply.sh`, ghi journal `role_app` và `doze_app` khi thao tác để `rollback.sh` khôi phục/gỡ đúng package đã chạm vào (dù người dùng cài hay gỡ app sau đó).
  4. **Giữ nguyên 100%:** rule VinaPhone `45202` IPv4-only (`ims_protocol_for_numeric`), `AccentColorCinnamonOverlay.apk` bind-mount, `phone_restart_boot`, và Surfing UID 1000 bypass.

---

### Module 3 — Root File Manager (`page_files.xml`)

- **Engine:** `RootFileEngine` xây dựng trên `libsu:nio` + AIDL `android.system.Os.lstat()` / `Os.chmod()` / `Os.chown()` (không parse text `ls`, hỗ trợ chính xác symlink, permission, UID/GID, mtime).
- **Chức năng UI:**
  - Breadcrumb cuộn ngang + chip lối tắt (`/sdcard`, `/data/adb`, `/data/adb/modules`, `/`).
  - Lọc/tìm kiếm, sắp xếp, chọn nhiều (multi-select), Copy/Move/Rename/Delete kèm progress bar + nút Hủy + dialog xử lý trùng tên (Ghi đè / Bỏ qua / Đổi tên).
  - Hộp thoại Properties: sửa `chmod` bằng số bát phân hoặc checkbox RWX + preset nhanh **`0644` / `0755` / `0777`**, hiện rõ đích symlink.
  - **Trình xem/sửa text chống OOM:** `≤ 1 MB` cho sửa UTF-8 (ghi atomic qua file tạm cùng thư mục + giữ nguyên mode/owner); `1–2 MB` chỉ xem read-only; `> 2 MB` chặn mở, gợi ý tải về PC.
- **Engine nén & giải nén (`jniLibs/arm64-v8a/lib7zz.so`):**
  - Nguồn: bản binary `7zz` `arm64-v8a` chính chủ từ release **`ip7z/7zip`**, kiểm tra **SHA-256 ghim cứng** bằng Gradle task trước khi đóng gói.
  - Định dạng hỗ trợ: `.zip`, `.tar`, `.tar.gz`, `.bz2`, `.xz`, `.7z`, `.rar` (RAR4/RAR5, có hộp thoại mật khẩu).
  - **Chống Zip Slip bắt buộc:** chạy `lib7zz.so l -slt <archive>` trước khi giải nén; duyệt mọi trường `Path =` và `Symbolic Link =`; **hủy ngay** nếu phát hiện đường dẫn bắt đầu bằng `/`, chứa `..`, hoặc `canonicalPath` thoát ra ngoài thư mục đích.
  - Parse progress real-time từ cờ `-bsp1`, hỗ trợ hủy giữa chừng (`Process.destroy()`).
- **Rào chắn an toàn (enforce trong Engine, không chỉ ở UI):**
  - **Chặn cứng ghi/xóa/chmod:** `/`, `/system`, `/vendor`, `/product`, `/odm`, `/prism`, `/optics`, `/boot`, `/efs`, `/sec_efs`, `/mnt/vendor/efs`, `/mnt/vendor/nvdata`, `/mnt/vendor/nvcfg`, `/nvram`, `/nvdata`, `/data/system`, `/data/adb/ksu`, `/dev`, `/proc`, `/sys`.
  - **Xác nhận 2 lớp:** thao tác sửa/xóa bên trong `/data/adb/modules/*`.
  - **Kiểm tra `StatFs`:** từ chối copy/giải nén nếu dung lượng trống dự kiến trên `/data` `< 1 GB`.

---

### Module 4 — Tweaks, Network/Wi-Fi/Data Control & Telegram Bot (`page_tweaks.xml`)

1. **Card Mạng di động, Sóng & Đồng bộ TTL (`apps/scr01-nettool`):**
   - Hiển thị nhanh nhà mạng, `4G/5G/CA/Band`, `RSRP/SINR`, IP WAN (`rmnet0`), IP IMS (`rmnet1`), và trạng thái TTL thực tế (`64`/`65`/`128`/`Off`, backend `NFQUEUE`/`sysctl`, PID `libttl_nfq.so`).
   - Nút chọn nhanh TTL (`Off` / `64` / `65` / `128`) gửi Broadcast `com.scr01.nettool.ACTION_SET_TTL` sang `scr01-nettool` (kiểm tra trạng thái lại sau 1.5s để xác nhận). Nếu `scr01-nettool` chưa cập nhật receiver mới, hiện thông báo rõ & giữ nút **Mở SCR01 NetTool** hoạt động.
2. **Card Data Usage & Tốc độ trực tiếp:**
   - Tổng dung lượng đã dùng **Hôm nay** & **Chu kỳ tháng** đọc từ `NetworkStatsManager` (quyền `PACKAGE_USAGE_STATS` cấp qua root), fallback parser `dumpsys netstats` theo `subscriberId` SIM trên `rmnet0` (bền vững qua reboot).
   - Tốc độ **DL/UL live** từ delta `/proc/net/dev` (`rmnet0`, chu kỳ `1.5s`).
   - Cấu hình hạn mức gói cước (GB), ngày reset, ngưỡng cảnh báo (`80%` / `95%`), đồng bộ tùy chọn với `MHSHome` (`settings system mhs_data_usage_month_max` + `scr01_bak_*`).
3. **Card Wi-Fi Hotspot (`swlan0`) & Connected Clients:**
   - Trạng thái Hotspot: SSID, băng tần (`2.4GHz`/`5GHz`), kênh, IP `swlan0`, switch bật/tắt an toàn.
   - Dữ liệu di động: bật/tắt + nút **Reconnect an toàn** (`svc data disable` → hẹn giờ bắt buộc **10s** tự gọi `svc data enable` kể cả khi app gặp lỗi).
   - *(Milestone 3)* **Đổi SSID / Mật khẩu SoftAP:** validate mật khẩu ≥ 8 ký tự, xác nhận 2 bước, cập nhật qua `IWifiManager`/`ISemWifiManager` **bảo toàn nguyên vẹn `ApBand` & `Channel`** (tuyệt đối không dùng `cmd wifi start-softap` vì lệnh này không kích hoạt tethering).
   - **Connected Clients:** gộp dữ liệu từ `/vendor/bin/hostapd_cli -p /data/vendor/wifi/hostapd/ctrl -i swlan0 all_sta` (MAC, RSSI, rx/tx bytes, connected_time) + `ip neigh dev swlan0` (IPv4/IPv6). Hỗ trợ đặt tên **`MAC → Alias`**, đánh dấu **Trusted MAC** (chỉ cảnh báo Telegram khi có MAC lạ ngoài danh sách).
   - **Chặn/Bỏ chặn Client (`SCR01_BLOCK`):** tạo chain riêng **`SCR01_BLOCK`** trong bảng **`filter`**, chèn `FORWARD 1 -i swlan0 -j SCR01_BLOCK` và thêm rule `-m mac --mac-source <MAC> -j DROP` cho cả `iptables` & `ip6tables`. Không đụng bảng `mangle` (`SCR01_TTL_POST`) hay `nat`. Có nút **Gỡ chặn tất cả** 1 chạm.
4. **Card Pin, Sạc & Thermal Guard (`MT6360` + `sec-battery`):**
   - **Dry-run thực nghiệm bắt buộc (trước khi bật tự động):** thử tuần tự `siop_level=0` → `store_mode=1` → fallback `batt_slate_mode=1`, theo dõi `battery/batt_current_ua_now` & `ac/online` trong 30 giây, tự ghi log kết quả:
     - `|I| < 150 mA` & `ac/online=1` → **Battery Idle thật** (mặc định Hysteresis `80% ngắt / 75% sạc lại`).
     - `I < -150 mA` (xả pin) → **Discharge Cutoff** (mặc định Hysteresis `80% ngắt / 60% sạc lại`, khóa khoảng cách tối thiểu `10%`).
   - **Thermal Guard:** tạm ngắt sạc khi `battery/temp ≥ 43.0°C` HOẶC `thermal_zone23 (mtktscharger) ≥ 52.0°C`; cho sạc lại khi `battery/temp ≤ 39.0°C` VÀ `thermal_zone23 ≤ 46.0°C`.
   - **Fail-safe & Khôi phục 1 chạm:** tự mở lại sạc mặc định (`siop_level=100`, `store_mode=0`, `batt_slate_mode=0`) nếu pin `< 20%`, đọc cảm biến lỗi, dừng service, hoặc nhấn **Khôi phục sạc mặc định**. Sau reboot, chờ `SCRoot` hoàn tất rồi mới tự áp lại.
5. **Telegram Bot (Trung tâm đọc & quản trị SCR01 từ xa):**
   - **Bảo mật:** mặc định **TẮT**; lưu Token + `allowed_chat_id` trong `EncryptedSharedPreferences`, không bao giờ log token ra `logcat`/file; bỏ qua im lặng mọi tin nhắn từ `chat_id` lạ; **cấm `/sh`** và cấm ghi phân vùng hệ thống.
   - **Chế độ:** **Push-only** (không mở long-polling, tiết kiệm RAM/pin tối đa) hoặc **2 chiều** (`getUpdates` timeout `30s`, exponential backoff `5s → 10s → 30s → 60s → 300s` khi mất mạng).
   - **Thông báo chủ động:** SMS/OTP mới đến, pin yếu / quá nhiệt / Charging Cutoff, vượt hạn mức Data `80%`/`95%`, máy vừa reboot & Root sẵn sàng, **MAC lạ** (chưa Trusted) nối vào `swlan0`.
   - **Lệnh đọc:** `/menu` (Inline Keyboard), `/status`, `/hw`, `/net` (sóng 4G/5G/band/CA/RSRP/SINR + IP WAN + TTL), `/wifi`, `/clients` (kèm tên tự đặt), `/data`, `/sms`, `/modules`, `/ls <path>`, `/get <file>` (`≤ 20 MB`, kiểm tra blocklist), `/log`.
   - **Lệnh điều khiển có cấu trúc (xác nhận 2 bước Inline Keyboard, nonce hết hạn sau `60s`, ghi audit log cho mọi lệnh mạnh):**
     - `/send <số> <nội_dung>`, `/ttl <64|65|128|off>`, `/data limit <GB> <ngày_reset>`, `/wifi on|off`, `/wifi config` *(M3)*, `/mobile on|off`, `/reconnect` *(tự bật lại sau 10s)*, `/rename <MAC> <tên>`, `/trust <MAC>`, `/block <MAC|IP>`, `/unblock <MAC|IP>`, `/charge on|off|auto`, `/thermal`, `/adblock on|off`, `/usb rndis|default`, `/adb on|off`, `/mod enable|disable <module>`, upload file → `/sdcard/Download/SCR01_Telegram/` (sanitize tên file, kiểm tra `StatFs ≥ 1 GB`), `/wake`, `/sleep`, `/restart ui`, `/reboot`.
6. **Auto USB Tethering:**
   - Khi cắm cáp USB dữ liệu và bật tùy chọn: gọi `svc usb setFunctions rndis`; xác minh `getprop sys.usb.state` chứa cả `rndis` và `adb` (nếu thiếu `adb`, lập tức khôi phục `mtp,adb` và cảnh báo). Có nút khôi phục `mtp,adb` 1 chạm.
7. **Systemless AdBlock cho Wi-Fi Hotspot:**
   - Tạo/quản lý module KSU **`/data/adb/modules/scr01_adblock/system/etc/hosts`** (`meta-overlayfs`, không chạm `/system` gốc) + bind-mount runtime vào namespace `init`/`dnsmasq` và gửi `kill -HUP $(pidof dnsmasq)` để có hiệu lực ngay mà không rớt Wi-Fi hotspot.
   - **Giữ nguyên** `private_dns_mode=hostname` (`54ffe5.dns.nextdns.io`) của người dùng; hiển thị rõ trên UI rằng hosts cục bộ chỉ chặn truy vấn DNS qua `dnsmasq`, không chặn DoT/DoH riêng trên thiết bị khách.
8. **Điều khiển màn hình (theo quyết định chốt):**
   - **Không có `aot_enable`** và **không có Stay Awake**.
   - Cung cấp nút **Tắt màn hình 1 chạm** (`input keyevent KEYCODE_SLEEP`), cùng lệnh Telegram **`/wake`** (`input keyevent KEYCODE_WAKEUP`) và **`/sleep`** (`input keyevent KEYCODE_SLEEP`).
9. **Tiện ích Root & Debug:**
   - **ADB over Wi-Fi:** bật/tắt 1 chạm (`setprop service.adb.tcp.port 5555` → `stop adbd` → `start adbd`; tắt đặt `-1`) + hiện `IP:5555`.
   - **Quản lý Module KernelSU-Next:** đọc `/data/adb/modules/*/module.prop`, bật/tắt file `disable` (cảnh báo đỏ đặc biệt nếu chạm `meta-overlayfs` / `scr01_scroot_menu`), xem `service.log` / `run.log`.
   - **Power Menu nâng cao:** Reboot, Shutdown, Khởi động lại `SystemUI`, Khởi động lại `MHSHome` (bắt buộc xác nhận).

---

## 4. Ma trận Rủi ro, Phòng vệ & Kế hoạch Kiểm thử an toàn

### 4.1. Ma trận Failure Mode & Phòng vệ

| # | Failure Mode | Dấu hiệu phát hiện | Cơ chế phòng vệ | Khôi phục / Rollback |
| --- | --- | --- | --- | --- |
| 1 | Chưa có Root sau reboot / `SCRoot` chưa chạy xong | `Shell.getShell().isRoot == false` | Không crash; hiện banner Calm One UI, dùng được SMS/Signal/`/sdcard`; `BootCompletedReceiver` chờ `AutoRootService` xong | Auto-retry backoff + nút **Thử lại** |
| 2 | `RootService` (`:root`) bị LMK kill trên RAM `2.31 GiB` | `onServiceDisconnected()` | Một service duy nhất, giải phóng buffer sau mỗi lệnh, polling tự tắt khi xuống nền | Auto-reconnect state machine |
| 3 | Đầy `/data` khi copy/giải nén/upload Telegram | `StatFs` `< 1 GB` trước khi ghi | Chặn sớm trước khi chạy thao tác, từ chối upload/giải nén nếu không đủ dung lượng | Xóa file tạm `.tmp`/partial khi hủy/lỗi |
| 4 | Sai node sạc hoặc kẹt chế độ ngắt sạc gây sập nguồn | `battery/capacity < 20%`, lỗi đọc sensor, hoặc dòng sạc bất thường khi dry-run | Dry-run 30s có giám sát; Hysteresis cứng; fail-safe mở sạc `< 20%` và khi dừng service | Nút **Khôi phục sạc mặc định** 1 chạm (`siop_level=100`, `store_mode=0`, `batt_slate_mode=0`) |
| 5 | Mất ADB khi bật Auto USB Tethering (`rndis`) | `sys.usb.state` không chứa `adb` sau khi đổi | Chỉ dùng `svc usb setFunctions rndis` (đã xác minh `rndis,adb` PID `0x6864` trong `init.mt6853.usb.rc`) | Tự fallback `mtp,adb` + nút khôi phục 1 chạm |
| 6 | Tự cắt mạng từ xa vĩnh viễn (`/mobile off`, `/wifi off`, `/reconnect`) | Người dùng gõ lệnh tắt/reset mạng qua Telegram | Xác nhận 2 bước Inline Keyboard + cảnh báo đỏ; `/reconnect` luôn gắn timer **10s** tự gọi `svc data enable` | Nếu mất mạng vẫn bật lại data sau 10s; hoặc thao tác trực tiếp trên màn hình SCR01 |
| 7 | Xung đột `iptables`/NFQUEUE/TTL với `scr01-nettool` | Watchdog 60s của `nettool` ghi đè rule cũ | `scr01-nettool` là single owner duy nhất; giao tiếp qua `ACTION_SET_TTL`; `SCR01_BLOCK` nằm riêng ở bảng `filter` | Tắt TTL sạch qua `nettool`; xóa sạch `SCR01_BLOCK` 1 chạm |
| 8 | Xung đột SoftAP SSID/pass với `MHSHome` / `wifi_band_nopopup` / `Auto-5GHz` | Hotspot tắt không tự bật lại hoặc nhảy sai băng tần | Dùng `IWifiManager`/`ISemWifiManager` bảo toàn `ApBand`/`Channel`; không dùng `cmd wifi start-softap` | Lưu bản backup `WifiConfigStoreSoftAp` metadata trước khi đổi (M3) |
| 9 | Xung đột SMS role / hỏng IMS VinaPhone `45202` | `role()` exit 1 hoặc không gửi được SMS | Patch tối thiểu dùng `target_app` + journal `role_app`/`doze_app`; không đụng logic `45202` IPv4-only | Chạy `/data/adb/modules/scr01_sms_receive/rollback.sh` |
| 10 | Zip Slip (`../` / symlink thoát thư mục) khi gọi `7zz` | `7zz l -slt` phát hiện path nguy hiểm | Pre-scan bắt buộc 100% entry trước khi giải nén; canonical path check | Hủy lệnh ngay, không ghi file nào |
| 11 | OOM trên RAM `2.31 GiB` | Mở file text lớn / bitmap / buffer log quá cỡ | Chặn sửa text `> 1 MB` (chặn mở `> 2 MB`); giới hạn log viewer tail; streaming `libsu:nio` | Không load toàn bộ file vào heap |
| 12 | Lộ Bot Token, chat ID lạ, hoặc loop hao pin khi mất mạng | Tin nhắn từ `chat_id` lạ / HTTP error lặp | `EncryptedSharedPreferences`; che token khỏi mọi log; drop im lặng `chat_id` lạ; cấm `/sh`; backoff `5s→300s` | Revoke token / tắt switch Bot 1 chạm |
| 13 | Lỗi SHA-256 / crash `MHSHome` khi sửa `scr01_vietnamese` | `scbspatch` fail hoặc `MHSHome` crash sau boot | Kiểm tra SHA-256 cứng trước & sau patch trên cả 2 base (`nopopup` & `scroot`) | `scr01_vietnamese/rollback.sh` tự gỡ bind-mount & giữ hệ thống sống |

### 4.2. Lộ trình 3 Milestone & Checklist kiểm thử an toàn trên SCR01 thật

#### Milestone 1 — Core Stable (Nền tảng, Hardware, File Manager, Tweaks Core & `MHSHome` Shortcut)
- **Deliverables:** Khung UI Calm One UI 3.1 (4 tab, Light/Dark, `layout-land/`, `values-vi/`), `Scr01RootService` + `RootBridge`, Module 1 (Hardware Info & Telemetry theo đúng mapping Bước 1), Module 3 (Root File Manager + `lib7zz.so` SHA-256 + anti-Zip Slip), Module 4 Core (TTL read + IPC `ACTION_SET_TTL` kèm cập nhật tối thiểu `apps/scr01-nettool`, `hostapd_cli` client list, 1-tap Sleep, ADB Wi-Fi, KSU modules list, Power Menu), cập nhật `scr01_vietnamese` thêm lối vào `SCR01 Utilities`.
- **Checklist kiểm thử an toàn (Read-only / Dry-run trước khi ghi):**
  - [ ] Mở app trước khi `SCRoot` cấp root → không crash, banner hiện rõ, tự kết nối lại khi root sẵn sàng.
  - [ ] Đối chiếu đơn vị Hardware Info với `adb shell`: điện áp `V`, dòng `mA`, nhiệt `°C`, `eMMC DX68MB`, bỏ qua `tz0`/`tz5`/`tz22`.
  - [ ] Kiểm tra polling tự dừng khi xuống nền (`dumpsys`/logcat/CPU).
  - [ ] File Manager: xác nhận chặn cứng ghi/xóa `/system`, `/efs`, `/data/adb/ksu`; test file zip có `../` bị chặn bởi pre-scan; test mở file `> 2 MB` bị chặn an toàn.
  - [ ] TTL IPC: đổi `64 → 65 → 128 → Off` từ `SCR01 Utilities`, chờ **> 90 giây** xác nhận watchdog của `scr01-nettool` **không** ghi đè ngược lại.
  - [ ] `hostapd_cli all_sta` hiển thị đúng client trên `swlan0` (không lỗi thiếu `iw`).
  - [ ] Tắt màn hình 1 chạm (`KEYCODE_SLEEP`), ADB Wi-Fi bật/tắt sạch, kiểm tra hash `MHSHome_*.bsdiff` + `rollback.sh` của `scr01_vietnamese`.

#### Milestone 2 — SMS, Bảo vệ Pin/Nhiệt & Kiểm soát Mạng
- **Deliverables:** Module 2 (SMS Engine thuần từ `FossifyOrg/Messages`, SMS/IMS Health Card, log viewer), patch tối thiểu `modules/scr01_sms_receive` (`target_app` + `role()` động + journal), Charging Cutoff & Thermal Guard (dry-run tool + Hysteresis + fail-safe `<20%` + boot reapply), Data Usage (`NetworkStatsManager`/`dumpsys netstats` + `rmnet0` live + đồng bộ `MHSHome`), `SCR01_BLOCK` (chain `filter FORWARD` IPv4+IPv6 + `MAC → Alias` + `Trusted MAC`), Auto USB Tethering (`rndis,adb`).
- **Checklist kiểm thử an toàn:**
  - [ ] Dry-run `scr01_sms_receive`: xác nhận fallback `org.fossify.messages` khi chưa đổi `target_app`, xác nhận VinaPhone `45202` giữ `protocol=IP`, test `rollback.sh` sạch 100%, sau đó test nhận/gửi SMS OTP qua `com.scr01.utilities`.
  - [ ] Charging dry-run có giám sát 30s trên từng node (`siop_level=0`, `store_mode=1`, `batt_slate_mode=1`), ghi rõ kết quả dòng pin `batt_current_ua_now` & `ac/online` vào tài liệu; test fail-safe & nút **Khôi phục sạc mặc định**.
  - [ ] Reboot máy → xác nhận Data Usage không bị reset về 0, `SCR01_BLOCK` chặn/bỏ chặn đúng 1 client mà **không** ảnh hưởng `SCR01_TTL_POST`.
  - [ ] Bật Auto USB Tethering → xác nhận PC vẫn giữ kết nối `adb devices` song song với card mạng RNDIS.

#### Milestone 3 — Quản trị từ xa Telegram Bot, AdBlock & SoftAP Config
- **Deliverables:** Telegram Bot (`Push-only` & `2 chiều`, đủ lệnh đọc + điều khiển có xác nhận 2 bước + audit log + upload/download giới hạn + `/wake` + `/sleep`), Systemless AdBlock (`scr01_adblock` + `dnsmasq` `SIGHUP`), Đổi SSID/mật khẩu SoftAP qua `IWifiManager`/`ISemWifiManager` bảo toàn `ApBand`/`Channel`.
- **Checklist kiểm thử an toàn:**
  - [ ] Xác nhận mặc định Bot TẮT; gửi tin từ `chat_id` lạ → bỏ qua im lặng; kiểm tra `logcat` & file log không chứa Bot Token.
  - [ ] Kiểm tra `/sh` không tồn tại; test Inline Keyboard 2 bước và hết hạn nonce `60s`.
  - [ ] Test `/sleep` → `/wake` bật/tắt màn hình từ xa ổn định.
  - [ ] Test `/reconnect` → xác nhận dữ liệu di động tự bật lại đúng sau `10s`.
  - [ ] Rút mạng/tắt data → xác nhận backoff `5s → 300s`, không spin CPU.
  - [ ] Bật/tắt `scr01_adblock` → `dnsmasq` reload không rớt Wi-Fi, kiểm tra `/system/etc/hosts` gốc không bị sửa khi reboot tắt module.
  - [ ] Đổi thử SSID/mật khẩu SoftAP → xác nhận `ApBand`/`Channel` giữ nguyên và Internet tethering vẫn hoạt động.

---

> **Trạng thái hiện tại:** Đã hoàn tất Bước 1, Bước 2 và Bước 3. **Dừng lại chờ phê duyệt** trước khi tạo `apps/scr01-utilities` hoặc sửa bất kỳ dòng code/module nào.
