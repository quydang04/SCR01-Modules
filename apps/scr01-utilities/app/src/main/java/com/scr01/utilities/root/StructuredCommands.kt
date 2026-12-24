package com.scr01.utilities.root

object StructuredCommands {
    const val CMD_SU_VERSION = 1
    const val CMD_GETENFORCE = 2
    const val CMD_GETPROP = 3
    const val CMD_HOSTAPD_ALL_STA = 4
    const val CMD_IP_NEIGH_SWLAN0 = 5
    const val CMD_IPTABLES_TTL_SHOW = 6
    const val CMD_IP6TABLES_TTL_SHOW = 7
    const val CMD_INPUT_KEYEVENT = 8
    const val CMD_CMD_OVERLAY_LOOKUP = 9
    const val CMD_DUMPSYS_ROLE = 10
    const val CMD_DUMPSYS_WIFI = 11
    const val CMD_DUMPSYS_TETHERING = 12
    const val CMD_ADB_WIFI_SET = 13
    const val CMD_POWER_ACTION = 14
    const val CMD_PM_GRANT_SELF = 15
    const val CMD_SEVEN_ZIP = 16
    const val CMD_FIND_PID = 17
    const val CMD_DUMPSYS_NETSTATS = 18
    const val CMD_SVC_DATA = 19
    const val CMD_SVC_USB = 20
    const val CMD_SETTINGS_GET = 21
    const val CMD_SETTINGS_PUT = 22
    const val CMD_IPTABLES_BLOCK = 23
    const val CMD_IP6TABLES_BLOCK = 24
    const val CMD_ADBLOCK_APPLY = 25
    const val CMD_SOFTAP_SET_CONFIG = 26
    const val CMD_SET_SMS_ROLE = 27

    private val SAFE_PROP_REGEX = Regex("^[a-zA-Z0-9._-]{1,80}$")
    private val SAFE_MAC_REGEX = Regex("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$")
    private val SAFE_NUM_REGEX = Regex("^[0-9]{1,6}(\\.[0-9]{1,2})?$")
    private val ALLOWED_SELF_PERMS = listOf(
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.READ_PHONE_STATE",
        "android.permission.READ_SMS",
        "android.permission.SEND_SMS",
        "android.permission.RECEIVE_SMS",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE"
    )
    private val ALLOWED_KEYEVENTS = setOf("223", "224") // SLEEP, WAKEUP
    private val ALLOWED_BIN_NAMES = setOf("libttl_nfq.so", "dnsmasq")
    private val ALLOWED_SETTINGS_KEYS = setOf(
        "mhs_data_usage_month_max",
        "scr01_bak_mhs_data_usage_month_max",
        "scr01_bak_mhs_data_usage_valid",
        "private_dns_mode",
        "private_dns_specifier",
        "tether_offload_disabled"
    )
    private val ALLOWED_SETTINGS_NS = setOf("system", "global")

    const val BLOCK_CHAIN = "SCR01_BLOCK"
    const val ADBLOCK_HOSTS = "/data/adb/modules/scr01_adblock/system/etc/hosts"
    const val SYSTEM_HOSTS = "/system/etc/hosts"

