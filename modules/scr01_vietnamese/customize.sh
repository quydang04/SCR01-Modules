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

# Seed backup snapshot from current data usage settings and pin sentinel so the
# very first reboot after install cannot reset user limits back to 15.0 GB.
DATA_USAGE_KEYS="mhs_data_usage_month_max mhs_data_usage_days_max mhs_data_usage_month_warning_show mhs_data_usage_month_limit_show mhs_data_usage_days_warning_show mhs_data_usage_month_start_billing mhs_data_usage_month_warning_accept mhs_data_usage_month_limit_accept mhs_data_usage_days_warning_accept mhs_data_usage_month_mode mhs_data_usage_days_mode"
settings put system mhs_ap_version SCR01_KEEP_DATA_USAGE >/dev/null 2>&1 || true
bak_valid=$(settings get system scr01_bak_mhs_data_usage_valid 2>/dev/null | tr -d '\r\n' || true)
if [ "$bak_valid" != "1" ]; then
    seeded=0
    for k in $DATA_USAGE_KEYS; do
        cur=$(settings get system "$k" 2>/dev/null | tr -d '\r\n' || true)
        if [ -n "$cur" ] && [ "$cur" != "null" ]; then
            settings put system "scr01_bak_$k" "$cur" >/dev/null 2>&1 || true
            seeded=1
        fi
    done
    if [ "$seeded" = "1" ]; then
        settings put system scr01_bak_mhs_data_usage_valid 1 >/dev/null 2>&1 || true
    fi
fi

ui_print "- Installed SCR01 Vietnamese Language Pack (Samsung One UI) v1.1.5"
ui_print "- Select Tiếng Việt in Settings -> Language after reboot/apply"
ui_print "- Persistent MHSHome data usage limits across reboots enabled"
ui_print "- Pure BSDIFF40 deltas + clean RRO overlays (keeps /system untouched)"
