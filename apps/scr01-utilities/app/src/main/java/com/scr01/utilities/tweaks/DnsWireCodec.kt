package com.scr01.utilities.tweaks

import java.io.ByteArrayOutputStream

data class DnsQuestion(
    val txId: Int,
    val qname: String,
    val qtype: Int,
    val qclass: Int,
    val cacheKey: String
)

/**
 * Pure Kotlin minimal RFC 1035 DNS wire parser & synthesizer.
 * Zero allocations where avoidable, strict bounds checks against malformed packets.
 */
object DnsWireCodec {
    const val QTYPE_A = 1
    const val QTYPE_AAAA = 28
    const val QCLASS_IN = 1
    const val MIN_TTL_SEC = 30
    const val MAX_TTL_SEC = 3600
    const val DEFAULT_TTL_SEC = 120

    fun parseQuestion(packet: ByteArray, length: Int = packet.size): DnsQuestion? {
        if (length < 12 || length > packet.size) return null
        val txId = ((packet[0].toInt() and 0xFF) shl 8) or (packet[1].toInt() and 0xFF)
        val qdCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
        if (qdCount < 1) return null

        val nameSb = StringBuilder(32)
        var pos = 12
        var jumps = 0
        while (pos < length) {
            val len = packet[pos].toInt() and 0xFF
            if (len == 0) {
                pos++
                break
            }
            if ((len and 0xC0) == 0xC0) {
                // Unexpected pointer inside question — bail safely
                return null
            }
            if (++jumps > 64 || pos + 1 + len > length) return null
            if (nameSb.isNotEmpty()) nameSb.append('.')
            for (i in 0 until len) {
                val c = packet[pos + 1 + i].toInt() and 0xFF
                nameSb.append(c.toChar().lowercaseChar())
            }
            pos += 1 + len
        }
        if (pos + 4 > length) return null
        val qtype = ((packet[pos].toInt() and 0xFF) shl 8) or (packet[pos + 1].toInt() and 0xFF)
        val qclass = ((packet[pos + 2].toInt() and 0xFF) shl 8) or (packet[pos + 3].toInt() and 0xFF)
        val qname = nameSb.toString()
        val cacheKey = "$qname|$qtype|$qclass"
        return DnsQuestion(txId, qname, qtype, qclass, cacheKey)
    }

    fun patchTxId(response: ByteArray, txId: Int): ByteArray {
        if (response.size < 2) return response
        val copy = response.copyOf()
        copy[0] = ((txId shr 8) and 0xFF).toByte()
        copy[1] = (txId and 0xFF).toByte()
        return copy
    }

