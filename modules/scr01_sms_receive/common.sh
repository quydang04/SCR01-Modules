#!/system/bin/sh
# SCR01 SMS Receive shared helpers. State is data, never shell code.
MODDIR=${MODDIR:-${0%/*}}
ROOT=${SCR01_ROOT:-}
STATE=$ROOT/data/adb/scr01_sms_receive_state
PROC=${SCR01_PROC:-$ROOT/proc}
TARGET=$ROOT/product/overlay/AccentColorCinnamon/AccentColorCinnamonOverlay.apk
PAYLOAD=$MODDIR/payload/AccentColorCinnamonOverlay.apk
IDMAP=$ROOT/data/resource-cache/product@overlay@AccentColorCinnamon@AccentColorCinnamonOverlay.apk@idmap
VIETTEL_IMS_TARGET=$ROOT/prism/etc/carriers/KDI/imsupdate.json
VIETTEL_IMS_JSON=$MODDIR/imsupdate_viettel.json
OVERLAY=com.android.theme.color.cinnamon
DEFAULT_APP=org.fossify.messages
UTILITIES_APP=com.scr01.utilities
RULE_TAG=scr01-sms-module-v1
ORIGINAL=7a206d842ad6baa60a22e10df8b154dc92b76e4ee3f5006adfbca9c89e2d8f19
CANDIDATE=be3101f4bbae894aa86cbe9493e7c110f9d669967a1622e3f5bfc95dd36591cf
FIRMWARE=KDDI/SCR01_jp_kdi/SCR01:11/RP1A.200720.012/SCR01KDU1AVK2:user/release-keys
APN_NAME='SCR01 SMS module v1 IMS'
IMS=content://com.sec.ims.settings/imsswitch
CARRIERS=content://telephony/carriers
# Official Fossify Messages release asset from FossifyOrg/Messages.
FOSSIFY_URL=https://github.com/FossifyOrg/Messages/releases/download/1.10.1/messages-25-foss-release.apk
FOSSIFY_SHA=af81e85e0e5442cf22d9669f43ecc42e39737389cff8fe91fd0ef58dab59703d
SURFING_SPECS='iptables:mangle:BOX_LOCAL iptables:nat:CLASH_DNS_LOCAL ip6tables:mangle:BOX_LOCAL ip6tables:mangle:CLASH_DNS_LOCAL'
CR=$(printf '\r')
LF=$(printf '\n ')
LF=${LF% }
umask 077

log() {
    mkdir -m 0700 "$STATE" 2>/dev/null
    printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >> "$STATE/run.log"
}
trim_run_log() {
    [ -f "$STATE/run.log" ] || return 0
    lines=$(wc -l < "$STATE/run.log" 2>/dev/null || echo 0)
    if [ "${lines:-0}" -gt 120 ]; then
        tail -n 80 "$STATE/run.log" > "$STATE/run.log.tmp" 2>/dev/null && mv -f "$STATE/run.log.tmp" "$STATE/run.log" || rm -f "$STATE/run.log.tmp"
    fi
}
die() { log "$*"; exit 1; }
fail() { printf '%s\n' "$*" >&2; return 1; }
say() { if command -v ui_print >/dev/null 2>&1; then ui_print "$*"; else printf '%s\n' "$*"; fi; }
module_on() { [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ]; }
run() { timeout -k 1s 15s "$@" 5>&- 6>&- 7>&- 8>&- 9>&-; }
need_tools() {
    for t in nsenter sha256sum timeout getprop id cmd pm dumpsys content pidof readlink ls awk grep sync mount umount flock chcon chmod rm mkdir; do
        command -v "$t" >/dev/null 2>&1 || { fail "Missing tool: $t"; return 1; }
    done
}
wait_for() {
    wf_n=$1
    wf_s=${WAIT_TICK:-$2}
    shift 2
    while ! "$@"; do
        wf_n=$((wf_n - 1))
        [ "$wf_n" -gt 0 ] || return 1
        sleep "$wf_s" 2>/dev/null || sleep 1
    done
}
provider() {
    p_out=$(run content "$@" 2>&1) || { fail "$p_out"; return 1; }
    printf '%s\n' "$p_out" | grep -Eq '(^|[[:space:]])(Error[:[:space:]]|.*Exception[:[:space:]])' && return 1 || printf '%s\n' "$p_out"
}
put() { printf '%s\n' "$2" > "$STATE/$1.new" && mv "$STATE/$1.new" "$STATE/$1"; }
mark() { put "$1" 1; }
get() {
    [ -f "$STATE/$1" ] || return 0
    v=
    IFS= read -r v < "$STATE/$1" || true
    printf '%s' "${v%"$CR"}"
}
boot_id() {
    [ -f "$PROC/sys/kernel/random/boot_id" ] && IFS= read -r v < "$PROC/sys/kernel/random/boot_id" && printf '%s' "${v%"$CR"}"
}
hash() {
    h=$(sha256sum "$1" 2>/dev/null) && [ -n "$h" ] && printf '%s\n' "${h%%[[:space:]]*}"
}
view_hash() {
    h=$(run nsenter -t "$1" -m -- sha256sum "${2:-$TARGET}" 2>/dev/null) && [ -n "$h" ] && printf '%s\n' "${h%%[[:space:]]*}"
}
firmware_guard() { [ "$(id -u)" = 0 ] && [ "$(getprop ro.build.fingerprint)" = "$FIRMWARE" ]; }
run_lock() {
    exec 5> "$ROOT/data/adb/.scr01_sms_receive.run.lock" && flock -n 5 || { fail 'Another module instance is running'; return 1; }
}
lock() {
    exec 9> "$ROOT/data/adb/.scr01_sms_receive.lock" && flock -n 9 || { fail 'Another module transaction is running'; return 1; }
}
unlock() {
    flock -u 9 2>/dev/null || true
    exec 9>&-
}

resolve_target_app() {
    if [ -f "$STATE/target_app" ]; then
        cfg_app=$(get target_app)
        case "$cfg_app" in
            com.scr01.utilities|org.fossify.messages)
                if command -v pm >/dev/null 2>&1 && run pm path "$cfg_app" 2>/dev/null | grep -q '^package:'; then
                    printf '%s\n' "$cfg_app"
                    return 0
                fi
                ;;
        esac
    fi
    if command -v pm >/dev/null 2>&1 && run pm path "$UTILITIES_APP" 2>/dev/null | grep -q '^package:'; then
        printf '%s\n' "$UTILITIES_APP"
        return 0
    fi
    printf '%s\n' "$DEFAULT_APP"
}
APP=$(resolve_target_app)

uptime_s() {
    IFS=' .' read -r u_sec _ < "$PROC/uptime" 2>/dev/null || u_sec=0
    printf '%s\n' "${u_sec:-0}"
}
rmnet_has_ip() {
    awk '$1=="rmnet0"{f=1; exit} END{exit !f}' "$PROC/net/route" 2>/dev/null ||
        awk '$6=="rmnet0" && $4=="00"{f=1; exit} END{exit !f}' "$PROC/net/if_inet6" 2>/dev/null
}
# Lock-free sysfs/procfs check: confirm rmnet0 has no IP and all rmnet* have IFF_UP cleared.
all_rmnet_down() {
    rmnet_has_ip && return 1
    for _rf in /sys/class/net/rmnet*/flags; do
        [ -r "$_rf" ] || continue
        _fv=
        IFS= read -r _fv < "$_rf" 2>/dev/null || continue
        case "$_fv" in
            *[13579bdfBDF]) return 1 ;;
        esac
    done
    return 0
}
radio_is_off() {
    _ss=$(run dumpsys telephony.registry 2>/dev/null | grep -m1 'mServiceState=') || return 1
    printf '%s\n' "$_ss" | grep -q 'mVoiceRegState=3(POWER_OFF)' &&
        printf '%s\n' "$_ss" | grep -q 'mDataRegState=3(POWER_OFF)'
}
radio_is_on() {
    _ss=$(run dumpsys telephony.registry 2>/dev/null | grep -m1 'mServiceState=') || return 1
    printf '%s\n' "$_ss" | grep -q 'mDataRegState=' &&
        ! printf '%s\n' "$_ss" | grep -q 'POWER_OFF'
}
# ITelephony$Stub.TRANSACTION_setRadioPower = 18 on SCR01KDU1AVK2 framework.jar.
# Cleanly powers down/up cellular radio (tearing down rmnet0 + rmnet1 IMS) without
# enabling Airplane Mode or disturbing Wi-Fi/Hotspot (swlan0)/Bluetooth.
set_cell_radio_power() {
    _out=$(run su 1000 -c "service call phone 18 i32 $1" 2>&1) || return 1
    printf '%s\n' "$_out" | grep -Eq '(Parcel\([[:space:]]*00000000[[:space:]]+00000001|0x00000000:[[:space:]]+00000000[[:space:]]+00000001)'
}
# Work around Linux 4.14 + MediaTek ccci_ccmni NETDEV_TX_BUSY livelock:
# attaching noqueue_qdisc (tx_queue_len=0 + root qdisc reset) ensures the kernel
# drops excess TX packets when rmnet is dormant/closing instead of raising
# NET_TX_SOFTIRQ forever and deadlocking rtnl_lock in dev_deactivate_many().
apply_rmnet_noqueue() {
    for _if in rmnet0 rmnet1 rmnet2 rmnet3 rmnet4 rmnet5 rmnet6 rmnet7; do
        [ -w "/sys/class/net/$_if/tx_queue_len" ] || continue
        printf '0\n' > "/sys/class/net/$_if/tx_queue_len" 2>/dev/null || continue
        if ! run /system/bin/tc qdisc show dev "$_if" 2>/dev/null | grep -q 'qdisc noqueue '; then
            run /system/bin/tc qdisc replace dev "$_if" root noqueue >/dev/null 2>&1 || true
        fi
    done
}

