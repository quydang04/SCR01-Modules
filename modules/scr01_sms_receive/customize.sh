#!/system/bin/sh
MODDIR=$MODPATH
. "$MODDIR/common.sh"
firmware_guard && need_tools || abort 'Unsupported firmware/root or missing tools'
[ "$(hash "$PAYLOAD")" = "$CANDIDATE" ] || abort 'Payload hash mismatch'
[ -f "$VIETTEL_IMS_JSON" ] || abort 'Missing imsupdate_viettel.json'
if ! pkg_apk "$APP" >/dev/null; then
    if [ "$APP" = "$DEFAULT_APP" ]; then
        ui_print 'Fossify Messages is not installed yet.'
        ui_print "It will be fetched at first boot from: $FOSSIFY_URL"
        ui_print 'or install it manually from the official Fossify releases beforehand.'
    else
        ui_print "$APP is not installed yet."
    fi
fi
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/imsupdate_viettel.json" 0 0 0644
for script in boot-completed.sh apply.sh rollback.sh uninstall.sh; do set_perm "$MODPATH/$script" 0 0 0755; done
ui_print 'SCR01 SMS Receive staged; activation runs after SCRoot recovery.'
ui_print 'Runtime bind-mount only: IMS APN and Viettel (45204) smsip follow the inserted SIM.'
