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

INTL_ICONS_DIR=/data/adb/modules/scr01_intl_net_icons
INTL_ICONS_LOG="$INTL_ICONS_DIR/service.log"
INTL_ICONS_LOCK=/data/adb/.scr01_intl_net_icons.lock
OVERVIEW_DIR=/data/adb/modules/scr01_overview_bridge
OVERVIEW_LOG="$OVERVIEW_DIR/service.log"
OVERVIEW_LOCK=/data/adb/.scr01_overview_bridge.activation.lock
SMS_LOCK=/data/adb/.scr01_sms_receive.lock

EXPECTED_DEVICE=SCR01
FIRMWARE='KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys'

HOME_PKG=com.samsung.android.mhshome
SYSUI_PKG=com.android.systemui
TARGET_HOME_APK=/system/priv-app/MHSHome/MHSHome.apk
TARGET_SYSUI_APK=/system/system_ext/priv-app/SystemUI/SystemUI.apk
SYSUI_OVERVIEW_SHA=9cf7faaaf9fbc587c0f15f032b22df4a4a585e3d8a220067b1e493e017bdbda8
SYSUI_INTL_SHA=b05b07b897b03f286730174a7996118ac3551a975dc2876e30ad4dd4ebcb9290
SYSUI_OVERVIEW_SHA_PREV=6814f34f7a382ed197b647294ccd166d78556431ec1cb3d914e2736837c6db14
SYSUI_INTL_SHA_PREV=41ee9c8a0bfe67da98d323547b38ace152e2efdf7977cc6b2d88247d7e919479

PATCH_NOPOPUP="$MODDIR/patch/MHSHome_nopopup.bsdiff"
PATCH_SCROOT="$MODDIR/patch/MHSHome_scroot.bsdiff"
GENERATED_DIR="$MODDIR/generated"
PAYLOAD_HOME_APK="$GENERATED_DIR/MHSHome.apk"

# Exact MHSHome SHA-256 hashes
STOCK_HOME_SHA=d69adf660a95ff156b02ff2f08e52c0c4acf0bdbb5fa8c3b7c5dd48b96138d45
SCROOT_HOME_SHA=bb226a5f4b7b2fe86b6f24870798a25c605fa123b4d578a69db51c4d50adf1bd
NOPOPUP_HOME_SHA=df283ba937aa55df773842ec6dd219cc669178f4395d7a027e9163d4c16ecb07

PATCHED_NOPOPUP_SHA=fa8b0233ad64807ca3394a0ee08d19102bbda065524cd76b2012099372b50dcf
DELTA_NOPOPUP_SHA=2686f82c7be5aa117850d6cef67591632ed265903000395e23fea0e4cf5f7300

PATCHED_SCROOT_SHA=1621c78f03cb15c2b54f0d8a04456d64f109052e1c4aa9d6429637853bbded74
DELTA_SCROOT_SHA=dd8d57229d15b5d13a0ca5c6d812d90ee039a5365b8777895e960377cfd3ac80

DATA_USAGE_SYNC_MARK=/dev/.scr01_data_usage_synced
VI_ACTIVE_MARK=/dev/.scr01_vi_active
DATA_USAGE_AP_SENTINEL=SCR01_KEEP_DATA_USAGE
DATA_USAGE_KEYS="mhs_data_usage_month_max mhs_data_usage_days_max mhs_data_usage_month_warning_show mhs_data_usage_month_limit_show mhs_data_usage_days_warning_show mhs_data_usage_month_start_billing mhs_data_usage_month_warning_accept mhs_data_usage_month_limit_accept mhs_data_usage_days_warning_accept mhs_data_usage_month_mode mhs_data_usage_days_mode"

# Clean RRO overlays (values-vi only; zero drawables/icons/colors; zero conflict with AccentColorCinnamon)
SYSUI_RRO_PKG=com.android.theme.icon_pack.rounded.systemui
SYSUI_RRO_TARGET=/product/overlay/IconPackRoundedSystemUI/IconPackRoundedSystemUIOverlay.apk
SYSUI_RRO_PAYLOAD="$MODDIR/payload/SystemUIViOverlay.apk"
SYSUI_RRO_STOCK_SHA=b0da454bfe03c675bbedb3ec266447830dbc74f8ebbb4cf88a037b31d85e8937
SYSUI_RRO_VI_SHA=c190544f6c93048d3a67a39d2fbf309ba53e3a77c1fb109c8562f8eca0535ae9
SYSUI_RRO_IDMAP=/data/resource-cache/product@overlay@IconPackRoundedSystemUI@IconPackRoundedSystemUIOverlay.apk@idmap
SYSUI_RRO_VI_IDMAP_CRC_LE=ce12ee62

