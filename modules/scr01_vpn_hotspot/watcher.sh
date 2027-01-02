#!/system/bin/sh
MODDIR=${0%/*}
PID_FILE="/dev/scr01_vpn_hotspot.pid"
PAUSE_FILE="/dev/scr01_vpn_hotspot.paused"
LOG_FILE="/dev/scr01_vpn_hotspot.log"
CONF_FILE="/data/adb/scr01_vpn_hotspot.conf"
MANAGED_FILE="/dev/.scr01_vpn_hs_ifaces"
VPN_IF_FILE="/dev/.scr01_vpn_hs_vpn_if"
MSS_FILE="/dev/.scr01_vpn_hs_mss"
BOOST_FILE="/dev/.scr01_vpn_hs_boosted"
LOCK_DIR="/dev/.scr01_vpn_hs.lock"
VPN_HS_ACTIVE_MARK="/dev/.scr01_vpn_hotspot_active"
DOH_ACTIVE_MARK="/dev/.scr01_doh_active"
IPT="iptables -w 2"
IP6T="ip6tables -w 2"
FALLBACK_TBL=5120
LOCK_HELD=0

log_msg() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG_FILE"
  if [ "$(wc -l < "$LOG_FILE" 2>/dev/null || echo 0)" -gt 200 ]; then
    tail -n 100 "$LOG_FILE" > "${LOG_FILE}.tmp" && mv -f "${LOG_FILE}.tmp" "$LOG_FILE"
  fi
}

acquire_lock() {
  tries=0
  missing_pid=0
  while ! mkdir "$LOCK_DIR" 2>/dev/null; do
    tries=$((tries + 1))
    if [ "$tries" -ge 25 ]; then
      return 1
    fi
    if [ -f "$LOCK_DIR/pid" ]; then
      missing_pid=0
      LPID="$(cat "$LOCK_DIR/pid" 2>/dev/null | tr -d '[:space:]')"
      if [ -n "$LPID" ] && [ ! -d "/proc/$LPID" ]; then
        rm -rf "$LOCK_DIR" 2>/dev/null || true
        continue
      fi
    else
      missing_pid=$((missing_pid + 1))
      if [ "$missing_pid" -ge 5 ]; then
        rm -rf "$LOCK_DIR" 2>/dev/null || true
        missing_pid=0
        continue
      fi
    fi
    sleep 0.2
  done
  echo "$$" > "$LOCK_DIR/pid" 2>/dev/null || true
  LOCK_HELD=1
  return 0
}

release_lock() {
  if [ "$LOCK_HELD" -eq 1 ]; then
    rm -rf "$LOCK_DIR" 2>/dev/null || true
    LOCK_HELD=0
  fi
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

refresh_net_cache() {
  IPV4_CACHE="$(ip -4 -o addr show 2>/dev/null)"
  LOCAL_NET_CACHE="$(ip route show table local_network 2>/dev/null)"
}

has_ipv4() {
  echo "$IPV4_CACHE" | awk -v ifn="$1" '$2 == ifn && $3 == "inet" { found = 1; exit } END { exit !found }'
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

append_word() {
  if [ -z "$1" ]; then
    echo "$2"
  else
    echo "$1 $2"
  fi
}

append_unique() {
  for _w in $1; do
    [ "$_w" = "$2" ] && { echo "$1"; return 0; }
  done
  append_word "$1" "$2"
}

is_excluded_iface() {
  case "$1" in
    epdg*|rmnet*|sit*|ip_vti*|ip6_vti*|ip6tnl*|dummy*|ifb*|ccmni*|lo|swlan*|wlan*|p2p*|eth*|rndis*|usb*) return 0 ;;
    *) return 1 ;;
  esac
}

discover_vpn() {
  VPN_CANDIDATES=""
  VPN_IFACE=""
  VPN_TABLE=""
  VPN_FALLBACK_TBL=0
  VPN_MTU=1400
  TCP_MSS=1360

  # Pass 1: Android VpnService tun* with native netd routing table
  for p in /sys/class/net/tun*; do
    [ -e "$p" ] || continue
    vif="${p##*/}"
    case "$vif" in
      tun[0-9]*)
        if is_excluded_iface "$vif"; then continue; fi
        if has_ipv4 "$vif" && has_native_table "$vif"; then
          VPN_CANDIDATES="$(append_unique "$VPN_CANDIDATES" "$vif")"
        fi
        ;;
    esac
  done

  # Pass 2: remaining tun* with IPv4
  for p in /sys/class/net/tun*; do
    [ -e "$p" ] || continue
    vif="${p##*/}"
    case "$vif" in
      tun[0-9]*)
        if is_excluded_iface "$vif"; then continue; fi
        if has_ipv4 "$vif"; then
          VPN_CANDIDATES="$(append_unique "$VPN_CANDIDATES" "$vif")"
        fi
        ;;
    esac
  done

  # Pass 3: wg*, tailscale*, ppp*, ipsec*, zt* with IPv4 (strict allowlist)
  for pat in '/sys/class/net/wg*' '/sys/class/net/tailscale*' '/sys/class/net/ppp*' '/sys/class/net/ipsec*' '/sys/class/net/zt*'; do
    for p in $pat; do
      [ -e "$p" ] || continue
      vif="${p##*/}"
      if is_excluded_iface "$vif"; then continue; fi
      case "$vif" in
        wg[0-9]*|tailscale[0-9]*|ppp[0-9]*|ipsec[0-9]*|zt[a-z0-9]*)
          case "$vif" in
            *[!a-z0-9]*) continue ;;
          esac
          if has_ipv4 "$vif"; then
            VPN_CANDIDATES="$(append_unique "$VPN_CANDIDATES" "$vif")"
          fi
          ;;
      esac
    done
  done

  if [ "$VPN_PREF" = "auto" ]; then
    for vif in $VPN_CANDIDATES; do
      VPN_IFACE="$vif"
      break
    done
  else
    for vif in $VPN_CANDIDATES; do
      if [ "$vif" = "$VPN_PREF" ]; then
        VPN_IFACE="$vif"
        break
      fi
    done
  fi

  if [ -n "$VPN_IFACE" ]; then
    if has_native_table "$VPN_IFACE"; then
      VPN_TABLE="$VPN_IFACE"
      VPN_FALLBACK_TBL=0
    else
      VPN_TABLE="$FALLBACK_TBL"
      VPN_FALLBACK_TBL=1
    fi

    RAW_MTU="$(cat "/sys/class/net/$VPN_IFACE/mtu" 2>/dev/null | tr -d '[:space:]')"
    case "$RAW_MTU" in
      ''|*[!0-9]*) VPN_MTU=1400 ;;
      *) VPN_MTU="$RAW_MTU" ;;
    esac
    TCP_MSS=$((VPN_MTU - 40))
    [ "$TCP_MSS" -lt 1200 ] && TCP_MSS=1200
    [ "$TCP_MSS" -gt 1360 ] && TCP_MSS=1360
  fi
}

