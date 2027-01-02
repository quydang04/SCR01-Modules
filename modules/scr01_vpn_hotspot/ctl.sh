#!/system/bin/sh
MODDIR=${0%/*}
PID_FILE="/dev/scr01_vpn_hotspot.pid"
PAUSE_FILE="/dev/scr01_vpn_hotspot.paused"
LOG_FILE="/dev/scr01_vpn_hotspot.log"
CONF_FILE="/data/adb/scr01_vpn_hotspot.conf"
VPN_IF_FILE="/dev/.scr01_vpn_hs_vpn_if"
MSS_FILE="/dev/.scr01_vpn_hs_mss"
BOOST_FILE="/dev/.scr01_vpn_hs_boosted"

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

is_valid_vpn_pref() {
  case "$1" in
    auto) return 0 ;;
    tun[0-9]*|wg[0-9]*|tailscale[0-9]*|ppp[0-9]*|ipsec[0-9]*|zt[a-z0-9]*)
      case "$1" in
        *[!a-z0-9]*) return 1 ;;
        *) return 0 ;;
      esac
      ;;
    *) return 1 ;;
  esac
}

load_config() {
  SHARE_WIFI=1
  SHARE_ETH=1
  SHARE_USB=1
  VPN_PREF="auto"
  VPN_BOOST=1
  [ -f "$CONF_FILE" ] || return 0
  V="$(awk -F= '/^SHARE_WIFI=/{print $2; exit}' "$CONF_FILE" 2>/dev/null | tr -d '\r\n[:space:]')"
  [ "$V" = "0" ] || [ "$V" = "1" ] && SHARE_WIFI="$V"
  V="$(awk -F= '/^SHARE_ETH=/{print $2; exit}' "$CONF_FILE" 2>/dev/null | tr -d '\r\n[:space:]')"
  [ "$V" = "0" ] || [ "$V" = "1" ] && SHARE_ETH="$V"
  V="$(awk -F= '/^SHARE_USB=/{print $2; exit}' "$CONF_FILE" 2>/dev/null | tr -d '\r\n[:space:]')"
  [ "$V" = "0" ] || [ "$V" = "1" ] && SHARE_USB="$V"
  V="$(awk -F= '/^VPN_BOOST=/{print $2; exit}' "$CONF_FILE" 2>/dev/null | tr -d '\r\n[:space:]')"
  [ "$V" = "0" ] || [ "$V" = "1" ] && VPN_BOOST="$V"
  V="$(awk -F= '/^VPN_PREF=/{print $2; exit}' "$CONF_FILE" 2>/dev/null | tr -d '\r\n[:space:]')"
  if [ -n "$V" ] && is_valid_vpn_pref "$V"; then
    VPN_PREF="$V"
  fi
}

save_config() {
  TMP="${CONF_FILE}.tmp"
  {
    echo "SHARE_WIFI=$SHARE_WIFI"
    echo "SHARE_ETH=$SHARE_ETH"
    echo "SHARE_USB=$SHARE_USB"
    echo "VPN_PREF=$VPN_PREF"
    echo "VPN_BOOST=$VPN_BOOST"
  } > "$TMP" && mv -f "$TMP" "$CONF_FILE" && chmod 0644 "$CONF_FILE"
}

get_ip() {
  echo "$IPV4_CACHE" | awk -v ifn="$1" '$2 == ifn && $3 == "inet" { print $4; exit }'
}

is_in_local_network() {
  echo "$LOCAL_NET_CACHE" | awk -v ifn="$1" '{
    for (i = 1; i <= NF; i++) {
      if ($i == "dev" && $(i + 1) == ifn) { found = 1; exit }
    }
  } END { exit !found }'
}

has_native_table() {
  ip route show table "$1" 2>/dev/null | awk -v ifn="$1" '{
    for (i = 1; i <= NF; i++) {
      if ($i == "dev" && $(i + 1) == ifn) { found = 1; exit }
    }
  } END { exit !found }'
}

append_csv() {
  if [ -z "$1" ]; then
    echo "$2"
  else
    echo "$1,$2"
  fi
}

append_unique_csv() {
  OLD_IFS="$IFS"
  IFS=','
  for _w in $1; do
    if [ "$_w" = "$2" ]; then
      IFS="$OLD_IFS"
      echo "$1"
      return 0
    fi
  done
  IFS="$OLD_IFS"
  append_csv "$1" "$2"
}

is_routed() {
  echo "$RULES_LIST" | grep -Eq "^5120:[[:space:]].*iif ${1}([[:space:]]|$)"
}

discover_vpn_candidates() {
  VPN_CAND_CSV=""
  for p in /sys/class/net/tun*; do
    [ -e "$p" ] || continue
    vif="${p##*/}"
    case "$vif" in
      tun[0-9]*)
        if [ -n "$(get_ip "$vif")" ] && has_native_table "$vif"; then
          VPN_CAND_CSV="$(append_unique_csv "$VPN_CAND_CSV" "$vif")"
        fi
        ;;
    esac
  done
  for p in /sys/class/net/tun*; do
    [ -e "$p" ] || continue
    vif="${p##*/}"
    case "$vif" in
      tun[0-9]*)
        if [ -n "$(get_ip "$vif")" ]; then
          VPN_CAND_CSV="$(append_unique_csv "$VPN_CAND_CSV" "$vif")"
        fi
        ;;
    esac
  done
  for pat in '/sys/class/net/wg*' '/sys/class/net/tailscale*' '/sys/class/net/ppp*' '/sys/class/net/ipsec*' '/sys/class/net/zt*'; do
    for p in $pat; do
      [ -e "$p" ] || continue
      vif="${p##*/}"
      case "$vif" in
        wg[0-9]*|tailscale[0-9]*|ppp[0-9]*|ipsec[0-9]*|zt[a-z0-9]*)
          case "$vif" in
            *[!a-z0-9]*) continue ;;
          esac
          if [ -n "$(get_ip "$vif")" ]; then
            VPN_CAND_CSV="$(append_unique_csv "$VPN_CAND_CSV" "$vif")"
          fi
          ;;
      esac
    done
  done
}

