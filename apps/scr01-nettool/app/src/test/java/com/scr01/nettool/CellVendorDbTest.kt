package com.scr01.nettool

import com.scr01.nettool.signal.CellVendorDb
import com.scr01.nettool.signal.MatchLevel
import com.scr01.nettool.signal.VendorEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CellVendorDbTest {

    @Test
    fun normalizePlmn_formatsConsistentMccMnc() {
        assertEquals("452-02", CellVendorDb.normalizePlmn("45202"))
        assertEquals("452-02", CellVendorDb.normalizePlmn("452-02"))
        assertEquals("452-04", CellVendorDb.normalizePlmn(" 452-04 "))
        assertEquals("", CellVendorDb.normalizePlmn(""))
    }

    @Test
    fun parseCsv_handlesHeaderCommentsAndEmptyEnb() {
        val csv = """
            # Sample vendor DB
            plmn,tac,enb,vendor,region,note
            452-02,6165,612761,Nokia,HCMC,5G NSA
            45202;6165;;Ericsson;HCMC;TAC fallback
            bad_line
        """.trimIndent()

        val (entries, skipped) = CellVendorDb.parseCsv(csv)
        assertEquals(2, entries.size)
        assertEquals(1, skipped)
        assertEquals(612761L, entries[0].enb)
        assertEquals("Nokia", entries[0].vendor)
        assertEquals("452-02", entries[1].plmn)
        assertNull(entries[1].enb)
        assertEquals("Ericsson", entries[1].vendor)
    }

    @Test
    fun parseJson_and_toJson_roundtrip() {
        val sample = listOf(
            VendorEntry("45202", 6165, 612761L, "Nokia", "HCMC", "5G"),
            VendorEntry("452-02", 6165, null, "Ericsson", "HCMC", "")
        )
        val json = CellVendorDb.toJson(sample)
        val (parsed, skipped) = CellVendorDb.parseAuto(json)
        assertEquals(0, skipped)
        assertEquals(2, parsed.size)
        assertEquals("452-02", parsed[0].plmn)
        assertEquals("Nokia", parsed[0].vendor)
        assertEquals("Ericsson", parsed[1].vendor)

        val wrapped = """{"entries": $json}"""
        assertEquals(2, CellVendorDb.parseJson(wrapped).first.size)
    }

    @Test
    fun lookup_respectsEnbThenTacThenPlmnPriority() {
        val db = listOf(
            VendorEntry("452-02", null, null, "DefaultOEM", "VN"),
            VendorEntry("452-02", 6165, null, "Ericsson", "HCMC"),
            VendorEntry("452-02", 6165, 612761L, "Nokia", "District 1")
        )

        val enbHit = CellVendorDb.lookup(db, "452-02", 6165, 612761L)
        assertNotNull(enbHit)
        assertEquals(MatchLevel.ENB, enbHit!!.matchLevel)
        assertEquals("Nokia", enbHit.entry.vendor)

        val tacHit = CellVendorDb.lookup(db, "45202", 6165, 999999L)
        assertNotNull(tacHit)
        assertEquals(MatchLevel.TAC, tacHit!!.matchLevel)
        assertEquals("Ericsson", tacHit.entry.vendor)

        val plmnHit = CellVendorDb.lookup(db, "452-02", 1234, 999999L)
        assertNotNull(plmnHit)
        assertEquals(MatchLevel.PLMN, plmnHit!!.matchLevel)
        assertEquals("DefaultOEM", plmnHit.entry.vendor)

        assertNull(CellVendorDb.lookup(db, "452-04", 6165, 612761L))
    }

    @Test
    fun buildCellMapperUrl_formatsMccMncAndRat() {
        assertEquals(
            "https://www.cellmapper.net/map?MCC=452&MNC=2&type=LTE&showTowers=true&latitude=16.0&longitude=106.5&zoom=6",
            CellVendorDb.buildCellMapperUrl("452-02", "LTE")
        )
        assertEquals(
            "https://www.cellmapper.net/map?MCC=452&MNC=4&type=NR&showTowers=true&latitude=16.0&longitude=106.5&zoom=6",
            CellVendorDb.buildCellMapperUrl("45204", "NR")
        )
        assertEquals(
            "https://www.cellmapper.net/map?MCC=440&MNC=50&type=LTE&showTowers=true",
            CellVendorDb.buildCellMapperUrl("440-50", "LTE")
        )
        assertNull(CellVendorDb.buildCellMapperUrl(null, "LTE"))
    }
}
