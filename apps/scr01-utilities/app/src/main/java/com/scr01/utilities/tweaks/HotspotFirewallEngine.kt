package com.scr01.utilities.tweaks

import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Manages client blocking strictly inside dedicated filter/FORWARD chain SCR01_BLOCK (IPv4 + IPv6).
 * NEVER touches mangle (SCR01_TTL_POST) or nat chains.
 */
object HotspotFirewallEngine {

    suspend fun blockMac(rawMac: String): Boolean = withContext(Dispatchers.IO) {
        val mac = ClientRegistryStore.normalizeMac(rawMac) ?: return@withContext false
        val r4 = RootBridge.exec(StructuredCommands.CMD_IPTABLES_BLOCK, arrayOf("add", mac), 5000)
        val r6 = RootBridge.exec(StructuredCommands.CMD_IP6TABLES_BLOCK, arrayOf("add", mac), 5000)
        (r4?.isSuccess == true) && (r6?.isSuccess == true)
    }

    suspend fun unblockMac(rawMac: String): Boolean = withContext(Dispatchers.IO) {
        val mac = ClientRegistryStore.normalizeMac(rawMac) ?: return@withContext false
        val r4 = RootBridge.exec(StructuredCommands.CMD_IPTABLES_BLOCK, arrayOf("remove", mac), 5000)
        val r6 = RootBridge.exec(StructuredCommands.CMD_IP6TABLES_BLOCK, arrayOf("remove", mac), 5000)
        (r4?.isSuccess == true) && (r6?.isSuccess == true)
    }

    suspend fun flushAll(): Boolean = withContext(Dispatchers.IO) {
        val r4 = RootBridge.exec(StructuredCommands.CMD_IPTABLES_BLOCK, arrayOf("flush"), 5000)
        val r6 = RootBridge.exec(StructuredCommands.CMD_IP6TABLES_BLOCK, arrayOf("flush"), 5000)
        (r4?.isSuccess == true) && (r6?.isSuccess == true)
    }

    suspend fun listBlockedMacs(): Set<String> = withContext(Dispatchers.IO) {
        val out = RootBridge.exec(StructuredCommands.CMD_IPTABLES_BLOCK, arrayOf("list"), 4000)?.stdout.orEmpty()
        Regex("--mac-source\\s+([0-9a-fA-F:]{17})")
            .findAll(out)
            .mapNotNull { ClientRegistryStore.normalizeMac(it.groupValues[1]) }
            .toSet()
    }
}
