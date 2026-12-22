#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/common.sh"

[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
firmware_guard || { log "firmware guard failed"; exit 1; }
lock || exit 1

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
            need_home_reload=1
        else
            log "MHSHome.apk already mounted ($cur_home); payload file absent (skipping re-bind)"
        fi
        ;;
    "$PATCHED_SCROOT_SHA")
        if [ -f "$PAYLOAD_HOME_APK" ]; then
            bind_home_across_namespaces "$PAYLOAD_HOME_APK" "$TARGET_HOME_APK" "$PATCHED_SCROOT_SHA" || exit 1
            need_home_reload=1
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

if [ "$need_home_reload" = 1 ]; then
    reload_mhshome
fi

# Avoid racing other modules' overlay/mount transactions
wait_lock_free "$INTL_ICONS_LOCK" 30 || log "warning: scr01_intl_net_icons lock still held; continuing"
wait_lock_free "$SMS_LOCK" 30 || log "warning: scr01_sms_receive lock still held; continuing"

# --- 2. Clean RRO overlays for SystemUI & framework-res (values-vi only) ---
if ! bind_overlay_across_namespaces "$SYSUI_RRO_PAYLOAD" "$SYSUI_RRO_TARGET" "$SYSUI_RRO_STOCK_SHA" "$SYSUI_RRO_VI_SHA"; then
    log "fail closed: SystemUIViOverlay bind failed"
    exit 1
fi
if ! bind_overlay_across_namespaces "$FW_RRO_PAYLOAD" "$FW_RRO_TARGET" "$FW_RRO_STOCK_SHA" "$FW_RRO_VI_SHA"; then
    log "fail closed: FrameworkViOverlay bind failed"
    exit 1
fi

need_enable_sysui=0
need_enable_fw=0
overlay_enabled "$SYSUI_RRO_PKG" || need_enable_sysui=1
overlay_enabled "$FW_RRO_PKG" || need_enable_fw=1

if [ "$need_enable_sysui" = 1 ] || [ "$need_enable_fw" = 1 ] || [ ! -f "$SYSUI_RRO_IDMAP" ] || [ ! -f "$FW_RRO_IDMAP" ]; then
    # Try disable->enable first without killing idmap2d (avoids STATE_NO_IDMAP race on back-to-back rollback->apply).
    cmd overlay disable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    cmd overlay disable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    cmd overlay enable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
    cmd overlay enable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true

    if ! overlay_enabled "$SYSUI_RRO_PKG" || ! overlay_enabled "$FW_RRO_PKG" || [ ! -f "$SYSUI_RRO_IDMAP" ] || [ ! -f "$FW_RRO_IDMAP" ]; then
        # Restart idmap2d so it inherits our bind-mounted init view, then retry disable->enable.
        reset_idmap2d
        sleep 2
        w=0
        while [ "$w" -lt 4 ]; do
            cmd overlay disable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
            cmd overlay disable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
            cmd overlay enable --user 0 "$SYSUI_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
            cmd overlay enable --user 0 "$FW_RRO_PKG" >> "$LOG_FILE" 2>&1 || true
            if overlay_enabled "$SYSUI_RRO_PKG" && overlay_enabled "$FW_RRO_PKG"; then
                break
            fi
            sleep 2
            w=$((w + 1))
        done
    fi
    if ! overlay_enabled "$SYSUI_RRO_PKG"; then
        log "fail closed: $SYSUI_RRO_PKG not STATE_ENABLED after enable"
        exit 1
    fi
    if ! overlay_enabled "$FW_RRO_PKG"; then
        log "fail closed: $FW_RRO_PKG not STATE_ENABLED after enable"
        exit 1
    fi
    log "overlays enabled: $SYSUI_RRO_PKG, $FW_RRO_PKG"
else
    log "overlays already enabled: $SYSUI_RRO_PKG, $FW_RRO_PKG"
fi

log "success: Vietnamese language pack active (MHSHome + SystemUI RRO + Framework RRO)"
exit 0
