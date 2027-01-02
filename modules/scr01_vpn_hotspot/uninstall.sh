#!/system/bin/sh
MODDIR=${0%/*}
/system/bin/sh "$MODDIR/ctl.sh" stop >/dev/null 2>&1 || true
ip route flush table 5120 2>/dev/null || true
rm -f /dev/scr01_vpn_hotspot.pid /dev/scr01_vpn_hotspot.log /dev/scr01_vpn_hotspot.paused /dev/.scr01_vpn_hs_ifaces /dev/.scr01_vpn_hs_vpn_if /dev/.scr01_vpn_hs_mss /dev/.scr01_vpn_hs_boosted /dev/.scr01_vpn_hotspot_active /data/adb/scr01_vpn_hotspot.conf
rmdir /dev/.scr01_vpn_hs.lock 2>/dev/null || rm -rf /dev/.scr01_vpn_hs.lock 2>/dev/null || true