discover_targets() {
  ACTIVE_IFACES=""
  WAN_ETH_IFACES=""

  # Wi-Fi Hotspot (swlan0)
  if [ "$SHARE_WIFI" = "1" ] && [ -e /sys/class/net/swlan0 ] && has_ipv4 swlan0; then
    ACTIVE_IFACES="$(append_word "$ACTIVE_IFACES" "swlan0")"
  fi

  # Ethernet Tethering (eth*) — only route interfaces inside Android local_network
  for p in /sys/class/net/eth*; do
    [ -e "$p" ] || continue
    iface="${p##*/}"
    case "$iface" in
      eth[0-9]*)
        if has_ipv4 "$iface"; then
          if is_in_local_network "$iface"; then
            if [ "$SHARE_ETH" = "1" ]; then
              ACTIVE_IFACES="$(append_word "$ACTIVE_IFACES" "$iface")"
            fi
          else
            WAN_ETH_IFACES="$(append_word "$WAN_ETH_IFACES" "$iface")"
          fi
        fi
        ;;
    esac
  done

  # USB Tethering (rndis*, usb*) — only route interfaces inside Android local_network
  for p in /sys/class/net/rndis* /sys/class/net/usb*; do
    [ -e "$p" ] || continue
    iface="${p##*/}"
    case "$iface" in
      rndis[0-9]*|usb[0-9]*)
        if has_ipv4 "$iface" && is_in_local_network "$iface"; then
          if [ "$SHARE_USB" = "1" ]; then
            ACTIVE_IFACES="$(append_word "$ACTIVE_IFACES" "$iface")"
          fi
        fi
        ;;
    esac
  done
}

