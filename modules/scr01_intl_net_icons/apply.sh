#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/common.sh"

[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
firmware_guard || { log "firmware guard failed"; exit 1; }
lock || exit 1

log "apply start"

# Wait for boot completion
w=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$w" -lt 120 ]; do
    sleep 2
    w=$((w + 2))
done
if [ "$(getprop sys.boot_completed)" != "1" ]; then
    log "fail closed: sys.boot_completed != 1"
    exit 1
fi

# Wait for scr01_overview_bridge to finish verifying stock SystemUI and activating first
need_overview=0
if overview_enabled; then
    need_overview=1
    w=0
    while [ "$w" -lt 90 ]; do
        [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
        cur_apk=$(global_sha256 "$TARGET_APK")
        if [ "$cur_apk" = "$PATCHED_APK_SHA" ]; then
            break
        fi
        if [ "$cur_apk" = "$OVERVIEW_APK_SHA" ] &&
           [ -f "$OVERVIEW_LOG" ] &&
           grep -q 'success:' "$OVERVIEW_LOG" 2>/dev/null; then
            break
        fi
        sleep 2
        w=$((w + 2))
    done
    wait_lock_free "$OVERVIEW_LOCK" 30 || { log "fail closed: scr01_overview_bridge lock still held"; exit 1; }
    sleep 2
fi

# Wait out SCRoot's AutoRootService / ManualFlowGuardService so SCRoot finishes
# committing its launcher integration receipt before we bind-mount SystemUI.apk.
w=0
while [ "$w" -lt 45 ]; do
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
    _sr=$("$TIMEOUT" -k 1s 10s dumpsys activity services com.scr01.scroot 2>/dev/null || true)
    if ! printf '%s\n' "$_sr" | grep -Eq 'ServiceRecord.*(AutoRootService|ManualFlowGuardService)'; then
        break
    fi
    sleep 2
    w=$((w + 2))
done

# Avoid racing SCR01-SMS-Receive boot transaction if it is actively running
wait_lock_free "$SMS_LOCK" 90 || log "warning: scr01_sms_receive lock still held after 90s; continuing"

# CRITICAL: generate/verify payloads BEFORE bind-mounting because /data uses shared mount propagation
ensure_generated_payloads || exit 1

cur_csc=$(global_sha256 "$TARGET_CSC")
cur_apk=$(global_sha256 "$TARGET_APK")
log "pre-mount hashes: csc=$cur_csc apk=$cur_apk"

csc_mounted_now=0
apk_mounted_now=0
need_restart=0

case "$cur_csc" in
    "$PATCHED_CSC_SHA")
        log "cscfeature.xml already bind-mounted"
        ;;
    "$STOCK_CSC_SHA")
        if ! global_exec "$TIMEOUT" -k 1s 10s mount --bind "$PAYLOAD_CSC" "$TARGET_CSC" >> "$LOG_FILE" 2>&1; then
            log "fail closed: cscfeature.xml bind-mount failed"
            exit 1
        fi
        if [ "$(global_sha256 "$TARGET_CSC")" != "$PATCHED_CSC_SHA" ]; then
            log "fail closed: cscfeature.xml hash mismatch after bind-mount"
            global_exec "$TIMEOUT" -k 1s 10s umount "$TARGET_CSC" >> "$LOG_FILE" 2>&1 ||
                global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_CSC" >> "$LOG_FILE" 2>&1 || true
            exit 1
        fi
        csc_mounted_now=1
        need_restart=1
        log "cscfeature.xml bind-mounted"
        ;;
    *)
        log "fail closed: unexpected cscfeature.xml hash ($cur_csc)"
        exit 1
        ;;
esac

case "$cur_apk" in
    "$PATCHED_APK_SHA")
        log "SystemUI.apk already bind-mounted"
        ;;
    "$OVERVIEW_APK_SHA")
        if ! global_exec "$TIMEOUT" -k 1s 10s mount --bind "$PAYLOAD_APK" "$TARGET_APK" >> "$LOG_FILE" 2>&1; then
            log "fail closed: SystemUI.apk bind-mount failed"
            if [ "$csc_mounted_now" = 1 ]; then
                global_exec "$TIMEOUT" -k 1s 10s umount "$TARGET_CSC" >> "$LOG_FILE" 2>&1 ||
                    global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_CSC" >> "$LOG_FILE" 2>&1 || true
            fi
            exit 1
        fi
        if [ "$(global_sha256 "$TARGET_APK")" != "$PATCHED_APK_SHA" ]; then
            log "fail closed: SystemUI.apk hash mismatch after bind-mount"
            global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_APK" >> "$LOG_FILE" 2>&1 || true
            if [ "$csc_mounted_now" = 1 ]; then
                global_exec "$TIMEOUT" -k 1s 10s umount "$TARGET_CSC" >> "$LOG_FILE" 2>&1 ||
                    global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_CSC" >> "$LOG_FILE" 2>&1 || true
            fi
            exit 1
        fi
        apk_mounted_now=1
        need_restart=1
        log "SystemUI.apk bind-mounted over scr01_overview_bridge view"
        ;;
    *)
        log "fail closed: unexpected SystemUI.apk hash ($cur_apk); expected scr01_overview_bridge ($OVERVIEW_APK_SHA)"
        if [ "$csc_mounted_now" = 1 ]; then
            global_exec "$TIMEOUT" -k 1s 10s umount "$TARGET_CSC" >> "$LOG_FILE" 2>&1 ||
                global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_CSC" >> "$LOG_FILE" 2>&1 || true
        fi
        exit 1
        ;;
esac

if [ "$need_restart" = 1 ]; then
    new_pid=$(restart_systemui)
    if [ -z "$new_pid" ]; then
        log "watchdog: SystemUI restart failed; rolling back"
        exec 9>&-
        /data/adb/ksu/bin/busybox sh "$MODDIR/rollback.sh" >> "$LOG_FILE" 2>&1 || true
        exit 1
    fi
    if ! verify_systemui_healthy "$new_pid" "$need_overview"; then
        log "watchdog: health check failed; rolling back"
        exec 9>&-
        /data/adb/ksu/bin/busybox sh "$MODDIR/rollback.sh" >> "$LOG_FILE" 2>&1 || true
        exit 1
    fi
    log "success: patched 5G/4G+ icons active (systemui pid=$new_pid)"
else
    log "already active (no restart needed)"
fi
exit 0
