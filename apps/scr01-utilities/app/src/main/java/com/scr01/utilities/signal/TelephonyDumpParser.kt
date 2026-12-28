package com.scr01.utilities.signal

/**
 * Pure parser for `dumpsys telephony.registry` used when Location is OFF or NetMonster returns empty.
 * Handles Android 11 masked values (e.g. `mCi=1******28`, `mPci = **9`, `2147483647`) safely as null.
 */
object TelephonyDumpParser {

    private const val UNAVAILABLE = Int.MAX_VALUE
    private const val UNAVAILABLE_LONG = Long.MAX_VALUE

    fun parse(
        dump: String,
        fallbackOperator: String = "",
        fallbackPlmn: String? = null,
        hasPermission: Boolean = false,
        locationEnabled: Boolean = false,
        rxBytesPerSec: Long = 0L,
        txBytesPerSec: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): SignalSnapshot {
        val ssLine = dump.lineSequence().firstOrNull { it.contains("mServiceState=") }.orEmpty()
        val sigLine = dump.lineSequence().firstOrNull { it.contains("mSignalStrength=") }.orEmpty()
        val cellInfoLine = dump.lineSequence().firstOrNull { it.contains("mCellInfo=") }.orEmpty()
        val dataState = Regex("mDataConnectionState=(\\d+)").find(dump)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1

        // 1. ServiceState basics
        val bwsKhz = Regex("mCellBandwidths=\\[([^\\]]*)\\]")
            .find(ssLine)?.groupValues?.getOrNull(1)
            ?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
            ?.filter { it > 0 && it < 500_000 }
            .orEmpty()
        val (bwLabels, totalBw) = SignalMapper.formatTotalBandwidthKhz(bwsKhz)

        val duplex = when (Regex("duplexMode\\(\\)=(\\d+)").find(ssLine)?.groupValues?.getOrNull(1)?.toIntOrNull()) {
            1 -> "FDD"
            2 -> "TDD"
            else -> null
        }
        val nrConnected = ssLine.contains("nrState=CONNECTED")
        val isRoaming = ssLine.contains("MobileDataRoamingType=roaming", ignoreCase = true)

        // Extract PS registration cell identity (prefer PS over CS)
        val psBlock = Regex("domain=PS[^\\n]*?cellIdentity=CellIdentityLte:\\{([^}]*)\\}").find(ssLine)?.groupValues?.getOrNull(1)
            ?: Regex("cellIdentity=CellIdentityLte:\\{([^}]*)\\}").find(ssLine)?.groupValues?.getOrNull(1)
        val ssAlphaLong = extractRawValue(psBlock.orEmpty(), "mAlphaLong")
        val ssMcc = extractExactInt(psBlock.orEmpty(), "mMcc")?.toString()
        val ssMnc = extractRawValue(psBlock.orEmpty(), "mMnc")?.takeIf { it.all { c -> c.isDigit() } && it.isNotEmpty() }
        val ssEarfcn = extractExactInt(psBlock.orEmpty(), "mEarfcn")
            ?: extractExactInt(ssLine, "mChannelNumber")
        val ssPci = extractExactInt(psBlock.orEmpty(), "mPci")
        val ssTac = extractExactInt(psBlock.orEmpty(), "mTac")
        val ssCi = extractExactLong(psBlock.orEmpty(), "mCi")

        val plmn = if (!ssMcc.isNullOrBlank() && !ssMnc.isNullOrBlank()) "$ssMcc-$ssMnc" else fallbackPlmn
        val operator = ssAlphaLong?.takeIf { it.isNotBlank() && it != "null" } ?: fallbackOperator.ifBlank { "--" }

        // 2. SignalStrength LTE & NR
        val lteSigBlock = Regex("mLte=CellSignalStrengthLte:\\s*([^,}]+)").find(sigLine)?.groupValues?.getOrNull(1).orEmpty()
        val nrSigBlock = Regex("mNr=CellSignalStrengthNr:\\{([^}]*)\\}").find(sigLine)?.groupValues?.getOrNull(1).orEmpty()

        val lteRssi = extractExactInt(lteSigBlock, "rssi")?.takeIf { it in -140..-10 }
        val lteRsrp = extractExactInt(lteSigBlock, "rsrp")?.takeIf { it in -150..-30 }?.toDouble()
        val lteRsrq = extractExactInt(lteSigBlock, "rsrq")?.takeIf { it in -35..5 }?.toDouble()
        val lteSinr = extractExactInt(lteSigBlock, "rssnr")?.takeIf { it in -30..50 }?.toDouble()
        val lteCqi = extractExactInt(lteSigBlock, "cqi")?.takeIf { it in 0..30 }
        val lteTa = extractExactInt(lteSigBlock, "ta")?.takeIf { it in 0..1282 }

        val nrSsRsrp = extractExactInt(nrSigBlock, "ssRsrp")?.takeIf { it in -156..-30 }?.toDouble()
        val nrSsRsrq = extractExactInt(nrSigBlock, "ssRsrq")?.takeIf { it in -43..20 }?.toDouble()
        val nrSsSinr = extractExactInt(nrSigBlock, "ssSinr")?.takeIf { it in -25..50 }?.toDouble()
        val nrCsiRsrp = extractExactInt(nrSigBlock, "csiRsrp")?.takeIf { it in -156..-30 }
        val nrCsiRsrq = extractExactInt(nrSigBlock, "csiRsrq")?.takeIf { it in -43..20 }
        val nrCsiSinr = extractExactInt(nrSigBlock, "csiSinr")?.takeIf { it in -25..50 }

        // 3. Parse mCellInfo entries for NR ARFCN + neighbor cells
        val parsedLteCells = parseCellInfoLte(cellInfoLine)
        val parsedNrCells = parseCellInfoNr(cellInfoLine)

        val regLte = parsedLteCells.firstOrNull { it.first }?.second
        val regNr = parsedNrCells.firstOrNull { it.first }?.second

        val primaryLte: CellUiModel? = if (lteRsrp != null || regLte != null || ssEarfcn != null) {
            val earfcn = regLte?.arfcn ?: ssEarfcn
            val resolved = RfFrequencyResolver.resolveLteEarfcn(earfcn)
            val rsrp = lteRsrp ?: regLte?.rsrp
            val rsrq = lteRsrq ?: regLte?.rsrq
            val sinr = lteSinr ?: regLte?.sinr
            val ta = lteTa ?: regLte?.ta
            val ci = ssCi ?: regLte?.fullCellId?.toLongOrNull()
            val enb = ci?.takeIf { it > 0 }?.let { (it / 256L).toInt() }
            val sector = ci?.takeIf { it > 0 }?.let { (it % 256L).toInt() }
            val cellIdLabel = when {
                enb != null && sector != null -> "$enb-$sector"
                ci != null -> ci.toString()
                else -> null
            }
            CellUiModel(
                rat = "LTE",
                techDetailLabel = "4G LTE",
                connectionRole = "PCC",
                isPrimary = true,
                isSecondary = false,
                bandLabel = resolved?.bandLabel ?: regLte?.bandLabel ?: "--",
                frequencyMhz = resolved?.frequencyMhz ?: regLte?.frequencyMhz,
                duplexMode = duplex ?: resolved?.duplex ?: regLte?.duplexMode,
                bandwidthMhz = bwLabels.firstOrNull(),
                arfcn = earfcn,
                pci = ssPci ?: regLte?.pci,
                enbId = enb,
                sectorId = sector,
                fullCellId = ci?.toString(),
                cellIdLabel = cellIdLabel,
                tacLac = ssTac ?: regLte?.tacLac,
                rsrp = rsrp,
                rsrq = rsrq,
                sinr = sinr,
                rssi = lteRssi ?: regLte?.rssi,
                cqi = lteCqi ?: regLte?.cqi,
                ta = ta,
                estimatedDistanceMeters = RfFrequencyResolver.estimateLteDistanceMeters(ta),
                quality = SignalMapper.classifyRsrp(rsrp),
                rsrqQuality = SignalMapper.classifyRsrq(rsrq),
                sinrQuality = SignalMapper.classifySinr(sinr)
            )
        } else null

        val secondaryNr: CellUiModel? = if (nrConnected || nrSsRsrp != null || regNr != null) {
            val arfcn = regNr?.arfcn
            val resolved = RfFrequencyResolver.resolveNrArfcn(arfcn)
            val rsrp = nrSsRsrp ?: nrCsiRsrp?.toDouble() ?: regNr?.rsrp
            val rsrq = nrSsRsrq ?: nrCsiRsrq?.toDouble() ?: regNr?.rsrq
            val sinr = nrSsSinr ?: nrCsiSinr?.toDouble() ?: regNr?.sinr
            CellUiModel(
                rat = "NR",
                techDetailLabel = "5G NR · NSA",
                connectionRole = "SCC",
                isPrimary = false,
                isSecondary = true,
                bandLabel = resolved?.bandLabel ?: regNr?.bandLabel ?: "--",
                frequencyMhz = resolved?.frequencyMhz ?: regNr?.frequencyMhz,
                duplexMode = resolved?.duplex ?: regNr?.duplexMode,
                bandwidthMhz = bwLabels.getOrNull(1),
                arfcn = arfcn,
                pci = regNr?.pci,
                tacLac = regNr?.tacLac,
                rsrp = rsrp,
                rsrq = rsrq,
                sinr = sinr,
                csiRsrp = nrCsiRsrp,
                csiRsrq = nrCsiRsrq,
                csiSinr = nrCsiSinr,
                quality = SignalMapper.classifyRsrp(rsrp),
                rsrqQuality = SignalMapper.classifyRsrq(rsrq),
                sinrQuality = SignalMapper.classifySinr(sinr)
            )
        } else null

        val neighbors = buildList {
            parsedLteCells.filter { !it.first }.forEach { add(it.second) }
            parsedNrCells.filter { !it.first }.forEach { add(it.second) }
        }.sortedByDescending { it.rsrp ?: it.rssi?.toDouble() ?: -999.0 }

        val caBands = linkedSetOf<String>()
        primaryLte?.bandLabel?.takeIf { it != "--" }?.let { caBands.add(it) }
        secondaryNr?.bandLabel?.takeIf { it != "--" }?.let { caBands.add(it) }

        val badge = when {
            primaryLte != null && secondaryNr != null -> "5G NSA"
            primaryLte == null && secondaryNr != null -> "5G SA"
            primaryLte != null && caBands.size > 1 -> "4G+ CA"
            primaryLte != null -> "4G LTE"
            else -> "--"
        }

        return SignalSnapshot(
            hasPermission = hasPermission,
            locationEnabled = locationEnabled,
            operatorName = operator,
            plmn = plmn,
            networkModeBadge = badge,
            primaryCell = primaryLte ?: secondaryNr?.copy(isPrimary = true, isSecondary = false, connectionRole = "PCC"),
            nrSecondaryCell = if (primaryLte != null) secondaryNr else null,
            caBands = caBands.toList(),
            cellBandwidthsMhz = bwLabels,
            totalBandwidthMhz = totalBw,
            duplexModeLabel = duplex ?: primaryLte?.duplexMode,
            dataStateCode = dataState,
            isRoaming = isRoaming,
            rxBytesPerSec = rxBytesPerSec,
            txBytesPerSec = txBytesPerSec,
            secondaryCells = if (primaryLte != null && secondaryNr != null) listOf(secondaryNr) else emptyList(),
            neighborCells = neighbors,
            fromRootFallback = true,
            updatedAtMs = nowMs
        )
    }

