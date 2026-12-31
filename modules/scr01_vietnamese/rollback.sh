#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/common.sh"

OPT_DISABLE=0
OPT_REMOVE=0
for arg in "$@"; do
    case "$arg" in
        --disable) OPT_DISABLE=1 ;;
        --remove) OPT_REMOVE=1 ;;
    esac
done

lock || exit 1
trim_log
log "rollback start (disable=$OPT_DISABLE remove=$OPT_REMOVE)"

rm -f "$VI_ACTIVE_MARK"

# Disable overlays, restart idmap2d, and remove ONLY our two idmap caches (never touch AccentColorCinnamon)
cmd overlay disable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
cmd overlay disable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
reset_idmap2d

unmount_across_namespaces "$SYSUI_RRO_TARGET" "$SYSUI_RRO_VI_SHA"
unmount_across_namespaces "$FW_RRO_TARGET" "$FW_RRO_VI_SHA"
unmount_across_namespaces "$TARGET_HOME_APK" "$PATCHED_NOPOPUP_SHA"
unmount_across_namespaces "$TARGET_HOME_APK" "$PATCHED_SCROOT_SHA"
reload_mhshome
log "rollback complete: MHSHome.apk now $(global_sha256 "$TARGET_HOME_APK")"

if [ "$OPT_DISABLE" = 1 ]; then
    put_system_setting_if_changed scr01_vi_ephemeral_mode 0
    put_system_setting_if_changed scr01_vi_restore_pending 0
    case "$(getprop persist.sys.locale 2>/dev/null | tr -d '\r\n')" in
        vi*|VI*) pin_disk_boot_locale_en_us ;;
    esac
    : > "$MODDIR/disable"
    log "rollback: module disabled"
fi
if [ "$OPT_REMOVE" = 1 ]; then
    put_system_setting_if_changed scr01_vi_ephemeral_mode 0
    put_system_setting_if_changed scr01_vi_restore_pending 0
    case "$(getprop persist.sys.locale 2>/dev/null | tr -d '\r\n')" in
        vi*|VI*) pin_disk_boot_locale_en_us ;;
    esac
    : > "$MODDIR/remove"
    log "rollback: module marked for removal"
fi
exit 0
