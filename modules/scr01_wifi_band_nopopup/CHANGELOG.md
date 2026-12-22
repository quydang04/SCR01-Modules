## v1.0.1 (2026-12-22)

- Recognized `scr01_vietnamese`'s combined no-popup + Vietnamese `MHSHome.apk` (`57574f06...`) when fast-mounted early at boot, avoiding unnecessary wait or hash mismatch rollback.

## v1.0.0

- Initial release for Samsung SCR01 (`SM-H412J`, firmware `SCR01KDU1AVK2`).
- Directly switches hotspot frequency between **2.4 GHz** and **5 GHz** without any Indoor/Outdoor warning, 30-second countdown, or OK confirmation popups.
- Patches all 3 popup sites in `MHSHome.apk` (`WifiFrequencyBandActivity`, `WifiApWarning`, `WifiApDongleSwitchEnabler`) while keeping unrelated error dialogs (e.g., No SIM) intact.
- Pure `BSDIFF40` delta (`patch/MHSHome.bsdiff`, ~68 KB) generated on-device via `scbspatch` — zero proprietary Samsung binaries distributed.
- Runtime bind-mount in init mount namespace after `scr01_scroot_menu` activates; includes `rollback.sh` (`--disable`, `--remove`).
