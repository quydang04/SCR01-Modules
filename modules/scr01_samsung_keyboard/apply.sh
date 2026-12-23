#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/common.sh"

[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
firmware_guard || { log "firmware guard failed"; exit 1; }
lock || exit 1
trim_log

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

# CRITICAL: generate/verify payload BEFORE bind-mounting because /data uses shared mount propagation
ensure_generated_payload || exit 1

cur_apk=$(global_sha256 "$TARGET_APK")
log "pre-mount HoneyBoard.apk hash: $cur_apk"

if ! bind_apk_across_namespaces "$PAYLOAD_APK" "$TARGET_APK" "$STOCK_APK_SHA" "$PATCHED_APK_SHA"; then
    log "fail closed: bind-mount failed; rolling back"
    exec 9>&-
    /data/adb/ksu/bin/busybox sh "$MODDIR/rollback.sh" >> "$LOG_FILE" 2>&1 || true
    exit 1
fi

if [ "$APK_DID_MOUNT" = 1 ]; then
    reload_honeyboard
    migrate_mhs_toolbar_once
    if ! verify_honeyboard_healthy; then
        log "watchdog: HoneyBoard health check failed; rolling back"
        exec 9>&-
        /data/adb/ksu/bin/busybox sh "$MODDIR/rollback.sh" >> "$LOG_FILE" 2>&1 || true
        exit 1
    fi
    log "success: full One UI 3.1 Samsung Keyboard active"
else
    log "already active (no reload needed)"
fi
exit 0