restore_iface_defaults() {
  rif="$1"
  [ -n "$rif" ] || return 0
  if [ -e "/proc/sys/net/ipv6/conf/$rif/disable_ipv6" ]; then
    echo 0 > "/proc/sys/net/ipv6/conf/$rif/disable_ipv6" 2>/dev/null || true
  fi
  if [ "$rif" = "swlan0" ]; then
    ip link set dev swlan0 txqueuelen 1000 2>/dev/null || true
  fi
}

clear_ip_rules() {
  for pref in 5010 5020 5105 5110 5120; do
    c=0
    while [ "$c" -lt 16 ] && ip rule del pref "$pref" 2>/dev/null; do
      c=$((c + 1))
    done
  done
}

clear_rules() {
  clear_ip_rules
  ip route flush table "$FALLBACK_TBL" 2>/dev/null || true
  ip route flush cache 2>/dev/null || true

  $IPT -t nat -D POSTROUTING -j VPN_HS_NAT 2>/dev/null || true
  $IPT -t nat -F VPN_HS_NAT 2>/dev/null || true
  $IPT -t nat -X VPN_HS_NAT 2>/dev/null || true

  $IPT -t nat -D PREROUTING -j VPN_HS_DNS 2>/dev/null || true
  $IPT -t nat -F VPN_HS_DNS 2>/dev/null || true
  $IPT -t nat -X VPN_HS_DNS 2>/dev/null || true

  $IPT -D FORWARD -j VPN_HS_FWD 2>/dev/null || true
  $IPT -F VPN_HS_FWD 2>/dev/null || true
  $IPT -X VPN_HS_FWD 2>/dev/null || true

  $IPT -t mangle -D FORWARD -j VPN_HS_MSS 2>/dev/null || true
  $IPT -t mangle -F VPN_HS_MSS 2>/dev/null || true
  $IPT -t mangle -X VPN_HS_MSS 2>/dev/null || true

  $IP6T -D FORWARD -j VPN_HS_FWD6 2>/dev/null || true
  $IP6T -F VPN_HS_FWD6 2>/dev/null || true
  $IP6T -X VPN_HS_FWD6 2>/dev/null || true

  if [ -f "$MANAGED_FILE" ]; then
    for old_if in $(cat "$MANAGED_FILE" 2>/dev/null); do
      restore_iface_defaults "$old_if"
    done
  fi
  restore_iface_defaults "swlan0"
  rm -f "$MANAGED_FILE" "$VPN_IF_FILE" "$MSS_FILE" "$BOOST_FILE" "$VPN_HS_ACTIVE_MARK" 2>/dev/null || true

  if [ ! -e "$DOH_ACTIVE_MARK" ]; then
    if [ "$(settings get global tether_offload_disabled 2>/dev/null | tr -d '\r\n')" = "1" ]; then
      settings put global tether_offload_disabled 0 >/dev/null 2>&1 || true
    fi
  fi
}

