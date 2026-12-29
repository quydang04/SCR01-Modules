#!/system/bin/sh
MODDIR=${0%/*}
echo "=== SCR01 VPN Hotspot ==="
OUT="$(/system/bin/sh "$MODDIR/ctl.sh" toggle)"
echo "$OUT"
echo ""
if echo "$OUT" | grep -q "^ACTIVE=1"; then
  echo "Trang thai: DA BAT (swlan0 -> tun0)"
else
  echo "Trang thai: DA TAT (tra Hotspot ve mac dinh)"
fi
