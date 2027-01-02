#!/system/bin/sh
# Restore recorded baseline: SMS role, overlay, binds, enabled state, IMS
# switches, owned APN, Doze whitelist, Viettel imsupdate.json, and Surfing rules.
MODDIR=${0%/*}
. "$MODDIR/common.sh"
firmware_guard && need_tools && lock || exit 1
[ -f "$STATE/installed" ] || { say 'Nothing installed; nothing to roll back'; exit 0; }
errors=0

want_role=$(get role)
want_en=$(get enabled)
[ -n "$want_en" ] || want_en=0
RAPP=$(get role_app)
[ -n "$RAPP" ] || RAPP="$APP"
restore_en() {
    case "$2" in
        0) run pm default-state --user 0 "$1";;
        1) run pm enable --user 0 "$1";;
    esac >/dev/null 2>&1
}
role_ok() { [ "$(role 2>/dev/null)" = "$want_role" ]; }

# If the baseline SMS holder was another supported package (e.g., Fossify
# Messages before switching to SCR01 Utilities), restore it while the
# capability overlay is still active.
if [ -f "$STATE/role_changed" ] && [ -n "$want_role" ] && [ "$want_role" != null ]; then
    if ! role_ok && pkg_apk "$want_role" >/dev/null; then
        resource_true 2>/dev/null || lift_overlay || say 'Capability lift failed; baseline role restore may fail'
        run cmd role add-role-holder --user 0 android.app.role.SMS "$want_role" >/dev/null 2>&1 || true
    fi
    if wait_for 10 0.3 role_ok; then
        rm -f "$STATE/role_changed" "$STATE/role_app"
    elif ! pkg_apk "$want_role" >/dev/null; then
        want_role=null
    else
        errors=1
    fi
fi

# Disable overlay, remove idmap, and detach every namespace showing candidate
# before purging a null-baseline SMS role (prevents fallback role re-grant).
run cmd overlay disable --user 0 "$OVERLAY" >/dev/null 2>&1
rm -f "$IDMAP"
done_ns=
for item in $(ls -ld "$PROC"/[0-9]*/ns/mnt 2>/dev/null | awk -v t="$TARGET" -v pr="$PROC" '
    $(NF-1)=="->" && !no[$NF] && hits[$NF]<4 {
        p=substr($(NF-2),length(pr)+2); sub(/\/.*$/,"",p); if(p!~/^[0-9]+$/) next
        mi=pr"/"p"/mountinfo"; h=0; r=0
        while((getline l<mi)>0){ r=1; split(l,m," "); if(m[5]==t){h=1; break} }
        close(mi)
        if(!r||h){ hits[$NF]++; print $NF"/"p } else no[$NF]=1
    }'); do
    id=${item%/*}
    pid=${item##*/}
    [ -d "$PROC/$pid" ] || continue
    case " $done_ns " in *" $id "*) continue;; esac
    h=$(view_hash "$pid" 2>/dev/null || true)
    n=0
    while [ "$h" = "$CANDIDATE" ] && [ "$n" -lt 4 ]; do
        nsenter -t "$pid" -m -- umount -l "$TARGET" 6>&- 7>&- 8>&- 9>&- 2>/dev/null || break
        [ -d "$PROC/$pid" ] || continue 2
        h=$(view_hash "$pid" 2>/dev/null || true)
        n=$((n + 1))
    done
    [ "$h" = "$ORIGINAL" ] && done_ns="$done_ns $id"
    [ "$h" != "$CANDIDATE" ] || errors=1
done
for pid in $(watched_pids 2>/dev/null); do
    id=$(readlink "$PROC/$pid/ns/mnt" 2>/dev/null || true)
    [ -n "$id" ] && case " $done_ns " in *" $id "*) continue;; esac
    [ "$(view_hash "$pid" 2>/dev/null)" = "$ORIGINAL" ] && done_ns="$done_ns $id" || errors=1
done

