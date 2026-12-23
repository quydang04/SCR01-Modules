#!/system/bin/sh
SKIPUNZIP=0

EXPECTED_DEVICE=SCR01
FIRMWARE='KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys'

if [ "$(getprop ro.product.device)" != "$EXPECTED_DEVICE" ]; then
    abort "Unsupported device: $(getprop ro.product.device) (expected $EXPECTED_DEVICE)"
fi
if [ "$(getprop ro.build.fingerprint)" != "$FIRMWARE" ]; then
    abort "Unsupported firmware: $(getprop ro.build.fingerprint)"
fi
if [ ! -x /system/bin/bzip2 ]; then
    abort "Missing required /system/bin/bzip2"
fi
if [ ! -x /data/adb/modules/scr01_scroot_menu/bin/scbspatch ] &&
   [ ! -x /data/adb/modules/scr01_overview_bridge/bin/scbspatch ]; then
    abort "Missing scbspatch (requires scr01_scroot_menu or scr01_overview_bridge)."
fi

set_perm "$MODPATH/common.sh" 0 0 0644
set_perm "$MODPATH/boot-completed.sh" 0 0 0755
set_perm "$MODPATH/apply.sh" 0 0 0755
set_perm "$MODPATH/rollback.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/patch/HoneyBoard.bsdiff" 0 0 0644

ui_print "- Installed SCR01 Samsung Keyboard (Full One UI 3.1) v1.0.0"
ui_print "- Pure BSDIFF40 delta mode (no proprietary APKs; keeps /system & /vendor untouched)"