apply_sysctls() {
  echo 1 > /proc/sys/net/ipv4/ip_forward 2>/dev/null || true
  echo cubic > /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null || true
  echo 0 > /proc/sys/net/ipv4/tcp_slow_start_after_idle 2>/dev/null || true
  echo 3 > /proc/sys/net/ipv4/tcp_fastopen 2>/dev/null || true
  echo 1 > /proc/sys/net/ipv4/tcp_mtu_probing 2>/dev/null || true
  echo 16384 > /proc/sys/net/ipv4/tcp_notsent_lowat 2>/dev/null || true
  echo 60 > /proc/sys/net/ipv4/tcp_keepalive_time 2>/dev/null || true
  echo 10 > /proc/sys/net/ipv4/tcp_keepalive_intvl 2>/dev/null || true
  echo 6 > /proc/sys/net/ipv4/tcp_keepalive_probes 2>/dev/null || true
  echo 2000 > /proc/sys/net/core/netdev_max_backlog 2>/dev/null || true
  echo 4194304 > /proc/sys/net/core/rmem_max 2>/dev/null || true
  echo 4194304 > /proc/sys/net/core/wmem_max 2>/dev/null || true
  echo "4096 131072 4194304" > /proc/sys/net/ipv4/tcp_rmem 2>/dev/null || true
  echo "4096 131072 4194304" > /proc/sys/net/ipv4/tcp_wmem 2>/dev/null || true
  echo 65536 > /proc/sys/net/netfilter/nf_conntrack_max 2>/dev/null || true
  echo 60 > /proc/sys/net/netfilter/nf_conntrack_udp_timeout 2>/dev/null || true
  echo 180 > /proc/sys/net/netfilter/nf_conntrack_udp_timeout_stream 2>/dev/null || true
}

boost_vpn_app() {
  if [ "$VPN_BOOST" != "1" ]; then
    rm -f "$BOOST_FILE" 2>/dev/null || true
    return 0
  fi

  TUN_PIDS="$(ls -l /proc/[0-9]*/fd 2>/dev/null | awk '
    /^\/proc\/[0-9]+\/fd:/ { sub(/^\/proc\//,""); sub(/\/fd:.*/,""); cur=$0; next }
    /-> \/dev\/(net\/)?tun$/ { if (cur != "" && !seen[cur]++) print cur }
  ')"
  CORE_PIDS="$(pidof org.nekovpn.v2ray hev-socks5-tunnel libhev-socks5-tunnel.so xray sing-box mihomo wireguard-go openvpn tailscaled pppd charon 2>/dev/null || true)"

  CAND_PIDS=""
  for p in $TUN_PIDS $CORE_PIDS; do
    case "$p" in
      ''|*[!0-9]*) continue ;;
    esac
    CAND_PIDS="$(append_unique "$CAND_PIDS" "$p")"
    PP="$(awk '/^PPid:/{print $2; exit}' "/proc/$p/status" 2>/dev/null | tr -d '[:space:]')"
    case "$PP" in
      ''|*[!0-9]*|0|1) ;;
      *) CAND_PIDS="$(append_unique "$CAND_PIDS" "$PP")" ;;
    esac
  done

  BOOST_COUNT=0
  BOOST_LABEL=""
  BOOST_FALLBACK_LABEL=""
  for p in $CAND_PIDS; do
    [ -r "/proc/$p/status" ] || continue
    P_UID="$(awk '/^Uid:/{print $2; exit}' "/proc/$p/status" 2>/dev/null | tr -d '[:space:]')"
    case "$P_UID" in
      ''|*[!0-9]*) continue ;;
      1000|1001|1002) continue ;;
    esac
    COMM="$(cat "/proc/$p/comm" 2>/dev/null | tr -d '\r\n')"
    CMD0="$(tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null | awk '{print $1}')"
    PROC_NAME="${CMD0:-$COMM}"
    BASE_NAME="${PROC_NAME##*/}"

    # Hard denylist — never touch Android system, telephony, UI or SCR01 companion apps
    case "$PROC_NAME" in
      *system_server*|*netd*|*surfaceflinger*|*adbd*|*zygote*|*com.android.systemui*|*com.samsung.android.*|*com.scr01.utilities*|*com.scr01.nettool*|*watcher.sh*) continue ;;
    esac
    case "$BASE_NAME" in
      init|sh|bash|toybox|busybox|system_server|netd|surfaceflinger|adbd|zygote|zygote64|watchdog*) continue ;;
    esac

    IS_CORE=0
    case "$BASE_NAME" in
      *hev-socks5-tunnel*|*xray*|*sing-box*|*mihomo*|*wireguard-go*|*openvpn*|*tailscaled*|*pppd*|*charon*) IS_CORE=1 ;;
    esac
    case "$PROC_NAME" in
      *hev-socks5-tunnel*|*xray*|*sing-box*|*mihomo*|*wireguard-go*|*openvpn*|*tailscaled*|*pppd*|*charon*) IS_CORE=1 ;;
    esac

    if [ "$P_UID" -ge 10000 ] || [ "$IS_CORE" -eq 1 ]; then
      CUR_OOM="$(cat "/proc/$p/oom_score_adj" 2>/dev/null | tr -d '[:space:]')"
      if [ "$CUR_OOM" != "-900" ]; then
        echo -900 > "/proc/$p/oom_score_adj" 2>/dev/null || true
      fi
      renice -n -5 -p "$p" >/dev/null 2>&1 || renice -5 "$p" >/dev/null 2>&1 || true
      BOOST_COUNT=$((BOOST_COUNT + 1))
      if [ -z "$BOOST_LABEL" ]; then
        case "$BASE_NAME" in
          *.*) BOOST_LABEL="$BASE_NAME" ;;
          *) [ -z "$BOOST_FALLBACK_LABEL" ] && BOOST_FALLBACK_LABEL="$BASE_NAME" ;;
        esac
      fi
    fi
  done

  if [ "$BOOST_COUNT" -gt 0 ]; then
    FINAL_LBL="${BOOST_LABEL:-${BOOST_FALLBACK_LABEL:-vpn}}"
    echo "${FINAL_LBL} (${BOOST_COUNT})" > "$BOOST_FILE" 2>/dev/null || true
  else
    rm -f "$BOOST_FILE" 2>/dev/null || true
  fi
}

