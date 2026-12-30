#!/system/bin/sh
MODDIR=${0%/*}
PID_FILE="/dev/scr01_vpn_hotspot.pid"
PAUSE_FILE="/dev/scr01_vpn_hotspot.paused"
LOG_FILE="/dev/scr01_vpn_hotspot.log"

is_running() {
  [ -f "$PID_FILE" ] || return 1
  P="$(cat "$PID_FILE" 2>/dev/null)"
  [ -n "$P" ] || return 1
  [ -d "/proc/$P" ] || return 1
  case "$(cat /proc/"$P"/cmdline 2>/dev/null | tr '\0' ' ')" in
    *scr01_vpn_hotspot/watcher.sh*) echo "$P"; return 0 ;;
  esac
  return 1
}

print_status() {
  PID="$(is_running 2>/dev/null || echo '')"
  ACTIVE=0; [ -n "$PID" ] && ACTIVE=1
  PAUSED=0; [ -e "$PAUSE_FILE" ] && PAUSED=1
  DISABLED=0; [ -e "$MODDIR/disable" ] && DISABLED=1
  TUN0_IP="$(ip -4 addr show dev tun0 2>/dev/null | awk '/inet /{print $2; exit}')"
  SWLAN0_IP="$(ip -4 addr show dev swlan0 2>/dev/null | awk '/inet /{print $2; exit}')"
  ROUTE_OK=0
  if [ -n "$SWLAN0_IP" ] && [ -n "$TUN0_IP" ]; then
    SUB_TEST="${SWLAN0_IP%.*}.10"
    ip route get 1.1.1.1 from "$SUB_TEST" iif swlan0 2>/dev/null | grep -q "dev tun0" && ROUTE_OK=1
  fi
  IPV6_OFF="$(cat /proc/sys/net/ipv6/conf/swlan0/disable_ipv6 2>/dev/null || echo '-')"
  TCP_CC="$(cat /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null || echo '-')"
  TX_BYTES="$(iptables -w -L VPN_HS_FWD -n -v -x 2>/dev/null | awk '/swlan0.*tun0/{print $2; exit}')"
  RX_BYTES="$(iptables -w -L VPN_HS_FWD -n -v -x 2>/dev/null | awk '/tun0.*swlan0/{print $2; exit}')"
  QUIC_BLK="$(iptables -w -L VPN_HS_FWD -n -v -x 2>/dev/null | awk '/udp dpt:443/{print $1; exit}')"
  KILL_BLK="$(iptables -w -L VPN_HS_FWD -n -v -x 2>/dev/null | awk '/swlan0.*rmnet0/{print $1; exit}')"
  echo "ACTIVE=$ACTIVE"
  echo "PID=${PID:-none}"
  echo "PAUSED=$PAUSED"
  echo "DISABLED=$DISABLED"
  echo "TUN0_IP=${TUN0_IP:-down}"
  echo "SWLAN0_IP=${SWLAN0_IP:-down}"
  echo "ROUTE_OK=$ROUTE_OK"
  echo "IPV6_OFF=$IPV6_OFF"
  echo "TCP_CC=$TCP_CC"
  echo "TX_BYTES=${TX_BYTES:-0}"
  echo "RX_BYTES=${RX_BYTES:-0}"
  echo "QUIC_BLOCKED=${QUIC_BLK:-0}"
  echo "KILL_BLOCKED=${KILL_BLK:-0}"
}

do_start() {
  rm -f "$MODDIR/paused" "$PAUSE_FILE"
  if [ -e "$MODDIR/disable" ]; then
    echo "Module dang bi disable trong KernelSU Manager."
    return 1
  fi
  /system/bin/sh "$MODDIR/watcher.sh"
  sleep 1.2
  print_status
}

do_stop() {
  rm -f "$MODDIR/paused" 2>/dev/null || true
  touch "$PAUSE_FILE"
  P="$(is_running 2>/dev/null || echo '')"
  if [ -n "$P" ]; then
    kill "$P" 2>/dev/null || true
    sleep 0.5
    kill -9 "$P" 2>/dev/null || true
  fi
  rm -f "$PID_FILE"
  /system/bin/sh "$MODDIR/watcher.sh" --clear
  print_status
}

case "${1:-status}" in
  start) do_start ;;
  stop) do_stop ;;
  reload)
    /system/bin/sh "$MODDIR/watcher.sh" --reload
    print_status
    ;;
  toggle)
    if is_running >/dev/null 2>&1 && [ ! -e "$PAUSE_FILE" ]; then
      do_stop
    else
      do_start
    fi
    ;;
  status) print_status ;;
  log) tail -n 30 "$LOG_FILE" 2>/dev/null || echo "(Chưa có log)" ;;
  *) echo "Usage: $0 {start|stop|reload|toggle|status|log}"; exit 1 ;;
esac
