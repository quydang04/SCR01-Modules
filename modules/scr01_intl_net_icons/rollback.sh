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
log "rollback start (disable=$OPT_DISABLE remove=$OPT_REMOVE)"

popped_apk=0
popped_csc=0

cur_apk=$(global_sha256 "$TARGET_APK")
if [ "$cur_apk" = "$PATCHED_APK_SHA" ]; then
    if ! global_exec "$TIMEOUT" -k 1s 10s umount "$TARGET_APK" >/dev/null 2>&1; then
        global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_APK" >> "$LOG_FILE" 2>&1 || {
            log "rollback: failed to unmount SystemUI.apk"
            exit 1
        }
    fi
    restored_apk=$(global_sha256 "$TARGET_APK")
    if [ "$restored_apk" != "$OVERVIEW_APK_SHA" ] && [ "$restored_apk" != "$STOCK_APK_SHA" ]; then
        log "rollback: unexpected SystemUI.apk hash after unmount ($restored_apk)"
        exit 1
    fi
    popped_apk=1
    log "rollback: SystemUI.apk restored to $restored_apk"
else
    log "rollback: SystemUI.apk not mounted by this module (hash=$cur_apk)"
fi

cur_csc=$(global_sha256 "$TARGET_CSC")
if [ "$cur_csc" = "$PATCHED_CSC_SHA" ]; then
    if ! global_exec "$TIMEOUT" -k 1s 10s umount "$TARGET_CSC" >/dev/null 2>&1; then
        global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_CSC" >> "$LOG_FILE" 2>&1 || {
            log "rollback: failed to unmount cscfeature.xml"
            exit 1
        }
    fi
    restored_csc=$(global_sha256 "$TARGET_CSC")
    if [ "$restored_csc" != "$STOCK_CSC_SHA" ]; then
        log "rollback: unexpected cscfeature.xml hash after unmount ($restored_csc)"
        exit 1
    fi
    popped_csc=1
    log "rollback: cscfeature.xml restored to stock ($restored_csc)"
else
    log "rollback: cscfeature.xml not mounted by this module (hash=$cur_csc)"
fi

if [ "$OPT_DISABLE" = 1 ]; then
    : > "$MODDIR/disable"
    log "rollback: module disabled"
fi
if [ "$OPT_REMOVE" = 1 ]; then
    : > "$MODDIR/remove"
    log "rollback: module marked for removal"
fi

if [ "$popped_apk" = 1 ] || [ "$popped_csc" = 1 ]; then
    new_pid=$(restart_systemui)
    if [ -z "$new_pid" ]; then
        log "rollback: SystemUI did not restart"
        exit 1
    fi
    req_ov=0
    if overview_enabled && [ "$(global_sha256 "$TARGET_APK")" = "$OVERVIEW_APK_SHA" ]; then
        req_ov=1
    fi
    if ! verify_systemui_healthy "$new_pid" "$req_ov"; then
        log "rollback: warning - post-rollback health check reported an issue (pid=$new_pid)"
        exit 1
    fi
    log "rollback complete: SystemUI healthy (pid=$new_pid)"
else
    log "rollback complete: nothing to unmount"
fi
exit 0