apply_rules() {
  apply_sysctls
  if [ "$(settings get global tether_offload_disabled 2>/dev/null | tr -d '\r\n')" != "1" ]; then
    settings put global tether_offload_disabled 1 >/dev/null 2>&1 || true
  fi
  touch "$VPN_HS_ACTIVE_MARK" 2>/dev/null || true
  echo 1 > /proc/sys/net/ipv4/ip_forward 2>/dev/null || true
  echo 2 > /proc/sys/net/ipv4/conf/all/rp_filter 2>/dev/null || true
  echo 2 > /proc/sys/net/ipv4/conf/default/rp_filter 2>/dev/null || true
  if [ -e "/proc/sys/net/ipv4/conf/$VPN_IFACE/rp_filter" ]; then
    echo 0 > "/proc/sys/net/ipv4/conf/$VPN_IFACE/rp_filter" 2>/dev/null || true
  fi
  ip link set dev "$VPN_IFACE" txqueuelen 300 2>/dev/null || true
  for q in /sys/class/net/"$VPN_IFACE"/queues/rx-*/rps_cpus; do
    [ -e "$q" ] && echo 3f > "$q" 2>/dev/null || true
  done

  # Restore any previously managed interface that is no longer active
  if [ -f "$MANAGED_FILE" ]; then
    for old_if in $(cat "$MANAGED_FILE" 2>/dev/null); do
      still_active=0
      for cur_if in $ACTIVE_IFACES; do
        if [ "$cur_if" = "$old_if" ]; then
          still_active=1
          break
        fi
      done
      if [ "$still_active" -eq 0 ]; then
        restore_iface_defaults "$old_if"
      fi
    done
  fi

  # Maintain fallback numeric routing table 5120 for non-rt_tables VPNs (wg0, tailscale0, etc.)
  ip route flush table "$FALLBACK_TBL" 2>/dev/null || true
  if [ "$VPN_FALLBACK_TBL" -eq 1 ]; then
    ip route replace default dev "$VPN_IFACE" table "$FALLBACK_TBL" 2>/dev/null || true
  fi

  clear_ip_rules
  ip rule add iif lo lookup local_network pref 5105 2>/dev/null || true

  for iface in $ACTIVE_IFACES; do
    if [ -e "/proc/sys/net/ipv4/conf/$iface/rp_filter" ]; then
      echo 2 > "/proc/sys/net/ipv4/conf/$iface/rp_filter" 2>/dev/null || true
    fi
    if [ -e "/proc/sys/net/ipv6/conf/$iface/disable_ipv6" ]; then
      echo 1 > "/proc/sys/net/ipv6/conf/$iface/disable_ipv6" 2>/dev/null || true
    fi
    # Lower txqueuelen only for swlan0 (Wi-Fi); keep Gigabit LAN / USB at default 1000
    if [ "$iface" = "swlan0" ]; then
      ip link set dev swlan0 txqueuelen 500 2>/dev/null || true
    fi
    for q in /sys/class/net/"$iface"/queues/rx-*/rps_cpus; do
      [ -e "$q" ] && echo 3f > "$q" 2>/dev/null || true
    done
    ip rule add iif "$iface" lookup local_network pref 5110 2>/dev/null || true
    ip rule add iif "$iface" lookup "$VPN_TABLE" pref 5120 2>/dev/null || true
  done
  ip route flush cache 2>/dev/null || true

  $IPT -t nat -D POSTROUTING -j VPN_HS_NAT 2>/dev/null || true
  $IPT -t nat -N VPN_HS_NAT 2>/dev/null || true
  $IPT -t nat -F VPN_HS_NAT
  $IPT -t nat -A VPN_HS_NAT -o "$VPN_IFACE" -j MASQUERADE
  $IPT -t nat -I POSTROUTING 1 -j VPN_HS_NAT

  $IPT -t nat -D PREROUTING -j VPN_HS_DNS 2>/dev/null || true
  $IPT -t nat -F VPN_HS_DNS 2>/dev/null || true
  $IPT -t nat -X VPN_HS_DNS 2>/dev/null || true

  $IPT -D FORWARD -j VPN_HS_FWD 2>/dev/null || true
  $IPT -N VPN_HS_FWD 2>/dev/null || true
  $IPT -F VPN_HS_FWD
  for iface in $ACTIVE_IFACES; do
    $IPT -A VPN_HS_FWD -i "$iface" -p udp --dport 443 -j REJECT --reject-with icmp-port-unreachable
    if ! $IPT -A VPN_HS_FWD -i "$VPN_IFACE" -o "$iface" -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT 2>/dev/null; then
      $IPT -A VPN_HS_FWD -i "$VPN_IFACE" -o "$iface" -m state --state RELATED,ESTABLISHED -j ACCEPT
    fi
    $IPT -A VPN_HS_FWD -i "$iface" -o "$VPN_IFACE" -j ACCEPT
    $IPT -A VPN_HS_FWD -i "$iface" -o rmnet0 -j REJECT
  done
  $IPT -I FORWARD 1 -j VPN_HS_FWD

  # Keep SCR01_DOH_FWD (DoT 853 block) above VPN_HS_FWD when DoH AdBlock is active
  if $IPT -C FORWARD -j SCR01_DOH_FWD 2>/dev/null; then
    c=0
    while [ "$c" -lt 8 ] && $IPT -D FORWARD -j SCR01_DOH_FWD 2>/dev/null; do
      c=$((c + 1))
    done
    $IPT -I FORWARD 1 -j SCR01_DOH_FWD 2>/dev/null || true
  fi

  $IPT -t mangle -D FORWARD -j VPN_HS_MSS 2>/dev/null || true
  $IPT -t mangle -N VPN_HS_MSS 2>/dev/null || true
  $IPT -t mangle -F VPN_HS_MSS
  $IPT -t mangle -A VPN_HS_MSS -o "$VPN_IFACE" -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss "$TCP_MSS"
  $IPT -t mangle -A VPN_HS_MSS -i "$VPN_IFACE" -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss "$TCP_MSS"
  $IPT -t mangle -I FORWARD 1 -j VPN_HS_MSS

  $IP6T -D FORWARD -j VPN_HS_FWD6 2>/dev/null || true
  $IP6T -N VPN_HS_FWD6 2>/dev/null || true
  $IP6T -F VPN_HS_FWD6
  for iface in $ACTIVE_IFACES; do
    $IP6T -A VPN_HS_FWD6 -i "$iface" -j REJECT --reject-with icmp6-no-route
  done
  $IP6T -I FORWARD 1 -j VPN_HS_FWD6

  echo "$ACTIVE_IFACES" > "$MANAGED_FILE" 2>/dev/null || true
  echo "$VPN_IFACE" > "$VPN_IF_FILE" 2>/dev/null || true
  echo "$TCP_MSS" > "$MSS_FILE" 2>/dev/null || true
  boost_vpn_app
}

