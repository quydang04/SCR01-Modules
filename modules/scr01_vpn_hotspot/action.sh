#!/system/bin/sh
MODDIR=${0%/*}
echo "=== SCR01 VPN Hotspot ==="
OUT="$(/system/bin/sh "$MODDIR/ctl.sh" toggle)"
echo "$OUT"
echo ""
if echo "$OUT" | grep -q "^ACTIVE=1"; then
  IFACES="$(echo "$OUT" | awk -F= '/^ACTIVE_IFACES=/{print $2; exit}')"
  VPN_IF="$(echo "$OUT" | awk -F= '/^VPN_IFACE=/{print $2; exit}')"
  if [ -n "$IFACES" ] && [ "$IFACES" != "none" ] && [ -n "$VPN_IF" ] && [ "$VPN_IF" != "none" ]; then
    echo "Status: ENABLED ($IFACES -> $VPN_IF)"
  else
    echo "Status: ENABLED (waiting for VPN / tethering interface)"
  fi
else
  echo "Status: DISABLED (restored default routing)"
fi
