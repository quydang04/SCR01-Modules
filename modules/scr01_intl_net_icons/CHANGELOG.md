## v1.0.4 (2027-01-02)

- Wait up to `45s` for `com.scr01.scroot`'s `AutoRootService` / `ManualFlowGuardService` to finish before bind-mounting `SystemUI.apk`, preventing a 1-second race against SCRoot's post-root launcher integration receipt commit.

## v1.0.3 (2027-01-02)

- Increased `wait_lock_free "$SMS_LOCK"` timeout from `30s` to `90s` in `apply.sh` so `SystemUI` is not restarted while `scr01_sms_receive` is converging `com.android.phone`.

## v1.0.2 (2027-01-02)

- Increased polling interval from `1s` to `2s` in `wait_lock_free()` and `restart_systemui()` to cut boot-time SELinux audit overhead.

## v1.0.1

- Rebased `patch/SystemUI.bsdiff` onto `scr01-overview-bridge` `0.4.38` (`SystemUI.apk` SHA `9cf7faaa...`) with the Home button `BasicRune.NAVBAR_SHOOTING` fix in `NavigationBarFragment.onHomeTouch` and `prepareNavigationBarView`.
- Preserves all 2-state boxed 5G and 4G/4G+ (CA) status bar icon changes identically.

## v1.0.0

- Initial public release for Samsung SCR01 (`SM-H412J`, firmware `SCR01KDU1AVK2`).
- Switches status bar 5G icon from 1-state `UseOneShapedIcon` to international 2-state boxed icons (`5G_CONNECTED` solid / `5G_AVAILABLE` hollow) using stock drawables inside `SystemUI.apk`.
- Displays `4G` on standard LTE and `4G+` when Carrier Aggregation (`NETWORK_TYPE_LTE_CA`, `OVERRIDE_NETWORK_TYPE_LTE_CA`, or `OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO`) is active.
- Ships pure `BSDIFF40` deltas (`patch/SystemUI.bsdiff` + `patch/cscfeature.bsdiff`) patched locally on-device with `scbspatch` — zero proprietary Samsung binaries distributed.
- Pure runtime bind-mount in init mount namespace after `scr01_overview_bridge` activates; fully compatible with SCRoot and `SCR01-SMS-Receive`, without restarting `com.android.phone`.
- Includes `rollback.sh` (supports `--disable` and `--remove`) and automatic health-check rollback.