    private fun parseCellInfoLte(line: String): List<Pair<Boolean, CellUiModel>> {
        val out = mutableListOf<Pair<Boolean, CellUiModel>>()
        val regex = Regex("CellInfoLte:\\{([^}]*CellIdentityLte:\\{[^}]*\\}[^}]*)\\}")
        regex.findAll(line).forEach { m ->
            val body = m.groupValues[1]
            val registered = body.contains("mRegistered=YES")
            val idPart = Regex("CellIdentityLte:\\{([^}]*)\\}").find(body)?.groupValues?.getOrNull(1).orEmpty()
            val sigPart = body.substringAfter("CellSignalStrengthLte:", "")
            val earfcn = extractExactInt(idPart, "mEarfcn")
            val resolved = RfFrequencyResolver.resolveLteEarfcn(earfcn)
            val ci = extractExactLong(idPart, "mCi")
            val rsrp = extractExactInt(sigPart, "rsrp")?.takeIf { it in -150..-30 }?.toDouble()
            val rsrq = extractExactInt(sigPart, "rsrq")?.takeIf { it in -35..5 }?.toDouble()
            val sinr = extractExactInt(sigPart, "rssnr")?.takeIf { it in -30..50 }?.toDouble()
            val ta = extractExactInt(sigPart, "ta")?.takeIf { it in 0..1282 }
            out.add(
                registered to CellUiModel(
                    rat = "LTE",
                    techDetailLabel = "4G LTE",
                    connectionRole = if (registered) "PCC" else "NBR",
                    isPrimary = registered,
                    isSecondary = false,
                    bandLabel = resolved?.bandLabel ?: "--",
                    frequencyMhz = resolved?.frequencyMhz,
                    duplexMode = resolved?.duplex,
                    arfcn = earfcn,
                    pci = extractExactInt(idPart, "mPci"),
                    enbId = ci?.takeIf { it > 0 }?.let { (it / 256L).toInt() },
                    sectorId = ci?.takeIf { it > 0 }?.let { (it % 256L).toInt() },
                    fullCellId = ci?.toString(),
                    tacLac = extractExactInt(idPart, "mTac"),
                    rsrp = rsrp,
                    rsrq = rsrq,
                    sinr = sinr,
                    rssi = extractExactInt(sigPart, "rssi")?.takeIf { it in -140..-10 },
                    cqi = extractExactInt(sigPart, "cqi")?.takeIf { it in 0..30 },
                    ta = ta,
                    estimatedDistanceMeters = RfFrequencyResolver.estimateLteDistanceMeters(ta),
                    quality = SignalMapper.classifyRsrp(rsrp),
                    rsrqQuality = SignalMapper.classifyRsrq(rsrq),
                    sinrQuality = SignalMapper.classifySinr(sinr)
                )
            )
        }
        return out
    }

