#!/system/bin/sh
MODDIR=${0%/*}
PID_FILE="/dev/scr01_vpn_hotspot.pid"
PAUSE_FILE="/dev/scr01_vpn_hotspot.paused"
LOG_FILE="/dev/scr01_vpn_hotspot.log"

log_msg() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG_FILE"
  if [ "$(wc -l < "$LOG_FILE" 2>/dev/null || echo 0)" -gt 200 ]; then
    tail -n 100 "$LOG_FILE" > "${LOG_FILE}.tmp" && mv -f "${LOG_FILE}.tmp" "$LOG_FILE"
  fi
}

clear_rules() {
  ip rule del pref 5010 2>/dev/null || true
  ip rule del pref 5020 2>/dev/null || true
  ip rule del pref 5105 2>/dev/null || true
  ip rule del pref 5110 2>/dev/null || true
  ip rule del pref 5120 2>/dev/null || true
  ip route flush cache 2>/dev/null || true

  iptables -w -t nat -D POSTROUTING -j VPN_HS_NAT 2>/dev/null || true
  iptables -w -t nat -F VPN_HS_NAT 2>/dev/null || true
  iptables -w -t nat -X VPN_HS_NAT 2>/dev/null || true

  iptables -w -t nat -D PREROUTING -j VPN_HS_DNS 2>/dev/null || true
  iptables -w -t nat -F VPN_HS_DNS 2>/dev/null || true
  iptables -w -t nat -X VPN_HS_DNS 2>/dev/null || true

  iptables -w -D FORWARD -j VPN_HS_FWD 2>/dev/null || true
  iptables -w -F VPN_HS_FWD 2>/dev/null || true
  iptables -w -X VPN_HS_FWD 2>/dev/null || true

  iptables -w -t mangle -D FORWARD -j VPN_HS_MSS 2>/dev/null || true
  iptables -w -t mangle -F VPN_HS_MSS 2>/dev/null || true
  iptables -w -t mangle -X VPN_HS_MSS 2>/dev/null || true

  ip6tables -w -D FORWARD -j VPN_HS_FWD6 2>/dev/null || true
  ip6tables -w -F VPN_HS_FWD6 2>/dev/null || true
  ip6tables -w -X VPN_HS_FWD6 2>/dev/null || true

  if [ -e /proc/sys/net/ipv6/conf/swlan0/disable_ipv6 ]; then
    echo 0 > /proc/sys/net/ipv6/conf/swlan0/disable_ipv6 2>/dev/null || true
  fi
}

apply_sysctls() {
  echo 1 > /proc/sys/net/ipv4/ip_forward 2>/dev/null || true
  echo cubic > /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null || true
  echo 0 > /proc/sys/net/ipv4/tcp_slow_start_after_idle 2>/dev/null || true
  echo 3 > /proc/sys/net/ipv4/tcp_fastopen 2>/dev/null || true
  echo 1 > /proc/sys/net/ipv4/tcp_mtu_probing 2>/dev/null || true
  echo 4194304 > /proc/sys/net/core/rmem_max 2>/dev/null || true
  echo 4194304 > /proc/sys/net/core/wmem_max 2>/dev/null || true
}

apply_rules() {
  echo 1 > /proc/sys/net/ipv4/ip_forward 2>/dev/null || true
  echo 1 > /proc/sys/net/ipv6/conf/swlan0/disable_ipv6 2>/dev/null || true
  ip link set dev swlan0 txqueuelen 2000 2>/dev/null || true
  ip link set dev tun0 txqueuelen 2000 2>/dev/null || true

  ip rule del pref 5010 2>/dev/null || true
  ip rule del pref 5020 2>/dev/null || true
  ip rule del pref 5105 2>/dev/null || true
  ip rule del pref 5110 2>/dev/null || true
  ip rule del pref 5120 2>/dev/null || true
  ip rule add iif lo lookup local_network pref 5105 2>/dev/null || true
  ip rule add iif swlan0 lookup local_network pref 5110 2>/dev/null || true
  ip rule add iif swlan0 lookup tun0 pref 5120 2>/dev/null || true
  ip route flush cache 2>/dev/null || true

  iptables -w -t nat -D POSTROUTING -j VPN_HS_NAT 2>/dev/null || true
  iptables -w -t nat -N VPN_HS_NAT 2>/dev/null || true
  iptables -w -t nat -F VPN_HS_NAT
  iptables -w -t nat -A VPN_HS_NAT -o tun0 -j MASQUERADE
  iptables -w -t nat -I POSTROUTING 1 -j VPN_HS_NAT

  iptables -w -t nat -D PREROUTING -j VPN_HS_DNS 2>/dev/null || true
  iptables -w -t nat -F VPN_HS_DNS 2>/dev/null || true
  iptables -w -t nat -X VPN_HS_DNS 2>/dev/null || true

  iptables -w -D FORWARD -j VPN_HS_FWD 2>/dev/null || true
  iptables -w -N VPN_HS_FWD 2>/dev/null || true
  iptables -w -F VPN_HS_FWD
  iptables -w -A VPN_HS_FWD -i swlan0 -p udp --dport 443 -j REJECT --reject-with icmp-port-unreachable
  iptables -w -A VPN_HS_FWD -i swlan0 -o tun0 -j ACCEPT
  if ! iptables -w -A VPN_HS_FWD -i tun0 -o swlan0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT 2>/dev/null; then
    iptables -w -A VPN_HS_FWD -i tun0 -o swlan0 -m state --state RELATED,ESTABLISHED -j ACCEPT
  fi
  iptables -w -A VPN_HS_FWD -i swlan0 -o rmnet0 -j REJECT
  iptables -w -I FORWARD 1 -j VPN_HS_FWD
  # Keep SCR01_DOH_FWD (DoT 853 block) above VPN_HS_FWD when DoH AdBlock is active
  if iptables -w -C FORWARD -j SCR01_DOH_FWD 2>/dev/null; then
    while iptables -w -D FORWARD -j SCR01_DOH_FWD 2>/dev/null; do :; done
    iptables -w -I FORWARD 1 -j SCR01_DOH_FWD
  fi

  iptables -w -t mangle -D FORWARD -j VPN_HS_MSS 2>/dev/null || true
  iptables -w -t mangle -N VPN_HS_MSS 2>/dev/null || true
  iptables -w -t mangle -F VPN_HS_MSS
  iptables -w -t mangle -A VPN_HS_MSS -o tun0 -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss 1440
  iptables -w -t mangle -A VPN_HS_MSS -i tun0 -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss 1440
  iptables -w -t mangle -I FORWARD 1 -j VPN_HS_MSS

  ip6tables -w -D FORWARD -j VPN_HS_FWD6 2>/dev/null || true
  ip6tables -w -N VPN_HS_FWD6 2>/dev/null || true
  ip6tables -w -F VPN_HS_FWD6
  ip6tables -w -A VPN_HS_FWD6 -i swlan0 -j REJECT --reject-with icmp6-no-route
  ip6tables -w -I FORWARD 1 -j VPN_HS_FWD6
}

if [ "${1:-}" = "--clear" ]; then
  clear_rules
  log_msg "rules cleared"
  exit 0
fi

if [ "${1:-}" = "--reload" ]; then
  apply_sysctls
  if [ -e /sys/class/net/tun0 ] && [ -e /sys/class/net/swlan0 ] && ip -4 addr show dev swlan0 2>/dev/null | grep -q "inet "; then
    apply_rules
    log_msg "manual reload applied"
  fi
  exit 0
fi

if [ "${1:-}" != "--daemon" ]; then
  if [ -e "$MODDIR/paused" ]; then
    touch "$PAUSE_FILE" 2>/dev/null || true
    rm -f "$MODDIR/paused" 2>/dev/null || true
  fi
  if [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ] || [ -e "$PAUSE_FILE" ]; then
    clear_rules
    exit 0
  fi
  SETSID=""
  if command -v setsid >/dev/null 2>&1; then
    SETSID="setsid"
  elif [ -x /data/adb/ksu/bin/busybox ]; then
    SETSID="/data/adb/ksu/bin/busybox setsid"
  fi
  nohup $SETSID /system/bin/sh "$MODDIR/watcher.sh" --daemon </dev/null >/dev/null 2>&1 3>&- 4>&- 5>&- 6>&- 7>&- 8>&- 9>&- &
  exit 0
fi

# --daemon mode
if [ -f "$PID_FILE" ]; then
  OLD_PID="$(cat "$PID_FILE" 2>/dev/null)"
  if [ -n "$OLD_PID" ] && [ "$OLD_PID" != "$$" ]; then
    case "$(cat /proc/"$OLD_PID"/cmdline 2>/dev/null | tr '\0' ' ')" in
      *scr01_vpn_hotspot/watcher.sh*)
        kill "$OLD_PID" 2>/dev/null || true
        sleep 1
        ;;
    esac
  fi
fi

echo "$$" > "$PID_FILE"
i=0
while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "$i" -lt 60 ]; do
  sleep 1
  i=$((i + 1))
done

settings put global tether_offload_disabled 1 >/dev/null 2>&1 || true
apply_sysctls
log_msg "watcher started pid=$$"

LAST_STATE=""
APPLIED=0
while true; do
  if [ -e "$PAUSE_FILE" ]; then
    clear_rules
    rm -f "$PID_FILE"
    log_msg "stopped by pause flag ($PAUSE_FILE); rules cleared"
    exit 0
  fi

  if [ -e /sys/class/net/tun0 ] && [ -e /sys/class/net/swlan0 ] && ip -4 addr show dev swlan0 2>/dev/null | grep -q "inet "; then
    TUN_IDX="$(cat /sys/class/net/tun0/ifindex 2>/dev/null)"
    SW_IDX="$(cat /sys/class/net/swlan0/ifindex 2>/dev/null)"
    CUR_STATE="${SW_IDX}:${TUN_IDX}"
    HAS_5105=0
    ip rule list 2>/dev/null | grep -q "^5105:" && HAS_5105=1
    HAS_5120=0
    ip rule list 2>/dev/null | grep -q "^5120:" && HAS_5120=1
    DIS_V6="$(cat /proc/sys/net/ipv6/conf/swlan0/disable_ipv6 2>/dev/null)"
    HAS_FWD=0
    iptables -w -C FORWARD -j VPN_HS_FWD 2>/dev/null && HAS_FWD=1

    if [ "$APPLIED" -eq 0 ] || [ "$CUR_STATE" != "$LAST_STATE" ] || [ "$HAS_5105" -eq 0 ] || [ "$HAS_5120" -eq 0 ] || [ "$DIS_V6" != "1" ] || [ "$HAS_FWD" -eq 0 ]; then
      apply_rules
      APPLIED=1
      LAST_STATE="$CUR_STATE"
      log_msg "applied swlan0->tun0 (state=$CUR_STATE has5105=$HAS_5105 has5120=$HAS_5120 disV6=$DIS_V6 hasFwd=$HAS_FWD)"
    fi
  else
    if [ "$APPLIED" -eq 1 ]; then
      clear_rules
      APPLIED=0
      LAST_STATE=""
      log_msg "tun0 or swlan0 down; cleared VPN_HS rules"
    fi
  fi

  if [ "$APPLIED" -eq 1 ]; then
    sleep 5
  else
    sleep 10
  fi
done