# Hybrid CS + PS radio helpers (isemtelephony transaction 27 adapted from
# storevani/SmartRouterScr01-Community, MIT).
radio_up() { [ "$1" = HOME ] || [ "$1" = ROAMING ]; }
parse_reg_domain() {
    _dom=$1
    _seg=${RADIO_LINE#*domain=$_dom transportType=WWAN }
    if [ "$_seg" = "$RADIO_LINE" ]; then
        _reg_state=; _reg_tech=; _reg_nr=
        return 1
    fi
    _seg=${_seg%%NetworkRegistrationInfo\{*}
    _tmp=${_seg#*registrationState=}
    [ "$_tmp" = "$_seg" ] && _reg_state= || _reg_state=${_tmp%%[!A-Z_]*}
    _tmp=${_seg#*accessNetworkTechnology=}
    [ "$_tmp" = "$_seg" ] && _reg_tech= || _reg_tech=${_tmp%%[!A-Z0-9_]*}
    _tmp=${_seg#*nrState=}
    [ "$_tmp" = "$_seg" ] && _reg_nr= || _reg_nr=${_tmp%%[!A-Z_]*}
    return 0
}
scan_radio() {
    CS_STATE=; CS_TECH=; PS_STATE=; PS_TECH=; PS_NR=; PS_ONLY=; MOBILE_VOICE=
    RADIO_LINE=$(run dumpsys telephony.registry 2>/dev/null | grep -m1 'mServiceState=') || return 1
    [ -n "$RADIO_LINE" ] || return 1
    _tmp=${RADIO_LINE#*PsOnly=}
    [ "$_tmp" = "$RADIO_LINE" ] && PS_ONLY= || PS_ONLY=${_tmp%%[!a-z]*}
    _tmp=${RADIO_LINE#*MobileVoice=}
    [ "$_tmp" = "$RADIO_LINE" ] && MOBILE_VOICE= || MOBILE_VOICE=${_tmp%%[!A-Z_]*}
    if parse_reg_domain CS; then CS_STATE=$_reg_state; CS_TECH=$_reg_tech; fi
    if parse_reg_domain PS; then PS_STATE=$_reg_state; PS_TECH=$_reg_tech; PS_NR=$_reg_nr; fi
    return 0
}
cs_up() {
    radio_up "${CS_STATE:-}" && [ "${PS_ONLY:-false}" != true ]
}
ps_up() { radio_up "${PS_STATE:-}"; }
# Only skip CS open on true 5G SA (NR / NR_SA); allow LTE, LTE_CA, 5G NSA (LTE+nrState=CONNECTED), 3G.
ps_is_5g_sa() {
    case "${PS_TECH:-}" in
        NR|NR_SA) return 0 ;;
        *) return 1 ;;
    esac
}
sim_sub_id() {
    run content query --uri content://telephony/siminfo --projection _id:sim_id --where 'sim_id=0' 2>/dev/null |
        awk '{ if (match($0, /_id=[0-9]+/)) { print substr($0, RSTART+4, RLENGTH-4); exit } }'
}
open_cs() {
    sub=$(sim_sub_id)
    case "$sub" in ''|*[!0-9]*) return 1;; esac
    out=$(run su 1000 -c "service call isemtelephony 27 i32 $sub i32 5 i32 83887106 i32 0 i32 256" 2>&1) || return 1
    printf '%s\n' "$out" | grep -Eq '0x00000000:[[:space:]]+00000000[[:space:]]+[0-7][0-9a-fA-F]{7}([[:space:]]|$)'
}
cs_scan_up() { scan_radio && cs_up; }
watch_cs_domain() {
    firmware_guard && need_tools && exec 6> "$ROOT/data/adb/.scr01_sms_cs_watch.lock" && flock -n 6 && wb=$(boot_id) || return 0
    mkdir -m 0700 "$STATE" 2>/dev/null
    printf '%s\n' "$$" > "$STATE/cs_watch.pid"
    trap 'if [ "$(get cs_watch.pid)" = "$$" ]; then rm -f "$STATE/cs_watch.pid"; fi; log "CS domain watch stopped"; exit 0' TERM INT
    # Wait for boot completion and initial apply.sh convergence on this boot.
    while module_on && [ "$(get rollback_boot)" != "$wb" ]; do
        [ "$(getprop sys.boot_completed)" = 1 ] && [ "$(get active_boot)" = "$wb" ] && break
        sleep 5
    done
    fast_tick=${CS_FAST_POLL_SEC:-15}
    deep_interval=${CS_DEEP_POLL_SEC:-90}
    key=; was=; closed=0; fails=0; next=0; last_scan=0
    while module_on && [ "$(get rollback_boot)" != "$wb" ]; do
        now=$(uptime_s)
        sim_state=$(getprop gsm.sim.state)
        sim=$(getprop gsm.sim.operator.numeric)
        phone_pid=$(pidof com.android.phone 2>/dev/null || true)
        cur_key="$sim_state:$sim:$phone_pid"
        if [ "$cur_key" != "$key" ]; then
            key=$cur_key
            was=; closed=0; fails=0; next=0; last_scan=0
        fi
        case "$sim_state:$sim" in
            LOADED:[0-9][0-9][0-9][0-9][0-9]|LOADED:[0-9][0-9][0-9][0-9][0-9][0-9]) ;;
            *)
                was=; closed=0
                sleep "$fast_tick"
                continue
                ;;
        esac
        # Battery-friendly polling: when CS is already open and key is unchanged,
        # only run dumpsys telephony.registry every deep_interval seconds.
        if [ "$was" = open ] && [ $((now - last_scan)) -lt "$deep_interval" ]; then
            sleep "$fast_tick"
            continue
        fi
        if scan_radio; then
            last_scan=$now
            if ! ps_up; then
                closed=0
            elif ps_is_5g_sa; then
                closed=0
                if [ "$was" != sa ]; then
                    log "PS on 5G SA (tech=$PS_TECH sim=$sim); skipping CS open"
                    was=sa
                fi
            elif cs_up; then
                if [ "$was" != open ]; then
                    log "CS domain open (state=$CS_STATE tech=$CS_TECH voice=${MOBILE_VOICE:-unknown} ps_only=${PS_ONLY:-unknown} sim=$sim)"
                fi
                was=open; closed=0; fails=0; next=0
            else
                was=
                closed=$((closed + 1))
                if [ "$closed" -ge 2 ] && [ "$now" -ge "$next" ]; then
                    if open_cs; then
                        log "CS domain closed (state=${CS_STATE:-unknown} voice=${MOBILE_VOICE:-unknown} ps_only=${PS_ONLY:-unknown}); sent CS+PS (sim=$sim)"
                    else
                        log "CS+PS OEM RIL request rejected (sim=$sim)"
                    fi
                    if wait_for 10 2 cs_scan_up; then
                        log "CS domain opened (state=$CS_STATE tech=$CS_TECH voice=${MOBILE_VOICE:-unknown} ps_only=${PS_ONLY:-unknown} sim=$sim)"
                        was=open; fails=0; next=0; last_scan=$(uptime_s)
                    else
                        fails=$((fails + 1))
                        wait_s=30
                        if [ "$fails" -ge 3 ]; then
                            wait_s=1800
                            _i=3
                            while [ "$_i" -lt "$fails" ] && [ "$wait_s" -lt 21600 ]; do
                                wait_s=$((wait_s * 2))
                                _i=$((_i + 1))
                            done
                            log "CS domain still closed after $fails attempts (sim=$sim); next retry in $((wait_s / 60))m"
                        fi
                        next=$(($(uptime_s) + wait_s))
                    fi
                    closed=0
                fi
            fi
        fi
        sleep "$fast_tick"
    done
    if [ "$(get cs_watch.pid)" = "$$" ]; then
        rm -f "$STATE/cs_watch.pid"
    fi
    log 'CS domain watch stopped'
}
# Absent role or empty/braced holders both count as null; any foreign holder
# exits 2 while dumpsys/parse failures exit 1.
role() {
    out=$(run dumpsys role) || return 1
    printf '%s\n' "$out" | awk -v app="$APP" -v util="$UTILITIES_APP" -v def="$DEFAULT_APP" '
    /user_id=|userId=/ { if(a) b=1; u=($0~/(user_id|userId)=0([^0-9]|$)/); u0=u0||u; a=0 }
    u && /name=/ { if(a) b=1; if($0~/name=android\.app\.role\.SMS([^A-Za-z0-9_.]|$)/){a=1; n++} }
    u && a && /holders=/ { sub(/^.*holders=/,""); gsub(/[][{}[:space:]]/,""); v=$0; a=0 }
    u && a && /^[[:space:]]*\}/ { a=0 }
    END {
        if(!u0||b||a||n>1) exit 1
        if(v=="") print "null"
        else if(v==app || v==util || v==def) print v
        else exit 2
    }'
}
app_enabled() {
    target_pkg=${1:-$APP}
    out=$(run dumpsys package "$target_pkg") && printf '%s\n' "$out" | awk '
    /User 0:/ { for(i=1;i<=NF;i++) if($i~/^enabled=[0-4]$/){print substr($i,9); n++} }
    END { if(n!=1) exit 1 }'
}
parse_switch_value() {
    awk -v k="$1" '
    {
        sub(/^Row: [0-9]+ /,"")
        m=split($0,f,", ")
        nm=""; en=""
        for(i=1;i<=m;i++) if(f[i]~/^name=/) nm=substr(f[i],6); else if(f[i]~/^enabled=/) en=substr(f[i],9)
        if(nm==k && en~/^[01]$/){print en; n++}
    }
    END { if(n!=1) exit 1 }'
}
switch_value() {
    out=$(provider query --uri "$IMS") && printf '%s\n' "$out" | parse_switch_value "$1"
}
doze_whitelisted() {
    target_pkg=${1:-$APP}
    run dumpsys deviceidle whitelist 2>/dev/null | grep -Eq "(^|,)$target_pkg(,|$)"
}
preferred() { provider query --uri "$CARRIERS/preferapn" --projection _id:name:apn:numeric; }
# Carriers whose IMS PDN rejects IPV4V6 with cause=14 (NAS_SIGNALLING) and
# require IPv4-only IMS: 45202 (VinaPhone Vietnam).
ims_protocol_for_numeric() {
    case "$1" in
        45202) printf 'IP\n';;
        *) printf 'IPV4V6\n';;
    esac
}
apn_rows() {
    provider query --uri "$CARRIERS" --projection _id:name:apn:type:numeric:protocol:roaming_protocol:carrier_enabled --where "name='$APN_NAME'"
}
apn_id() {
    owned_numeric=$(get apn_numeric)
    [ -n "$owned_numeric" ] || return 1
    owned_proto=$(ims_protocol_for_numeric "$owned_numeric")
    apn_rows | awk -v name="$APN_NAME" -v numeric="$owned_numeric" -v proto="$owned_proto" '
    index($0,"name="name", apn=ims, type=ims, numeric="numeric", protocol="proto", roaming_protocol="proto", carrier_enabled=1") {
        sub(/^.*_id=/,""); sub(/,.*/,""); if($0 ~ /^[0-9]+$/){print; found++}
    }
    END { if(found!=1) exit 1 }'
}
resource_true() {
    v1=$(run cmd overlay lookup android android:bool/config_sms_capable) && [ "${v1%"$CR"}" = true ] &&
    v2=$(run cmd overlay lookup com.android.phone android:bool/config_sms_capable) && [ "${v2%"$CR"}" = true ]
}
phone_capable() {
    out=$(run dumpsys phone) && printf '%s\n' "$out" | grep -Eq 'isSmsCapable[=:][[:space:]]*true'
}
watched_pids() {
    printf '1\n'
    for p in system_server zygote64 zygote com.android.phone com.google.android.permissioncontroller; do
        pids=$(pidof "$p" 2>/dev/null || true)
        case "$p:$pids" in system_server:|com.android.phone:) return 1;; esac
        for pid in $pids; do
            case "$pid" in ''|*[!0-9]*) return 1;; *) printf '%s\n' "$pid";; esac
        done
    done
}
lift_overlay() {
    chmod 0644 "$PAYLOAD" && chcon u:object_r:vendor_overlay_file:s0 "$PAYLOAD" && pids=$(watched_pids) || return 1
    bound_ns=
    changed=0
    for pid in $pids; do
        id=$(readlink "$PROC/$pid/ns/mnt" 2>/dev/null || true)
        [ -n "$id" ] && case " $bound_ns " in *" $id "*) continue;; esac
        case "$(view_hash "$pid")" in
            "$CANDIDATE") ;;
            "$ORIGINAL")
                nsenter -t "$pid" -m -- mount -o bind "$PAYLOAD" "$TARGET" 5>&- 6>&- 7>&- 8>&- 9>&- &&
                [ "$(view_hash "$pid")" = "$CANDIDATE" ] || return 1
                changed=1
                ;;
            *) return 1;;
        esac
        [ -n "$id" ] && bound_ns="$bound_ns $id"
    done
    [ "$changed" = 0 ] && resource_true && return 0
    k=0
    i=0
    while ipids=$(pidof idmap2d 2>/dev/null) && [ -n "$ipids" ] && [ "$i" -lt 5 ]; do
        kill $ipids 2>/dev/null
        k=1
        sleep "${WAIT_TICK:-1}"
        i=$((i + 1))
    done
    [ "$k" = 1 ] && sleep "${WAIT_TICK:-1}"
    rm -f "$IDMAP"
    run cmd overlay disable --user 0 "$OVERLAY" >/dev/null 2>&1
    run cmd overlay enable --user 0 "$OVERLAY" >/dev/null &&
    run cmd overlay dump "$OVERLAY" | grep -q 'STATE_ENABLED' &&
    wait_for 15 0.2 resource_true
}