print_status() {
  load_config
  PID="$(is_running 2>/dev/null || echo '')"
  ACTIVE=0; [ -n "$PID" ] && ACTIVE=1
  PAUSED=0; [ -e "$PAUSE_FILE" ] && PAUSED=1
  DISABLED=0; [ -e "$MODDIR/disable" ] && DISABLED=1
  IPV4_CACHE="$(ip -4 -o addr show 2>/dev/null)"
  LOCAL_NET_CACHE="$(ip route show table local_network 2>/dev/null)"
  RULES_LIST="$(ip rule list 2>/dev/null)"

  discover_vpn_candidates

  VPN_IFACE="$(cat "$VPN_IF_FILE" 2>/dev/null | tr -d '\r\n[:space:]')"
  if [ -n "$VPN_IFACE" ] && [ ! -e "/sys/class/net/$VPN_IFACE" ]; then
    VPN_IFACE=""
  fi
  if [ -z "$VPN_IFACE" ] && [ -n "$VPN_CAND_CSV" ]; then
    if [ "$VPN_PREF" = "auto" ]; then
      VPN_IFACE="${VPN_CAND_CSV%%,*}"
    else
      OLD_IFS="$IFS"; IFS=','
      for _c in $VPN_CAND_CSV; do
        if [ "$_c" = "$VPN_PREF" ]; then VPN_IFACE="$_c"; break; fi
      done
      IFS="$OLD_IFS"
    fi
  fi

  VPN_IP=""
  VPN_MTU="-"
  VPN_TABLE="none"
  if [ -n "$VPN_IFACE" ]; then
    VPN_IP="$(get_ip "$VPN_IFACE")"
    VPN_MTU="$(cat "/sys/class/net/$VPN_IFACE/mtu" 2>/dev/null | tr -d '[:space:]')"
    [ -n "$VPN_MTU" ] || VPN_MTU="-"
    LIVE_TBL="$(echo "$RULES_LIST" | awk '/^5120:/{for(i=1;i<=NF;i++) if($i=="lookup"){print $(i+1); exit}}')"
    if [ -n "$LIVE_TBL" ]; then
      VPN_TABLE="$LIVE_TBL"
    elif has_native_table "$VPN_IFACE"; then
      VPN_TABLE="$VPN_IFACE"
    else
      VPN_TABLE="5120"
    fi
  fi

  # Wi-Fi Hotspot (swlan0)
  WIFI_IP="$(get_ip swlan0)"
  WIFI_ROUTED=0
  if [ -n "$WIFI_IP" ] && is_routed swlan0; then WIFI_ROUTED=1; fi

  # Ethernet (eth*)
  ETH_IFACES=""
  ETH_WAN=""
  ETH_IP=""
  ETH_ROUTED=0
  for p in /sys/class/net/eth*; do
    [ -e "$p" ] || continue
    iface="${p##*/}"
    case "$iface" in
      eth[0-9]*)
        eip="$(get_ip "$iface")"
        [ -n "$eip" ] || continue
        if is_in_local_network "$iface"; then
          ETH_IFACES="$(append_csv "$ETH_IFACES" "$iface")"
          [ -z "$ETH_IP" ] && ETH_IP="$eip"
          is_routed "$iface" && ETH_ROUTED=1
        else
          ETH_WAN="$(append_csv "$ETH_WAN" "$iface")"
        fi
        ;;
    esac
  done

  # USB Tethering (rndis*, usb*)
  USB_IFACES=""
  USB_IP=""
  USB_ROUTED=0
  for p in /sys/class/net/rndis* /sys/class/net/usb*; do
    [ -e "$p" ] || continue
    iface="${p##*/}"
    case "$iface" in
      rndis[0-9]*|usb[0-9]*)
        uip="$(get_ip "$iface")"
        [ -n "$uip" ] || continue
        if is_in_local_network "$iface"; then
          USB_IFACES="$(append_csv "$USB_IFACES" "$iface")"
          [ -z "$USB_IP" ] && USB_IP="$uip"
          is_routed "$iface" && USB_ROUTED=1
        fi
        ;;
    esac
  done

  # Active VPN-routed interfaces from live ip rule pref 5120
  ROUTED_LIST="$(echo "$RULES_LIST" | awk '/^5120:/{for(i=1;i<=NF;i++) if($i=="iif") print $(i+1)}')"
  ACTIVE_IFACES=""
  ROUTE_OK=0
  ROUTE_ALL_OK=1
  IPV6_ALL_OFF=1
  ROUTED_CNT=0
  for iface in $ROUTED_LIST; do
    [ -e "/sys/class/net/$iface" ] || continue
    ACTIVE_IFACES="$(append_csv "$ACTIVE_IFACES" "$iface")"
    ROUTED_CNT=$((ROUTED_CNT + 1))
    iip="$(get_ip "$iface")"
    if [ -n "$VPN_IFACE" ] && [ -n "$VPN_IP" ] && [ -n "$iip" ]; then
      SUB_TEST="${iip%.*}.10"
      if ! ip route get 1.1.1.1 from "$SUB_TEST" iif "$iface" 2>/dev/null | grep -Eq "dev ${VPN_IFACE}([[:space:]]|$)"; then
        ROUTE_ALL_OK=0
      fi
    else
      ROUTE_ALL_OK=0
    fi
    if [ -e "/proc/sys/net/ipv6/conf/$iface/disable_ipv6" ]; then
      [ "$(cat /proc/sys/net/ipv6/conf/"$iface"/disable_ipv6 2>/dev/null)" = "1" ] || IPV6_ALL_OFF=0
    fi
  done
  if [ "$ROUTED_CNT" -gt 0 ] && [ "$ROUTE_ALL_OK" = "1" ]; then
    ROUTE_OK=1
  fi

  if [ "$ROUTED_CNT" -gt 0 ]; then
    IPV6_OFF="$IPV6_ALL_OFF"
  else
    IPV6_OFF="$(cat /proc/sys/net/ipv6/conf/swlan0/disable_ipv6 2>/dev/null || echo '-')"
  fi

  TCP_CC="$(cat /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null || echo '-')"
  TCP_MSS="$(cat "$MSS_FILE" 2>/dev/null | tr -d '\r\n[:space:]')"
  if [ -z "$TCP_MSS" ]; then
    if [ "$VPN_MTU" != "-" ]; then
      case "$VPN_MTU" in
        ''|*[!0-9]*) TCP_MSS=1360 ;;
        *)
          TCP_MSS=$((VPN_MTU - 40))
          [ "$TCP_MSS" -lt 1200 ] && TCP_MSS=1200
          [ "$TCP_MSS" -gt 1360 ] && TCP_MSS=1360
          ;;
      esac
    else
      TCP_MSS=1360
    fi
  fi

  FWD_DUMP="$(iptables -w 2 -L VPN_HS_FWD -n -v -x 2>/dev/null)"
  if [ -n "$VPN_IFACE" ]; then
    TX_BYTES="$(echo "$FWD_DUMP" | awk -v vf="$VPN_IFACE" '$3=="ACCEPT" && $7==vf{s+=$2} END{print s+0}')"
    RX_BYTES="$(echo "$FWD_DUMP" | awk -v vf="$VPN_IFACE" '$3=="ACCEPT" && $6==vf{s+=$2} END{print s+0}')"
  else
    TX_BYTES=0
    RX_BYTES=0
  fi
  QUIC_BLK="$(echo "$FWD_DUMP" | awk '$3=="REJECT" && /udp dpt:443/{s+=$1} END{print s+0}')"
  KILL_BLK="$(echo "$FWD_DUMP" | awk '$3=="REJECT" && $7=="rmnet0"{s+=$1} END{print s+0}')"

  BOOSTED_APPS="$(cat "$BOOST_FILE" 2>/dev/null | tr -d '\r\n')"
  [ -n "$BOOSTED_APPS" ] || BOOSTED_APPS="none"

  echo "ACTIVE=$ACTIVE"
  echo "PID=${PID:-none}"
  echo "PAUSED=$PAUSED"
  echo "DISABLED=$DISABLED"
  echo "VPN_IFACE=${VPN_IFACE:-none}"
  echo "VPN_IP=${VPN_IP:-down}"
  echo "VPN_MTU=$VPN_MTU"
  echo "VPN_TABLE=$VPN_TABLE"
  echo "VPN_PREF=$VPN_PREF"
  echo "VPN_CANDIDATES=${VPN_CAND_CSV:-none}"
  echo "VPN_BOOST=$VPN_BOOST"
  echo "BOOSTED_APPS=$BOOSTED_APPS"
  echo "TUN0_IP=${VPN_IP:-down}"
  echo "SWLAN0_IP=${WIFI_IP:-down}"
  echo "SHARE_WIFI=$SHARE_WIFI"
  echo "SHARE_ETH=$SHARE_ETH"
  echo "SHARE_USB=$SHARE_USB"
  echo "ACTIVE_IFACES=${ACTIVE_IFACES:-none}"
  echo "WIFI_IFACE=swlan0"
  echo "WIFI_IP=${WIFI_IP:-down}"
  echo "WIFI_ROUTED=$WIFI_ROUTED"
  echo "ETH_IFACES=${ETH_IFACES:-none}"
  echo "ETH_IP=${ETH_IP:-down}"
  echo "ETH_ROUTED=$ETH_ROUTED"
  echo "ETH_WAN=${ETH_WAN:-none}"
  echo "USB_IFACES=${USB_IFACES:-none}"
  echo "USB_IP=${USB_IP:-down}"
  echo "USB_ROUTED=$USB_ROUTED"
  echo "ROUTE_OK=$ROUTE_OK"
  echo "IPV6_OFF=$IPV6_OFF"
  echo "TCP_CC=$TCP_CC"
  echo "TCP_MSS=$TCP_MSS"
  echo "TX_BYTES=${TX_BYTES:-0}"
  echo "RX_BYTES=${RX_BYTES:-0}"
  echo "QUIC_BLOCKED=${QUIC_BLK:-0}"
  echo "KILL_BLOCKED=${KILL_BLK:-0}"
}