    fun extractMinTtlSeconds(response: ByteArray): Int {
        if (response.size < 12) return DEFAULT_TTL_SEC
        val qdCount = readU16(response, 4)
        val anCount = readU16(response, 6)
        val nsCount = readU16(response, 8)
        var pos = 12
        repeat(qdCount) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 4 > response.size) return DEFAULT_TTL_SEC
            pos += 4
        }
        val rrTotal = anCount + nsCount
        var minTtl = Int.MAX_VALUE
        repeat(rrTotal) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 10 > response.size) return if (minTtl == Int.MAX_VALUE) DEFAULT_TTL_SEC else minTtl.coerceIn(MIN_TTL_SEC, MAX_TTL_SEC)
            val ttl = readU32(response, pos + 4)
            val rdLen = readU16(response, pos + 8)
            if (ttl in 1..Int.MAX_VALUE.toLong() && ttl < minTtl) {
                minTtl = ttl.toInt()
            }
            pos += 10 + rdLen
            if (pos > response.size) return if (minTtl == Int.MAX_VALUE) DEFAULT_TTL_SEC else minTtl.coerceIn(MIN_TTL_SEC, MAX_TTL_SEC)
        }
        if (minTtl == Int.MAX_VALUE) return 60
        return minTtl.coerceIn(MIN_TTL_SEC, MAX_TTL_SEC)
    }

    fun isBlockedAnswer(response: ByteArray): Boolean {
        if (response.size < 12) return false
        val rcode = response[3].toInt() and 0x0F
        if (rcode == 3 || rcode == 5) return true // NXDOMAIN / REFUSED
        val qdCount = readU16(response, 4)
        val anCount = readU16(response, 6)
        if (anCount == 0) return false
        var pos = 12
        repeat(qdCount) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 4 > response.size) return false
            pos += 4
        }
        repeat(anCount) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 10 > response.size) return false
            val type = readU16(response, pos)
            val rdLen = readU16(response, pos + 8)
            val rdataStart = pos + 10
            if (rdataStart + rdLen > response.size) return false
            if (type == QTYPE_A && rdLen == 4) {
                if (response[rdataStart] == 0.toByte() &&
                    response[rdataStart + 1] == 0.toByte() &&
                    response[rdataStart + 2] == 0.toByte() &&
                    response[rdataStart + 3] == 0.toByte()
                ) return true
            } else if (type == QTYPE_AAAA && rdLen == 16) {
                var allZero = true
                for (i in 0 until 16) {
                    if (response[rdataStart + i] != 0.toByte()) {
                        allZero = false
                        break
                    }
                }
                if (allZero) return true
            }
            pos = rdataStart + rdLen
        }
        return false
    }

    fun buildLocalIpv4Response(query: ByteArray, length: Int, ipv4: ByteArray, ttlSec: Int = 60): ByteArray? {
        if (length < 12 || ipv4.size != 4) return null
        val qEnd = findQuestionEnd(query, length) ?: return null
        val out = ByteArrayOutputStream(qEnd + 16)
        // Header (12 bytes)
        out.write(query[0].toInt() and 0xFF)
        out.write(query[1].toInt() and 0xFF)
        val rd = query[2].toInt() and 0x01
        out.write(0x80 or 0x04 or rd) // QR=1, AA=1, RD mirrored
        out.write(0x80) // RA=1, RCODE=0
        out.write(0); out.write(1) // QDCOUNT=1
        out.write(0); out.write(1) // ANCOUNT=1
        out.write(0); out.write(0) // NSCOUNT=0
        out.write(0); out.write(0) // ARCOUNT=0
        // Original question
        out.write(query, 12, qEnd - 12)
        // Answer: pointer to name at offset 12
        out.write(0xC0); out.write(0x0C)
        out.write(0); out.write(QTYPE_A)
        out.write(0); out.write(QCLASS_IN)
        out.write((ttlSec shr 24) and 0xFF)
        out.write((ttlSec shr 16) and 0xFF)
        out.write((ttlSec shr 8) and 0xFF)
        out.write(ttlSec and 0xFF)
        out.write(0); out.write(4) // RDLENGTH=4
        out.write(ipv4)
        return out.toByteArray()
    }

    fun buildEmptyNoError(query: ByteArray, length: Int): ByteArray? = buildHeaderOnlyAnswer(query, length, rcode = 0)

    fun buildServFail(query: ByteArray, length: Int): ByteArray? = buildHeaderOnlyAnswer(query, length, rcode = 2)

    fun buildIpv4Query(hostname: String, txId: Int = 0x1A2B): ByteArray? {
        val clean = hostname.trim().trimEnd('.').lowercase()
        if (clean.isEmpty() || clean.length > 253) return null
        val labels = clean.split('.')
        val out = ByteArrayOutputStream(18 + clean.length)
        // Header (12 bytes): RD=1, QDCOUNT=1
        out.write((txId shr 8) and 0xFF)
        out.write(txId and 0xFF)
        out.write(0x01); out.write(0x00)
        out.write(0x00); out.write(0x01)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        for (label in labels) {
            if (label.isEmpty() || label.length > 63) return null
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00)
        out.write(0x00); out.write(QTYPE_A)
        out.write(0x00); out.write(QCLASS_IN)
        return out.toByteArray()
    }

    fun extractIpv4Addresses(response: ByteArray): List<ByteArray> {
        if (response.size < 12) return emptyList()
        val rcode = response[3].toInt() and 0x0F
        if (rcode != 0) return emptyList()
        val qdCount = readU16(response, 4)
        val anCount = readU16(response, 6)
        if (anCount == 0) return emptyList()
        var pos = 12
        repeat(qdCount) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 4 > response.size) return emptyList()
            pos += 4
        }
        val result = ArrayList<ByteArray>(anCount)
        repeat(anCount) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 10 > response.size) return result
            val type = readU16(response, pos)
            val cls = readU16(response, pos + 2)
            val rdLen = readU16(response, pos + 8)
            val rdataStart = pos + 10
            if (rdataStart + rdLen > response.size) return result
            if (type == QTYPE_A && cls == QCLASS_IN && rdLen == 4) {
                val ip = response.copyOfRange(rdataStart, rdataStart + 4)
                val isZero = ip[0] == 0.toByte() && ip[1] == 0.toByte() && ip[2] == 0.toByte() && ip[3] == 0.toByte()
                if (!isZero) result.add(ip)
            }
            pos = rdataStart + rdLen
        }
        return result
    }

    private fun buildHeaderOnlyAnswer(query: ByteArray, length: Int, rcode: Int): ByteArray? {
        if (length < 12) return null
        val qEnd = findQuestionEnd(query, length) ?: 12
        val out = ByteArrayOutputStream(qEnd)
        out.write(query[0].toInt() and 0xFF)
        out.write(query[1].toInt() and 0xFF)
        val rd = query[2].toInt() and 0x01
        out.write(0x80 or rd)
        out.write(0x80 or (rcode and 0x0F))
        out.write(if (qEnd > 12) 0 else 0)
        out.write(if (qEnd > 12) 1 else 0)
        out.write(0); out.write(0)
        out.write(0); out.write(0)
        out.write(0); out.write(0)
        if (qEnd > 12) out.write(query, 12, qEnd - 12)
        return out.toByteArray()
    }

    private fun findQuestionEnd(packet: ByteArray, length: Int): Int? {
        var pos = 12
        var jumps = 0
        while (pos < length) {
            val len = packet[pos].toInt() and 0xFF
            if (len == 0) {
                pos++
                return if (pos + 4 <= length) pos + 4 else null
            }
            if ((len and 0xC0) == 0xC0) return null
            if (++jumps > 64) return null
            pos += 1 + len
        }
        return null
    }

    private fun skipName(packet: ByteArray, start: Int): Int {
        var pos = start
        var jumps = 0
        while (pos < packet.size) {
            val len = packet[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if ((len and 0xC0) == 0xC0) {
                return if (pos + 1 < packet.size) pos + 2 else -1
            }
            if (++jumps > 64) return -1
            pos += 1 + len
        }
        return -1
    }

    private fun readU16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun readU32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
}
