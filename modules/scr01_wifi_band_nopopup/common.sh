#!/system/bin/sh
MODDIR=${MODDIR:-${0%/*}}
LOG_FILE="$MODDIR/service.log"
LOCK_FILE=/data/adb/.scr01_wifi_band_nopopup.lock
SCROOT_MENU_DIR=/data/adb/modules/scr01_scroot_menu
SCROOT_MENU_LOG="$SCROOT_MENU_DIR/service.log"
SCROOT_MENU_LOCK=/data/adb/.scr01_scroot_menu.activation.lock
SCROOT_HOME_APK="$SCROOT_MENU_DIR/generated/MHSHome.apk"
PATCHER="$SCROOT_MENU_DIR/bin/scbspatch"

EXPECTED_DEVICE=SCR01
FIRMWARE='KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys'

HOME_PKG=com.samsung.android.mhshome
TARGET_APK=/system/priv-app/MHSHome/MHSHome.apk
PATCH_APK="$MODDIR/patch/MHSHome.bsdiff"
GENERATED_DIR="$MODDIR/generated"
PAYLOAD_APK="$GENERATED_DIR/MHSHome.apk"

STOCK_HOME_SHA=d69adf660a95ff156b02ff2f08e52c0c4acf0bdbb5fa8c3b7c5dd48b96138d45
SCROOT_HOME_SHA=bb226a5f4b7b2fe86b6f24870798a25c605fa123b4d578a69db51c4d50adf1bd
PATCHED_HOME_SHA=df283ba937aa55df773842ec6dd219cc669178f4395d7a027e9163d4c16ecb07
VI_NOPOPUP_HOME_SHA=fa8b0233ad64807ca3394a0ee08d19102bbda065524cd76b2012099372b50dcf
MHSHOME_DELTA_SHA=4391a963cd89714c666ead77eff4fda8b3dc76da3515b1d02f130a3e22de66fe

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

global_exec() {
    "$NSENTER" -t 1 -m -- "$@"
}

file_sha256() {
    sha256sum "$1" 2>/dev/null | cut -d' ' -f1
}

global_sha256() {
    global_exec "$TIMEOUT" -k 1s 15s sha256sum "$1" 2>/dev/null | cut -d' ' -f1
}

firmware_guard() {
    [ "$(id -u)" = 0 ] &&
    [ "$(getprop ro.product.device)" = "$EXPECTED_DEVICE" ] &&
    [ "$(getprop ro.build.fingerprint)" = "$FIRMWARE" ]
}

lock() {
    exec 9> "$LOCK_FILE" || return 1
    "$FLOCK" -n 9 || { log "another scr01_wifi_band_nopopup transaction is running"; return 1; }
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

scroot_menu_enabled() {
    [ -d "$SCROOT_MENU_DIR" ] &&
    [ ! -e "$SCROOT_MENU_DIR/disable" ] &&
    [ ! -e "$SCROOT_MENU_DIR/remove" ]
}

ensure_generated_payload() {
    mkdir -p "$GENERATED_DIR" || return 1
    chmod 0700 "$GENERATED_DIR" || return 1

    if [ "$(file_sha256 "$PAYLOAD_APK")" = "$PATCHED_HOME_SHA" ]; then
        log "reusing cached generated MHSHome.apk"
    else
        [ -x "$PATCHER" ] && [ -x "$BZIP2" ] || {
            log "fail closed: scbspatch or bzip2 unavailable ($PATCHER)"
            return 1
        }
        [ "$(file_sha256 "$PATCH_APK")" = "$MHSHOME_DELTA_SHA" ] || {
            log "fail closed: MHSHome.bsdiff integrity mismatch"
            return 1
        }
        src_hash=$(file_sha256 "$SCROOT_HOME_APK")
        [ "$src_hash" = "$SCROOT_HOME_SHA" ] || {
            log "fail closed: scr01_scroot_menu MHSHome.apk hash mismatch ($src_hash)"
            return 1
        }
        tmp_apk="$GENERATED_DIR/.MHSHome.apk.$$"
        rm -f "$tmp_apk" "$tmp_apk".*.bz2
        log "generating MHSHome.apk from local delta"
        if ! "$TIMEOUT" -k 2s 60s "$PATCHER" "$SCROOT_HOME_APK" "$tmp_apk" "$PATCH_APK" >> "$LOG_FILE" 2>&1; then
            rm -f "$tmp_apk" "$tmp_apk".*.bz2
            log "fail closed: scbspatch failed for MHSHome.apk"
            return 1
        fi
        gen_hash=$(file_sha256 "$tmp_apk")
        if [ "$gen_hash" != "$PATCHED_HOME_SHA" ]; then
            rm -f "$tmp_apk" "$tmp_apk".*.bz2
            log "fail closed: generated MHSHome.apk hash mismatch ($gen_hash)"
            return 1
        fi
        chown 0:0 "$tmp_apk" && chmod 0644 "$tmp_apk" && chcon u:object_r:system_file:s0 "$tmp_apk" || {
            rm -f "$tmp_apk"
            return 1
        }
        mv -f "$tmp_apk" "$PAYLOAD_APK" || {
            rm -f "$tmp_apk"
            return 1
        }
        "$SYNC" || true
        log "generated MHSHome.apk verified"
    fi

    chown 0:0 "$PAYLOAD_APK" || return 1
    chmod 0644 "$PAYLOAD_APK" || return 1
    chcon u:object_r:system_file:s0 "$PAYLOAD_APK" || return 1
    return 0
}

reload_mhshome() {
    "$TIMEOUT" -k 1s 10s am force-stop "$HOME_PKG" >> "$LOG_FILE" 2>&1 || true
}
