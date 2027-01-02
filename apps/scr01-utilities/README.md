# SCR01 Utilities (`v1.2.5`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Companion Android utility for the rooted **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, KernelSU-Next), bundling hardware telemetry, SMS client, root file manager, multi-interface DoH AdBlock proxy, charging/thermal tweaks, and a Telegram remote bot in a calm **Samsung One UI 3.1** interface.

Author: **`quydang04`**

## Features

1. **Hardware Telemetry**: monitors battery temperature, voltage, current, CPU/SoC stats, RAM/storage usage, and live network interfaces.
2. **SMS Client**: pairs seamlessly with [`scr01_sms_receive` (`0.2.0`)](../../modules/scr01_sms_receive/README.md) for sending/receiving SMS, pinning threads, and checking SIM/IMS status.
3. **Root File Manager**: full root filesystem browser powered by **`7-Zip` (`lib7zz`)** with archive extraction and compression.
4. **Hardened Multi-Interface DoH AdBlock Proxy**:
   - Covers **`swlan0`** (Wi-Fi Hotspot), **`eth+`** (Ethernet Tethering), **`rndis+`** & **`usb+`** (USB Tethering).
   - Coordinates `tether_offload_disabled` via `/dev/.scr01_doh_active` marker alongside `scr01_vpn_hotspot`.
   - `DohBootstrapDns` with hardcoded IPv4 Anycast presets (**AdGuard**, **Cloudflare**, **Control D**, **Mullvad**, **NextDNS**) plus direct UDP/53 IPv4 bootstrap for custom URLs.
   - VPN-friendly **`4.5s` DoH timeout**, **`30m` serve-stale grace**, 3-IP fallback, circuit breaker, DoT (`853`) blocking (`SCR01_DOH_FWD`), `ip rule pref 5104` local reply routing, and instant SoftAP **`WIFI_AP_STATE_CHANGED`** recovery.
5. **Charging & Thermal Tweaks**:
   - Configurable battery charge cutoff and thermal pause/resume guard.
   - Ephemeral runtime `vi-VN` boot locale handoff support (keeps disk `persist.sys.locale=en-US` safe across cold boots, paired with [`scr01_vietnamese` `v1.2.1`](../../modules/scr01_vietnamese/README.md)).
   - RAM-buffered, eMMC-safe audit logger.
   - Instant post-root launch hook via `/data/adb/service.d/99-scr01-utilities-boot.sh`.
6. **Telegram Remote Bot**: compact anti-spam commands:
   - `/wifi` (2.4/5 GHz status + spoiler-protected password)
   - `/signal` (unmasked Root 4G/5G serving & neighbor cell metrics)
   - `/data` (`MHSHome` SI parity + carrier SMS plan lookup `888`/`191`/`9199`)
   - `/send` (remote SMS dispatch)
7. **One UI 3.1 Interface**: Dark / Light / System theme, bilingual **EN / VI**, One UI **About** dialog (`⋮ → About`), and `MHSHome` **Tiện ích** deep-links (`open_tab`: `"hardware"`, `"sms"`, `"files"`, `"tweaks"`).

## Install & KernelSU-Next Root Setup

1. Download **`SCR01-Utilities-v1.2.5.apk`** from [SCR01-Modules Releases (`scr01_utilities-v1.2.5`)](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_utilities-v1.2.5) and install it.
2. Open **KernelSU-Next Manager → Superuser**.
3. Enable root access for **SCR01 Utilities**.
4. Open **SCR01 Utilities** and grant requested permissions (for SMS integration, keep [`scr01_sms_receive`](../../modules/scr01_sms_receive/README.md) active).

## Building from Source

Requirements: **JDK 17**, **Android SDK** (`compileSdk 34`, `minSdk 26`, `targetSdk 30`).

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew testDebugUnitTest verifyLib7zzSha256 assembleRelease --no-daemon
```

## Credits

- Author: **`quydang04`** ([quydang04/SCR01-Modules](https://github.com/quydang04/SCR01-Modules))
- [`topjohnwu/libsu`](https://github.com/topjohnwu/libsu) (Apache-2.0 — root IPC library)
- [`Square OkHttp`](https://github.com/square/okhttp) (Apache-2.0 — HTTP / DoH client)
- [`7-Zip`](https://www.7-zip.org/) by Igor Pavlov (`lib7zz`, LGPL / BSD — archive engine)