FW_RRO_PKG=com.android.theme.icon_pack.rounded.android
FW_RRO_TARGET=/product/overlay/IconPackRoundedAndroid/IconPackRoundedAndroidOverlay.apk
FW_RRO_PAYLOAD="$MODDIR/payload/FrameworkViOverlay.apk"
FW_RRO_STOCK_SHA=1447a4775d76b0c4a80200a66977f672d81b12043b4d2396982a86e3ebd86e91
FW_RRO_VI_SHA=07f259c0f2b1ec3a706b4d02d82833099d7ac5a89772cd3750d1fb3e907cf3f3
FW_RRO_IDMAP=/data/resource-cache/product@overlay@IconPackRoundedAndroid@IconPackRoundedAndroidOverlay.apk@idmap
FW_RRO_VI_IDMAP_CRC_LE=e8caf5bb

TIMEOUT=/system/bin/timeout
NSENTER=/system/bin/nsenter
FLOCK=/system/bin/flock
SYNC=/system/bin/sync
BZIP2=/system/bin/bzip2
OD=/system/bin/od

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

lock_is_free() {
    [ ! -e "$1" ] || ( exec 8< "$1" && "$FLOCK" -n 8 ) 2>/dev/null
}

wait_lock_free() {
    lf=$1
    max_wait=$2
    [ -e "$lf" ] || return 0
    w=0
    while [ "$w" -lt "$max_wait" ]; do
        if lock_is_free "$lf"; then
            return 0
        fi
        sleep 2
        w=$((w + 2))
    done
    return 1
}

mod_enabled() {
    [ -d "$1" ] && [ ! -e "$1/disable" ] && [ ! -e "$1/remove" ]
}

