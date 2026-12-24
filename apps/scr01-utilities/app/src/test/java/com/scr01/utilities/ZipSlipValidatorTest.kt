package com.scr01.utilities

import com.scr01.utilities.files.ArchiveEngine
import com.scr01.utilities.root.PathSafetyGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZipSlipValidatorTest {

    @Test
    fun rejectsTraversalAndAbsolutePaths() {
        assertFalse(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "../evil.txt"))
        assertFalse(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "/system/evil.so"))
        assertFalse(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "sub/../../escape.txt"))
        assertFalse(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "ok/link", "../../etc/passwd"))
        assertFalse(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "ok/link", "/data/system/x"))
    }

    @Test
    fun acceptsNormalRelativeEntries() {
        assertTrue(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "readme.txt"))
        assertTrue(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "dir/sub/file.bin"))
        assertTrue(PathSafetyGuard.isSafeArchiveEntry("/sdcard/out", "dir/link", "../readme.txt"))
    }

    @Test
    fun sltListingValidationCatchesBadEntry() {
        val badListing = """
            7-Zip (z) 24.09
            ----------
            Path = safe/a.txt
            Size = 10

            Path = safe/../../evil.sh
            Size = 20
        """.trimIndent()
        assertFalse(ArchiveEngine.validateSltListing("/sdcard/extract", badListing))

        val goodListing = """
            ----------
            Path = folder/a.txt
            Size = 10

            Path = folder/b.txt
            Size = 20
        """.trimIndent()
        assertTrue(ArchiveEngine.validateSltListing("/sdcard/extract", goodListing))
    }
}
