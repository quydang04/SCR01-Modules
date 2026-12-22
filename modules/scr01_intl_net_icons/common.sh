#!/system/bin/sh
MODDIR=${MODDIR:-${0%/*}}
LOG_FILE="$MODDIR/service.log"
LOCK_FILE=/data/adb/.scr01_intl_net_icons.lock
OVERVIEW_DIR=/data/adb/modules/scr01_overview_bridge
OVERVIEW_LOG="$OVERVIEW_DIR/service.log"
OVERVIEW_LOCK=/data/adb/.scr01_overview_bridge.activation.lock
OVERVIEW_APK="$OVERVIEW_DIR/generated/SystemUI.apk"
PATCHER="$OVERVIEW_DIR/bin/scbspatch"
SMS_LOCK=/data/adb/.scr01_sms_receive.lock

EXPECTED_DEVICE=SCR01
FIRMWARE='KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys'

TARGET_APK=/system/system_ext/priv-app/SystemUI/SystemUI.apk
TARGET_CSC=/optics/configs/carriers/KDI/conf/cscfeature.xml
PATCH_APK="$MODDIR/patch/SystemUI.bsdiff"
PATCH_CSC="$MODDIR/patch/cscfeature.bsdiff"
GENERATED_DIR="$MODDIR/generated"
PAYLOAD_APK="$GENERATED_DIR/SystemUI.apk"
PAYLOAD_CSC="$GENERATED_DIR/cscfeature.xml"

STOCK_APK_SHA=83d1cf22a48b864351c4e3fde0f6463f54806819d12b5abd5596275f7e2b6f20
OVERVIEW_APK_SHA=6814f34f7a382ed197b647294ccd166d78556431ec1cb3d914e2736837c6db14
PATCHED_APK_SHA=41ee9c8a0bfe67da98d323547b38ace152e2efdf7977cc6b2d88247d7e919479
SYSTEMUI_DELTA_SHA=95a31da8bf3a0eabf2a87a1d6e66cf04f9b6d2e3b812aaa7352932101291d5cd
STOCK_CSC_SHA=7746cf08db6a68461f0177dc66ac703c950f24ae98afabc7919cca8c4edeae1f
PATCHED_CSC_SHA=5b7f706a682b36e46a4ed79bda251cfe02fe99967a8036700610e8edc46c418e
CSC_DELTA_SHA=ffb9f5a1a3240e730f7d933b8d073243b357ebdfe94c0a94b533b64052f12074

SYSTEMUI_PKG=com.android.systemui
SMS_OVERLAY=com.android.theme.color.cinnamon
TIMEOUT=/system/bin/timeout
NSENTER=/system/bin/nsenter
FLOCK=/system/bin/flock
SYNC=/system/bin/sync
BZIP2=/system/bin/bzip2

log() {
    printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >> "$LOG_FILE"
}

say() {
    if command -v ui_print >/dev/null 2>&1; then
        ui_print "$*"
    else
        printf '%s\n' "$*"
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
    "$FLOCK" -n 9 || { log "another scr01_intl_net_icons transaction is running"; return 1; }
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

systemui_pid() {
    pidof "$SYSTEMUI_PKG" 2>/dev/null | cut -d' ' -f1
}

restart_systemui() {
    old_pid=$(systemui_pid)
    if [ -n "$old_pid" ]; then
        kill -TERM "$old_pid" >> "$LOG_FILE" 2>&1 || true
    fi
    w=0
    while [ "$w" -lt 25 ]; do
        new_pid=$(systemui_pid)
        if [ -n "$new_pid" ] && [ "$new_pid" != "$old_pid" ]; then
            printf '%s\n' "$new_pid"
            return 0
        fi
        sleep 1
        w=$((w + 1))
    done
    return 1
}

verify_systemui_healthy() {
    expected_pid=$1
    require_overview=$2
    sleep 8
    cur_pid=$(systemui_pid)
    [ -n "$cur_pid" ] && [ "$cur_pid" = "$expected_pid" ] || {
        log "health: SystemUI PID unstable (expected=$expected_pid current=$cur_pid)"
        return 1
    }
    state_file="$MODDIR/.sysui-state.$$"
    rm -f "$state_file"
    if ! "$TIMEOUT" -k 1s 10s dumpsys activity service com.android.systemui/.SystemUIService > "$state_file" 2>/dev/null; then
        rm -f "$state_file"
        log "health: dumpsys SystemUIService failed"
        return 1
    fi
    if [ "$require_overview" = 1 ]; then
        if ! grep -q 'quickStepIntentResolved=true' "$state_file" ||
           ! grep -q 'isConnected=true' "$state_file" ||
           ! grep -q 'mCurrentLayout: .*recent' "$state_file"; then
            log "health: OverviewProxyService / Recents layout check failed"
            rm -f "$state_file"
            return 1
        fi
    fi
    rm -f "$state_file"
    sleep 5
    cur_pid2=$(systemui_pid)
    [ "$cur_pid2" = "$expected_pid" ] || {
        log "health: SystemUI restarted during stability window (expected=$expected_pid current=$cur_pid2)"
        return 1
    }
    if [ -d /data/adb/modules/scr01_sms_receive ] &&
       [ ! -e /data/adb/modules/scr01_sms_receive/disable ] &&
       [ ! -e /data/adb/modules/scr01_sms_receive/remove ]; then
        if cmd overlay list 2>/dev/null | grep -q "\[ \] $SMS_OVERLAY"; then
            log "health: warning - $SMS_OVERLAY is disabled"
        fi
    fi
    return 0
}

ensure_generated_payloads() {
    mkdir -p "$GENERATED_DIR" || return 1
    chmod 0700 "$GENERATED_DIR" || return 1

    # 1. SystemUI.apk (built locally from scr01_overview_bridge payload)
    if [ "$(file_sha256 "$PAYLOAD_APK")" = "$PATCHED_APK_SHA" ]; then
        log "reusing cached generated SystemUI.apk"
    else
        [ -x "$PATCHER" ] && [ -x "$BZIP2" ] || {
            log "fail closed: scbspatch or bzip2 unavailable ($PATCHER)"
            return 1
        }
        [ "$(file_sha256 "$PATCH_APK")" = "$SYSTEMUI_DELTA_SHA" ] || {
            log "fail closed: SystemUI.bsdiff integrity mismatch"
            return 1
        }
        src_apk_hash=$(file_sha256 "$OVERVIEW_APK")
        [ "$src_apk_hash" = "$OVERVIEW_APK_SHA" ] || {
            log "fail closed: scr01_overview_bridge SystemUI.apk hash mismatch ($src_apk_hash)"
            return 1
        }
        tmp_apk="$GENERATED_DIR/.SystemUI.apk.$$"
        rm -f "$tmp_apk" "$tmp_apk".*.bz2
        log "generating SystemUI.apk from local delta"
        if ! "$TIMEOUT" -k 2s 60s "$PATCHER" "$OVERVIEW_APK" "$tmp_apk" "$PATCH_APK" >> "$LOG_FILE" 2>&1; then
            rm -f "$tmp_apk" "$tmp_apk".*.bz2
            log "fail closed: scbspatch failed for SystemUI.apk"
            return 1
        fi
        gen_apk_hash=$(file_sha256 "$tmp_apk")
        if [ "$gen_apk_hash" != "$PATCHED_APK_SHA" ]; then
            rm -f "$tmp_apk" "$tmp_apk".*.bz2
            log "fail closed: generated SystemUI.apk hash mismatch ($gen_apk_hash)"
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
        log "generated SystemUI.apk verified"
    fi

    # 2. cscfeature.xml (built locally from stock /optics file)
    if [ "$(file_sha256 "$PAYLOAD_CSC")" = "$PATCHED_CSC_SHA" ]; then
        log "reusing cached generated cscfeature.xml"
    else
        [ -x "$PATCHER" ] && [ -x "$BZIP2" ] || {
            log "fail closed: scbspatch or bzip2 unavailable ($PATCHER)"
            return 1
        }
        [ "$(file_sha256 "$PATCH_CSC")" = "$CSC_DELTA_SHA" ] || {
            log "fail closed: cscfeature.bsdiff integrity mismatch"
            return 1
        }
        src_csc_hash=$(global_sha256 "$TARGET_CSC")
        [ "$src_csc_hash" = "$STOCK_CSC_SHA" ] || {
            log "fail closed: stock cscfeature.xml hash mismatch ($src_csc_hash)"
            return 1
        }
        tmp_csc="$GENERATED_DIR/.cscfeature.xml.$$"
        rm -f "$tmp_csc" "$tmp_csc".*.bz2
        log "generating cscfeature.xml from local delta"
        if ! global_exec "$TIMEOUT" -k 2s 30s "$PATCHER" "$TARGET_CSC" "$tmp_csc" "$PATCH_CSC" >> "$LOG_FILE" 2>&1; then
            rm -f "$tmp_csc" "$tmp_csc".*.bz2
            log "fail closed: scbspatch failed for cscfeature.xml"
            return 1
        fi
        gen_csc_hash=$(file_sha256 "$tmp_csc")
        if [ "$gen_csc_hash" != "$PATCHED_CSC_SHA" ]; then
            rm -f "$tmp_csc" "$tmp_csc".*.bz2
            log "fail closed: generated cscfeature.xml hash mismatch ($gen_csc_hash)"
            return 1
        fi
        chown 0:0 "$tmp_csc" && chmod 0644 "$tmp_csc" && chcon u:object_r:vendor_configs_file:s0 "$tmp_csc" || {
            rm -f "$tmp_csc"
            return 1
        }
        mv -f "$tmp_csc" "$PAYLOAD_CSC" || {
            rm -f "$tmp_csc"
            return 1
        }
        "$SYNC" || true
        log "generated cscfeature.xml verified"
    fi

    chown 0:0 "$PAYLOAD_APK" "$PAYLOAD_CSC" || return 1
    chmod 0644 "$PAYLOAD_APK" "$PAYLOAD_CSC" || return 1
    chcon u:object_r:system_file:s0 "$PAYLOAD_APK" || return 1
    chcon u:object_r:vendor_configs_file:s0 "$PAYLOAD_CSC" || return 1
    return 0
}

overview_enabled() {
    [ -d "$OVERVIEW_DIR" ] &&
    [ ! -e "$OVERVIEW_DIR/disable" ] &&
    [ ! -e "$OVERVIEW_DIR/remove" ]
}
