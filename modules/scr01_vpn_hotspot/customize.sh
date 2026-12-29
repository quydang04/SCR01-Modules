#!/system/bin/sh
SKIPUNZIP=0

EXPECTED_DEVICE=SCR01
if [ "$(getprop ro.product.device)" != "$EXPECTED_DEVICE" ]; then
    abort "Unsupported device: $(getprop ro.product.device) (expected $EXPECTED_DEVICE)"
fi

# Remove legacy standalone service.d script if present
rm -f /data/adb/service.d/98-scr01-vpn-hotspot.sh /data/adb/vpn_hotspot.disable

set_perm "$MODPATH/boot-completed.sh" 0 0 0755
set_perm "$MODPATH/watcher.sh" 0 0 0755
set_perm "$MODPATH/ctl.sh" 0 0 0755
set_perm "$MODPATH/action.sh" 0 0 0755
set_perm "$MODPATH/rollback.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/webroot/index.html" 0 0 0644

ui_print "- Installed SCR01 VPN Hotspot v1.0.0"
ui_print "- Runtime-only swlan0 -> tun0 router (zero /system edits)"
ui_print "- Manage via KernelSU Next -> Module -> WebUI / Action"
