#!/system/bin/sh
MODDIR=${0%/*}
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] && [ ! -e "$MODDIR/paused" ] || exit 0
/system/bin/sh "$MODDIR/ctl.sh" start >/dev/null 2>&1 </dev/null &
exit 0