if [ "${1:-}" = "--clear" ]; then
  trap 'release_lock' EXIT INT TERM
  if acquire_lock; then
    clear_rules
    release_lock
    log_msg "rules cleared"
  else
    log_msg "clear skipped: lock busy"
    exit 1
  fi
  exit 0
fi

if [ "${1:-}" = "--reload" ]; then
  trap 'release_lock' EXIT INT TERM
  if acquire_lock; then
    load_config
    refresh_net_cache
    discover_vpn
    discover_targets
    if [ -n "$VPN_IFACE" ] && [ -n "$ACTIVE_IFACES" ]; then
      apply_rules
      log_msg "manual reload applied ([$ACTIVE_IFACES]->$VPN_IFACE tbl=$VPN_TABLE mtu=$VPN_MTU mss=$TCP_MSS)"
    else
      clear_rules
      log_msg "manual reload cleared (vpn or active ifaces down; pref=$VPN_PREF)"
    fi
    release_lock
  else
    log_msg "reload skipped: lock busy"
    exit 1
  fi
  exit 0
fi

if [ "${1:-}" != "--daemon" ]; then
  if [ -e "$MODDIR/paused" ]; then
    touch "$PAUSE_FILE" 2>/dev/null || true
    rm -f "$MODDIR/paused" 2>/dev/null || true
  fi
  if [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ] || [ -e "$PAUSE_FILE" ]; then
    if acquire_lock; then
      clear_rules
      release_lock
    fi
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
trap 'release_lock; exit 0' INT TERM HUP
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

