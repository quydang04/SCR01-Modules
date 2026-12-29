#!/system/bin/sh
MODDIR=${0%/*}
/system/bin/sh "$MODDIR/ctl.sh" stop >/dev/null 2>&1 || true
rm -f /dev/scr01_vpn_hotspot.pid /dev/scr01_vpn_hotspot.log
