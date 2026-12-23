#!/system/bin/sh
MODDIR=${MODDIR:-${0%/*}}
LOG_FILE="$MODDIR/service.log"
LOCK_FILE=/data/adb/.scr01_samsung_keyboard.lock
TOOLBAR_MARK="$MODDIR/.toolbar_migrated_v2"

EXPECTED_DEVICE=SCR01
FIRMWARE='KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys'

HONEY_PKG=com.samsung.android.honeyboard
TARGET_APK=/system/app/HoneyBoard/HoneyBoard.apk
PATCH_APK="$MODDIR/patch/HoneyBoard.bsdiff"
GENERATED_DIR="$MODDIR/generated"
PAYLOAD_APK="$GENERATED_DIR/HoneyBoard.apk"
PREFS_FILE=/data/user/0/com.samsung.android.honeyboard/shared_prefs/com.samsung.android.honeyboard_preferences.xml

STOCK_APK_SHA=fd03d5281e46c14c277edf000a317691452f167c30c343da5549105474e658be
PATCHED_APK_SHA=4bb9dea8b98335b189a7f1d86f18214d629d16e39e6e3aa639295c2cec373dbb
DELTA_SHA=8d8607aa19c36e8797f444297b9edaa92b63dbc91429f8a43c77c1383e883d2a

TIMEOUT=/system/bin/timeout
NSENTER=/system/bin/nsenter
FLOCK=/system/bin/flock
SYNC=/system/bin/sync
BZIP2=/system/bin/bzip2

log() {
    printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >> "$LOG_FILE"
}

trim_log() {
    [ -f "$LOG_FILE" ] || return 0
    lines=$(wc -l < "$LOG_FILE" 2>/dev/null || echo 0)
    if [ "${lines:-0}" -gt 120 ]; then
        tmp_log="$LOG_FILE.tmp.$$"
        tail -n 80 "$LOG_FILE" > "$tmp_log" 2>/dev/null && mv -f "$tmp_log" "$LOG_FILE" || rm -f "$tmp_log"
    fi
}

find_patcher() {
    for p in \
        /data/adb/modules/scr01_scroot_menu/bin/scbspatch \
        /data/adb/modules/scr01_overview_bridge/bin/scbspatch; do
        if [ -x "$p" ]; then
            printf '%s\n' "$p"
            return 0
        fi
    done
    return 1
}

global_exec() {
    "$NSENTER" -t 1 -m -- "$@"
}

file_sha256() {
    sha256sum "$1" 2>/dev/null | cut -d' ' -f1
}

ns_sha256() {
    "$NSENTER" -t "$1" -m -- "$TIMEOUT" -k 1s 20s sha256sum "$2" 2>/dev/null | cut -d' ' -f1
}

global_sha256() {
    ns_sha256 1 "$1"
}

ns_id() {
    readlink "/proc/$1/ns/mnt" 2>/dev/null
}

firmware_guard() {
    [ "$(id -u)" = 0 ] &&
    [ "$(getprop ro.product.device)" = "$EXPECTED_DEVICE" ] &&
    [ "$(getprop ro.build.fingerprint)" = "$FIRMWARE" ]
}

lock() {
    exec 9> "$LOCK_FILE" || return 1
    "$FLOCK" -n 9 || { log "another scr01_samsung_keyboard transaction is running"; return 1; }
}

watched_pids() {
    out=1
    for name in zygote zygote64 system_server "$HONEY_PKG"; do
        for p in $(pidof "$name" 2>/dev/null); do
            out="$out $p"
        done
    done
    printf '%s\n' "$out"
}

ensure_generated_payload() {
    mkdir -p "$GENERATED_DIR" || return 1
    chmod 0700 "$GENERATED_DIR" || return 1
    rm -f "$GENERATED_DIR"/.base.apk.* "$GENERATED_DIR"/.HoneyBoard.apk.* "$GENERATED_DIR"/*.bz2 "$LOG_FILE".tmp.*

    if [ "$(file_sha256 "$PAYLOAD_APK")" = "$PATCHED_APK_SHA" ]; then
        log "reusing cached generated HoneyBoard.apk"
    else
        PATCHER=$(find_patcher) || {
            log "fail closed: scbspatch unavailable"
            return 1
        }
        [ -x "$BZIP2" ] || {
            log "fail closed: bzip2 unavailable ($BZIP2)"
            return 1
        }
        [ "$(file_sha256 "$PATCH_APK")" = "$DELTA_SHA" ] || {
            log "fail closed: HoneyBoard.bsdiff integrity mismatch"
            return 1
        }

        tmp_base="$GENERATED_DIR/.base.apk.$$"
        tmp_out="$GENERATED_DIR/.HoneyBoard.apk.$$"
        rm -f "$tmp_base" "$tmp_out" "$tmp_out".*.bz2

        # Copy stock APK from PID 1 namespace BEFORE bind-mounting (/data uses shared mount propagation)
        if ! global_exec "$TIMEOUT" -k 2s 45s cp "$TARGET_APK" "$tmp_base" >> "$LOG_FILE" 2>&1; then
            rm -f "$tmp_base"
            log "fail closed: failed to copy stock HoneyBoard.apk"
            return 1
        fi
        base_hash=$(file_sha256 "$tmp_base")
        if [ "$base_hash" != "$STOCK_APK_SHA" ]; then
            rm -f "$tmp_base"
            log "fail closed: stock HoneyBoard.apk hash mismatch ($base_hash)"
            return 1
        fi

        log "generating HoneyBoard.apk from local BSDIFF40 delta"
        if ! "$TIMEOUT" -k 2s 90s "$PATCHER" "$tmp_base" "$tmp_out" "$PATCH_APK" >> "$LOG_FILE" 2>&1; then
            rm -f "$tmp_base" "$tmp_out" "$tmp_out".*.bz2
            log "fail closed: scbspatch failed for HoneyBoard.apk"
            return 1
        fi
        rm -f "$tmp_base"

        gen_hash=$(file_sha256 "$tmp_out")
        if [ "$gen_hash" != "$PATCHED_APK_SHA" ]; then
            rm -f "$tmp_out" "$tmp_out".*.bz2
            log "fail closed: generated HoneyBoard.apk hash mismatch ($gen_hash)"
            return 1
        fi
        chown 0:0 "$tmp_out" && chmod 0644 "$tmp_out" && chcon u:object_r:system_file:s0 "$tmp_out" || {
            rm -f "$tmp_out"
            return 1
        }
        mv -f "$tmp_out" "$PAYLOAD_APK" || {
            rm -f "$tmp_out"
            return 1
        }
        "$SYNC" || true
        log "generated HoneyBoard.apk verified ($gen_hash)"
    fi

    chown 0:0 "$PAYLOAD_APK" || return 1
    chmod 0644 "$PAYLOAD_APK" || return 1
    chcon u:object_r:system_file:s0 "$PAYLOAD_APK" || return 1
    return 0
}

bind_apk_across_namespaces() {
    payload=$1
    target=$2
    stock_sha=$3
    patched_sha=$4
    seen_ns=""
    APK_DID_MOUNT=0

    for pid in $(watched_pids); do
        if [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ]; then
            continue
        fi
        nid=$(ns_id "$pid")
        if [ -z "$nid" ]; then
            [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
            nid="pid:$pid"
        fi
        case " $seen_ns " in
            *" $nid "*) continue ;;
        esac
        seen_ns="$seen_ns $nid"
        cur=$(ns_sha256 "$pid" "$target")
        if [ -z "$cur" ] && [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ]; then
            continue
        fi
        case "$cur" in
            "$patched_sha")
                ;;
            "$stock_sha")
                if ! "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s mount --bind "$payload" "$target" >> "$LOG_FILE" 2>&1; then
                    [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
                    log "fail closed: HoneyBoard.apk bind failed (pid=$pid)"
                    return 1
                fi
                if [ "$(ns_sha256 "$pid" "$target")" != "$patched_sha" ]; then
                    [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
                    log "fail closed: HoneyBoard.apk hash mismatch after bind (pid=$pid)"
                    return 1
                fi
                APK_DID_MOUNT=1
                ;;
            *)
                log "fail closed: unexpected HoneyBoard.apk hash ($cur) at $target (pid=$pid)"
                return 1
                ;;
        esac
    done

    if [ "$APK_DID_MOUNT" = 1 ]; then
        log "HoneyBoard.apk bind-mounted across namespaces"
    else
        log "HoneyBoard.apk already bind-mounted across namespaces"
    fi
    return 0
}

unmount_across_namespaces() {
    target=$1
    patched_sha=$2
    seen_ns=""

    for pid in $(watched_pids); do
        [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
        nid=$(ns_id "$pid")
        if [ -z "$nid" ]; then
            [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
            nid="pid:$pid"
        fi
        case " $seen_ns " in
            *" $nid "*) continue ;;
        esac
        seen_ns="$seen_ns $nid"
        cur=$(ns_sha256 "$pid" "$target")
        if [ "$cur" = "$patched_sha" ]; then
            "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s umount "$target" >/dev/null 2>&1 ||
                "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s umount -l "$target" >> "$LOG_FILE" 2>&1 || true
            log "unmounted $target (pid=$pid)"
        fi
    done
}

migrate_mhs_toolbar_once() {
    [ -e "$TOOLBAR_MARK" ] && return 0
    if [ ! -f "$PREFS_FILE" ]; then
        : > "$TOOLBAR_MARK" 2>/dev/null || true
        return 0
    fi
    # Only reset toolbar keys if still matching stock 4-item MHS preset OR Japanese preset
    is_mhs=0
    is_jpn=0
    if grep -q 'name="bee_user_set_main".*&quot;id&quot;:&quot;symbol&quot;' "$PREFS_FILE" 2>/dev/null &&
       grep -q 'name="bee_user_set_main_primary_count" value="4"' "$PREFS_FILE" 2>/dev/null; then
        is_mhs=1
    fi
    if grep -qE 'name="bee_user_set_main".*(kaomoji|kbd_full_half_width)' "$PREFS_FILE" 2>/dev/null; then
        is_jpn=1
    fi
    if [ "$is_mhs" = 1 ] || [ "$is_jpn" = 1 ]; then
        orig_uid=$(stat -c '%u' "$PREFS_FILE" 2>/dev/null)
        orig_gid=$(stat -c '%g' "$PREFS_FILE" 2>/dev/null)
        orig_mode=$(stat -c '%a' "$PREFS_FILE" 2>/dev/null)
        orig_ctx=$(ls -Z "$PREFS_FILE" 2>/dev/null | cut -d' ' -f1)
        if [ -z "$orig_uid" ] || [ -z "$orig_gid" ] || [ -z "$orig_mode" ]; then
            log "toolbar migration skipped: could not stat $PREFS_FILE"
            return 0
        fi
        tmp_prefs="${PREFS_FILE}.scr01tmp.$$"
        if grep -vE 'name="bee_user_set_main(_primary_count)?"' "$PREFS_FILE" > "$tmp_prefs" 2>/dev/null &&
           [ -s "$tmp_prefs" ] &&
           chown "${orig_uid}:${orig_gid}" "$tmp_prefs" 2>/dev/null &&
           chmod "$orig_mode" "$tmp_prefs" 2>/dev/null; then
            if [ -n "$orig_ctx" ] && [ "$orig_ctx" != "?" ]; then
                chcon "$orig_ctx" "$tmp_prefs" 2>/dev/null || true
            fi
            if mv -f "$tmp_prefs" "$PREFS_FILE" 2>/dev/null; then
                log "migrated toolbar prefs (mhs=$is_mhs jpn=$is_jpn uid=$orig_uid gid=$orig_gid mode=$orig_mode ctx=${orig_ctx:-none})"
            else
                rm -f "$tmp_prefs"
                log "toolbar migration failed: mv failed"
                return 0
            fi
        else
            rm -f "$tmp_prefs"
            log "toolbar migration skipped: temp file creation failed"
            return 0
        fi
    else
        log "toolbar prefs already customized or non-MHS/non-JPN; leaving untouched"
    fi
    : > "$TOOLBAR_MARK" 2>/dev/null || true
    return 0
}

reload_honeyboard() {
    "$TIMEOUT" -k 1s 10s am force-stop "$HONEY_PKG" >> "$LOG_FILE" 2>&1 || true
}

verify_honeyboard_healthy() {
    if [ "$(global_sha256 "$TARGET_APK")" != "$PATCHED_APK_SHA" ]; then
        log "health: PID 1 HoneyBoard.apk hash mismatch"
        return 1
    fi
    zpid=$(pidof zygote64 2>/dev/null | cut -d' ' -f1)
    if [ -n "$zpid" ]; then
        if [ "$(ns_sha256 "$zpid" "$TARGET_APK")" != "$PATCHED_APK_SHA" ]; then
            log "health: zygote64 HoneyBoard.apk hash mismatch"
            return 1
        fi
    fi
    pkg_path=$("$TIMEOUT" -k 1s 10s pm path "$HONEY_PKG" 2>/dev/null | tr -d '\r\n')
    if [ "$pkg_path" != "package:$TARGET_APK" ]; then
        log "health: unexpected pm path ($pkg_path)"
        return 1
    fi
    return 0
}
