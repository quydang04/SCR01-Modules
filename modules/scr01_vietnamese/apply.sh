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

# Determine desired variant up front
if mod_enabled "$NOPOPUP_DIR"; then
    want_variant=nopopup
    want_src_sha=$NOPOPUP_HOME_SHA
    want_base=$NOPOPUP_HOME_APK
    want_patch=$PATCH_NOPOPUP
    want_delta_sha=$DELTA_NOPOPUP_SHA
    want_out_sha=$PATCHED_NOPOPUP_SHA
else
    want_variant=scroot
    want_src_sha=$SCROOT_HOME_SHA
    want_base=$SCROOT_HOME_APK
    want_patch=$PATCH_SCROOT
    want_delta_sha=$DELTA_SCROOT_SHA
    want_out_sha=$PATCHED_SCROOT_SHA
fi

# Fast-mount path: if stock MHSHome is currently mounted and we already have the
# verified Vietnamese payload (or verified base APK on disk), mount immediately
# BEFORE scr01_scroot_menu runs its watchdog (which otherwise crashes under vi-VN
# due to Samsung's comma-decimal NumberFormatException).
fast_mount=0
cur_home=$(global_sha256 "$TARGET_HOME_APK")
if [ "$cur_home" = "$STOCK_HOME_SHA" ]; then
    if [ "$(file_sha256 "$PAYLOAD_HOME_APK")" = "$want_out_sha" ] ||
       [ "$(file_sha256 "$want_base")" = "$want_src_sha" ]; then
        fast_mount=1
        log "fast-mount: mounting $want_variant+Vietnamese MHSHome before scr01_scroot_menu watchdog"
    fi
fi