do_start() {
  rm -f "$MODDIR/paused" "$PAUSE_FILE"
  if [ -e "$MODDIR/disable" ]; then
    echo "Module is disabled in KernelSU Manager."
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

do_set() {
  TARGET="${1:-}"
  VAL="${2:-}"
  load_config
  case "$TARGET" in
    wifi|eth|usb|boost)
      if [ "$VAL" != "0" ] && [ "$VAL" != "1" ]; then
        echo "Usage: $0 set {wifi|eth|usb|boost} {0|1}"
        exit 1
      fi
      case "$TARGET" in
        wifi) SHARE_WIFI="$VAL" ;;
        eth) SHARE_ETH="$VAL" ;;
        usb) SHARE_USB="$VAL" ;;
        boost) VPN_BOOST="$VAL" ;;
      esac
      ;;
    vpn)
      if ! is_valid_vpn_pref "$VAL"; then
        echo "Invalid VPN interface: $VAL (use auto, tun*, wg*, tailscale*, ppp*, ipsec*, zt*)"
        exit 1
      fi
      VPN_PREF="$VAL"
      ;;
    *)
      echo "Usage: $0 set {wifi|eth|usb|boost} {0|1} | set vpn {auto|<iface>}"
      exit 1
      ;;
  esac
  save_config
  if is_running >/dev/null 2>&1 && [ ! -e "$PAUSE_FILE" ]; then
    /system/bin/sh "$MODDIR/watcher.sh" --reload >/dev/null 2>&1 || true
  fi
  print_status
}

case "${1:-status}" in
  start) do_start ;;
  stop) do_stop ;;
  reload)
    /system/bin/sh "$MODDIR/watcher.sh" --reload
    print_status
    ;;
  set) do_set "${2:-}" "${3:-}" ;;
  toggle)
    if is_running >/dev/null 2>&1 && [ ! -e "$PAUSE_FILE" ]; then
      do_stop
    else
      do_start
    fi
    ;;
  status) print_status ;;
  log) tail -n 30 "$LOG_FILE" 2>/dev/null || echo "(No logs yet)" ;;
  *) echo "Usage: $0 {start|stop|reload|set <wifi|eth|usb|boost> <0|1>|set vpn <auto|iface>|toggle|status|log}"; exit 1 ;;
esac
