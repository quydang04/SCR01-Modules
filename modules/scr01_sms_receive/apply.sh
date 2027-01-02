#!/system/bin/sh
# Idempotent per-boot convergence: overlay, SMS role, Doze, IMS APN, Viettel
# imsupdate.json bind-mount, IMS switches, and phone capability cache refresh.
MODDIR=${0%/*}
. "$MODDIR/common.sh"
module_on || exit 0
firmware_guard && need_tools && run_lock || exit 1
mkdir -m 0700 "$STATE" 2>/dev/null
chmod 0700 "$STATE" 2>/dev/null
trim_run_log
rm -f "$STATE/rollback_boot"
[ "$(hash "$PAYLOAD")" = "$CANDIDATE" ] && boot=$(boot_id) || die 'Payload hash mismatch'

# Fast-path: skip full convergence when already committed on this boot,
# provided the current SIM matches the owned APN and Viettel mount state.
fast_sim_ok() {
    sim_now=$(getprop gsm.sim.operator.numeric)
    case "$sim_now" in
        [0-9][0-9][0-9][0-9][0-9]|[0-9][0-9][0-9][0-9][0-9][0-9])
            [ "$(get apn_numeric)" = "$sim_now" ] || return 1
            if [ "$sim_now" = 45204 ]; then
                viettel_ims_bound_ok || return 1
            else
                [ ! -f "$STATE/viettel_ims_bound" ] || return 1
            fi
            ;;
        *)
            [ -z "$(get apn_numeric)" ] && [ ! -f "$STATE/viettel_ims_bound" ] || return 1
            ;;
    esac
}
if [ "$(get active_boot)" = "$boot" ] && [ "$(get transaction)" = committed ] && [ "$(app_enabled 2>/dev/null)" != 2 ] &&
   resource_true 2>/dev/null && phone_capable 2>/dev/null && [ "$(role 2>/dev/null)" = "$APP" ] && fast_sim_ok; then
    ensure_surfing_bypass
    apply_rmnet_noqueue
    exit 0
fi

# Readiness: wait out SCRoot's boot-time rooting flow (with one extra recheck
# tick if SCRoot was seen), then require boot complete and a loaded SIM.
saw_scroot=0
boot_ready() {
    module_on || exit 0
    [ "$(getprop sys.boot_completed):$(getprop gsm.sim.state)" = 1:LOADED ] || return 1
    s=$(run dumpsys activity services com.scr01.scroot) || return 1
    if printf '%s\n' "$s" | grep -Eq 'ServiceRecord.*(AutoRootService|ManualFlowGuardService)'; then
        saw_scroot=1
        return 1
    fi
    if [ "$saw_scroot" = 1 ]; then
        saw_scroot=2
        sleep "${WAIT_TICK:-2}" 2>/dev/null || sleep 2
        return 1
    fi
    return 0
}
read_role() { cur_role=$(role 2>/dev/null); rr=$?; [ "$rr" = 0 ] || [ "$rr" = 2 ]; }
check_role() {
    wait_for 5 1 read_role
    [ "$rr" = 0 ] || { [ "$rr" = 2 ] && die 'Another package holds the SMS role' || die 'Cannot read SMS role state'; }
}
wait_for 90 2 boot_ready || die 'Readiness wait failed'
ensure_fossify || die 'Fossify Messages unavailable'

# Acquire the cross-module coordination lock only for the active convergence
# critical section (not during boot_ready or post-commit CS/pref_ok waits).
lock || exit 1
apply_rmnet_noqueue

check_role
cur_en=$(app_enabled) && [ "$cur_en" != 2 ] || {
    [ "${cur_en:-}" = 2 ] && die "$APP is disabled by the user; enable it first" || die "Cannot read $APP enabled state"
}

# Lazy baseline on first run: record exactly what rollback must restore.
if [ ! -f "$STATE/installed" ]; then
    b_volte=$(switch_value volte 2>/dev/null) || b_volte=unknown
    b_smsip=$(switch_value smsip 2>/dev/null) || b_smsip=unknown
    b_pref=$(preferred 2>/dev/null) || b_pref=unknown
    put firmware "$FIRMWARE" && put role "$cur_role" && put enabled "$cur_en" &&
    put volte "$b_volte" && put smsip "$b_smsip" && put preferred "$b_pref" &&
    put installed 1 && sync || exit 1
    log "Baseline recorded: role=$cur_role enabled=$cur_en volte=$b_volte smsip=$b_smsip"
fi
[ "$(get firmware)" = "$FIRMWARE" ] || die 'Firmware changed since baseline'

# Automatic SIM-swap migration: the owned IMS APN follows whichever SIM is
# actually inserted (IPv4-only for VinaPhone 45202, IPV4V6 for others).
sim=$(getprop gsm.sim.operator.numeric)
case "$sim" in
    [0-9][0-9][0-9][0-9][0-9]|[0-9][0-9][0-9][0-9][0-9][0-9]) ;;
    *) log "No well-formed SIM numeric ('$sim'); IMS APN skipped"; sim=;;
esac
if [ -n "$sim" ]; then
    owned=$(get apn_numeric)
    if [ -n "$owned" ] && [ "$owned" != "$sim" ]; then
        log "SIM changed ($owned -> $sim); migrating owned IMS APN"
        provider delete --uri "$CARRIERS" --where "name='$APN_NAME' AND apn='ims' AND type='ims'" >/dev/null 2>&1 ||
            log 'Old owned IMS APN delete failed (non-fatal)'
        rm -f "$STATE/apn_id" "$STATE/apn_requested" "$STATE/phone_restart_boot"
        put apn_numeric "$sim" || exit 1
    elif [ -z "$owned" ]; then
        put apn_numeric "$sim" || exit 1
    fi
fi

# Capability overlay bind + idmap refresh.
lift_overlay || { sleep "${WAIT_TICK:-3}" 2>/dev/null || sleep 3; lift_overlay; } || die 'Overlay enable or resource lookup failed'

# Best-effort Doze whitelist so Android does not throttle inbound SMS delivery.
if ! doze_whitelisted "$APP"; then
    run dumpsys deviceidle whitelist "+$APP" >/dev/null 2>&1 || true
    if doze_whitelisted "$APP"; then
        mark doze_whitelisted 2>/dev/null
        put doze_app "$APP" 2>/dev/null
        log "$APP added to Doze whitelist"
    else
        log "$APP Doze whitelist failed (non-fatal)"
    fi
fi

# Owned IMS APN insert and automatic reconciliation if numeric/protocol drifts.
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
        owned_numeric=$(get apn_numeric)
        owned_proto=$(ims_protocol_for_numeric "$owned_numeric")
        mnc=${owned_numeric#???}
        mcc=${owned_numeric%"$mnc"}
        put apn_requested 1 2>/dev/null
        if provider insert --uri "$CARRIERS" --bind "name:s:$APN_NAME" --bind apn:s:ims --bind type:s:ims \
            --bind "numeric:s:$owned_numeric" --bind "mcc:s:$mcc" --bind "mnc:s:$mnc" \
            --bind "protocol:s:$owned_proto" --bind "roaming_protocol:s:$owned_proto" \
            --bind carrier_enabled:b:true >/dev/null 2>&1; then
            owned_id=$(apn_id 2>/dev/null) && put apn_id "$owned_id" 2>/dev/null &&
                log "Owned IMS APN inserted (numeric=$owned_numeric, protocol=$owned_proto)" || log 'IMS APN inserted; id unresolved'
        else
            log 'IMS APN insert failed (non-fatal)'
        fi
    fi
fi

# Viettel 45204 IMS smsip bind-mount (before enabling volte/smsip switches and
# before restarting com.android.phone); cleanly unmount on any other SIM.
if [ "$sim" = 45204 ]; then
    apply_viettel_ims || log 'Viettel IMS bind-mount failed (non-fatal)'
elif [ -f "$STATE/viettel_ims_bound" ]; then
    drop_viettel_ims || log 'Viettel IMS unmount failed (non-fatal)'
fi

# Enable volte/smsip IMS switches with lazy baseline backfill when initially unknown.
# Snapshot imsswitch first because enabling volte in Samsung's provider also
# flips smsip to 1 before the second loop iteration runs.
ims_dump=$(provider query --uri "$IMS" 2>/dev/null) || ims_dump=
for svc in volte smsip; do
    val=$(printf '%s\n' "$ims_dump" | parse_switch_value "$svc" 2>/dev/null) || { log "Cannot read $svc switch (non-fatal)"; continue; }
    [ "$(get "$svc")" = unknown ] && [ ! -f "$STATE/${svc}_changed" ] && put "$svc" "$val"
    [ "$val" = 1 ] && continue
    if [ "$val" = 0 ] && [ "$(get "$svc")" = 0 ]; then put "${svc}_changed" 1 || continue; fi
    provider update --uri "$IMS" --bind "service:s:$svc" --bind enabled:b:true >/dev/null 2>&1 ||
        log "$svc enable failed (non-fatal)"
done

# One phone restart per boot refreshes the inbound-SMS capability cache.
# Detect the dynamic default HOME launcher (supports third-party and screen-off
# launchers) while keeping the non-FallbackHome check from upstream v0.2.2.
default_home_component() {
    comp=$(run cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null |
        awk '/\//{c=$0} END{gsub(/\r/,"",c); print c}')
    case "$comp" in
        */*) printf '%s\n' "$comp";;
        *) printf '%s\n' 'com.samsung.android.mhshome/.MainActivity';;
    esac
}
home_ok() {
    comp=$(default_home_component)
    pkg=${comp%%/*}
    pkg_up=0
    pidof "$pkg" >/dev/null 2>&1 && pkg_up=1
    out=$(run dumpsys activity activities 2>/dev/null) || return 1
    printf '%s\n' "$out" | awk -v comp="$comp" -v pkg_up="$pkg_up" '
    pkg_up==1 && index($0, "Resumed") && index($0, comp) { ok=1; exit }
    pkg_up==1 && index($0, "ActivityRecord{") && index($0, comp) { in_comp=1 }
    in_comp && /^[[:space:]]*(\*[[:space:]]*)?(ActivityRecord|Stack|Task|Display|Hist)\{/ && !index($0, comp) { in_comp=0 }
    in_comp && (/state=(RESUMED|PAUSED|STOPPED|STARTED)([^A-Z_]|$)/ || /firstWindowDrawn=true/) { ok=1; exit }
    /^  Stack #|\* Task\{/ { h=0 }
    /\* Hist #[0-9]+: ActivityRecord\{/ { h=($0!~/FallbackHome/); t=0; d=0 }
    h && /mActivityType=home/ { t=1 }
    h && (/state=RESUMED/ || /firstWindowDrawn=true/) { d=1 }
    h && t && d { ok=1; exit }
    END { exit (ok ? 0 : 1) }'
}
if ! phone_capable || [ "$(get phone_restart_boot)" != "$boot" ]; then
    [ "$(get phone_restart_boot)" != "$boot" ] || die 'Phone capability false after an earlier restart'
    wait_for 45 2 home_ok || log 'Launcher activity not ready before phone restart; continuing anyway'
    ensure_surfing_bypass
    pid=$(pidof com.android.phone) && [ "$(view_hash "$pid")" = "$CANDIDATE" ] || die 'Phone process missing or view mismatch'
    airplane_was_on=0
    [ "$(run settings get global airplane_mode_on 2>/dev/null | tr -d '\r\n')" = "1" ] && airplane_was_on=1
    data_was_on=0
    if [ "$(run settings get global mobile_data 2>/dev/null | tr -d '\r\n')" = "1" ] && [ "$airplane_was_on" = 0 ]; then
        data_was_on=1
    fi
    old_rild=$(pidof rild 2>/dev/null || true)
    radio_paused=0
    paused_data=0
    if [ "$airplane_was_on" = 0 ]; then
        log 'Powering down cellular radio cleanly before phone restart'
        if set_cell_radio_power 0; then
            radio_paused=1
            radio_and_rmnet_down() { all_rmnet_down && radio_is_off; }
            wait_for 10 1 radio_and_rmnet_down || {
                log 'Cellular radio/rmnet shutdown timed out (non-fatal); waiting 2s'
                sleep 2
            }
            apply_rmnet_noqueue
            sleep 3
        elif [ "$data_was_on" = 1 ] && rmnet_has_ip; then
            log 'setRadioPower unavailable; falling back to svc data disable before phone restart'
            run svc data disable >/dev/null 2>&1 || true
            wait_for 6 1 all_rmnet_down || sleep 2
            paused_data=1
        fi
    fi
    put phone_restart_boot "$boot" && kill -TERM "$pid" || {
        if [ "$radio_paused" = 1 ]; then
            set_cell_radio_power 1 >/dev/null 2>&1 || true
        elif [ "$paused_data" = 1 ]; then
            run svc data enable >/dev/null 2>&1 || true
        fi
        exit 1
    }
    sleep 2
    if [ -n "$old_rild" ]; then
        rild_restarted() {
            _rp=$(pidof rild 2>/dev/null || true)
            [ -n "$_rp" ] && [ "$_rp" != "$old_rild" ]
        }
        wait_for 12 1 rild_restarted || log 'rild PID unchanged after phone restart (continuing)'
    fi
    phone_up() {
        np=$(pidof com.android.phone 2>/dev/null) && [ -n "$np" ] && [ "$np" != "$pid" ] &&
        phone_capable && resource_true
    }
    if ! wait_for 45 1 phone_up; then
        if [ "$radio_paused" = 1 ]; then
            set_cell_radio_power 1 >/dev/null 2>&1 || true
        elif [ "$paused_data" = 1 ]; then
            run svc data enable >/dev/null 2>&1 || true
        fi
        die 'Phone restart recovery failed'
    fi
    if [ "$radio_paused" = 1 ]; then
        if ! wait_for 6 1 radio_is_on; then
            set_cell_radio_power 1 >/dev/null 2>&1 || true
            log 'Cellular radio explicitly re-enabled after phone restart'
            wait_for 10 1 radio_is_on || log 'Cellular radio still reporting off after explicit enable (non-fatal)'
        fi
    elif [ "$paused_data" = 1 ]; then
        wait_for 10 1 radio_is_on || true
        sim_loaded() { [ "$(getprop gsm.sim.state)" = LOADED ]; }
        wait_for 10 1 sim_loaded || true
        sleep 2
        run svc data enable >/dev/null 2>&1 || true
        log 'Mobile data re-enabled after phone restart'
    fi
    sim_loaded() { [ "$(getprop gsm.sim.state)" = LOADED ]; }
    wait_for 20 1 sim_loaded || log 'SIM state not LOADED yet after phone restart (non-fatal)'
    # Recover cellular data (rmnet0) automatically if modem/PDN stays wedged after phone restart
    if [ "$data_was_on" = 1 ]; then
        rmnet_stable=0
        if wait_for 12 2 rmnet_has_ip; then
            sleep 4
            if rmnet_has_ip; then
                sleep 4
                rmnet_has_ip && rmnet_stable=1
            fi
        fi
        if [ "$rmnet_stable" = 0 ]; then
            log 'rmnet0 has no stable IP after phone restart; cycling mobile data'
            run svc data disable >/dev/null 2>&1 || true
            sleep 2
            run svc data enable >/dev/null 2>&1 || true
            if wait_for 8 2 rmnet_has_ip; then
                log 'rmnet0 recovered after mobile data cycle'
            else
                log 'mobile data still wedged; cycling cellular radio'
                set_cell_radio_power 0 >/dev/null 2>&1 || true
                wait_for 6 1 all_rmnet_down || sleep 2
                sleep 4
                set_cell_radio_power 1 >/dev/null 2>&1 || true
                if wait_for 12 2 rmnet_has_ip; then
                    log 'rmnet0 recovered after cellular radio cycle'
                else
                    log 'rmnet0 still has no IP after recovery attempts (non-fatal)'
                fi
            fi
        fi
        apply_rmnet_noqueue
    fi
fi

# Bootstrap SMS role AFTER com.android.phone has reloaded config_sms_capable=true
# so non-destructive cmd role add-role-holder succeeds without falling back to
# pm disable-user/enable (which kills com.scr01.utilities services).
check_role
if [ "$cur_role" != "$APP" ]; then
    role_ok() { [ "$(role 2>/dev/null)" = "$APP" ]; }
    role_set=0
    for _rtry in 1 2 3; do
        run cmd role add-role-holder --user 0 android.app.role.SMS "$APP" >/dev/null 2>&1
        if wait_for 3 1 role_ok; then
            role_set=1
            break
        fi
        sleep 1
    done
    if [ "$role_set" = 1 ]; then
        put role_changed 1 && put role_app "$APP" || exit 1
        log "SMS role bootstrapped to $APP (non-destructive)"
    else
        run pm disable-user --user 0 "$APP" >/dev/null 2>&1
        run pm enable --user 0 "$APP" >/dev/null 2>&1
        wait_for 10 1 role_ok || {
            run cmd role add-role-holder --user 0 android.app.role.SMS "$APP" >/dev/null 2>&1
            wait_for 10 1 role_ok
        } || die 'Role bootstrap failed'
        put role_changed 1 && put role_app "$APP" || exit 1
        if [ "$(get enabled)" = 0 ]; then
            run pm default-state --user 0 "$APP" >/dev/null && wait_for 5 0.4 role_ok || die 'Role lost while restoring enabled state'
        fi
        log "SMS role bootstrapped to $APP (fallback)"
    fi
fi

resource_true && phone_capable && [ "$(role 2>/dev/null)" = "$APP" ] || die 'Final verification failed'
ensure_surfing_bypass
put transaction committed && put active_boot "$boot" && sync || exit 1

# Release cross-module coordination lock before best-effort CS/pref_ok waits.
unlock

# One-shot best-effort CS + PS check (watch_cs_domain handles ongoing recovery).
if [ "${data_was_on:-0}" = 1 ] && ! rmnet_has_ip; then
    log 'Skipping activation CS+PS request until rmnet0 stabilizes (watch_cs_domain will retry)'
elif scan_radio 2>/dev/null && ps_up && ! ps_is_5g_sa && ! cs_up; then
    sleep 2
    if open_cs; then
        if wait_for 5 2 cs_scan_up; then
            log "CS domain opened during activation (state=$CS_STATE tech=$CS_TECH voice=${MOBILE_VOICE:-unknown} ps_only=${PS_ONLY:-unknown})"
        else
            log "CS+PS sent during activation; waiting for watch_cs_domain"
        fi
    else
        log "CS+PS request failed during activation (non-fatal; watch_cs_domain will retry)"
    fi
fi
pref_ok() { [ -n "$(preferred 2>/dev/null)" ]; }
wait_for 15 1 pref_ok || log 'Preferred data APN not visible yet (non-fatal)'
log "Active: capability true, role=$APP, phone pid=$(pidof com.android.phone), CS=${CS_STATE:-unknown}(ps_only=${PS_ONLY:-unknown}), PS=${PS_STATE:-unknown}(${PS_TECH:-unknown})"
