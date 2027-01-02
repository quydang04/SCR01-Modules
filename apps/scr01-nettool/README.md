# SCR01 NetTool (`v1.1.2`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Standalone Android utility for the rooted **Samsung Galaxy 5G Mobile Wi-Fi SCR01** (`SM-H412J`, Android 11, KernelSU-Next) combining a detailed **4G/5G (SA & NSA) Signal Monitor**, **Public IPv4/IPv6/GeoIP**, and a **3-tier Root TTL / Hop Limit Changer** with a lightweight native C `NFQUEUE` daemon designed specifically for SCR01's stock `4.14.186` kernel.

Author: **`quydang04`**

## Features

### 1. Signal Monitor (`Đo sóng`)
- Powered by [`mroczis/netmonster-core`](https://github.com/mroczis/netmonster-core) (`1.3.0`).
- Calm **Samsung One UI 3.1** interface (Dark / Light / System theme, Vietnamese & English, plus One UI **About** dialog via `⋮ → About`).
- **4-bar signal meter** with quality label (`Rất tốt` / `Tốt` / `Trung bình` / `Yếu`), `RSRP`, `RSRQ`, `SINR`, and `RSSI`.
- **Unified All-Cells view**: displays **4G LTE**, **5G NR (SA & NSA)**, **3G**, and **2G** serving & neighbor cells with aligned RF metrics, `PCI`/`PSC`/`BSIC`, `eNB`/`ECI`/`NCI`, `TAC`/`LAC`, `CQI`, and `TA` distance estimate.
- **3GPP Frequency & Band Resolver**: resolves LTE `EARFCN` and 5G `NR-ARFCN` to band, downlink frequency (MHz), and duplex mode (`FDD`/`TDD`).
- **Network Details**: network mode (`5G NSA`, `5G SA`, `4G+ CA`, `4G LTE`), PLMN, SIM carrier, total aggregated bandwidth, cell count summary, data state, live DL/UL throughput, **Public IPv4 / IPv6 / GeoIP**, Mobile IP (`rmnet0`), and Hotspot IP (`swlan0` / `rndis*`).
- **Minimalist RSRP History chart** (cached shader, zero per-frame allocation).
- **Local TAC/eNB → Vendor DB**: 100% offline userspace JSON/CSV import/export & quick in-app tagging, plus one-tap **CellMapper** link (auto-copies `eNB` and opens Vietnam tower map when MCC is 452).

### 2. Root TTL / Hop Limit Changer (`Đổi TTL`)
- Clean-room 3-tier engine safe for SCR01's stock kernel (`4.14.186`, which lacks `xt_TTL`/`xt_HL` targets but supports `CONFIG_NETFILTER_NETLINK_QUEUE` + `ttl`/`hl` matchers):
  1. **Tier 1 (`sysctl`)**: writes `/proc/sys/net/ipv4/ip_default_ttl` and `/proc/sys/net/ipv6/conf/*/hop_limit`.
  2. **Tier 2 (`iptables`/`ip6tables` native)**: uses `-j TTL` / `-j HL` automatically on kernels that support them.
  3. **Tier 3 (C `NFQUEUE` daemon — `libttl_nfq.so`)**: double-forked daemon (`PPID=1`), 128 KB / 4 MB netlink buffers, `maxlen = 8192`, `NFQA_CFG_F_FAIL_OPEN`, `--queue-bypass`, kernel-side `-m ttl ! --ttl-eq` / `-m hl ! --hl-eq` filtering, full IPv4 checksum recomputation, IPv6 Hop Limit rewrite, and blocking `recv()` with zero idle CPU wakeups or `auditd` spam.
- Presets **`64`**, **`65`**, **`128`** plus custom `1–255` (default **`64`** for native mobile TTL on `POSTROUTING` hotspot rewriting across Windows, iOS, Android, and macOS clients).
- Dedicated `SCR01_TTL_POST` chain covering `rmnet+`, `v4-rmnet+`, `ccmni+`, and `seth_lte+`.
- **Master ON/OFF switch** cleanly restores `TTL = 64`, removes chains, stops daemon, and restores the original `tether_offload_disabled` setting.
- **Tether Offload toggle**, **Boot persistence** (`BOOT_COMPLETED` + instant post-root `service.d` launch hook), **Keep-Alive foreground service** (`NetworkCallback` + `60s` watchdog), **Home Widget**, **Quick Settings Tile**, and exported `TtlToggleReceiver` (`com.scr01.nettool.ACTION_TOGGLE_TTL`).

### 3. MHSHome Drawer Integration
Supports direct tab deep-links via `open_tab` intent extra (`"signal"` / `"ttl"`) with `launchMode="singleTop"`, paired with **[`scr01_vietnamese v1.2.1`](../../modules/scr01_vietnamese/README.md)**:
- **Tiện ích → Đo sóng** (`Signal`) opens the Signal Monitor tab directly.
- **Tiện ích → Thay đổi TTL** (`Change TTL`) opens the TTL Changer tab directly.

## KernelSU-Next Root Setup

KernelSU-Next hides `su` from newly installed apps by default:
1. Install `SCR01-NetTool-v1.1.2.apk` from [SCR01-Modules Releases (`scr01_nettool-v1.1.2`)](https://github.com/quydang04/SCR01-Modules/releases/tag/scr01_nettool-v1.1.2).
2. Open **KernelSU-Next Manager → Superuser**.
3. Enable root access for **SCR01 NetTool**.
4. Open **SCR01 NetTool** and tap **Refresh** (or grant location/phone permissions directly with the in-app **Auto-grant via Root** button).

> **Note**: Never touches modem/firmware partitions or MediaTek `/dev/ccci_*` nodes.

## Building from Source

Requirements:
- **JDK 17**
- **Android SDK** (`compileSdk 34`, `minSdk 26`, `targetSdk 30`)
- **NDK `25.1.8937393`** & **CMake `3.22.1`**

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew testDebugUnitTest assembleDebug --no-daemon
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk` (includes `arm64-v8a` and `armeabi-v7a` builds of `libttl_nfq.so`).

## License & Credits

- Licensed under the **MIT License** — see [LICENSE](LICENSE).
- Signal monitoring powered by [`mroczis/netmonster-core`](https://github.com/mroczis/netmonster-core) (Apache-2.0).
- TTL changer architecture cleanly re-implemented from scratch (inspired by [`aleksey-saenko/TTLChanger`](https://github.com/aleksey-saenko/TTLChanger)).
