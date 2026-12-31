package com.scr01.utilities.root

object StructuredCommands {
    const val CMD_SU_VERSION = 1
    const val CMD_GETENFORCE = 2
    const val CMD_GETPROP = 3
    const val CMD_IPTABLES_TTL_SHOW = 6
    const val CMD_IP6TABLES_TTL_SHOW = 7
    const val CMD_INPUT_KEYEVENT = 8
    const val CMD_CMD_OVERLAY_LOOKUP = 9
    const val CMD_DUMPSYS_ROLE = 10
    const val CMD_DUMPSYS_TETHERING = 12
    const val CMD_ADB_WIFI_SET = 13
    const val CMD_POWER_ACTION = 14
    const val CMD_PM_GRANT_SELF = 15
    const val CMD_SEVEN_ZIP = 16
    const val CMD_FIND_PID = 17
    const val CMD_SVC_USB = 20
    const val CMD_SETTINGS_GET = 21
    const val CMD_SET_SMS_ROLE = 27
    const val CMD_DOH_IPTABLES = 28
    const val CMD_CLEANUP_LEGACY_ADBLOCK = 29
    const val CMD_HOSTAPD_STATUS = 30
    const val CMD_HOSTAPD_ALL_STA = 31
    const val CMD_IP_NEIGH_SWLAN0 = 32
    const val CMD_DUMPSYS_WIFI = 33
    const val CMD_DUMPSYS_NETSTATS = 34
    const val CMD_DUMPSYS_TELEPHONY = 35
    const val CMD_SOFTAP_ACTION = 36
    const val CMD_SYNC_BOOT_HOOK = 37
    const val CMD_MHS_DATA_SETTINGS = 38
    const val CMD_DATA_USAGE_QUERY = 39
    const val CMD_TELEPHONY_CELLS = 40
    const val CMD_PREPARE_LOCALE_SHUTDOWN = 41
    const val CMD_APPLY_LOCALE = 42
    const val CMD_APPLY_EPHEMERAL_LOCALE = 43
    const val CMD_PIN_SAFE_BOOT_LOCALE = 44

    const val BOOT_HOOK_PATH = "/data/adb/service.d/99-scr01-utilities-boot.sh"
    const val BOOT_HOOK_CONTENT = "#!/system/bin/sh\n" +
        "(\n" +
        "  i=0\n" +
        "  while [ \"$(getprop sys.boot_completed 2>/dev/null)\" != \"1\" ] && [ \"${'$'}i\" -lt 40 ]; do\n" +
        "    sleep 1\n" +
        "    i=${'$'}((i + 1))\n" +
        "  done\n" +
        "  am broadcast -n com.scr01.utilities/.service.PostBootStartReceiver -a com.scr01.utilities.ACTION_ROOT_READY --receiver-include-background >/dev/null 2>&1\n" +
        "  sleep 4\n" +
        "  last_pid=$(pidof com.scr01.utilities 2>/dev/null)\n" +
        "  for delay in 16 15 15 20 25; do\n" +
        "    sleep \"${'$'}delay\"\n" +
        "    cur_pid=$(pidof com.scr01.utilities 2>/dev/null)\n" +
        "    if [ -z \"${'$'}cur_pid\" ] || [ \"${'$'}cur_pid\" != \"${'$'}last_pid\" ]; then\n" +
        "      sleep 3\n" +
        "      am broadcast -n com.scr01.utilities/.service.PostBootStartReceiver -a com.scr01.utilities.ACTION_ENSURE_SERVICES --receiver-include-background >/dev/null 2>&1\n" +
        "      sleep 3\n" +
        "      last_pid=$(pidof com.scr01.utilities 2>/dev/null)\n" +
        "    fi\n" +
        "  done\n" +
        ") &\n"

    private val SAFE_PROP_REGEX = Regex("^[a-zA-Z0-9._-]{1,80}$")
    private val SAFE_PORT_REGEX = Regex("^[0-9]{4,5}$")
    private val ALLOWED_SELF_PERMS = listOf(
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION",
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
        "private_dns_mode",
        "private_dns_specifier",
        "tether_offload_disabled"
    )
    private val ALLOWED_SETTINGS_NS = setOf("system", "global")