watched_pids() {
    out=1
    for name in zygote zygote64 system_server com.android.phone "$SYSUI_PKG" "$HOME_PKG"; do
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
    rm -f "$GENERATED_DIR"/.base.apk.* "$GENERATED_DIR"/.MHSHome.apk.* "$GENERATED_DIR"/*.bz2 "$LOG_FILE".tmp.*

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
    HOME_DID_MOUNT=0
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
            "$vi_sha")
                ;;
            "$STOCK_HOME_SHA"|"$NOPOPUP_HOME_SHA"|"$SCROOT_HOME_SHA")
                if ! "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s mount --bind "$payload" "$target" >> "$LOG_FILE" 2>&1; then
                    [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
                    log "fail closed: MHSHome bind failed (pid=$pid)"
                    return 1
                fi
                if [ "$(ns_sha256 "$pid" "$target")" != "$vi_sha" ]; then
                    [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
                    log "fail closed: MHSHome hash mismatch after bind (pid=$pid)"
                    return 1
                fi
                HOME_DID_MOUNT=1
                ;;
            *)
                log "fail closed: unexpected MHSHome hash ($cur) at $target (pid=$pid)"
                return 1
                ;;
        esac
    done
    if [ "$HOME_DID_MOUNT" = 1 ]; then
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
            "$vi_sha")
                ;;
            "$stock_sha")
                if ! "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s mount --bind "$payload" "$target" >> "$LOG_FILE" 2>&1; then
                    [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
                    log "fail closed: overlay bind failed (pid=$pid target=$target)"
                    return 1
                fi
                if [ "$(ns_sha256 "$pid" "$target")" != "$vi_sha" ]; then
                    [ "$pid" != 1 ] && [ ! -d "/proc/$pid" ] && continue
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

unmount_across_namespaces() {
    target=$1
    vi_sha=$2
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
        if [ "$cur" = "$vi_sha" ]; then
            "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s umount "$target" >/dev/null 2>&1 ||
                "$NSENTER" -t "$pid" -m -- "$TIMEOUT" -k 1s 10s umount -l "$target" >> "$LOG_FILE" 2>&1 || true
            log "unmounted $target (pid=$pid)"
        fi
    done
}

reset_idmap2d() {
    # Wait gracefully for Android 11 idmap2d to exit on its 10s idle timeout
    # so system_server's IdmapDaemon clears mService cleanly (force-killing
    # idmap2d leaves a dead Binder reference if cmd overlay is retried within 10s).
    w=0
    while [ -n "$(pidof idmap2d 2>/dev/null)" ] && [ "$w" -lt 18 ]; do
        sleep 2
        w=$((w + 2))
    done
    pids=$(pidof idmap2d 2>/dev/null)
    if [ -n "$pids" ]; then
        kill $pids 2>/dev/null || true
        sleep 12
    fi
    rm -f "$SYSUI_RRO_IDMAP" "$FW_RRO_IDMAP"
}

idmap_overlay_crc_le() {
    [ -f "$1" ] || return 1
    "$OD" -An -tx1 -j 12 -N 4 "$1" 2>/dev/null | tr -d ' \t\r\n'
}

sysui_drawable_sanity_ok() {
    val=$("$TIMEOUT" -k 1s 8s cmd overlay lookup "$SYSUI_PKG" "$SYSUI_PKG:drawable/ic_settings" 2>/dev/null | tr -d '\r\n')
    case "$val" in
        res/*) return 0 ;;
        *)
            log "sanity check failed: $SYSUI_PKG:drawable/ic_settings -> '$val'"
            return 1
            ;;
    esac
}

rollback_overlays_safe() {
    log "rolling back Vietnamese RRO overlays safely"
    cmd overlay disable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    cmd overlay disable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    reset_idmap2d
    unmount_across_namespaces "$SYSUI_RRO_TARGET" "$SYSUI_RRO_VI_SHA"
    unmount_across_namespaces "$FW_RRO_TARGET" "$FW_RRO_VI_SHA"
}

overlay_enabled() {
    cmd overlay dump "$1" 2>/dev/null | grep -q 'STATE_ENABLED'
}

reload_mhshome() {
    "$TIMEOUT" -k 1s 10s am force-stop "$HOME_PKG" >> "$LOG_FILE" 2>&1 || true
    default_home=$("$TIMEOUT" -k 1s 8s cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | awk '/\//{c=$0} END{gsub(/\r/,"",c); print c}')
    case "$default_home" in
        "$HOME_PKG"/*)
            sleep 1
            home_pid=$(pidof "$HOME_PKG" 2>/dev/null | cut -d' ' -f1)
            if [ -z "$home_pid" ]; then
                "$TIMEOUT" -k 1s 10s am start -a android.intent.action.MAIN -c android.intent.category.HOME --activity-no-animation >/dev/null 2>&1 || true
                sleep 1
                home_pid=$(pidof "$HOME_PKG" 2>/dev/null | cut -d' ' -f1)
                log "restarted $HOME_PKG (pid=${home_pid:-none})"
            fi
            ;;
    esac
}

sync_rotation_setting() {
    mhs_rot=$(settings get system mhs_requested_orientation 2>/dev/null | tr -d '\r\n')
    case "$mhs_rot" in
        0) want_user_rot=1 ;;
        1) want_user_rot=0 ;;
        *) return 0 ;;
    esac
    cur_acc=$(settings get system accelerometer_rotation 2>/dev/null | tr -d '\r\n')
    cur_user_rot=$(settings get system user_rotation 2>/dev/null | tr -d '\r\n')
    if [ "$cur_acc" != "0" ]; then
        settings put system accelerometer_rotation 0 >/dev/null 2>&1 || true
    fi
    if [ "$cur_user_rot" != "$want_user_rot" ]; then
        settings put system user_rotation "$want_user_rot" >/dev/null 2>&1 || true
        log "synced rotation setting: mhs_requested_orientation=$mhs_rot -> user_rotation=$want_user_rot"
    fi
}

persist_data_usage_settings() {
    DATA_USAGE_RESTORED=0
    cur_ap=$(settings get system mhs_ap_version 2>/dev/null | tr -d '\r\n')
    if [ "$cur_ap" != "$DATA_USAGE_AP_SENTINEL" ]; then
        settings put system mhs_ap_version "$DATA_USAGE_AP_SENTINEL" >/dev/null 2>&1 || true
        log "pinned mhs_ap_version=$DATA_USAGE_AP_SENTINEL (was ${cur_ap:-null})"
    fi

    if [ ! -f "$DATA_USAGE_SYNC_MARK" ]; then
        valid=$(settings get system scr01_bak_mhs_data_usage_valid 2>/dev/null | tr -d '\r\n')
        if [ "$valid" = "1" ]; then
            for k in $DATA_USAGE_KEYS; do
                bak=$(settings get system "scr01_bak_$k" 2>/dev/null | tr -d '\r\n')
                cur=$(settings get system "$k" 2>/dev/null | tr -d '\r\n')
                if [ -n "$bak" ] && [ "$bak" != "null" ] && [ "$bak" != "$cur" ]; then
                    settings put system "$k" "$bak" >/dev/null 2>&1 || true
                    log "restored data usage setting $k: ${cur:-null} -> $bak"
                    DATA_USAGE_RESTORED=1
                fi
            done
        else
            seeded=0
            for k in $DATA_USAGE_KEYS; do
                cur=$(settings get system "$k" 2>/dev/null | tr -d '\r\n')
                if [ -n "$cur" ] && [ "$cur" != "null" ]; then
                    settings put system "scr01_bak_$k" "$cur" >/dev/null 2>&1 || true
                    seeded=1
                fi
            done
            if [ "$seeded" = "1" ]; then
                settings put system scr01_bak_mhs_data_usage_valid 1 >/dev/null 2>&1 || true
                log "seeded scr01_bak_mhs_data_usage_* snapshot from current settings"
            fi
        fi
        : > "$DATA_USAGE_SYNC_MARK" 2>/dev/null || true
    fi
}

live_locale_tag() {
    dumpsys activity 2>/dev/null | grep -m1 'mGlobalConfiguration:' | sed -n 's/.*\[\([^],]*\).*/\1/p' | tr -d '\r\n'
}