# Viettel 45204 IMS smsip bind-mount helpers (runtime only; never writes /prism).
viettel_ims_pids() {
    printf '1\n'
    for v_proc in system_server zygote64 zygote com.sec.imsservice; do
        v_pids=$(pidof "$v_proc" 2>/dev/null || true)
        case "$v_proc:$v_pids" in system_server:) return 1;; esac
        for v_pid in $v_pids; do
            case "$v_pid" in ''|*[!0-9]*) return 1;; *) printf '%s\n' "$v_pid";; esac
        done
    done
}
viettel_ims_bound_ok() {
    [ -f "$VIETTEL_IMS_JSON" ] && [ -f "$STATE/viettel_ims_bound" ] || return 1
    v_want=$(hash "$VIETTEL_IMS_JSON") || return 1
    v_pids=$(viettel_ims_pids) || return 1
    v_seen=
    for v_pid in $v_pids; do
        v_id=$(readlink "$PROC/$v_pid/ns/mnt" 2>/dev/null || true)
        [ -n "$v_id" ] && case " $v_seen " in *" $v_id "*) continue;; esac
        [ "$(view_hash "$v_pid" "$VIETTEL_IMS_TARGET")" = "$v_want" ] || return 1
        [ -n "$v_id" ] && v_seen="$v_seen $v_id"
    done
}
apply_viettel_ims() {
    [ -f "$VIETTEL_IMS_JSON" ] && [ -f "$VIETTEL_IMS_TARGET" ] || return 1
    chmod 0644 "$VIETTEL_IMS_JSON" || return 1
    chcon u:object_r:system_file:s0 "$VIETTEL_IMS_JSON" 2>/dev/null || true
    v_want=$(hash "$VIETTEL_IMS_JSON") || return 1
    v_pids=$(viettel_ims_pids) || return 1
    v_seen=
    v_changed=0
    for v_pid in $v_pids; do
        v_id=$(readlink "$PROC/$v_pid/ns/mnt" 2>/dev/null || true)
        [ -n "$v_id" ] && case " $v_seen " in *" $v_id "*) continue;; esac
        if [ "$(view_hash "$v_pid" "$VIETTEL_IMS_TARGET")" != "$v_want" ]; then
            put viettel_ims_bound 1 || return 1
            nsenter -t "$v_pid" -m -- mount -o bind "$VIETTEL_IMS_JSON" "$VIETTEL_IMS_TARGET" 5>&- 6>&- 7>&- 8>&- 9>&- || return 1
            [ "$(view_hash "$v_pid" "$VIETTEL_IMS_TARGET")" = "$v_want" ] || return 1
            v_changed=1
        fi
        [ -n "$v_id" ] && v_seen="$v_seen $v_id"
    done
    put viettel_ims_bound 1 || return 1
    if [ "$v_changed" = 1 ]; then
        log 'Bind-mounted Viettel imsupdate.json'
        v_old=$(pidof com.sec.imsservice 2>/dev/null || true)
        if [ -n "$v_old" ]; then
            kill $v_old 2>/dev/null || true
            log "Restarted com.sec.imsservice for Viettel IMS (old pid=$v_old)"
            v_i=0
            while [ "$v_i" -lt 15 ]; do
                v_new=$(pidof com.sec.imsservice 2>/dev/null || true)
                if [ -n "$v_new" ] && [ "$v_new" != "$v_old" ]; then
                    break
                fi
                sleep "${WAIT_TICK:-1}" 2>/dev/null || sleep 1
                v_i=$((v_i + 1))
            done
        fi
        v_i=0
        while [ "$v_i" -lt 10 ]; do
            switch_value volte >/dev/null 2>&1 && break
            sleep "${WAIT_TICK:-1}" 2>/dev/null || sleep 1
            v_i=$((v_i + 1))
        done
    fi
    return 0
}
drop_viettel_ims() {
    v_want=
    [ -f "$VIETTEL_IMS_JSON" ] && v_want=$(hash "$VIETTEL_IMS_JSON" 2>/dev/null || true)
    if [ -z "$v_want" ] && [ ! -f "$STATE/viettel_ims_bound" ]; then
        return 0
    fi
    v_err=0
    v_unmounted=0
    v_done=
    for v_item in $(ls -ld "$PROC"/[0-9]*/ns/mnt 2>/dev/null | awk -v t="$VIETTEL_IMS_TARGET" -v pr="$PROC" '
        $(NF-1)=="->" && !no[$NF] && hits[$NF]<4 {
            p=substr($(NF-2),length(pr)+2); sub(/\/.*$/,"",p); if(p!~/^[0-9]+$/) next
            mi=pr"/"p"/mountinfo"; h=0; r=0
            while((getline l<mi)>0){ r=1; split(l,m," "); if(m[5]==t){h=1; break} }
            close(mi)
            if(!r||h){ hits[$NF]++; print $NF"/"p } else no[$NF]=1
        }'); do
        v_id=${v_item%/*}
        v_pid=${v_item##*/}
        [ -d "$PROC/$v_pid" ] || continue
        case " $v_done " in *" $v_id "*) continue;; esac
        v_n=0
        if [ -n "$v_want" ]; then
            v_h=$(view_hash "$v_pid" "$VIETTEL_IMS_TARGET" 2>/dev/null || true)
            while [ "$v_h" = "$v_want" ] && [ "$v_n" -lt 4 ]; do
                nsenter -t "$v_pid" -m -- umount -l "$VIETTEL_IMS_TARGET" 5>&- 6>&- 7>&- 8>&- 9>&- 2>/dev/null || break
                v_unmounted=1
                [ -d "$PROC/$v_pid" ] || continue 2
                v_h=$(view_hash "$v_pid" "$VIETTEL_IMS_TARGET" 2>/dev/null || true)
                v_n=$((v_n + 1))
            done
            [ "$v_h" != "$v_want" ] || v_err=1
            [ -n "$v_h" ] && [ "$v_h" != "$v_want" ] && v_done="$v_done $v_id"
        else
            while awk -v t="$VIETTEL_IMS_TARGET" '{if($5==t) found=1} END{exit !found}' "$PROC/$v_pid/mountinfo" 2>/dev/null && [ "$v_n" -lt 4 ]; do
                nsenter -t "$v_pid" -m -- umount -l "$VIETTEL_IMS_TARGET" 5>&- 6>&- 7>&- 8>&- 9>&- 2>/dev/null || break
                v_unmounted=1
                [ -d "$PROC/$v_pid" ] || continue 2
                v_n=$((v_n + 1))
            done
            if [ -d "$PROC/$v_pid" ]; then
                if awk -v t="$VIETTEL_IMS_TARGET" '{if($5==t) found=1} END{exit !found}' "$PROC/$v_pid/mountinfo" 2>/dev/null; then
                    v_err=1
                else
                    v_done="$v_done $v_id"
                fi
            fi
        fi
    done
    if [ -n "$v_want" ]; then
        for v_pid in $(viettel_ims_pids 2>/dev/null); do
            v_id=$(readlink "$PROC/$v_pid/ns/mnt" 2>/dev/null || true)
            [ -n "$v_id" ] && case " $v_done " in *" $v_id "*) continue;; esac
            v_h=$(view_hash "$v_pid" "$VIETTEL_IMS_TARGET" 2>/dev/null || true)
            if [ "$v_h" = "$v_want" ]; then
                v_err=1
            elif [ -n "$v_id" ] && [ -n "$v_h" ]; then
                v_done="$v_done $v_id"
            fi
        done
    fi
    if [ "$v_unmounted" = 1 ]; then
        log 'Unmounted Viettel imsupdate.json'
        v_old=$(pidof com.sec.imsservice 2>/dev/null || true)
        if [ -n "$v_old" ]; then
            kill $v_old 2>/dev/null || true
            log "Restarted com.sec.imsservice after Viettel IMS unmount (old pid=$v_old)"
            v_i=0
            while [ "$v_i" -lt 10 ]; do
                v_new=$(pidof com.sec.imsservice 2>/dev/null || true)
                if [ -n "$v_new" ] && [ "$v_new" != "$v_old" ]; then
                    break
                fi
                sleep "${WAIT_TICK:-1}" 2>/dev/null || sleep 1
                v_i=$((v_i + 1))
            done
        fi
    fi
    if [ "$v_err" = 0 ]; then
        rm -f "$STATE/viettel_ims_bound"
        return 0
    fi
    return 1
}