    fun buildArgvList(cmdId: Int, args: Array<String>?): List<List<String>>? {
        val safeArgs = args ?: emptyArray()
        return when (cmdId) {
            CMD_SU_VERSION -> listOf(listOf("su", "-v"))
            CMD_GETENFORCE -> listOf(listOf("/system/bin/getenforce"))
            CMD_GETPROP -> {
                if (safeArgs.isEmpty()) listOf(listOf("/system/bin/getprop"))
                else {
                    val prop = safeArgs[0]
                    if (!SAFE_PROP_REGEX.matches(prop)) return null
                    listOf(listOf("/system/bin/getprop", prop))
                }
            }
            CMD_HOSTAPD_ALL_STA -> listOf(
                listOf("/vendor/bin/hostapd_cli", "-p", "/data/vendor/wifi/hostapd/ctrl", "-i", "swlan0", "all_sta")
            )
            CMD_IP_NEIGH_SWLAN0 -> listOf(
                listOf("/system/bin/ip", "neigh", "show", "dev", "swlan0")
            )
            CMD_IPTABLES_TTL_SHOW -> listOf(
                listOf("/system/bin/iptables", "-w", "2", "-t", "mangle", "-S", "SCR01_TTL_POST")
            )
            CMD_IP6TABLES_TTL_SHOW -> listOf(
                listOf("/system/bin/ip6tables", "-w", "2", "-t", "mangle", "-S", "SCR01_TTL_POST")
            )
            CMD_INPUT_KEYEVENT -> {
                val code = safeArgs.getOrNull(0) ?: return null
                if (code !in ALLOWED_KEYEVENTS) return null
                listOf(listOf("/system/bin/input", "keyevent", code))
            }
            CMD_CMD_OVERLAY_LOOKUP -> {
                val pkg = safeArgs.getOrNull(0) ?: "android"
                val res = safeArgs.getOrNull(1) ?: "android:bool/config_sms_capable"
                if (pkg !in setOf("android", "com.android.phone")) return null
                if (res !in setOf("android:bool/config_sms_capable")) return null
                listOf(listOf("/system/bin/cmd", "overlay", "lookup", pkg, res))
            }
            CMD_DUMPSYS_ROLE -> listOf(listOf("/system/bin/dumpsys", "role"))
            CMD_DUMPSYS_WIFI -> listOf(listOf("/system/bin/dumpsys", "wifi"))
            CMD_DUMPSYS_TETHERING -> listOf(listOf("/system/bin/dumpsys", "tethering"))
            CMD_DUMPSYS_NETSTATS -> listOf(listOf("/system/bin/dumpsys", "netstats"))
            CMD_ADB_WIFI_SET -> {
                val enable = safeArgs.getOrNull(0) == "1"
                val port = if (enable) "5555" else "-1"
                listOf(
                    listOf("/system/bin/setprop", "service.adb.tcp.port", port),
                    listOf("/system/bin/setprop", "ctl.restart", "adbd")
                )
            }
            CMD_POWER_ACTION -> {
                when (safeArgs.getOrNull(0)) {
                    "restart_home" -> listOf(listOf("/system/bin/am", "force-stop", "com.samsung.android.mhshome"))
                    "restart_sysui" -> listOf(listOf("/system/bin/pkill", "-TERM", "-f", "com.android.systemui"))
                    "reboot" -> listOf(listOf("/system/bin/svc", "power", "reboot"))
                    "shutdown" -> listOf(listOf("/system/bin/svc", "power", "shutdown"))
                    else -> null
                }
            }
            CMD_PM_GRANT_SELF -> {
                val pkg = safeArgs.getOrNull(0) ?: return null
                if (pkg != "com.scr01.utilities") return null
                buildList {
                    ALLOWED_SELF_PERMS.forEach { add(listOf("/system/bin/pm", "grant", pkg, it)) }
                    add(listOf("/system/bin/appops", "set", pkg, "GET_USAGE_STATS", "allow"))
                }
            }
            CMD_SEVEN_ZIP -> {
                if (safeArgs.size < 2) return null
                val bin = safeArgs[0]
                if (!bin.endsWith("/lib7zz.so") || !bin.startsWith("/data/app/") || bin.contains("..")) return null
                listOf(safeArgs.toList())
            }
            CMD_FIND_PID -> {
                val proc = safeArgs.getOrNull(0) ?: return null
                if (proc !in ALLOWED_BIN_NAMES) return null
                listOf(listOf("/system/bin/pidof", proc))
            }
            CMD_SVC_DATA -> {
                val action = safeArgs.getOrNull(0) ?: return null
                if (action !in setOf("enable", "disable")) return null
                listOf(listOf("/system/bin/svc", "data", action))
            }
            CMD_SVC_USB -> {
                val fn = safeArgs.getOrNull(0) ?: return null
                if (fn !in setOf("rndis", "mtp")) return null
                listOf(listOf("/system/bin/svc", "usb", "setFunctions", fn))
            }
            CMD_SETTINGS_GET -> {
                val ns = safeArgs.getOrNull(0) ?: return null
                val key = safeArgs.getOrNull(1) ?: return null
                if (ns !in ALLOWED_SETTINGS_NS || key !in ALLOWED_SETTINGS_KEYS) return null
                listOf(listOf("/system/bin/settings", "get", ns, key))
            }
            CMD_SETTINGS_PUT -> {
                val ns = safeArgs.getOrNull(0) ?: return null
                val key = safeArgs.getOrNull(1) ?: return null
                val value = safeArgs.getOrNull(2) ?: return null
                if (ns !in ALLOWED_SETTINGS_NS || key !in ALLOWED_SETTINGS_KEYS) return null
                if (!SAFE_NUM_REGEX.matches(value)) return null
                listOf(listOf("/system/bin/settings", "put", ns, key, value))
            }
            CMD_IPTABLES_BLOCK -> buildBlockChainArgv("/system/bin/iptables", safeArgs)
            CMD_IP6TABLES_BLOCK -> buildBlockChainArgv("/system/bin/ip6tables", safeArgs)
            CMD_ADBLOCK_APPLY -> {
                val op = safeArgs.getOrNull(0) ?: return null
                when (op) {
                    "enable" -> listOf(
                        listOf("/data/adb/ksu/bin/busybox", "sh", "-c",
                            "if [ -f $ADBLOCK_HOSTS ]; then " +
                                "while nsenter -t 1 -m -- umount -l $SYSTEM_HOSTS 2>/dev/null; do :; done; " +
                                "chmod 0644 $ADBLOCK_HOSTS; " +
                                "nsenter -t 1 -m -- mount --bind $ADBLOCK_HOSTS $SYSTEM_HOSTS 2>/dev/null || true; " +
                                "INIT_NS=\$(readlink /proc/1/ns/mnt 2>/dev/null); " +
                                "for p in \$(pidof dnsmasq 2>/dev/null); do " +
                                "P_NS=\$(readlink /proc/\$p/ns/mnt 2>/dev/null); " +
                                "if [ -n \"\$P_NS\" ] && [ \"\$P_NS\" != \"\$INIT_NS\" ]; then " +
                                "while nsenter -t \$p -m -- umount -l $SYSTEM_HOSTS 2>/dev/null; do :; done; " +
                                "nsenter -t \$p -m -- mount --bind $ADBLOCK_HOSTS $SYSTEM_HOSTS 2>/dev/null || true; " +
                                "fi; " +
                                "kill -HUP \$p 2>/dev/null || true; " +
                                "done; " +
                            "fi")
                    )
                    "disable" -> listOf(
                        listOf("/data/adb/ksu/bin/busybox", "sh", "-c",
                            "while nsenter -t 1 -m -- umount -l $SYSTEM_HOSTS 2>/dev/null; do :; done; " +
                                "INIT_NS=\$(readlink /proc/1/ns/mnt 2>/dev/null); " +
                                "for p in \$(pidof dnsmasq 2>/dev/null); do " +
                                "P_NS=\$(readlink /proc/\$p/ns/mnt 2>/dev/null); " +
                                "if [ -n \"\$P_NS\" ] && [ \"\$P_NS\" != \"\$INIT_NS\" ]; then " +
                                "while nsenter -t \$p -m -- umount -l $SYSTEM_HOSTS 2>/dev/null; do :; done; " +
                                "fi; " +
                                "kill -HUP \$p 2>/dev/null || true; " +
                                "done")
                    )
                    else -> null
                }
            }
            CMD_SET_SMS_ROLE -> listOf(
                listOf("/data/adb/ksu/bin/busybox", "sh", "-c",
                    "cmd role add-role-holder --user 0 android.app.role.SMS com.scr01.utilities && " +
                        "dumpsys deviceidle whitelist +com.scr01.utilities >/dev/null 2>&1 || true; " +
                        "mkdir -m 0700 -p /data/adb/scr01_sms_receive_state 2>/dev/null || true; " +
                        "printf 'com.scr01.utilities\\n' > /data/adb/scr01_sms_receive_state/target_app")
            )
            CMD_SOFTAP_SET_CONFIG -> {
                // Handled directly inside Scr01RootService via safe shell-free WifiManager / cmd wifi check
                null
            }
            else -> null
        }
    }

