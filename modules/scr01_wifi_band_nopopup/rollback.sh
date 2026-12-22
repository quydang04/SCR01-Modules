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

cur_apk=$(global_sha256 "$TARGET_APK")
if [ "$cur_apk" = "$PATCHED_HOME_SHA" ]; then
    if ! global_exec "$TIMEOUT" -k 1s 10s umount "$TARGET_APK" >/dev/null 2>&1; then
        global_exec "$TIMEOUT" -k 1s 10s umount -l "$TARGET_APK" >> "$LOG_FILE" 2>&1 || {
            log "rollback: failed to unmount MHSHome.apk"
            exit 1
        }
    fi
    restored=$(global_sha256 "$TARGET_APK")
    if [ "$restored" != "$SCROOT_HOME_SHA" ] && [ "$restored" != "$STOCK_HOME_SHA" ]; then
        log "rollback: unexpected MHSHome.apk hash after unmount ($restored)"
        exit 1
    fi
    reload_mhshome
    log "rollback complete: MHSHome.apk restored to $restored"
else
    log "rollback: MHSHome.apk not mounted by this module (hash=$cur_apk)"
fi

if [ "$OPT_DISABLE" = 1 ]; then
    : > "$MODDIR/disable"
    log "rollback: module disabled"
fi
if [ "$OPT_REMOVE" = 1 ]; then
    : > "$MODDIR/remove"
    log "rollback: module marked for removal"
fi
exit 0
