package com.scr01.utilities

import com.scr01.utilities.signal.SignalTelemetryEngine
import com.scr01.utilities.signal.TelephonyDumpParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalFallbackParserTest {

    @Test
    fun parsesRealScr01TelephonyRegistryWithMaskedFields() {
        val dump = """
            mServiceState={mVoiceRegState=0(IN_SERVICE), mDataRegState=0(IN_SERVICE), mChannelNumber=1300, duplexMode()=1, mCellBandwidths=[20000, 100000], isManualNetworkSelection=false(automatic), MobileDataRoamingType=home, mNetworkRegistrationInfos=[NetworkRegistrationInfo{ domain=PS transportType=WWAN registrationState=HOME roamingType=NOT_ROAMING accessNetworkTechnology=LTE cellIdentity=CellIdentityLte:{ mCi=1******28 mPci=344 mTac=6**5 mEarfcn=1300 mBands=[] mBandwidth=2147483647 mMcc=452 mMnc=02 mAlphaLong=VinaPhone mAlphaShort=VinaPhone} dataSpecificInfo=android.telephony.DataSpecificRegistrationInfo :{ isEnDcAvailable = true } nrState=CONNECTED rRplmn=45202}]}
            mSignalStrength=SignalStrength:{mLte=CellSignalStrengthLte: rssi=-69 rsrp=-69 rsrq=-8 rssnr=17 cqi=12 ta=2147483647 level=4,mNr=CellSignalStrengthNr:{ csiRsrp = 2147483647 csiRsrq = 2147483647 csiSinr = 2147483647 ssRsrp = -97 ssRsrq = -11 ssSinr = 16 level = 1 },rat=14,primary=CellSignalStrengthLte}
            mDataConnectionState=2
            mCellInfo=[CellInfoLte:{mRegistered=YES CellIdentityLte:{ mCi=1******28 mPci=344 mTac=6**5 mEarfcn=1300 } CellSignalStrengthLte: rssi=-65 rsrp=-71 rsrq=-7 rssnr=0 cqi=13 ta=0 }, CellInfoNr:{mRegistered=YES CellIdentityNr:{ mPci = **9 mTac = 2147483647 mNrArfcn = 647328 } CellSignalStrengthNr:{ csiRsrp = 2147483647 csiRsrq = 2147483647 csiSinr = 2147483647 ssRsrp = -95 ssRsrq = -11 ssSinr = 14 } }, CellInfoNr:{mRegistered=NO CellIdentityNr:{ mPci = **0 mTac = 2147483647 mNrArfcn = 647328 } CellSignalStrengthNr:{ csiRsrp = 2147483647 csiRsrq = 2147483647 csiSinr = 2147483647 ssRsrp = -112 ssRsrq = -16 ssSinr = -4 } }]
        """.trimIndent()

        val snap = TelephonyDumpParser.parse(dump)
        assertTrue(snap.fromRootFallback)
        assertEquals("5G NSA", snap.networkModeBadge)
        assertEquals("VinaPhone", snap.operatorName)
        assertEquals("452-02", snap.plmn)
        assertEquals("20 + 100 MHz (120 MHz)", snap.totalBandwidthMhz)
        assertEquals(listOf("B3", "n78"), snap.caBands)

        val lte = snap.primaryCell
        assertNotNull(lte)
        assertEquals("B3", lte?.bandLabel)
        assertEquals("FDD", lte?.duplexMode)
        assertEquals(1300, lte?.arfcn)
        assertEquals(344, lte?.pci)
        assertNull(lte?.fullCellId) // masked 1******28 must safely parse as null
        assertNull(lte?.tacLac)     // masked 6**5 must safely parse as null
        assertEquals(-69.0, lte?.rsrp ?: 0.0, 0.01)
        assertEquals(17.0, lte?.sinr ?: 0.0, 0.01)
        assertEquals(12, lte?.cqi)

        val nr = snap.nrSecondaryCell
        assertNotNull(nr)
        assertEquals("n78", nr?.bandLabel)
        assertEquals(647328, nr?.arfcn)
        assertNull(nr?.pci)         // masked **9 must safely parse as null
        assertEquals(-97.0, nr?.rsrp ?: 0.0, 0.01)
        assertEquals(16.0, nr?.sinr ?: 0.0, 0.01)

        assertEquals(1, snap.neighborCells.size)
        assertEquals(-112.0, snap.neighborCells.first().rsrp ?: 0.0, 0.01)
    }

    @Test
    fun parsesRootTelephonyJsonWithUnmaskedLteAndNr() {
        val json = """
            {
              "operator": "VinaPhone",
              "netOp": "45202",
              "duplex": "FDD",
              "nrConnected": true,
              "bandwidths": [20000, 100000],
              "sigLte": {"rsrp": -75, "rsrq": -10, "rssnr": 11, "rssi": -75, "cqi": 13},
              "sigNr": {"ssRsrp": -93, "ssRsrq": -11, "ssSinr": 12},
              "cells": [
                {"rat":"LTE","registered":true,"ci":12345628,"pci":344,"tac":6015,"earfcn":1300,"mcc":"452","mnc":"02","rsrp":-80,"rsrq":-12,"rssnr":0,"cqi":10,"ta":2},
                {"rat":"LTE","registered":false,"pci":343,"tac":6015,"earfcn":1300,"rsrp":-81,"rsrq":-15,"rssi":-67},
                {"rat":"NR","registered":true,"pci":129,"nrarfcn":647328,"ssRsrp":-96,"ssRsrq":-11,"ssSinr":11},
                {"rat":"NR","registered":false,"pci":120,"nrarfcn":647328,"ssRsrp":-115,"ssRsrq":-22,"ssSinr":-9}
              ]
            }
        """.trimIndent()
        val snap = SignalTelemetryEngine.parseRootTelephonyJson(json, locationEnabled = true)
        assertNotNull(snap)
        assertEquals("5G NSA", snap!!.networkModeBadge)
        assertEquals(listOf("B3", "n78"), snap.caBands)
        assertEquals("20 + 100 MHz (120 MHz)", snap.totalBandwidthMhz)
        assertEquals(344, snap.primaryCell?.pci)
        assertEquals(1300, snap.primaryCell?.arfcn)
        assertEquals(6015, snap.primaryCell?.tacLac)
        assertEquals(-75.0, snap.primaryCell?.rsrp ?: 0.0, 0.01) // prefers fresh sigLte
        assertEquals(13, snap.primaryCell?.cqi)
        assertEquals(129, snap.nrSecondaryCell?.pci)
        assertEquals(647328, snap.nrSecondaryCell?.arfcn)
        assertEquals(-93.0, snap.nrSecondaryCell?.rsrp ?: 0.0, 0.01) // prefers fresh sigNr
        assertEquals(2, snap.neighborCells.size)
    }
}
