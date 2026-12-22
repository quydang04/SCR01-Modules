#!/system/bin/sh
MODDIR=${0%/*}
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
/data/adb/ksu/bin/busybox sh "$MODDIR/apply.sh" >/dev/null 2>&1 &
