#!/system/bin/sh
# Idempotent per-boot convergence: capability overlay, Fossify role, IMS link.
# Any failure just exits 1 and the next boot retries; nothing self-disables.
MODDIR=${0%/*}
. "$MODDIR/common.sh"
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
firmware_guard && need_tools && lock || exit 1
mkdir -m 0700 "$STATE" 2>/dev/null; chmod 0700 "$STATE" 2>/dev/null
[ "$(hash "$MODDIR/payload/AccentColorCinnamonOverlay.apk")" = "$CANDIDATE" ] || { log 'Payload hash mismatch'; exit 1; }

# Readiness: wait out SCRoot's boot-time rooting flow (including deferred UI
# retries and phase transitions), then require boot complete and a loaded SIM.
count=0
saw_scroot=0
while [ "$count" -lt 240 ]; do
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
    if [ "$(getprop sys.boot_completed)" != 1 ] || [ "$(getprop gsm.sim.state)" != LOADED ]; then
        sleep 2; count=$((count + 2)); continue
    fi
    services=$(run dumpsys activity services com.scr01.scroot) || exit 1
    if printf '%s\n' "$services" | grep -Eq 'ServiceRecord.*(AutoRootService|ManualFlowGuardService)'; then
        saw_scroot=1
        sleep 1; count=$((count + 1)); continue
    fi
    if [ "$saw_scroot" = 1 ]; then
        sleep 2; count=$((count + 2))
        services=$(run dumpsys activity services com.scr01.scroot) || exit 1
        if printf '%s\n' "$services" | grep -Eq 'ServiceRecord.*(AutoRootService|ManualFlowGuardService)'; then
            continue
        fi
    fi
    break
done
[ "$count" -lt 240 ] || { log 'Readiness wait failed'; exit 1; }

ensure_fossify || { log 'Fossify Messages unavailable'; exit 1; }

# Lazy baseline on first run: record exactly what rollback must restore.
ims_dump=
ims_queried=0
if [ ! -f "$STATE/installed" ]; then
    baseline_role=$(role 2>/dev/null) || { log 'Another package already holds the SMS role'; exit 1; }
    baseline_enabled=$(app_enabled) || { log 'Cannot read Fossify enabled state'; exit 1; }
    [ "$baseline_enabled" != 2 ] || { log 'Fossify is disabled by the user; enable it first'; exit 1; }
    ims_dump=$(provider query --uri "$IMS" 2>/dev/null) || ims_dump=
    ims_queried=1
    baseline_volte=$(printf '%s\n' "$ims_dump" | parse_switch_value volte 2>/dev/null) || baseline_volte=unknown
    baseline_smsip=$(printf '%s\n' "$ims_dump" | parse_switch_value smsip 2>/dev/null) || baseline_smsip=unknown
    baseline_preferred=$(preferred 2>/dev/null) || baseline_preferred=unknown
    put firmware "$FIRMWARE" && put role "$baseline_role" && put enabled "$baseline_enabled" &&
    put volte "$baseline_volte" && put smsip "$baseline_smsip" && put preferred "$baseline_preferred" &&
    mark installed || exit 1
    log "Baseline recorded: role=$baseline_role enabled=$baseline_enabled volte=$baseline_volte smsip=$baseline_smsip"
fi
[ "$(get firmware)" = "$FIRMWARE" ] || { log 'Firmware changed since baseline'; exit 1; }

# The owned APN follows whichever SIM is actually inserted; no numeric gate.
sim_numeric=$(getprop gsm.sim.operator.numeric)
case "$sim_numeric" in
    [0-9][0-9][0-9][0-9][0-9]|[0-9][0-9][0-9][0-9][0-9][0-9]) ;;
    *) log "No well-formed SIM numeric ('$sim_numeric'); IMS APN skipped"; sim_numeric=;;
esac
if [ -n "$sim_numeric" ]; then
    owned=$(get apn_numeric)
    if [ -n "$owned" ] && [ "$owned" != "$sim_numeric" ]; then
        log "SIM changed ($owned -> $sim_numeric); migrating owned IMS APN"
        provider delete --uri "$CARRIERS" --where "name='$APN_NAME' AND apn='ims' AND type='ims'" >/dev/null 2>&1 ||
            log 'Old owned IMS APN delete failed (non-fatal)'
        rm -f "$STATE/apn_id" "$STATE/apn_requested" "$STATE/phone_restart_boot"
        put apn_numeric "$sim_numeric" || exit 1
    elif [ -z "$owned" ]; then
        put apn_numeric "$sim_numeric" || exit 1
    fi
fi

# Mounts: init is bound first so that idmap2d, which the framework respawns
# into the inherited init view, regenerates the idmap from the candidate file
# instead of the on-disk original; then the running watched processes.
chmod 0644 "$MODDIR/payload/AccentColorCinnamonOverlay.apk" &&
chcon u:object_r:vendor_overlay_file:s0 "$MODDIR/payload/AccentColorCinnamonOverlay.apk" || exit 1
# Bind only namespaces still showing the original; candidate means already
# bound by an earlier run, anything else is a foreign mount. Deduplicate by
# mount namespace to avoid redundant nsenter/sha256sum calls.
bind_pid() {
    current_hash=$(view_hash "$1")
    case "$current_hash" in
        "$CANDIDATE") return 0;;
        "$ORIGINAL") nsenter -t "$1" -m -- mount -o bind "$MODDIR/payload/AccentColorCinnamonOverlay.apk" "$TARGET";;
        *) return 1;;
    esac && [ "$(view_hash "$1")" = "$CANDIDATE" ]
}
pids=$(watched_pids) || { log 'Watched processes unavailable'; exit 1; }
seen_ns=
for pid in $pids; do
    identity=$(ns "$pid" 2>/dev/null) || identity="pid:$pid"
    case " $seen_ns " in
        *" $identity "*) continue;;
    esac
    bind_pid "$pid" || { log "Bind failed: pid=$pid"; exit 1; }
    seen_ns="$seen_ns $identity"
done
# A live idmap2d would rebuild the idmap from the on-disk original file; it
# must be gone so the next enable regenerates one from the candidate view.
reset_idmap() {
    tries=0
    while [ "$tries" -lt 5 ]; do
        idmap_pids=$(pidof idmap2d 2>/dev/null)
        [ -n "$idmap_pids" ] || break
        kill $idmap_pids 2>/dev/null
        sleep 1
        tries=$((tries + 1))
    done
    rm -f /data/resource-cache/product@overlay@AccentColorCinnamon@AccentColorCinnamonOverlay.apk@idmap
}
enable_overlay() {
    reset_idmap
    run cmd overlay enable --user 0 "$OVERLAY" &&
    run cmd overlay dump "$OVERLAY" | grep -q 'STATE_ENABLED' || return 1
    resource_true && return 0
    tries=0
    while [ "$tries" -lt 4 ]; do
        sleep 1
        resource_true && return 0
        tries=$((tries + 1))
    done
    return 1
}
if ! resource_true; then
    enable_overlay || { sleep 3; enable_overlay; } || { log 'Overlay enable or resource lookup failed'; exit 1; }
fi

# Role bootstrap: on a fresh device the role registry has no SMS role name at
# all; a package-state change while the capability is true makes the registry
# re-evaluate and grant it, with the shell API as fallback.
current_role=$(role 2>/dev/null) || { log 'Another package holds the SMS role'; exit 1; }
if [ "$current_role" != "$APP" ]; then
    pm disable-user --user 0 "$APP" >/dev/null 2>&1
    pm enable --user 0 "$APP" >/dev/null 2>&1
    count=0; while [ "$count" -lt 10 ] && [ "$(role 2>/dev/null)" != "$APP" ]; do sleep 1; count=$((count + 1)); done
    if [ "$(role 2>/dev/null)" != "$APP" ]; then
        run cmd role add-role-holder --user 0 android.app.role.SMS "$APP" >/dev/null 2>&1
        count=0; while [ "$count" -lt 10 ] && [ "$(role 2>/dev/null)" != "$APP" ]; do sleep 1; count=$((count + 1)); done
    fi
    [ "$(role)" = "$APP" ] || { log 'Role bootstrap failed'; exit 1; }
    mark role_changed && put role_app "$APP" || exit 1
    # Return the recorded enabled state (default or explicit) without losing
    # the role; the re-evaluation keeps the holder across the restore.
    if [ "$(get enabled)" = 0 ]; then
        run pm default-state --user 0 "$APP" || exit 1
        sleep 2
    fi
    [ "$(role)" = "$APP" ] || { log 'Role lost while restoring enabled state'; exit 1; }
    log "SMS role bootstrapped to $APP"
fi

# Best-effort Doze whitelist so Android does not throttle inbound SMS delivery.
# Journaled only when added by this module so a user whitelist is preserved.
if ! doze_whitelisted; then
    run dumpsys deviceidle whitelist "+$APP" >/dev/null 2>&1 || true
    if doze_whitelisted; then
        mark doze_whitelisted 2>/dev/null
        put doze_app "$APP" 2>/dev/null
        log "$APP added to Doze whitelist"
    else
        log "$APP Doze whitelist failed (non-fatal)"
    fi
fi

# IMS link, best effort: one owned APN row plus volte/smsip switches.
# Receiving worked on the test device before either existed, so failures
# are logged and never abort the run.
if [ -n "$(get apn_numeric)" ]; then
    rows=$(apn_rows 2>/dev/null) || rows=
    if printf '%s\n' "$rows" | grep -q '^Row:' && ! apn_id >/dev/null 2>&1; then
        log 'Owned IMS APN mismatch; replacing for current SIM'
        provider delete --uri "$CARRIERS" --where "name='$APN_NAME' AND apn='ims' AND type='ims'" >/dev/null 2>&1 ||
            log 'Mismatched owned IMS APN delete failed (non-fatal)'
        rm -f "$STATE/apn_id" "$STATE/apn_requested"
        rows=$(apn_rows 2>/dev/null) || rows=
    fi
    if ! printf '%s\n' "$rows" | grep -q '^Row:'; then
        mark apn_requested 2>/dev/null
        owned_numeric=$(get apn_numeric)
        owned_proto=$(ims_protocol_for_numeric "$owned_numeric")
        if provider insert --uri "$CARRIERS" --bind "name:s:$APN_NAME" --bind apn:s:ims --bind type:s:ims \
            --bind "numeric:s:$owned_numeric" --bind "mcc:s:$(printf '%s' "$owned_numeric" | cut -c1-3)" \
            --bind "mnc:s:$(printf '%s' "$owned_numeric" | cut -c4-)" --bind "protocol:s:$owned_proto" \
            --bind "roaming_protocol:s:$owned_proto" --bind carrier_enabled:b:true >/dev/null 2>&1; then
            owned_id=$(apn_id 2>/dev/null) && put apn_id "$owned_id" 2>/dev/null &&
                log "Owned IMS APN inserted (numeric=$owned_numeric, protocol=$owned_proto)" || log 'IMS APN inserted; id unresolved'
        else
            log 'IMS APN insert failed (non-fatal)'
        fi
    fi
fi
if [ "$ims_queried" != 1 ]; then
    ims_dump=$(provider query --uri "$IMS" 2>/dev/null) || ims_dump=
    ims_queried=1
fi
for service in volte smsip; do
    value=$(printf '%s\n' "$ims_dump" | parse_switch_value "$service" 2>/dev/null) || { log "Cannot read $service switch (non-fatal)"; continue; }
    if [ "$value" = 0 ] && [ "$(get "$service")" = 0 ]; then mark "${service}_changed" 2>/dev/null; fi
    if [ "$value" != 1 ]; then
        provider update --uri "$IMS" --bind "service:s:$service" --bind enabled:b:true >/dev/null 2>&1 ||
            log "$service enable failed (non-fatal)"
    fi
done

# One phone restart per boot refreshes the inbound-SMS capability cache. Wait
# until the default home activity is initialized (resumed, paused, stopped or
# started), not strictly resumed, so screen-off, SCRoot's trace screen, or a
# third-party launcher does not stall boot for 90s while still avoiding killing
# phone during home initialization.
default_home_component() {
    comp=$(run cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null |
        awk '/\//{c=$0} END{gsub(/\r/,"",c); print c}')
    case "$comp" in
        */*) printf '%s\n' "$comp" ;;
        *) printf '%s\n' 'com.samsung.android.mhshome/.MainActivity' ;;
    esac
}
home_ready() {
    comp=$(default_home_component)
    pkg=${comp%%/*}
    pidof "$pkg" >/dev/null 2>&1 || return 1
    run dumpsys activity activities 2>/dev/null | awk -v comp="$comp" '
    index($0, "Resumed") && index($0, comp) { ok=1; exit }
    index($0, "ActivityRecord{") && index($0, comp) { in_home=1; next }
    in_home && /^[[:space:]]*(\*[[:space:]]*)?(ActivityRecord|Stack|Task|Display|Hist)\{/ { in_home=0 }
    in_home && /state=(RESUMED|PAUSED|STOPPED|STARTED)([^A-Z_]|$)/ { ok=1; exit }
    END { exit (ok ? 0 : 1) }'
}
count=0
home_is_ready=0
while [ "$count" -lt 90 ]; do
    if home_ready; then home_is_ready=1; break; fi
    sleep 1; count=$((count + 1))
done
[ "$home_is_ready" = 1 ] || log 'Launcher activity not ready before phone restart; continuing anyway'

# Assert Surfing bypass before restarting phone so the first IMS registration
# attempt is not caught by TPROXY.
ensure_surfing_bypass
boot=$(tr -d '\n' < /proc/sys/kernel/random/boot_id)
phone_verified=0
if ! phone_capable || [ "$(get phone_restart_boot)" != "$boot" ]; then
    [ "$(get phone_restart_boot)" != "$boot" ] || { log 'Phone capability false after an earlier restart'; exit 1; }
    pid=$(pidof com.android.phone) || { log 'Phone process missing'; exit 1; }
    [ "$(view_hash "$pid")" = "$CANDIDATE" ] || { log 'Phone view mismatch before restart'; exit 1; }
    put phone_restart_boot "$boot" || exit 1
    kill -TERM "$pid" || exit 1
    count=0
    while [ "$count" -lt 45 ]; do
        new_pid=$(pidof com.android.phone 2>/dev/null || true)
        if [ -n "$new_pid" ] && [ "$new_pid" != "$pid" ] && [ "$(getprop gsm.sim.state)" = LOADED ] &&
           phone_capable && resource_true; then
            phone_verified=1
            break
        fi
        sleep 1; count=$((count + 1))
    done
    [ "$count" -lt 45 ] || { log 'Phone restart recovery failed'; exit 1; }
fi

if [ "$phone_verified" != 1 ]; then
    resource_true || { log 'Final resource lookup failed'; exit 1; }
    phone_capable || { log 'Final phone capability failed'; exit 1; }
fi
[ "$(role)" = "$APP" ] || { log 'Final SMS role failed'; exit 1; }
# Re-assert after the phone restart in case Surfing rebuilt its chains.
ensure_surfing_bypass
[ -n "$(preferred 2>/dev/null)" ] || log 'Preferred data APN not visible yet (non-fatal)'
put transaction committed && put active_boot "$boot" || exit 1
log "Active: capability true, role=$APP, phone pid=$(pidof com.android.phone)"
