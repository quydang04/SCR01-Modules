package com.scr01.utilities

import com.scr01.utilities.root.PathSafetyGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PathSafetyGuardTest {

    @Test
    fun blocksCriticalSystemAndRadioPaths() {
        val blocked = listOf(
            "/",
            "/system",
            "/system/etc/hosts",
            "/vendor/bin/hostapd_cli",
            "/product/overlay/test.apk",
            "/odm/etc/foo",
            "/efs",
            "/efs/nv_data.bin",
            "/sec_efs/test",
            "/mnt/vendor/efs/x",
            "/mnt/vendor/nvdata/y",
            "/nvram/z",
            "/nvdata/w",
            "/data/system/packages.xml",
            "/data/adb/ksu/bin/busybox",
            "/dev/ccci_fs",
            "/proc/version",
            "/sys/class/power_supply/battery/siop_level"
        )
        for (p in blocked) {
            assertTrue("Expected blocked: $p", PathSafetyGuard.isHardBlockedForWrite(p))
        }
    }

    @Test
    fun allowsUserAndSafeAdbPaths() {
        assertFalse(PathSafetyGuard.isHardBlockedForWrite("/sdcard/Download/test.txt"))
        assertFalse(PathSafetyGuard.isHardBlockedForWrite("/data/local/tmp/foo"))
        assertFalse(PathSafetyGuard.isHardBlockedForWrite("/data/adb/modules/scr01_demo/disable"))
    }

    @Test
    fun traversalIntoBlockedPathIsBlocked() {
        assertTrue(PathSafetyGuard.isHardBlockedForWrite("/sdcard/../system/etc/hosts"))
        assertTrue(PathSafetyGuard.isHardBlockedForWrite("/data/adb/../../efs/test"))
    }

    @Test
    fun modulesPathRequiresExtraConfirm() {
        assertTrue(PathSafetyGuard.requiresExtraConfirm("/data/adb/modules"))
        assertTrue(PathSafetyGuard.requiresExtraConfirm("/data/adb/modules/scr01_sms_receive/disable"))
        assertFalse(PathSafetyGuard.requiresExtraConfirm("/sdcard/test.zip"))
    }
}