if [ "$fast_mount" = 0 ]; then
    # Wait for scr01_scroot_menu to finish first
    if mod_enabled "$SCROOT_MENU_DIR"; then
        w=0
        while [ "$w" -lt 90 ]; do
            [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
            cur_apk=$(global_sha256 "$TARGET_HOME_APK")
            if [ "$cur_apk" = "$PATCHED_NOPOPUP_SHA" ] ||
               [ "$cur_apk" = "$PATCHED_SCROOT_SHA" ] ||
               [ "$cur_apk" = "$NOPOPUP_HOME_SHA" ]; then
                break
            fi
            if [ "$cur_apk" = "$SCROOT_HOME_SHA" ] &&
               [ -f "$SCROOT_MENU_LOG" ] &&
               grep -q 'success:' "$SCROOT_MENU_LOG" 2>/dev/null; then
                break
            fi
            if lock_is_free "$SCROOT_MENU_LOCK" &&
               [ -f "$SCROOT_MENU_LOG" ] &&
               grep -qE 'watchdog:|fail closed:' "$SCROOT_MENU_LOG" 2>/dev/null; then
                log "detected scr01_scroot_menu rollback/failure; proceeding with Vietnamese MHSHome"
                break
            fi
            sleep 2
            w=$((w + 2))
        done
        wait_lock_free "$SCROOT_MENU_LOCK" 30 || { log "fail closed: scr01_scroot_menu lock still held"; exit 1; }
    fi

    # Wait for scr01_wifi_band_nopopup if enabled so we layer cleanly on top of it
    if mod_enabled "$NOPOPUP_DIR"; then
        w=0
        while [ "$w" -lt 60 ]; do
            [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
            cur_apk=$(global_sha256 "$TARGET_HOME_APK")
            if [ "$cur_apk" = "$PATCHED_NOPOPUP_SHA" ] || [ "$cur_apk" = "$NOPOPUP_HOME_SHA" ]; then
                break
            fi
            if [ -f "$NOPOPUP_LOG" ] && grep -q 'success:' "$NOPOPUP_LOG" 2>/dev/null; then
                break
            fi
            sleep 2
            w=$((w + 2))
        done
        wait_lock_free "$NOPOPUP_LOCK" 30 || log "warning: scr01_wifi_band_nopopup lock still held; continuing"
        sleep 1
    fi
fi

# --- 1. MHSHome.apk (native Tiếng Việt + 602 strings, 11 arrays, 12 plurals) ---
cur_home=$(global_sha256 "$TARGET_HOME_APK")
log "pre-mount MHSHome hash: $cur_home"
need_home_reload=0

case "$cur_home" in
    "$PATCHED_NOPOPUP_SHA")
        if [ -f "$PAYLOAD_HOME_APK" ]; then
            bind_home_across_namespaces "$PAYLOAD_HOME_APK" "$TARGET_HOME_APK" "$PATCHED_NOPOPUP_SHA" || exit 1
            [ "$HOME_DID_MOUNT" = 1 ] && need_home_reload=1
        else
            log "MHSHome.apk already mounted ($cur_home); payload file absent (skipping re-bind)"
        fi
        ;;
    "$PATCHED_SCROOT_SHA")
        if [ -f "$PAYLOAD_HOME_APK" ]; then
            bind_home_across_namespaces "$PAYLOAD_HOME_APK" "$TARGET_HOME_APK" "$PATCHED_SCROOT_SHA" || exit 1
            [ "$HOME_DID_MOUNT" = 1 ] && need_home_reload=1
        else
            log "MHSHome.apk already mounted ($cur_home); payload file absent (skipping re-bind)"
        fi
        ;;
    "$STOCK_HOME_SHA")
        if [ "$(file_sha256 "$PAYLOAD_HOME_APK")" = "$want_out_sha" ] ||
           [ "$(file_sha256 "$want_base")" = "$want_src_sha" ]; then
            generate_home_payload "$want_variant" "$want_src_sha" "$want_patch" "$want_delta_sha" "$want_out_sha" "$want_base" || exit 1
            if ! bind_home_across_namespaces "$PAYLOAD_HOME_APK" "$TARGET_HOME_APK" "$want_out_sha"; then
                exit 1
            fi
            need_home_reload=1
            log "MHSHome.apk bind-mounted ($want_variant + Vietnamese over stock)"
        elif [ "$(file_sha256 "$SCROOT_HOME_APK")" = "$SCROOT_HOME_SHA" ]; then
            generate_home_payload "scroot" "$SCROOT_HOME_SHA" "$PATCH_SCROOT" "$DELTA_SCROOT_SHA" "$PATCHED_SCROOT_SHA" "$SCROOT_HOME_APK" || exit 1
            if ! bind_home_across_namespaces "$PAYLOAD_HOME_APK" "$TARGET_HOME_APK" "$PATCHED_SCROOT_SHA"; then
                exit 1
            fi
            need_home_reload=1
            log "MHSHome.apk bind-mounted (scroot + Vietnamese fallback over stock)"
        else
            log "fail closed: stock MHSHome.apk hash and no verified cached payload/base available"
            exit 1
        fi
        ;;
    "$NOPOPUP_HOME_SHA")
        generate_home_payload "nopopup" "$NOPOPUP_HOME_SHA" "$PATCH_NOPOPUP" "$DELTA_NOPOPUP_SHA" "$PATCHED_NOPOPUP_SHA" "$NOPOPUP_HOME_APK" || exit 1
        if ! bind_home_across_namespaces "$PAYLOAD_HOME_APK" "$TARGET_HOME_APK" "$PATCHED_NOPOPUP_SHA"; then
            exit 1
        fi
        need_home_reload=1
        log "MHSHome.apk bind-mounted (nopopup + Vietnamese)"
        ;;
    "$SCROOT_HOME_SHA")
        generate_home_payload "scroot" "$SCROOT_HOME_SHA" "$PATCH_SCROOT" "$DELTA_SCROOT_SHA" "$PATCHED_SCROOT_SHA" "$SCROOT_HOME_APK" || exit 1
        if ! bind_home_across_namespaces "$PAYLOAD_HOME_APK" "$TARGET_HOME_APK" "$PATCHED_SCROOT_SHA"; then
            exit 1
        fi
        need_home_reload=1
        log "MHSHome.apk bind-mounted (scroot + Vietnamese)"
        ;;
    *)
        log "fail closed: unexpected MHSHome.apk hash ($cur_home)"
        exit 1
        ;;
esac

persist_data_usage_settings
sync_rotation_setting
if [ "$DATA_USAGE_RESTORED" = 1 ]; then
    need_home_reload=1
fi

if [ "$need_home_reload" = 1 ]; then
    reload_mhshome
fi

