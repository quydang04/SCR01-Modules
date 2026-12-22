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

# Disable overlays and remove ONLY our two idmap caches (never touch AccentColorCinnamon)
cmd overlay disable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
cmd overlay disable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
rm -f "$SYSUI_RRO_IDMAP" "$FW_RRO_IDMAP"

unmount_across_namespaces() {
    target=$1
    vi_sha=$2
    seen_ns=""
    for pid in $(watched_pids); do
        nid=$(ns_id "$pid")
        [ -n "$nid" ] || nid="pid:$pid"
        case " $seen_ns " in
            *" $nid "*) continue ;;
        esac
        seen_ns="$seen_ns $nid"
        cur=$(ns_sha256 "$pid" "$target")
        if [ "$cur" = "$vi_sha" ]; then
            "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s umount "$target" >/dev/null 2>&1 ||
                "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s umount -l "$target" >> "$LOG_FILE" 2>&1 || true
            log "rollback: unmounted $target (pid=$pid)"
        fi
    done
}

unmount_across_namespaces "$SYSUI_RRO_TARGET" "$SYSUI_RRO_VI_SHA"
unmount_across_namespaces "$FW_RRO_TARGET" "$FW_RRO_VI_SHA"
unmount_across_namespaces "$TARGET_HOME_APK" "$PATCHED_NOPOPUP_SHA"
unmount_across_namespaces "$TARGET_HOME_APK" "$PATCHED_SCROOT_SHA"
reload_mhshome
log "rollback complete: MHSHome.apk now $(global_sha256 "$TARGET_HOME_APK")"

if [ "$OPT_DISABLE" = 1 ]; then
    : > "$MODDIR/disable"
    log "rollback: module disabled"
fi
if [ "$OPT_REMOVE" = 1 ]; then
    : > "$MODDIR/remove"
    log "rollback: module marked for removal"
fi
exit 0