pin_disk_boot_locale_en_us() {
    cur_prop=$(getprop persist.sys.locale 2>/dev/null | tr -d '\r\n')
    cur_disk=$(/data/adb/ksud resetprop -P persist.sys.locale 2>/dev/null | tr -d '\r\n')
    if [ "$cur_prop" != "en-US" ] || [ "$cur_disk" != "en-US" ]; then
        /data/adb/ksud resetprop -n -p persist.sys.locale en-US >> "$LOG_FILE" 2>&1 || true
    fi
    cur_set=$(settings get system system_locales 2>/dev/null | tr -d '\r\n')
    if [ "$cur_set" != "en-US" ]; then
        settings put system system_locales en-US >> "$LOG_FILE" 2>&1 || true
    fi
    v_prop=$(getprop persist.sys.locale 2>/dev/null | tr -d '\r\n')
    v_disk=$(/data/adb/ksud resetprop -P persist.sys.locale 2>/dev/null | tr -d '\r\n')
    v_set=$(settings get system system_locales 2>/dev/null | tr -d '\r\n')
    if [ "$v_prop" = "en-US" ] && [ "$v_disk" = "en-US" ] && [ "$v_set" = "en-US" ]; then
        return 0
    fi
    log "warning: failed to pin safe boot locale on disk (prop=${v_prop:-empty} disk=${v_disk:-empty} settings=${v_set:-empty})"
    return 1
}

put_system_setting_if_changed() {
    _k=$1
    _v=$2
    _cur=$(settings get system "$_k" 2>/dev/null | tr -d '\r\n')
    [ "$_cur" = "null" ] && _cur=""
    if [ "$_cur" != "$_v" ]; then
        settings put system "$_k" "$_v" >/dev/null 2>&1 || true
    fi
}