    private fun parseCellInfoNr(line: String): List<Pair<Boolean, CellUiModel>> {
        val out = mutableListOf<Pair<Boolean, CellUiModel>>()
        val regex = Regex("CellInfoNr:\\{([^}]*CellIdentityNr:\\{[^}]*\\}\\s*CellSignalStrengthNr:\\{[^}]*\\}[^}]*)\\}")
        regex.findAll(line).forEach { m ->
            val body = m.groupValues[1]
            val registered = body.contains("mRegistered=YES")
            val idPart = Regex("CellIdentityNr:\\{([^}]*)\\}").find(body)?.groupValues?.getOrNull(1).orEmpty()
            val sigPart = Regex("CellSignalStrengthNr:\\{([^}]*)\\}").find(body)?.groupValues?.getOrNull(1).orEmpty()
            val arfcn = extractExactInt(idPart, "mNrArfcn")
            val resolved = RfFrequencyResolver.resolveNrArfcn(arfcn)
            val ssRsrp = extractExactInt(sigPart, "ssRsrp")?.takeIf { it in -156..-30 }?.toDouble()
            val ssRsrq = extractExactInt(sigPart, "ssRsrq")?.takeIf { it in -43..20 }?.toDouble()
            val ssSinr = extractExactInt(sigPart, "ssSinr")?.takeIf { it in -25..50 }?.toDouble()
            out.add(
                registered to CellUiModel(
                    rat = "NR",
                    techDetailLabel = if (registered) "5G NR · NSA" else "5G NR",
                    connectionRole = if (registered) "SCC" else "NBR",
                    isPrimary = false,
                    isSecondary = registered,
                    bandLabel = resolved?.bandLabel ?: "--",
                    frequencyMhz = resolved?.frequencyMhz,
                    duplexMode = resolved?.duplex,
                    arfcn = arfcn,
                    pci = extractExactInt(idPart, "mPci"),
                    tacLac = extractExactInt(idPart, "mTac"),
                    rsrp = ssRsrp,
                    rsrq = ssRsrq,
                    sinr = ssSinr,
                    csiRsrp = extractExactInt(sigPart, "csiRsrp")?.takeIf { it in -156..-30 },
                    csiRsrq = extractExactInt(sigPart, "csiRsrq")?.takeIf { it in -43..20 },
                    csiSinr = extractExactInt(sigPart, "csiSinr")?.takeIf { it in -25..50 },
                    quality = SignalMapper.classifyRsrp(ssRsrp),
                    rsrqQuality = SignalMapper.classifyRsrq(ssRsrq),
                    sinrQuality = SignalMapper.classifySinr(ssSinr)
                )
            )
        }
        return out
    }

    private fun extractRawValue(block: String, key: String): String? {
        return Regex("\\b$key\\s*=\\s*([^\\s,}]+)").find(block)?.groupValues?.getOrNull(1)
    }

    private fun extractExactInt(block: String, key: String): Int? {
        val raw = extractRawValue(block, key) ?: return null
        if (raw.contains('*')) return null
        val v = raw.toIntOrNull() ?: return null
        return if (v == UNAVAILABLE) null else v
    }

    private fun extractExactLong(block: String, key: String): Long? {
        val raw = extractRawValue(block, key) ?: return null
        if (raw.contains('*')) return null
        val v = raw.toLongOrNull() ?: return null
        return if (v == UNAVAILABLE_LONG || v == UNAVAILABLE.toLong()) null else v
    }
}
