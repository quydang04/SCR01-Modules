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

unmount_across_namespaces "$TARGET_APK" "$PATCHED_APK_SHA"
restored=$(global_sha256 "$TARGET_APK")
if [ "$restored" != "$STOCK_APK_SHA" ]; then
    log "rollback: unexpected HoneyBoard.apk hash after unmount ($restored)"
    exit 1
fi
reload_honeyboard
log "rollback complete: HoneyBoard.apk restored to $restored"

if [ "$OPT_DISABLE" = 1 ]; then
    : > "$MODDIR/disable"
    log "rollback: module disabled"
fi
if [ "$OPT_REMOVE" = 1 ]; then
    : > "$MODDIR/remove"
    log "rollback: module marked for removal"
fi
exit 0