refresh_net_cache
VPN_PREF="auto"
discover_vpn
if [ -z "$VPN_IFACE" ] && [ ! -e "$DOH_ACTIVE_MARK" ]; then
  if [ "$(settings get global tether_offload_disabled 2>/dev/null | tr -d '\r\n')" = "1" ]; then
    settings put global tether_offload_disabled 0 >/dev/null 2>&1 || true
    log_msg "restored tether_offload_disabled=0 (no active VPN/DoH)"
  fi
fi
log_msg "watcher started pid=$$ (v1.1.0 universal-vpn multi-iface)"

LAST_STATE=""
LAST_WAN_ETH=""
APPLIED=0
BOOST_TICK=0
while true; do
  if [ -e "$PAUSE_FILE" ]; then
    if acquire_lock; then
      clear_rules
      release_lock
    fi
    rm -f "$PID_FILE"
    log_msg "stopped by pause flag ($PAUSE_FILE); rules cleared"
    exit 0
  fi

  load_config
  refresh_net_cache
  discover_vpn
  discover_targets

  if [ "$WAN_ETH_IFACES" != "$LAST_WAN_ETH" ]; then
    if [ -n "$WAN_ETH_IFACES" ]; then
      log_msg "skip $WAN_ETH_IFACES: not in local_network (WAN/upstream mode)"
    fi
    LAST_WAN_ETH="$WAN_ETH_IFACES"
  fi

  if [ -n "$VPN_IFACE" ] && [ -n "$ACTIVE_IFACES" ]; then
    VPN_IDX="$(cat "/sys/class/net/$VPN_IFACE/ifindex" 2>/dev/null)"
    CUR_STATE="${VPN_IFACE}:${VPN_IDX}:${VPN_TABLE}:${TCP_MSS}|cfg:${SHARE_WIFI}${SHARE_ETH}${SHARE_USB}:${VPN_PREF}:${VPN_BOOST}"
    for iface in $ACTIVE_IFACES; do
      IDX="$(cat /sys/class/net/"$iface"/ifindex 2>/dev/null)"
      CUR_STATE="${CUR_STATE}|${iface}:${IDX}"
    done

    RULES_LIST="$(ip rule list 2>/dev/null)"
    HAS_5105=0
    echo "$RULES_LIST" | grep -q "^5105:" && HAS_5105=1
    HAS_FWD=0
    $IPT -C FORWARD -j VPN_HS_FWD 2>/dev/null && HAS_FWD=1
    DRIFT=0
    if [ "$VPN_FALLBACK_TBL" -eq 1 ]; then
      if ! ip route show table "$FALLBACK_TBL" 2>/dev/null | grep -Eq "dev ${VPN_IFACE}([[:space:]]|$)"; then
        DRIFT=1
      fi
    fi
    if [ "$DRIFT" -eq 0 ]; then
      for iface in $ACTIVE_IFACES; do
        if ! echo "$RULES_LIST" | grep -Eq "^5120:[[:space:]].*iif ${iface}([[:space:]]|$).*lookup ${VPN_TABLE}([[:space:]]|$)"; then
          DRIFT=1
          break
        fi
        if [ -e "/proc/sys/net/ipv6/conf/$iface/disable_ipv6" ]; then
          if [ "$(cat /proc/sys/net/ipv6/conf/"$iface"/disable_ipv6 2>/dev/null)" != "1" ]; then
            DRIFT=1
            break
          fi
        fi
      done
    fi

    if [ "$APPLIED" -eq 0 ] || [ "$CUR_STATE" != "$LAST_STATE" ] || [ "$HAS_5105" -eq 0 ] || [ "$HAS_FWD" -eq 0 ] || [ "$DRIFT" -eq 1 ]; then
      if acquire_lock; then
        apply_rules
        release_lock
        APPLIED=1
        LAST_STATE="$CUR_STATE"
        BOOST_TICK=0
        log_msg "applied [$ACTIVE_IFACES]->$VPN_IFACE (tbl=$VPN_TABLE mtu=$VPN_MTU mss=$TCP_MSS state=$CUR_STATE has5105=$HAS_5105 hasFwd=$HAS_FWD drift=$DRIFT)"
      fi
    else
      BOOST_TICK=$((BOOST_TICK + 1))
      if [ "$BOOST_TICK" -ge 6 ]; then
        if [ "$VPN_BOOST" = "1" ]; then
          boost_vpn_app
        else
          rm -f "$BOOST_FILE" 2>/dev/null || true
        fi
        BOOST_TICK=0
      fi
    fi
  else
    if [ "$APPLIED" -eq 1 ] || [ -f "$MANAGED_FILE" ]; then
      if acquire_lock; then
        clear_rules
        release_lock
        APPLIED=0
        LAST_STATE=""
        BOOST_TICK=0
        log_msg "VPN or active targets down; cleared VPN_HS rules"
      fi
    fi
  fi

  if [ "$APPLIED" -eq 1 ]; then
    sleep 5
  else
    sleep 10
  fi
done