    private fun buildBlockChainArgv(tool: String, args: Array<String>): List<List<String>>? {
        val op = args.getOrNull(0) ?: return null
        return when (op) {
            "list" -> listOf(listOf(tool, "-w", "2", "-t", "filter", "-S", BLOCK_CHAIN))
            "flush" -> listOf(
                listOf("/data/adb/ksu/bin/busybox", "sh", "-c",
                    "$tool -w 2 -t filter -D FORWARD -i swlan0 -j $BLOCK_CHAIN 2>/dev/null || true; " +
                        "$tool -w 2 -t filter -F $BLOCK_CHAIN 2>/dev/null || true; " +
                        "$tool -w 2 -t filter -X $BLOCK_CHAIN 2>/dev/null || true")
            )
            "add" -> {
                val mac = args.getOrNull(1)?.lowercase() ?: return null
                if (!SAFE_MAC_REGEX.matches(mac)) return null
                listOf(
                    listOf("/data/adb/ksu/bin/busybox", "sh", "-c",
                        "$tool -w 2 -t filter -N $BLOCK_CHAIN 2>/dev/null || true; " +
                            "$tool -w 2 -t filter -C FORWARD -i swlan0 -j $BLOCK_CHAIN 2>/dev/null || $tool -w 2 -t filter -I FORWARD 1 -i swlan0 -j $BLOCK_CHAIN; " +
                            "$tool -w 2 -t filter -C $BLOCK_CHAIN -m mac --mac-source $mac -j DROP 2>/dev/null || $tool -w 2 -t filter -A $BLOCK_CHAIN -m mac --mac-source $mac -j DROP")
                )
            }
            "remove" -> {
                val mac = args.getOrNull(1)?.lowercase() ?: return null
                if (!SAFE_MAC_REGEX.matches(mac)) return null
                listOf(
                    listOf("/data/adb/ksu/bin/busybox", "sh", "-c",
                        "while $tool -w 2 -t filter -D $BLOCK_CHAIN -m mac --mac-source $mac -j DROP 2>/dev/null; do :; done")
                )
            }
            else -> null
        }
    }
}