# Wait for scr01_overview_bridge and scr01_intl_net_icons so they finish
# restarting SystemUI BEFORE we touch SystemUI's RRO overlay/idmap.
if mod_enabled "$OVERVIEW_DIR"; then
    w=0
    while [ "$w" -lt 90 ]; do
        [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
        cur_sysui=$(global_sha256 "$TARGET_SYSUI_APK")
        if [ "$cur_sysui" = "$SYSUI_OVERVIEW_SHA" ] ||
           [ "$cur_sysui" = "$SYSUI_INTL_SHA" ] ||
           [ "$cur_sysui" = "$SYSUI_OVERVIEW_SHA_PREV" ] ||
           [ "$cur_sysui" = "$SYSUI_INTL_SHA_PREV" ]; then
            if lock_is_free "$OVERVIEW_LOCK"; then
                break
            fi
            if [ -f "$OVERVIEW_LOG" ] && grep -qE 'success:|reused' "$OVERVIEW_LOG" 2>/dev/null; then
                break
            fi
        fi
        if lock_is_free "$OVERVIEW_LOCK" &&
           [ -f "$OVERVIEW_LOG" ] &&
           grep -qE 'watchdog:|fail closed:' "$OVERVIEW_LOG" 2>/dev/null; then
            break
        fi
        sleep 2
        w=$((w + 2))
    done
    wait_lock_free "$OVERVIEW_LOCK" 30 || log "warning: scr01_overview_bridge lock still held; continuing"
fi

if mod_enabled "$INTL_ICONS_DIR"; then
    w=0
    while [ "$w" -lt 90 ]; do
        [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
        cur_sysui=$(global_sha256 "$TARGET_SYSUI_APK")
        if [ "$cur_sysui" = "$SYSUI_INTL_SHA" ] || [ "$cur_sysui" = "$SYSUI_INTL_SHA_PREV" ]; then
            break
        fi
        if lock_is_free "$INTL_ICONS_LOCK" &&
           [ -f "$INTL_ICONS_LOG" ] &&
           grep -qE 'success:|already active|fail closed:' "$INTL_ICONS_LOG" 2>/dev/null; then
            break
        fi
        sleep 2
        w=$((w + 2))
    done
    wait_lock_free "$INTL_ICONS_LOCK" 30 || log "warning: scr01_intl_net_icons lock still held; continuing"
fi

# Avoid racing SCR01-SMS-Receive overlay transaction
wait_lock_free "$SMS_LOCK" 90 || log "warning: scr01_sms_receive lock still held after 90s; continuing"

# --- 2. Clean RRO overlays for SystemUI & framework-res (values-vi only) ---
# Fast idempotent check: skip disable/reset/re-enable ONLY when both APKs are
# already bind-mounted in init, both overlays are STATE_ENABLED, both @idmap
# files match our exact VI overlay resources.arsc CRC32, AND drawable lookup is sane.
if [ "$(global_sha256 "$SYSUI_RRO_TARGET")" = "$SYSUI_RRO_VI_SHA" ] &&
   [ "$(global_sha256 "$FW_RRO_TARGET")" = "$FW_RRO_VI_SHA" ] &&
   overlay_enabled "$SYSUI_RRO_PKG" &&
   overlay_enabled "$FW_RRO_PKG" &&
   [ "$(idmap_overlay_crc_le "$SYSUI_RRO_IDMAP")" = "$SYSUI_RRO_VI_IDMAP_CRC_LE" ] &&
   [ "$(idmap_overlay_crc_le "$FW_RRO_IDMAP")" = "$FW_RRO_VI_IDMAP_CRC_LE" ] &&
   sysui_drawable_sanity_ok; then
    bind_overlay_across_namespaces "$SYSUI_RRO_PAYLOAD" "$SYSUI_RRO_TARGET" "$SYSUI_RRO_STOCK_SHA" "$SYSUI_RRO_VI_SHA" || {
        rollback_overlays_safe
        exit 1
    }
    bind_overlay_across_namespaces "$FW_RRO_PAYLOAD" "$FW_RRO_TARGET" "$FW_RRO_STOCK_SHA" "$FW_RRO_VI_SHA" || {
        rollback_overlays_safe
        exit 1
    }
    log "overlays already active and verified (sysui_crc=$SYSUI_RRO_VI_IDMAP_CRC_LE fw_crc=$FW_RRO_VI_IDMAP_CRC_LE)"
    sync_ephemeral_vietnamese_locale
    log "success: Vietnamese language pack active (MHSHome + SystemUI RRO + Framework RRO)"
    exit 0
fi

# Atomic activation to prevent stale stock @idmap from pairing with VI overlay APKs:
# 1. Disable both overlays BEFORE bind-mounting (only if currently enabled) so no process can load a mismatched pair.
did_disable=0
if overlay_enabled "$SYSUI_RRO_PKG"; then
    cmd overlay disable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    did_disable=1
fi
if overlay_enabled "$FW_RRO_PKG"; then
    cmd overlay disable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    did_disable=1
fi
[ "$did_disable" = 1 ] && sleep 1

# 2. Bind-mount VI overlay APKs across all watched namespaces (init PID 1 first).
if ! bind_overlay_across_namespaces "$SYSUI_RRO_PAYLOAD" "$SYSUI_RRO_TARGET" "$SYSUI_RRO_STOCK_SHA" "$SYSUI_RRO_VI_SHA"; then
    log "fail closed: SystemUIViOverlay bind failed"
    rollback_overlays_safe
    exit 1
fi
if ! bind_overlay_across_namespaces "$FW_RRO_PAYLOAD" "$FW_RRO_TARGET" "$FW_RRO_STOCK_SHA" "$FW_RRO_VI_SHA"; then
    log "fail closed: FrameworkViOverlay bind failed"
    rollback_overlays_safe
    exit 1
fi

# 3. Wait gracefully for idmap2d to exit on its idle timeout and remove our stale
#    stock @idmap files so Android spawns a clean idmap2d inheriting our bind mounts.
reset_idmap2d

# 4. Enable both overlays and verify both STATE_ENABLED and exact VI idmap CRCs.
overlays_ok=0
w=0
while [ "$w" -lt 3 ]; do
    cmd overlay enable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    cmd overlay enable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    sleep 1
    sysui_crc=$(idmap_overlay_crc_le "$SYSUI_RRO_IDMAP")
    fw_crc=$(idmap_overlay_crc_le "$FW_RRO_IDMAP")
    if overlay_enabled "$SYSUI_RRO_PKG" &&
       overlay_enabled "$FW_RRO_PKG" &&
       [ "$sysui_crc" = "$SYSUI_RRO_VI_IDMAP_CRC_LE" ] &&
       [ "$fw_crc" = "$FW_RRO_VI_IDMAP_CRC_LE" ]; then
        overlays_ok=1
        break
    fi
    log "overlay enable attempt $((w + 1)) incomplete (sysui_crc=${sysui_crc:-none} fw_crc=${fw_crc:-none} idmap2d_pid=$(pidof idmap2d 2>/dev/null)); retrying"
    cmd overlay disable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    cmd overlay disable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    reset_idmap2d
    w=$((w + 1))
done

if [ "$overlays_ok" != 1 ]; then
    log "fail closed: overlays failed CRC/state check (sysui_crc=${sysui_crc:-none} fw_crc=${fw_crc:-none})"
    rollback_overlays_safe
    exit 1
fi

# 5. Post-enable drawable sanity & SystemUI stability watchdog (prevents RescueParty loops).
if ! sysui_drawable_sanity_ok; then
    log "fail closed: post-enable drawable sanity failed; rolling back overlays"
    rollback_overlays_safe
    exit 1
fi

sysui_pid_before=$(pidof "$SYSUI_PKG" 2>/dev/null | cut -d' ' -f1)
sleep 4
sysui_pid_after=$(pidof "$SYSUI_PKG" 2>/dev/null | cut -d' ' -f1)
if [ -z "$sysui_pid_after" ] || { [ -n "$sysui_pid_before" ] && [ "$sysui_pid_after" != "$sysui_pid_before" ]; }; then
    log "watchdog: SystemUI unstable after overlay enable (before=${sysui_pid_before:-none} after=${sysui_pid_after:-none}); rolling back overlays"
    rollback_overlays_safe
    exit 1
fi

log "overlays enabled and verified: $SYSUI_RRO_PKG (crc=$sysui_crc), $FW_RRO_PKG (crc=$fw_crc)"
sync_ephemeral_vietnamese_locale
log "success: Vietnamese language pack active (MHSHome + SystemUI RRO + Framework RRO)"
exit 0
