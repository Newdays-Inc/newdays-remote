// NEWDAYS: JVM unit tests of the pos rules (spec PHASE5 s4.1, s7.1, s14.2) and the colours (s14.3).
// Licence: AGPL-3.0.
package ca.newdays.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PosPolicyTest {
    private val options = PosPolicy.FORCED_OPTIONS.toMap()

    @Test
    fun forcedOptionsMatchTheSpec() {
        assertEquals("password", options["approve-mode"])
        assertEquals("use-permanent-password", options["verification-method"])
        assertEquals("N", options["enable-file-transfer"])
        assertEquals("Y", options["enable-clipboard"])
        assertEquals("N", options["enable-audio"])
        assertEquals("N", options["direct-server"])
        assertEquals("Y", options["enable-keyboard"])
    }

    @Test
    fun forcedOptionKeysAreUnique() {
        assertEquals(PosPolicy.FORCED_OPTIONS.size, options.size)
    }

    @Test
    fun serverLockKeysAreNotTouchedAtRuntime() {
        // These are locked at build time (apply-config.sh); the runtime list must never change them.
        for (k in listOf("custom-rendezvous-server", "relay-server", "key", "api-server", "proxy-url")) {
            assertFalse(k, options.containsKey(k))
        }
    }

    @Test
    fun startsOnBootAndAfterUpdateOnly() {
        assertTrue(PosPolicy.shouldStartOn("android.intent.action.BOOT_COMPLETED"))
        assertTrue(PosPolicy.shouldStartOn("android.intent.action.QUICKBOOT_POWERON"))
        assertTrue(PosPolicy.shouldStartOn("android.intent.action.MY_PACKAGE_REPLACED"))
        // Upstream's adb debug action is not a start action in pos.
        assertFalse(PosPolicy.shouldStartOn("com.carriez.flutter_hbb.DEBUG_BOOT_COMPLETED"))
        assertFalse(PosPolicy.shouldStartOn(null))
        assertFalse(PosPolicy.shouldStartOn(""))
        assertFalse(PosPolicy.shouldStartOn("android.intent.action.PACKAGE_REPLACED"))
        assertFalse(PosPolicy.shouldStartOn("android.intent.action.SCREEN_ON"))
    }

    @Test
    fun locksHoldWhenEveryForcedOptionReadsBack() {
        assertTrue(PosPolicy.locksHold { options[it] })
    }

    @Test
    fun locksFailClosedOnAnyMismatch() {
        // The accept prompt would come back: approve-mode not password.
        assertFalse(PosPolicy.locksHold { if (it == "approve-mode") "click" else options[it] })
        assertFalse(PosPolicy.locksHold { if (it == "approve-mode") "" else options[it] })
        // Temporary password allowed.
        assertFalse(PosPolicy.locksHold { if (it == "verification-method") "use-both-passwords" else options[it] })
        // File transfer on (folder picker path).
        assertFalse(PosPolicy.locksHold { if (it == "enable-file-transfer") "Y" else options[it] })
        // JNI read failed.
        assertFalse(PosPolicy.locksHold { if (it == "verification-method") null else options[it] })
        assertFalse(PosPolicy.locksHold { null })
        // Nothing locked at all (lockOption missing): stock defaults read back.
        assertFalse(PosPolicy.locksHold { "" })
    }

    @Test
    fun everyPromptingChannelMethodIsRefused() {
        // Stock "mChannel" methods that open a prompt or a settings screen (s14.2 P2-P7, P9).
        for (m in listOf(
            "init_service", "request_permission", "start_action", "stop_service", "stop_input",
            "pick_import_files", "export_file", "pick_import_directory", "export_files", "import_file",
            "import_directory", "check_permission", "on_voice_call_started", "set_start_on_boot_opt",
        )) {
            assertFalse(m, PosPolicy.isChannelMethodAllowed(m))
        }
        assertFalse(PosPolicy.isChannelMethodAllowed(null))
    }

    @Test
    fun notificationTextIsTheAppName() {
        assertEquals("Newdays Support", PosPolicy.APP_NAME)
        assertEquals(1, PosPolicy.NOTIFICATION_ID)
    }

    @Test
    fun coloursMatchTheSpec() {
        assertEquals(0xFFFFFBF6.toInt(), NewdaysColors.PAPER)
        assertEquals(0xFFFDE7D6.toInt(), NewdaysColors.DAWN_TOP)
        assertEquals(0xFFFFC24B.toInt(), NewdaysColors.SUN)
        assertEquals(0xFFC0850F.toInt(), NewdaysColors.SUN_DEEP)
        assertEquals(0xFF0E2038.toInt(), NewdaysColors.INK)
        assertEquals(0xFF46506A.toInt(), NewdaysColors.INK_SOFT)
        assertEquals(0xFFFF5A4D.toInt(), NewdaysColors.CORAL)
    }
}
