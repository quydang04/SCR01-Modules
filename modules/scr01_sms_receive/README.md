# SCR01 SMS Receive (`0.2.0`)

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-1f6feb?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-2f363d?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

A minimal KernelSU module that brings SMS send and receive back to the SCR01, including carrier-specific runtime fixes for **VinaPhone (`45202`)** and **Viettel (`45204`)**.

## Requirements

| Item | Requirement |
| --- | --- |
| Device | Samsung SCR-01 / SM-H412J |
| Firmware | `SCR01KDU1AVK2` exact match (hard-checked by every script) |
| Android | 11 |
| Root | Required; not rooted yet? Use [SCRoot](https://github.com/hackintoanetwork/SCRoot) for one-click rooting |
| SIM | Any operator; the IMS APN follows the inserted SIM (with dedicated runtime fixes for VinaPhone `45202` and Viettel `45204`) |

`/data/adb/ksu/bin/busybox` must be available (bundled with SCRoot / KernelSU-Next).

## How it works

The stock firmware ships `config_sms_capable=false`, so the SMS role does not exist in the system and no SMS app can start. On every boot the module automatically:

1. Resolves the target SMS app: prefers **SCR01 Utilities** (`com.scr01.utilities`, or the package pinned in `/data/adb/scr01_sms_receive_state/target_app`) and falls back to **Fossify Messages** (`org.fossify.messages`). When Fossify is the target and absent, it fetches the official release (pinned URL + SHA-256 verified before and after install);
2. Turns the SMS capability back on through Samsung's own theme-overlay channel (runtime bind-mount only; no partition is modified);
3. Bootstraps the SMS role, grants it to the target SMS app, and adds it to the Doze whitelist (best effort, removed on rollback if added by this module);
4. Configures an owned IMS APN for the inserted SIM (`IP` / IPv4-only for **VinaPhone `45202`**, `IPV4V6` for other carriers) and automatically migrates/reconciles it on SIM swap;
5. For **Viettel (`45204`)**, bind-mounts `imsupdate_viettel.json` onto `/prism/etc/carriers/KDI/imsupdate.json` across `init`, `system_server`, `zygote64`, `zygote`, and `com.sec.imsservice` namespaces to add `"smsip"` to `VIETTEL VOLTE` (`Viettel_VN`) on `lte` and `wifi` while preserving `KDDI_JP`, and restarts `com.sec.imsservice` if changed. Swapping to another SIM or running `rollback.sh` cleanly unmounts it via `drop_viettel_ims()`;
6. Enables `volte`/`smsip` IMS switches (with lazy baseline backfill if initially `unknown`) and restarts `com.android.phone` once per boot after the default `HOME` launcher is ready to refresh the receive cache;
7. If Surfing is installed and enabled, inserts a RETURN for system UID 1000 at the head of its four local proxy/DNS chains (asserted before and after the phone restart) so IMS registration is not caught by TPROXY. A boot-time watcher keeps the rule restored across chain rebuilds and stops cleanly after Surfing is disabled/removed or after `rollback.sh` runs on that boot;
8. **Hybrid `CS + PS` domain layer**: reads `domain=CS`, `domain=PS`, `accessNetworkTechnology=`, `PsOnly=`, and `MobileVoice=` directly from `mServiceState` (never hardcodes `gsm.network.type != LTE`, so `LTE_CA`, 5G NSA, and 3G stay supported; only true 5G SA `NR`/`NR_SA` skips CS open). When CS is closed or `PsOnly=true`, sends `isemtelephony` transaction `27` (`CS + PS`, wrapped with `timeout` and closed lock FDs). A battery-optimized background watcher (`watch_cs_domain`) polls `getprop`/`pidof` every 15s and only runs `dumpsys telephony.registry` every 90s while CS is open, with exponential backoff (30m → 60m → max 6h) for data-only SIMs.

Tap **Action** in KernelSU-Next (or run `action.sh`) for a read-only snapshot of carrier, PS/CS/tech, `rmnet0`, IMS switches, `isSmsCapable`, default SMS app, Viettel bind-mount, Surfing bypass, CS watcher status, and the last 10 lines of `run.log`.

Installing is blocked if another SMS module (`scr01_sms`, `scr01_viettel_sms`, `scr01_cs_domain`, or `SCR01_SMS_Enable`) is already installed without `remove`.

Failures only log; the next boot retries. Every change is runtime state with per-item journaling, no partition is modified, and `rollback.sh` restores everything. The only visible side effect is the system accent color switching to Cinnamon.

## Install

```sh
adb push scr01_sms_receive-v0.2.0.zip /data/local/tmp/
adb shell "su -c 'ksud module install /data/local/tmp/scr01_sms_receive-v0.2.0.zip'"
adb reboot
```

Allow 2-5 minutes after reboot; an `Active:` line in `/data/adb/scr01_sms_receive_state/run.log` means success.

## Known limitations

- Roughly 2-5 minutes after each reboot, sends may report "no service" — just wait.
- Sending depends on IMS registration (receiving is unaffected); if a broken 5G configuration keeps IMS from registering, re-run the appendix procedure and reboot.
- The phone process restarts once per boot; mobile data or hotspot may blip for a few seconds.
- `volte` being enabled does not imply voice calling works.
- Swapping SIM cards is handled automatically on the next boot (`v0.1.6+` deletes the old owned IMS APN and recreates one matching the new SIM's numeric/protocol; `v0.1.8+` also mounts/unmounts `imsupdate_viettel.json` automatically for Viettel `45204`).

## Rollback and uninstall

```sh
# Restore everything (role, switches, APN, Doze whitelist, Viettel IMS mount, overlay, binds, Surfing rules); the module stays
adb shell "su -c '/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_sms_receive/rollback.sh'"

# To remove entirely: roll back first, then uninstall in the KernelSU manager
```

Reboot once after rollback to clear the phone process cache; the state directory is intentionally preserved for inspection and can be deleted once verified.

## Appendix: enabling 5G (Samsung service mode)

The device camps on 4G by default; the procedure below enables 5G (including SA) at the modem level and takes effect after a reboot:

1. Settings → About → Status → Phone number — **tap it quickly 10 times** to enter DRParser Mode;
2. Type `*#0011#` to enter Service Mode;
3. Tap the top-right menu → tap Back once → tap Key input;
4. Enter an uppercase `Q` and confirm, then wait about a minute for the main menu;
5. Navigate `[2] UE SETTING & INFO` → `[1] SETTING` → `[1] PROTOCOL` → `[9] NR` → `[2] allow list control` → `[2] allow list off` (shows APLY success); tap the top-right menu, tap Back twice to return to the parent list;
6. Enter `[1] nr5g sa/nsa mode control` → `[1] sa/nsa enable` and reboot the device when prompted.

To type an uppercase Q on the default 9-key IME: tap the globe icon at the bottom-left to switch to English, tap `A/a` for uppercase, then tap `PQRS` twice.

## Credits

- Maintained for Vietnam carriers & **SCR01 Utilities** integration by **quydang04** ([quydang04/SCR01-Modules](https://github.com/quydang04/SCR01-Modules))
- Original SCR01 SMS module by **Earrmouth** (https://github.com/earrmouth) and hardened upstream fixes by **Aaron** ([27Aaron/SCR01-SMS-Receive](https://github.com/27Aaron/SCR01-SMS-Receive), `v0.2.2`)
- Viettel `45204` `imsupdate.json` `smsip` fix adapted from **DUY NGUYEN** (`SCR01-SMS-Vietnam`)
- Hybrid `CS + PS` OEM RIL technique (`isemtelephony` transaction `27`) adapted from **storevani** ([storevani/SmartRouterScr01-Community](https://github.com/storevani/SmartRouterScr01-Community), MIT license)
- Fossify Messages: <https://github.com/FossifyOrg/Messages> (GPL-3.0, distributed from the official releases)
- Root environment: [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next, provided by the device; this module contains no root components of its own.
- The overlay candidate derives from this firmware's own theme overlay with only `bool/config_sms_capable=true` added; all other rights remain with their respective owners.
