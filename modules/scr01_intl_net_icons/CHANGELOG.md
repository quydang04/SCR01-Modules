## v1.0.0

- Initial public release for Samsung SCR01 (`SM-H412J`, firmware `SCR01KDU1AVK2`).
- Switches status bar 5G icon from 1-state `UseOneShapedIcon` to international 2-state boxed icons (`5G_CONNECTED` solid / `5G_AVAILABLE` hollow) using stock drawables inside `SystemUI.apk`.
- Displays `4G` on standard LTE and `4G+` when Carrier Aggregation (`NETWORK_TYPE_LTE_CA`, `OVERRIDE_NETWORK_TYPE_LTE_CA`, or `OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO`) is active.
- Ships pure `BSDIFF40` deltas (`patch/SystemUI.bsdiff` + `patch/cscfeature.bsdiff`) patched locally on-device with `scbspatch` — zero proprietary Samsung binaries distributed.
- Pure runtime bind-mount in init mount namespace after `scr01_overview_bridge` activates; fully compatible with SCRoot and `SCR01-SMS-Receive`, without restarting `com.android.phone`.
- Includes `rollback.sh` (supports `--disable` and `--remove`) and automatic health-check rollback.
