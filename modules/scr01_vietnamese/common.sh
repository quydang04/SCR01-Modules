#!/system/bin/sh
MODDIR=${MODDIR:-${0%/*}}
LOG_FILE="$MODDIR/service.log"
LOCK_FILE=/data/adb/.scr01_vietnamese.lock

SCROOT_MENU_DIR=/data/adb/modules/scr01_scroot_menu
SCROOT_MENU_LOG="$SCROOT_MENU_DIR/service.log"
SCROOT_MENU_LOCK=/data/adb/.scr01_scroot_menu.activation.lock
SCROOT_HOME_APK="$SCROOT_MENU_DIR/generated/MHSHome.apk"
PATCHER="$SCROOT_MENU_DIR/bin/scbspatch"

NOPOPUP_DIR=/data/adb/modules/scr01_wifi_band_nopopup
NOPOPUP_LOG="$NOPOPUP_DIR/service.log"
NOPOPUP_LOCK=/data/adb/.scr01_wifi_band_nopopup.lock
NOPOPUP_HOME_APK="$NOPOPUP_DIR/generated/MHSHome.apk"

INTL_ICONS_LOCK=/data/adb/.scr01_intl_net_icons.lock
SMS_LOCK=/data/adb/.scr01_sms_receive.lock

EXPECTED_DEVICE=SCR01
FIRMWARE='KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys'

HOME_PKG=com.samsung.android.mhshome
SYSUI_PKG=com.android.systemui
TARGET_HOME_APK=/system/priv-app/MHSHome/MHSHome.apk

PATCH_NOPOPUP="$MODDIR/patch/MHSHome_nopopup.bsdiff"
PATCH_SCROOT="$MODDIR/patch/MHSHome_scroot.bsdiff"
GENERATED_DIR="$MODDIR/generated"
PAYLOAD_HOME_APK="$GENERATED_DIR/MHSHome.apk"

# Exact MHSHome SHA-256 hashes
STOCK_HOME_SHA=d69adf660a95ff156b02ff2f08e52c0c4acf0bdbb5fa8c3b7c5dd48b96138d45
SCROOT_HOME_SHA=bb226a5f4b7b2fe86b6f24870798a25c605fa123b4d578a69db51c4d50adf1bd
NOPOPUP_HOME_SHA=df283ba937aa55df773842ec6dd219cc669178f4395d7a027e9163d4c16ecb07

PATCHED_NOPOPUP_SHA=57574f0682b6888453fd3cbce807af2f3b12bdfbe9d04d8c4ddb784fe3e0eeaa
DELTA_NOPOPUP_SHA=777d668dd421a38cfc59b07d9cb7468546603eb24a66fd1f3dd30a61cb1964cb

PATCHED_SCROOT_SHA=9d65d54b872afcc92c6c8802b725411b9f5f8bfa65fd29b467bbc7aba2fbfbeb
DELTA_SCROOT_SHA=a5a679794f1910329ffd1b4343371ede74c4667c563704051a59547f503ea51f

# Clean RRO overlays (values-vi only; zero drawables/icons/colors; zero conflict with AccentColorCinnamon)
SYSUI_RRO_PKG=com.android.theme.icon_pack.rounded.systemui
SYSUI_RRO_TARGET=/product/overlay/IconPackRoundedSystemUI/IconPackRoundedSystemUIOverlay.apk
SYSUI_RRO_PAYLOAD="$MODDIR/payload/SystemUIViOverlay.apk"
SYSUI_RRO_STOCK_SHA=b0da454bfe03c675bbedb3ec266447830dbc74f8ebbb4cf88a037b31d85e8937
SYSUI_RRO_VI_SHA=c190544f6c93048d3a67a39d2fbf309ba53e3a77c1fb109c8562f8eca0535ae9
SYSUI_RRO_IDMAP=/data/resource-cache/product@overlay@IconPackRoundedSystemUI@IconPackRoundedSystemUIOverlay.apk@idmap

FW_RRO_PKG=com.android.theme.icon_pack.rounded.android
FW_RRO_TARGET=/product/overlay/IconPackRoundedAndroid/IconPackRoundedAndroidOverlay.apk
FW_RRO_PAYLOAD="$MODDIR/payload/FrameworkViOverlay.apk"
FW_RRO_STOCK_SHA=1447a4775d76b0c4a80200a66977f672d81b12043b4d2396982a86e3ebd86e91
FW_RRO_VI_SHA=07f259c0f2b1ec3a706b4d02d82833099d7ac5a89772cd3750d1fb3e907cf3f3
FW_RRO_IDMAP=/data/resource-cache/product@overlay@IconPackRoundedAndroid@IconPackRoundedAndroidOverlay.apk@idmap

TIMEOUT=/system/bin/timeout
NSENTER=/system/bin/nsenter
FLOCK=/system/bin/flock
SYNC=/system/bin/sync
BZIP2=/system/bin/bzip2

log() {
    printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >> "$LOG_FILE"
}

global_exec() {
    "$NSENTER" -t 1 -m -- "$@"
}

file_sha256() {
    sha256sum "$1" 2>/dev/null | cut -d' ' -f1
}

ns_sha256() {
    "$NSENTER" -t "$1" -m -- "$TIMEOUT" -k 1s 15s sha256sum "$2" 2>/dev/null | cut -d' ' -f1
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
    "$FLOCK" -n 9 || { log "another scr01_vietnamese transaction is running"; return 1; }
}

wait_lock_free() {
    lf=$1
    max_wait=$2
    [ -e "$lf" ] || return 0
    w=0
    while [ "$w" -lt "$max_wait" ]; do
        if ( exec 8< "$lf" && "$FLOCK" -n 8 ) 2>/dev/null; then
            return 0
        fi
        sleep 1
        w=$((w + 1))
    done
    return 1
}

mod_enabled() {
    [ -d "$1" ] && [ ! -e "$1/disable" ] && [ ! -e "$1/remove" ]
}

watched_pids() {
    out=1
    for name in zygote zygote64 system_server "$SYSUI_PKG" "$HOME_PKG"; do
        for p in $(pidof "$name" 2>/dev/null); do
            out="$out $p"
        done
    done
    printf '%s\n' "$out"
}

generate_home_payload() {
    variant=$1
    src_hash_exp=$2
    patch_file=$3
    patch_sha_exp=$4
    out_sha_exp=$5
    base_file=${6:-}

    mkdir -p "$GENERATED_DIR" || return 1
    chmod 0700 "$GENERATED_DIR" || return 1

    if [ "$(file_sha256 "$PAYLOAD_HOME_APK")" = "$out_sha_exp" ]; then
        log "reusing cached generated MHSHome.apk ($variant)"
    else
        [ -x "$PATCHER" ] && [ -x "$BZIP2" ] || {
            log "fail closed: scbspatch or bzip2 unavailable ($PATCHER)"
            return 1
        }
        [ "$(file_sha256 "$patch_file")" = "$patch_sha_exp" ] || {
            log "fail closed: $patch_file integrity mismatch"
            return 1
        }
        # Copy active base BEFORE bind-mounting to avoid /data shared mount propagation issues
        tmp_base="$GENERATED_DIR/.base.apk.$$"
        tmp_out="$GENERATED_DIR/.MHSHome.apk.$$"
        rm -f "$tmp_base" "$tmp_out" "$tmp_out".*.bz2
        if [ -n "$base_file" ] && [ -f "$base_file" ]; then
            if ! cp "$base_file" "$tmp_base" >> "$LOG_FILE" 2>&1; then
                rm -f "$tmp_base"
                log "fail closed: failed to copy base MHSHome.apk from $base_file ($variant)"
                return 1
            fi
        elif ! global_exec cp "$TARGET_HOME_APK" "$tmp_base" >> "$LOG_FILE" 2>&1; then
            rm -f "$tmp_base"
            log "fail closed: failed to copy base MHSHome.apk ($variant)"
            return 1
        fi
        base_hash=$(file_sha256 "$tmp_base")
        if [ "$base_hash" != "$src_hash_exp" ]; then
            rm -f "$tmp_base"
            log "fail closed: copied base hash mismatch ($base_hash != $src_hash_exp)"
            return 1
        fi
        log "generating MHSHome.apk ($variant) from local BSDIFF40 delta"
        if ! "$TIMEOUT" -k 2s 60s "$PATCHER" "$tmp_base" "$tmp_out" "$patch_file" >> "$LOG_FILE" 2>&1; then
            rm -f "$tmp_base" "$tmp_out" "$tmp_out".*.bz2
            log "fail closed: scbspatch failed for $variant"
            return 1
        fi
        rm -f "$tmp_base"
        gen_hash=$(file_sha256 "$tmp_out")
        if [ "$gen_hash" != "$out_sha_exp" ]; then
            rm -f "$tmp_out" "$tmp_out".*.bz2
            log "fail closed: generated MHSHome.apk hash mismatch ($gen_hash != $out_sha_exp)"
            return 1
        fi
        chown 0:0 "$tmp_out" && chmod 0644 "$tmp_out" && chcon u:object_r:system_file:s0 "$tmp_out" || {
            rm -f "$tmp_out"
            return 1
        }
        mv -f "$tmp_out" "$PAYLOAD_HOME_APK" || {
            rm -f "$tmp_out"
            return 1
        }
        "$SYNC" || true
        log "generated MHSHome.apk ($variant) verified ($gen_hash)"
    fi

    chown 0:0 "$PAYLOAD_HOME_APK" || return 1
    chmod 0644 "$PAYLOAD_HOME_APK" || return 1
    chcon u:object_r:system_file:s0 "$PAYLOAD_HOME_APK" || return 1
    return 0
}

bind_home_across_namespaces() {
    payload=$1
    target=$2
    vi_sha=$3
    seen_ns=""
    did_mount=0
    for pid in $(watched_pids); do
        nid=$(ns_id "$pid")
        [ -n "$nid" ] || nid="pid:$pid"
        case " $seen_ns " in
            *" $nid "*) continue ;;
        esac
        seen_ns="$seen_ns $nid"
        cur=$(ns_sha256 "$pid" "$target")
        case "$cur" in
            "$vi_sha")
                ;;
            "$STOCK_HOME_SHA"|"$NOPOPUP_HOME_SHA"|"$SCROOT_HOME_SHA")
                if ! "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s mount --bind "$payload" "$target" >> "$LOG_FILE" 2>&1; then
                    log "fail closed: MHSHome bind failed (pid=$pid)"
                    return 1
                fi
                if [ "$(ns_sha256 "$pid" "$target")" != "$vi_sha" ]; then
                    log "fail closed: MHSHome hash mismatch after bind (pid=$pid)"
                    return 1
                fi
                did_mount=1
                ;;
            *)
                log "fail closed: unexpected MHSHome hash ($cur) at $target (pid=$pid)"
                return 1
                ;;
        esac
    done
    if [ "$did_mount" = 1 ]; then
        log "MHSHome.apk bind-mounted across namespaces"
    else
        log "MHSHome.apk already bind-mounted across namespaces"
    fi
    return 0
}

bind_overlay_across_namespaces() {
    payload=$1
    target=$2
    stock_sha=$3
    vi_sha=$4

    [ "$(file_sha256 "$payload")" = "$vi_sha" ] || {
        log "fail closed: overlay payload hash mismatch ($payload)"
        return 1
    }
    chown 0:0 "$payload" && chmod 0644 "$payload" && chcon u:object_r:vendor_overlay_file:s0 "$payload" || {
        log "fail closed: failed to label overlay payload ($payload)"
        return 1
    }

    seen_ns=""
    did_mount=0
    for pid in $(watched_pids); do
        nid=$(ns_id "$pid")
        [ -n "$nid" ] || nid="pid:$pid"
        case " $seen_ns " in
            *" $nid "*) continue ;;
        esac
        seen_ns="$seen_ns $nid"
        cur=$(ns_sha256 "$pid" "$target")
        case "$cur" in
            "$vi_sha")
                ;;
            "$stock_sha")
                if ! "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s mount --bind "$payload" "$target" >> "$LOG_FILE" 2>&1; then
                    log "fail closed: overlay bind failed (pid=$pid target=$target)"
                    return 1
                fi
                if [ "$(ns_sha256 "$pid" "$target")" != "$vi_sha" ]; then
                    log "fail closed: overlay hash mismatch after bind (pid=$pid target=$target)"
                    return 1
                fi
                did_mount=1
                ;;
            *)
                log "fail closed: unexpected overlay hash ($cur) at $target (pid=$pid)"
                return 1
                ;;
        esac
    done
    if [ "$did_mount" = 1 ]; then
        log "overlay bind-mounted: $target"
    else
        log "overlay already bind-mounted: $target"
    fi
    return 0
}

reset_idmap2d() {
    tries=0
    while [ "$tries" -lt 5 ]; do
        pids=$(pidof idmap2d 2>/dev/null)
        [ -n "$pids" ] || break
        kill $pids 2>/dev/null
        sleep 1
        tries=$((tries + 1))
    done
    rm -f "$SYSUI_RRO_IDMAP" "$FW_RRO_IDMAP"
}

overlay_enabled() {
    cmd overlay dump "$1" 2>/dev/null | grep -q 'STATE_ENABLED'
}

reload_mhshome() {
    "$TIMEOUT" -k 1s 10s am force-stop "$HOME_PKG" >> "$LOG_FILE" 2>&1 || true
}
