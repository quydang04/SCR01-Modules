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
if [ ! -x /data/adb/modules/scr01_scroot_menu/bin/scbspatch ]; then
    abort "Missing scr01_scroot_menu (scbspatch). Enable SCRoot Home menu first."
fi

set_perm "$MODPATH/common.sh" 0 0 0644
set_perm "$MODPATH/boot-completed.sh" 0 0 0755
set_perm "$MODPATH/apply.sh" 0 0 0755
set_perm "$MODPATH/rollback.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/patch/MHSHome_nopopup.bsdiff" 0 0 0644
set_perm "$MODPATH/patch/MHSHome_scroot.bsdiff" 0 0 0644
set_perm "$MODPATH/payload/SystemUIViOverlay.apk" 0 0 0644
set_perm "$MODPATH/payload/FrameworkViOverlay.apk" 0 0 0644

ui_print "- Installed SCR01 Vietnamese Language Pack (Samsung One UI) v1.1.4"
ui_print "- Select Tiếng Việt in Settings -> Language after reboot/apply"
ui_print "- Pure BSDIFF40 deltas + clean RRO overlays (keeps /system untouched)"
