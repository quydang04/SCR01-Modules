#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/common.sh"

[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
firmware_guard || { log "firmware guard failed"; exit 1; }
lock || exit 1
trim_log

log "apply start"

w=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$w" -lt 120 ]; do
    sleep 2
    w=$((w + 2))
done
if [ "$(getprop sys.boot_completed)" != "1" ]; then
    log "fail closed: sys.boot_completed != 1"
    exit 1
fi

if scroot_menu_enabled; then
    w=0
    while [ "$w" -lt 90 ]; do
        [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
        cur_apk=$(global_sha256 "$TARGET_APK")
        if [ "$cur_apk" = "$PATCHED_HOME_SHA" ] || [ "$cur_apk" = "$VI_NOPOPUP_HOME_SHA" ]; then
            break
        fi
        if [ "$cur_apk" = "$SCROOT_HOME_SHA" ] &&
           [ -f "$SCROOT_MENU_LOG" ] &&
           grep -q 'success:' "$SCROOT_MENU_LOG" 2>/dev/null; then
            break
        fi
        sleep 2
        w=$((w + 2))
    done
    wait_lock_free "$SCROOT_MENU_LOCK" 30 || { log "fail closed: scr01_scroot_menu lock still held"; exit 1; }
    sleep 2
fi

cur_apk=$(global_sha256 "$TARGET_APK")
if [ "$cur_apk" = "$VI_NOPOPUP_HOME_SHA" ]; then
    log "MHSHome.apk already bind-mounted by scr01_vietnamese (no-popup + Vietnamese active)"
    exit 0
fi

# CRITICAL: generate/verify BEFORE bind-mounting because /data uses shared mount propagation
ensure_generated_payload || exit 1

cur_apk=$(global_sha256 "$TARGET_APK")
log "pre-mount MHSHome hash: $cur_apk"

case "$cur_apk" in
    "$PATCHED_HOME_SHA")
        log "MHSHome.apk already bind-mounted"
        ;;
    "$SCROOT_HOME_SHA")
        if ! global_exec "$TIMEOUT" -k 1s 10s mount --bind "$PAYLOAD_APK" "$TARGET_APK" >> "$LOG_FILE" 2>&1; then
            log "fail closed: MHSHome.apk bind-mount failed"
            exit 1
        fi
        if [ "$(global_sha256 "$TARGET_APK")" != "$PATCHED_HOME_SHA" ]; then
            log "fail closed: MHSHome.apk hash mismatch after bind-mount"
            global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_APK" >> "$LOG_FILE" 2>&1 || true
            exit 1
        fi
        reload_mhshome
        log "success: MHSHome.apk bind-mounted (no-popup 2.4GHz/5GHz active)"
        ;;
    *)
        log "fail closed: unexpected MHSHome.apk hash ($cur_apk); expected scr01_scroot_menu ($SCROOT_HOME_SHA)"
        exit 1
        ;;
esac
exit 0
