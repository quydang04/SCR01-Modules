#!/system/bin/sh
# Read-only status viewer for KernelSU-Next Action button.
# Never acquires locks, modifies system state, or writes to run.log.
MODDIR=${0%/*}
. "$MODDIR/common.sh"

alpha=$(getprop gsm.sim.operator.alpha)
numeric=$(getprop gsm.sim.operator.numeric)
sim_state=$(getprop gsm.sim.state)

if scan_radio 2>/dev/null; then
    ps_out="${PS_STATE:-unknown} (tech=${PS_TECH:-unknown}, nr=${PS_NR:-unknown})"
    cs_out="${CS_STATE:-unknown} (tech=${CS_TECH:-unknown}, voice=${MOBILE_VOICE:-unknown}, ps_only=${PS_ONLY:-unknown})"
else
    ps_out="unknown"
    cs_out="unknown"
fi

rmnet_has_ip && rmnet_out="up" || rmnet_out="down"

ims_dump=$(provider query --uri "$IMS" 2>/dev/null) || ims_dump=
v_val=$(printf '%s\n' "$ims_dump" | parse_switch_value volte 2>/dev/null) || v_val=unknown
s_val=$(printf '%s\n' "$ims_dump" | parse_switch_value smsip 2>/dev/null) || s_val=unknown

phone_capable 2>/dev/null && cap_out="true" || cap_out="false"
cur_role=$(role 2>/dev/null) || cur_role="unknown"

if [ "$numeric" = 45204 ]; then
    viettel_ims_bound_ok 2>/dev/null && vt_out="active" || vt_out="inactive"
elif [ -f "$STATE/viettel_ims_bound" ]; then
    vt_out="mounted (non-45204 SIM)"
else
    vt_out="n/a"
fi

if surfing_present; then
    sf_ok=0
    sf_total=0
    for s in $SURFING_SPECS; do
        sf_total=$((sf_total + 1))
        t=${s%%:*}; r=${s#*:}; tb=${r%:*}; c=${r#*:}
        surfing_rule "$t" "$tb" "$c" -C && sf_ok=$((sf_ok + 1))
    done
    if [ "$sf_ok" = "$sf_total" ]; then
        sf_out="active ($sf_ok/$sf_total)"
    else
        sf_out="partial ($sf_ok/$sf_total)"
    fi
else
    sf_out="disabled/not installed"
fi

cs_pid=$(get cs_watch.pid)
case "$cs_pid" in
    ''|*[!0-9]*) cs_watch_out="stopped" ;;
    *)
        if [ -r "$PROC/$cs_pid/cmdline" ] && tr '\0' ' ' < "$PROC/$cs_pid/cmdline" 2>/dev/null | grep -q 'watch_cs_domain'; then
            cs_watch_out="running (pid=$cs_pid)"
        else
            cs_watch_out="stopped"
        fi
        ;;
esac

printf 'Carrier:        %s (%s), SIM=%s\n' "${alpha:-unknown}" "${numeric:-none}" "${sim_state:-unknown}"
printf 'Radio PS:       %s\n' "$ps_out"
printf 'Radio CS:       %s\n' "$cs_out"
printf 'Mobile data:    rmnet0=%s\n' "$rmnet_out"
printf 'IMS switches:   volte=%s, smsip=%s\n' "$v_val" "$s_val"
printf 'isSmsCapable:   %s\n' "$cap_out"
printf 'Default SMS:    %s (target=%s)\n' "$cur_role" "$APP"
printf 'Viettel bind:   %s\n' "$vt_out"
printf 'Surfing bypass: %s\n' "$sf_out"
printf 'CS watcher:     %s\n' "$cs_watch_out"
if [ -f "$STATE/run.log" ]; then
    printf '\n--- Last 10 lines of run.log ---\n'
    tail -n 10 "$STATE/run.log"
fi