# Purge null-baseline SMS role via disable-user + wait + restore original enabled state.
if [ -f "$STATE/role_changed" ] && [ "$want_role" = null ]; then
    if [ "$(role 2>/dev/null)" = "$RAPP" ]; then
        run pm disable-user --user 0 "$RAPP" >/dev/null 2>&1
        wait_for 10 0.3 role_ok || true
        restore_en "$RAPP" "$want_en"
    fi
    wait_for 10 0.3 role_ok && rm -f "$STATE/role_changed" "$STATE/role_app" || errors=1
fi
cur_en=$(app_enabled "$RAPP" 2>/dev/null) || cur_en=unknown
if [ "$cur_en" != unknown ] && [ "$cur_en" != "$want_en" ]; then
    restore_en "$RAPP" "$want_en"
    [ "$(app_enabled "$RAPP" 2>/dev/null)" = "$want_en" ] || errors=1
fi

for svc in volte smsip; do
    [ -f "$STATE/${svc}_changed" ] || continue
    old=$(get "$svc")
    want=false
    [ "$old" = 1 ] && want=true
    case "$old" in
        0|1)
            [ "$(switch_value "$svc" 2>/dev/null)" = "$old" ] ||
                provider update --uri "$IMS" --bind "service:s:$svc" --bind "enabled:b:$want" >/dev/null 2>&1 || errors=1
            [ "$(switch_value "$svc" 2>/dev/null)" = "$old" ] && rm -f "$STATE/${svc}_changed" || errors=1
            ;;
    esac
done

if [ -f "$STATE/apn_requested" ] || [ -f "$STATE/apn_numeric" ]; then
    owned=$(get apn_numeric)
    apn_rows 2>/dev/null | grep -q '^Row:' && {
        [ -n "$owned" ] && provider delete --uri "$CARRIERS" --where "name='$APN_NAME' AND apn='ims' AND type='ims' AND numeric='$owned'" >/dev/null 2>&1 || errors=1
    }
    rows=$(apn_rows 2>/dev/null) && ! printf '%s\n' "$rows" | grep -q '^Row:' &&
        rm -f "$STATE/apn_requested" "$STATE/apn_id" "$STATE/apn_numeric" || errors=1
fi

if [ -f "$STATE/doze_whitelisted" ]; then
    DAPP=$(get doze_app)
    [ -n "$DAPP" ] || DAPP="$APP"
    if doze_whitelisted "$DAPP"; then
        run dumpsys deviceidle whitelist "-$DAPP" >/dev/null 2>&1 || errors=1
    fi
    if ! doze_whitelisted "$DAPP"; then
        rm -f "$STATE/doze_whitelisted" "$STATE/doze_app"
    else
        errors=1
    fi
fi

# Unmount Viettel imsupdate.json after IMS switches are restored so restarting
# com.sec.imsservice does not race imsswitch updates.
drop_viettel_ims || errors=1

rb=$(boot_id 2>/dev/null || true)
[ -n "$rb" ] && put rollback_boot "$rb"
cs_pid=$(get cs_watch.pid)
case "$cs_pid" in
    ''|*[!0-9]*) ;;
    *)
        if [ -r "$PROC/$cs_pid/cmdline" ] && tr '\0' ' ' < "$PROC/$cs_pid/cmdline" 2>/dev/null | grep -q 'watch_cs_domain'; then
            kill -TERM "$cs_pid" 2>/dev/null || true
            _w=0
            while [ -d "$PROC/$cs_pid" ] && [ "$_w" -lt 6 ]; do
                sleep 0.5 2>/dev/null || sleep 1
                _w=$((_w + 1))
            done
        fi
        rm -f "$STATE/cs_watch.pid"
        ;;
esac
drop_surfing_bypass
if [ "$errors" = 0 ]; then
    rm -f "$STATE/installed" "$STATE/active_boot" "$STATE/phone_restart_boot" &&
    put transaction rolled_back && sync &&
    log 'Rollback complete. Reboot once to clear the phone capability cache.' || errors=1
else
    log 'Rollback incomplete; durable state retained for retry'
fi
[ "$errors" = 0 ]