sync_ephemeral_vietnamese_locale() {
    has_utils=0
    pm path com.scr01.utilities >/dev/null 2>&1 && has_utils=1

    ephem=$(settings get system scr01_vi_ephemeral_mode 2>/dev/null | tr -d '\r\n')
    pending=$(settings get system scr01_vi_restore_pending 2>/dev/null | tr -d '\r\n')
    want_loc=$(settings get system scr01_vi_desired_locale 2>/dev/null | tr -d '\r\n')
    if [ -z "$want_loc" ] || [ "$want_loc" = "null" ]; then
        want_loc=$(settings get system scr01_vi_restore_locale 2>/dev/null | tr -d '\r\n')
    fi
    if [ -z "$want_loc" ] || [ "$want_loc" = "null" ]; then
        want_loc="vi-VN"
    fi

    disk_loc=$(getprop persist.sys.locale 2>/dev/null | tr -d '\r\n')
    set_loc=$(settings get system system_locales 2>/dev/null | tr -d '\r\n')
    live_loc=$(live_locale_tag)

    case "$live_loc" in
        vi*|VI*)
            if [ "$has_utils" = 1 ]; then
                put_system_setting_if_changed scr01_vi_ephemeral_mode 1
                put_system_setting_if_changed scr01_vi_desired_locale "$want_loc"
                put_system_setting_if_changed scr01_vi_restore_pending 0
                case "$disk_loc" in
                    vi*|VI*)
                        if pin_disk_boot_locale_en_us; then
                            log "pinned safe boot locale (en-US) on disk; live UI remains Vietnamese"
                        fi
                        ;;
                    *)
                        case "$set_loc" in
                            vi*|VI*)
                                if pin_disk_boot_locale_en_us; then
                                    log "pinned safe boot locale (en-US) on disk; live UI remains Vietnamese"
                                fi
                                ;;
                            *)
                                _disk_p=$(/data/adb/ksud resetprop -P persist.sys.locale 2>/dev/null | tr -d '\r\n')
                                if [ "$disk_loc" != "en-US" ] || [ "$_disk_p" != "en-US" ] || [ "$set_loc" != "en-US" ]; then
                                    if pin_disk_boot_locale_en_us; then
                                        log "pinned safe boot locale (en-US) on disk; live UI remains Vietnamese"
                                    fi
                                fi
                                ;;
                        esac
                        ;;
                esac
            else
                put_system_setting_if_changed scr01_vi_restore_pending 0
                log "locale already $live_loc; cleared pending restore"
            fi
            ;;
        *)
            if [ "$ephem" = "1" ] || [ "$pending" = "1" ]; then
                put_system_setting_if_changed scr01_vi_restore_pending 0
                if [ "$has_utils" = 1 ]; then
                    # Avoid broadcasting LOCALE_CHANGED while SMS module is restarting com.android.phone.
                    _pw=0
                    while [ "$_pw" -lt 15 ]; do
                        if lock_is_free "$SMS_LOCK" && pidof com.android.phone >/dev/null 2>&1; then
                            break
                        fi
                        sleep 1
                        _pw=$((_pw + 1))
                    done
                    am broadcast -n com.scr01.utilities/.service.PostBootStartReceiver -a com.scr01.utilities.ACTION_APPLY_EPHEMERAL_LOCALE --es locale "$want_loc" --receiver-include-background >/dev/null 2>&1 || true
                    _w=0
                    applied_ok=0
                    while [ "$_w" -lt 10 ]; do
                        sleep 1
                        _live_now=$(live_locale_tag)
                        case "$_live_now" in
                            vi*|VI*)
                                applied_ok=1
                                break
                                ;;
                        esac
                        _w=$((_w + 1))
                    done
                    if [ "$applied_ok" = 1 ]; then
                        _dp=$(getprop persist.sys.locale 2>/dev/null | tr -d '\r\n')
                        _dd=$(/data/adb/ksud resetprop -P persist.sys.locale 2>/dev/null | tr -d '\r\n')
                        _ds=$(settings get system system_locales 2>/dev/null | tr -d '\r\n')
                        if [ "$_dp" != "en-US" ] || [ "$_dd" != "en-US" ] || [ "$_ds" != "en-US" ]; then
                            pin_disk_boot_locale_en_us
                        fi
                        log "applied ephemeral Vietnamese locale ($want_loc); disk boot locale remains en-US"
                    else
                        am broadcast -n com.scr01.utilities/.service.PostBootStartReceiver -a com.scr01.utilities.ACTION_RESTORE_LOCALE --es locale "$want_loc" --receiver-include-background >/dev/null 2>&1 || true
                        sleep 3
                        _live_now=$(live_locale_tag)
                        case "$_live_now" in
                            vi*|VI*)
                                pin_disk_boot_locale_en_us
                                log "restored Vietnamese locale ($want_loc) via legacy ACTION_RESTORE_LOCALE fallback"
                                ;;
                            *)
                                settings put system system_locales "$want_loc" >/dev/null 2>&1 || true
                                /data/adb/ksud resetprop -n -p persist.sys.locale "$want_loc" >> "$LOG_FILE" 2>&1 || true
                                reload_mhshome
                                log "restored Vietnamese locale ($want_loc) via resetprop + reload fallback"
                                ;;
                        esac
                    fi
                else
                    # Standalone mode without SCR01 Utilities
                    settings put system system_locales "$want_loc" >/dev/null 2>&1 || true
                    /data/adb/ksud resetprop -n -p persist.sys.locale "$want_loc" >> "$LOG_FILE" 2>&1 || true
                    reload_mhshome
                    log "restored Vietnamese locale ($want_loc) in standalone mode"
                fi
            fi
            ;;
    esac

    : > "$VI_ACTIVE_MARK" 2>/dev/null || true
}