    private const val BUSYBOX = "/data/adb/ksu/bin/busybox"
    private const val IPT = "/system/bin/iptables"
    private const val IP6T = "/system/bin/ip6tables"
    private const val LEGACY_ADBLOCK_DIR = "/data/adb/modules/scr01_adblock"
    private const val SYSTEM_HOSTS = "/system/etc/hosts"

    const val DOH_PRE_CHAIN = "SCR01_DOH_PRE"
    const val DOH_IN_CHAIN = "SCR01_DOH_IN"
    const val DOH_FWD_CHAIN = "SCR01_DOH_FWD"
    const val DOH6_IN_CHAIN = "SCR01_DOH6_IN"
    const val DOH6_FWD_CHAIN = "SCR01_DOH6_FWD"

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
            CMD_IPTABLES_TTL_SHOW -> listOf(
                listOf(IPT, "-w", "2", "-t", "mangle", "-S", "SCR01_TTL_POST")
            )
            CMD_IP6TABLES_TTL_SHOW -> listOf(
                listOf(IP6T, "-w", "2", "-t", "mangle", "-S", "SCR01_TTL_POST")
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
            CMD_DUMPSYS_TETHERING -> listOf(listOf("/system/bin/dumpsys", "tethering"))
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
                    "reboot" -> listOf(
                        listOf("/system/bin/svc", "power", "reboot")
                    )
                    "shutdown" -> listOf(
                        listOf("/system/bin/svc", "power", "shutdown")
                    )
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
            CMD_SET_SMS_ROLE -> listOf(
                listOf(
                    BUSYBOX, "sh", "-c",
                    "cmd role add-role-holder --user 0 android.app.role.SMS com.scr01.utilities && " +
                        "dumpsys deviceidle whitelist +com.scr01.utilities >/dev/null 2>&1 || true; " +
                        "mkdir -m 0700 -p /data/adb/scr01_sms_receive_state 2>/dev/null || true; " +
                        "printf 'com.scr01.utilities\\n' > /data/adb/scr01_sms_receive_state/target_app"
                )
            )
            CMD_DOH_IPTABLES -> buildDohArgv(safeArgs)
            CMD_HOSTAPD_STATUS -> listOf(
                listOf("/vendor/bin/hostapd_cli", "-p", "/data/vendor/wifi/hostapd/ctrl", "-i", "swlan0", "status")
            )
            CMD_HOSTAPD_ALL_STA -> listOf(
                listOf("/vendor/bin/hostapd_cli", "-p", "/data/vendor/wifi/hostapd/ctrl", "-i", "swlan0", "all_sta")
            )
            CMD_IP_NEIGH_SWLAN0 -> listOf(
                listOf("/system/bin/ip", "neigh", "show", "dev", "swlan0")
            )
            CMD_DUMPSYS_WIFI -> listOf(listOf("/system/bin/dumpsys", "wifi"))
            CMD_DUMPSYS_NETSTATS -> listOf(listOf("/system/bin/dumpsys", "netstats"))
            CMD_DUMPSYS_TELEPHONY -> listOf(listOf("/system/bin/dumpsys", "telephony.registry"))
            CMD_SOFTAP_ACTION -> null // Handled directly inside Scr01RootService without shell
            CMD_SYNC_BOOT_HOOK -> null // Handled directly inside Scr01RootService (avoids needless eMMC writes)
            CMD_DATA_USAGE_QUERY -> null // Handled directly inside Scr01RootService via NetworkStatsManager
            CMD_TELEPHONY_CELLS -> null // Handled directly inside Scr01RootService via TelephonyManager (uid=0)
            CMD_PREPARE_LOCALE_SHUTDOWN -> null // Handled directly inside Scr01RootService via safe boot locale pin
            CMD_APPLY_LOCALE -> null // Handled directly inside Scr01RootService via LocalePicker.updateLocales
            CMD_APPLY_EPHEMERAL_LOCALE -> null // Handled directly inside Scr01RootService via IActivityManager.updateConfiguration
            CMD_PIN_SAFE_BOOT_LOCALE -> null // Handled directly inside Scr01RootService via setprop/settings
            CMD_MHS_DATA_SETTINGS -> listOf(
                listOf(
                    BUSYBOX, "sh", "-c",
                    "for k in mhs_data_usage_month_max mhs_data_usage_days_max mhs_data_usage_month_start_billing " +
                        "scr01_bak_mhs_data_usage_month_max scr01_bak_mhs_data_usage_days_max scr01_bak_mhs_data_usage_month_start_billing; do " +
                        "echo \"\$k=\$(/system/bin/settings get system \$k 2>/dev/null)\"; done"
                )
            )
            CMD_CLEANUP_LEGACY_ADBLOCK -> listOf(
                listOf(
                    BUSYBOX, "sh", "-c",
                    // 1. Unmount legacy /system/etc/hosts bind-mount in init & dnsmasq namespaces
                    "while nsenter -t 1 -m -- umount -l $SYSTEM_HOSTS 2>/dev/null; do :; done; " +
                        "INIT_NS=\$(readlink /proc/1/ns/mnt 2>/dev/null); " +
                        "for p in \$(pidof dnsmasq 2>/dev/null); do " +
                        "P_NS=\$(readlink /proc/\$p/ns/mnt 2>/dev/null); " +
                        "if [ -n \"\$P_NS\" ] && [ \"\$P_NS\" != \"\$INIT_NS\" ]; then " +
                        "while nsenter -t \$p -m -- umount -l $SYSTEM_HOSTS 2>/dev/null; do :; done; " +
                        "fi; " +
                        "kill -HUP \$p 2>/dev/null || true; " +
                        "done; " +
                        // 2. Remove legacy hosts module directory
                        "if [ -d $LEGACY_ADBLOCK_DIR ]; then rm -rf $LEGACY_ADBLOCK_DIR; fi; " +
                        // 3. Remove any legacy SCR01_BLOCK chains cleanly
                        "$IPT -w 2 -t filter -D FORWARD -i swlan0 -j SCR01_BLOCK 2>/dev/null || true; " +
                        "$IPT -w 2 -t filter -F SCR01_BLOCK 2>/dev/null || true; " +
                        "$IPT -w 2 -t filter -X SCR01_BLOCK 2>/dev/null || true; " +
                        "$IP6T -w 2 -t filter -D FORWARD -i swlan0 -j SCR01_BLOCK 2>/dev/null || true; " +
                        "$IP6T -w 2 -t filter -F SCR01_BLOCK 2>/dev/null || true; " +
                        "$IP6T -w 2 -t filter -X SCR01_BLOCK 2>/dev/null || true; " +
                        "true"
                )
            )
            else -> null
        }
    }

    private fun clearDohShellSnippet(): String =
        "/system/bin/ip rule del pref 5104 2>/dev/null || true; " +
            "while $IPT -w 2 -t nat -D PREROUTING -j $DOH_PRE_CHAIN 2>/dev/null; do :; done; " +
            "$IPT -w 2 -t nat -F $DOH_PRE_CHAIN 2>/dev/null || true; " +
            "$IPT -w 2 -t nat -X $DOH_PRE_CHAIN 2>/dev/null || true; " +
            "while $IPT -w 2 -t filter -D INPUT -j $DOH_IN_CHAIN 2>/dev/null; do :; done; " +
            "$IPT -w 2 -t filter -F $DOH_IN_CHAIN 2>/dev/null || true; " +
            "$IPT -w 2 -t filter -X $DOH_IN_CHAIN 2>/dev/null || true; " +
            "while $IPT -w 2 -t filter -D FORWARD -j $DOH_FWD_CHAIN 2>/dev/null; do :; done; " +
            "$IPT -w 2 -t filter -F $DOH_FWD_CHAIN 2>/dev/null || true; " +
            "$IPT -w 2 -t filter -X $DOH_FWD_CHAIN 2>/dev/null || true; " +
            "while $IP6T -w 2 -t filter -D INPUT -j $DOH6_IN_CHAIN 2>/dev/null; do :; done; " +
            "$IP6T -w 2 -t filter -F $DOH6_IN_CHAIN 2>/dev/null || true; " +
            "$IP6T -w 2 -t filter -X $DOH6_IN_CHAIN 2>/dev/null || true; " +
            "while $IP6T -w 2 -t filter -D FORWARD -j $DOH6_FWD_CHAIN 2>/dev/null; do :; done; " +
            "$IP6T -w 2 -t filter -F $DOH6_FWD_CHAIN 2>/dev/null || true; " +
            "$IP6T -w 2 -t filter -X $DOH6_FWD_CHAIN 2>/dev/null || true"

    private fun buildDohArgv(args: Array<String>): List<List<String>>? {
        val op = args.getOrNull(0) ?: return null
        return when (op) {
            "clear" -> listOf(listOf(BUSYBOX, "sh", "-c", "${clearDohShellSnippet()}; true"))
            "status" -> listOf(listOf(IPT, "-w", "2", "-t", "nat", "-S", DOH_PRE_CHAIN))
            "verify" -> listOf(
                listOf(
                    BUSYBOX, "sh", "-c",
                    "$IPT -w 2 -t nat -C PREROUTING -j $DOH_PRE_CHAIN >/dev/null 2>&1 && " +
                        "$IPT -w 2 -t filter -C INPUT -j $DOH_IN_CHAIN >/dev/null 2>&1 && " +
                        "/system/bin/ip rule list 2>/dev/null | grep -q '^5104:'"
                )
            )
            "apply" -> {
                val port = args.getOrNull(1) ?: return null
                val blockDot = args.getOrNull(2) ?: "1"
                if (!SAFE_PORT_REGEX.matches(port)) return null
                val portNum = port.toIntOrNull() ?: return null
                if (portNum !in 1024..65535) return null
                if (blockDot != "0" && blockDot != "1") return null

                val sb = StringBuilder()
                // Always clear first for idempotency (zero duplicate rules)
                sb.append(clearDohShellSnippet()).append("; ")
                // Ensure MediaTek hardware tethering offload does not bypass nat PREROUTING
                sb.append("/system/bin/settings put global tether_offload_disabled 1 >/dev/null 2>&1 || true; ")
                // Route local DoH replies to swlan0/rndis clients BEFORE Android's pref 12000 VPN UID rule
                sb.append("/system/bin/ip rule add iif lo lookup local_network pref 5104 && ")
                // IPv4 NAT PREROUTING -> redirect hotspot/USB DNS (53) to local DoH proxy
                sb.append("$IPT -w 2 -t nat -N $DOH_PRE_CHAIN && ")
                sb.append("$IPT -w 2 -t nat -I PREROUTING 1 -j $DOH_PRE_CHAIN && ")
                sb.append("$IPT -w 2 -t nat -A $DOH_PRE_CHAIN -i swlan0 -p udp --dport 53 -j REDIRECT --to-ports $portNum && ")
                sb.append("$IPT -w 2 -t nat -A $DOH_PRE_CHAIN -i swlan0 -p tcp --dport 53 -j REDIRECT --to-ports $portNum && ")
                sb.append("$IPT -w 2 -t nat -A $DOH_PRE_CHAIN -i rndis+ -p udp --dport 53 -j REDIRECT --to-ports $portNum && ")
                sb.append("$IPT -w 2 -t nat -A $DOH_PRE_CHAIN -i rndis+ -p tcp --dport 53 -j REDIRECT --to-ports $portNum && ")
                // IPv4 filter INPUT -> allow redirected packets to reach our forwarder socket
                sb.append("$IPT -w 2 -t filter -N $DOH_IN_CHAIN && ")
                sb.append("$IPT -w 2 -t filter -I INPUT 1 -j $DOH_IN_CHAIN && ")
                sb.append("$IPT -w 2 -t filter -A $DOH_IN_CHAIN -i swlan0 -p udp --dport $portNum -j ACCEPT && ")
                sb.append("$IPT -w 2 -t filter -A $DOH_IN_CHAIN -i swlan0 -p tcp --dport $portNum -j ACCEPT && ")
                sb.append("$IPT -w 2 -t filter -A $DOH_IN_CHAIN -i rndis+ -p udp --dport $portNum -j ACCEPT && ")
                sb.append("$IPT -w 2 -t filter -A $DOH_IN_CHAIN -i rndis+ -p tcp --dport $portNum -j ACCEPT && ")
                // IPv6 filter INPUT & FORWARD -> REJECT port 53 (kernel 4.14 lacks ip6tables nat)
                sb.append("$IP6T -w 2 -t filter -N $DOH6_IN_CHAIN && ")
                sb.append("$IP6T -w 2 -t filter -I INPUT 1 -j $DOH6_IN_CHAIN && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_IN_CHAIN -i swlan0 -p udp --dport 53 -j REJECT --reject-with icmp6-port-unreachable && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_IN_CHAIN -i swlan0 -p tcp --dport 53 -j REJECT --reject-with tcp-reset && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_IN_CHAIN -i rndis+ -p udp --dport 53 -j REJECT --reject-with icmp6-port-unreachable && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_IN_CHAIN -i rndis+ -p tcp --dport 53 -j REJECT --reject-with tcp-reset && ")
                sb.append("$IP6T -w 2 -t filter -N $DOH6_FWD_CHAIN && ")
                sb.append("$IP6T -w 2 -t filter -I FORWARD 1 -j $DOH6_FWD_CHAIN && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i swlan0 -p udp --dport 53 -j REJECT --reject-with icmp6-port-unreachable && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i swlan0 -p tcp --dport 53 -j REJECT --reject-with tcp-reset && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i rndis+ -p udp --dport 53 -j REJECT --reject-with icmp6-port-unreachable && ")
                sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i rndis+ -p tcp --dport 53 -j REJECT --reject-with tcp-reset")
                if (blockDot == "1") {
                    // Block client DoT (port 853) bypass on IPv4 & IPv6 FORWARD
                    sb.append(" && $IPT -w 2 -t filter -N $DOH_FWD_CHAIN && ")
                    sb.append("$IPT -w 2 -t filter -I FORWARD 1 -j $DOH_FWD_CHAIN && ")
                    sb.append("$IPT -w 2 -t filter -A $DOH_FWD_CHAIN -i swlan0 -p tcp --dport 853 -j REJECT --reject-with tcp-reset && ")
                    sb.append("$IPT -w 2 -t filter -A $DOH_FWD_CHAIN -i swlan0 -p udp --dport 853 -j REJECT --reject-with icmp-port-unreachable && ")
                    sb.append("$IPT -w 2 -t filter -A $DOH_FWD_CHAIN -i rndis+ -p tcp --dport 853 -j REJECT --reject-with tcp-reset && ")
                    sb.append("$IPT -w 2 -t filter -A $DOH_FWD_CHAIN -i rndis+ -p udp --dport 853 -j REJECT --reject-with icmp-port-unreachable && ")
                    sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i swlan0 -p tcp --dport 853 -j REJECT --reject-with tcp-reset && ")
                    sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i swlan0 -p udp --dport 853 -j REJECT --reject-with icmp6-port-unreachable && ")
                    sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i rndis+ -p tcp --dport 853 -j REJECT --reject-with tcp-reset && ")
                    sb.append("$IP6T -w 2 -t filter -A $DOH6_FWD_CHAIN -i rndis+ -p udp --dport 853 -j REJECT --reject-with icmp6-port-unreachable")
                }
                listOf(listOf(BUSYBOX, "sh", "-c", sb.toString()))
            }
            else -> null
        }
    }
}