# Surfing's TPROXY path does not honor tun.exclude-package. IMS registration
# runs as system UID 1000, so it is caught by the four local proxy/DNS chains.
# Use a dedicated lock (.scr01_sms_surf.lock) and stop re-inserting on any boot
# after rollback_boot is recorded.
surfing_installed() {
    d=$ROOT/data/adb/modules/Surfing
    [ -f "$d/module.prop" ] && [ ! -f "$d/remove" ]
}
surfing_present() { surfing_installed && [ ! -f "$ROOT/data/adb/modules/Surfing/disable" ]; }
surfing_rule() {
    "$1" -w 5 -t "$2" "$4" "$3" ${5:+$5} -m owner --uid-owner 1000 -m comment --comment "$RULE_TAG" -j RETURN >/dev/null 2>&1
}
surfing_op() {
    (
        exec 8> "$ROOT/data/adb/.scr01_sms_surf.lock" && flock 8 || exit 1
        for s in $SURFING_SPECS; do
            t=${s%%:*}; r=${s#*:}; tb=${r%:*}; c=${r#*:}
            if [ "$1" = drop ]; then
                while surfing_rule "$t" "$tb" "$c" -D; do :; done
            elif surfing_present && ! surfing_rule "$t" "$tb" "$c" -C && "$t" -w 5 -t "$tb" -S "$c" >/dev/null 2>&1; then
                surfing_rule "$t" "$tb" "$c" -I 1 && log "Surfing bypass inserted: $t $tb $c" || log "Surfing bypass insert failed: $t $tb $c"
            fi
        done
    )
}
ensure_surfing_bypass() {
    if surfing_present; then
        surfing_op add
    elif [ "${1:-}" != quiet ]; then
        log 'Surfing not installed or disabled; bypass not applied'
    fi
}
drop_surfing_bypass() { surfing_op drop; }
watch_surfing_bypass() {
    firmware_guard && need_tools && surfing_installed && exec 7> "$ROOT/data/adb/.scr01_sms_watch.lock" && flock -n 7 && wb=$(boot_id) || return 0
    trap 'exit 0' TERM INT
    while module_on && surfing_installed && [ "$(get rollback_boot)" != "$wb" ]; do
        surfing_present && [ "$(get rollback_boot)" != "$wb" ] && ensure_surfing_bypass quiet || true
        sleep "${SURFING_POLL_SEC:-5}"
    done
    log 'Surfing bypass watch stopped'
}

pkg_apk() {
    target_pkg=${1:-$APP}
    out=$(run pm path "$target_pkg" 2>/dev/null) && case "$out" in
        package:*)
            v=${out#package:}
            v=${v%%"$LF"*}
            printf '%s\n' "${v%"$CR"}"
            ;;
        *) return 1;;
    esac
}
# Fetch the official Fossify release only when Fossify is the target app and
# absent; skip completely when com.scr01.utilities is selected. Verify SHA-256
# both before and after pm install.
ensure_fossify() {
    [ "$APP" = "$DEFAULT_APP" ] || return 0
    pkg_apk "$APP" >/dev/null && return 0
    staged=$ROOT/data/local/tmp/scr01-fossify-messages.apk
    say "Fossify Messages absent; fetching $FOSSIFY_URL"
    rm -f "$staged"
    ("${KSU_BUSYBOX:-$ROOT/data/adb/ksu/bin/busybox}" wget -q -O "$staged" "$FOSSIFY_URL" 2>/dev/null || wget -q -O "$staged" "$FOSSIFY_URL" 2>/dev/null) &&
        [ -f "$staged" ] && [ ! -L "$staged" ] || { rm -f "$staged"; say 'Download failed; install Fossify Messages manually and reboot'; return 1; }
    [ "$(hash "$staged")" = "$FOSSIFY_SHA" ] || { rm -f "$staged"; say 'Downloaded Fossify APK hash mismatch'; return 1; }
    out=$(timeout -k 5s 180s pm install -r --user 0 "$staged" 5>&- 6>&- 7>&- 8>&- 9>&- 2>&1)
    rc=$?
    rm -f "$staged"
    [ "$rc" = 0 ] && apk=$(pkg_apk "$APP") && case "$out" in *Success*) true;; *) false;; esac && [ "$(hash "$apk")" = "$FOSSIFY_SHA" ] && {
        say 'Fossify Messages installed from the official release'
        return 0
    }
    pkg_apk "$APP" >/dev/null && run pm uninstall "$APP" >/dev/null 2>&1
    say "Fossify install failed: $out"
    return 1
}
