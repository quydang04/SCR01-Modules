#!/system/bin/sh
MODDIR=${0%/*}
if [ -f "$MODDIR/rollback.sh" ]; then
    /data/adb/ksu/bin/busybox sh "$MODDIR/rollback.sh" >/dev/null 2>&1 || true
fi
rm -f /data/adb/.scr01_wifi_band_nopopup.lock
