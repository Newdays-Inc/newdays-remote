// NEWDAYS: IssueBridge, the client side of PHASE4 s6.5: check order, every keep/drop decision of the 5.9 row, the
// reply rules, and that the text never reaches the log. Licence: AGPL-3.0.
package ca.newdays.remote.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class IssueBridgeTest {
    private val logs = mutableListOf<String>()
    private val updater = FakeUpdater()

    private fun bridge(pin: String = TEST_PIN) =
        IssueBridge(updater, IssueContract.UPDATER_AUTHORITY, IssueContract.UPDATER_PACKAGE, pin) { logs += it }

    private val secret = "my card reader PIN is 4321"

    @Test
    fun `acquire, then package, then pinned signer, then call on the same client, then close`() {
        val r = bridge().submit(report("r1", secret))
        assertEquals(Handoff.Accepted(IssueContract.STATUS_QUEUED), r)
        assertEquals(
            listOf(
                "acquire:ca.newdays.fleet.updater.issues",
                "resolve:ca.newdays.fleet.updater.issues",
                "cert:ca.newdays.fleet.updater",
                "call:submitIssue",
                "close",
            ),
            updater.calls,
        )
        // Exactly the cleaned text, createdAtMs and rustdeskId reach the provider, under the reportId.
        val stored = updater.outbox.getValue("r1")
        assertEquals(secret, stored[IssueContract.EXTRA_MESSAGE])
        assertEquals(1_000L, stored[IssueContract.EXTRA_CREATED_AT_MS])
        assertEquals("123456789", stored[IssueContract.EXTRA_RUSTDESK_ID])
    }

    @Test
    fun `null rustdeskId is passed as null`() {
        bridge().submit(report("r1", rustdeskId = null))
        assertTrue(updater.outbox.getValue("r1").containsKey(IssueContract.EXTRA_RUSTDESK_ID))
        assertNull(updater.outbox.getValue("r1")[IssueContract.EXTRA_RUSTDESK_ID])
    }

    @Test
    fun `not installed = unavailable, nothing called`() {
        updater.installed = false
        assertEquals(Handoff.Unavailable("not_installed"), bridge().submit(report("r1")))
        assertTrue(updater.outbox.isEmpty())
    }

    @Test
    fun `wrong package serving the authority = unavailable, text not sent, client closed`() {
        updater.servingPackage = "com.evil.squatter"
        assertEquals(Handoff.Unavailable("wrong_package"), bridge().submit(report("r1", secret)))
        assertFalse(updater.calls.any { it.startsWith("call:") })
        assertEquals(0, updater.certChecks)
        assertEquals(1, updater.closed)
        assertTrue(updater.outbox.isEmpty())
    }

    @Test
    fun `no provider package resolved = unavailable`() {
        updater.servingPackage = null
        assertEquals(Handoff.Unavailable("wrong_package"), bridge().submit(report("r1")))
    }

    @Test
    fun `wrong signer against the pin = unavailable, text not sent`() {
        updater.certSha256 = OTHER_PIN
        assertEquals(Handoff.Unavailable("wrong_signer"), bridge().submit(report("r1", secret)))
        assertFalse(updater.calls.any { it.startsWith("call:") })
        assertEquals(1, updater.closed)
    }

    @Test
    fun `empty or malformed pin fails closed before anything is acquired`() {
        for (pin in listOf("", "abc", TEST_PIN.dropLast(1) + "g", TEST_PIN + "0")) {
            assertEquals(pin, Handoff.Unavailable("no_pin"), bridge(pin).submit(report("r1")))
        }
        assertEquals(0, updater.acquired)
        assertTrue(updater.outbox.isEmpty())
    }

    @Test
    fun `upper-case pin is accepted`() {
        assertEquals(Handoff.Accepted(IssueContract.STATUS_QUEUED), bridge(TEST_PIN.uppercase()).submit(report("r1")))
    }

    @Test
    fun `a throw and a DeadObjectException = unavailable, client closed, class name logged only`() {
        for (e in listOf(SecurityException("no permission"), DeadObjectException(), IllegalStateException("x"))) {
            updater.throwOnCall = e
            assertEquals(Handoff.Unavailable(e.javaClass.simpleName), bridge().submit(report("r1", secret)))
        }
        assertEquals(3, updater.closed)
        assertTrue(logs.any { it.contains("DeadObjectException") })
        assertTrue(logs.none { it.contains(secret) || it.contains("no permission") })
    }

    @Test
    fun `busy, outbox_full, apiVersion below 1, missing reply = unavailable`() {
        val cases = listOf<Pair<() -> Map<String, Any?>?, Handoff>>(
            Pair({ updater.reply(false, IssueContract.REPLY_ERROR to "busy") }, Handoff.Unavailable("busy")),
            Pair({ updater.reply(false, IssueContract.REPLY_ERROR to "outbox_full") }, Handoff.Unavailable("outbox_full")),
            Pair(
                { mapOf(IssueContract.REPLY_API_VERSION to 0, IssueContract.REPLY_OK to true, IssueContract.REPLY_STATUS to "sent") },
                Handoff.Unavailable("api_version"),
            ),
            Pair({ mapOf(IssueContract.REPLY_OK to true, IssueContract.REPLY_STATUS to "sent") }, Handoff.Unavailable("api_version")),
            Pair({ mapOf(IssueContract.REPLY_API_VERSION to "1", IssueContract.REPLY_OK to true) }, Handoff.Unavailable("api_version")),
            Pair({ null }, Handoff.Unavailable("no_reply")),
        )
        for ((reply, expected) in cases) {
            updater.submitReply = reply
            assertEquals(expected, bridge().submit(report("r1")))
        }
    }

    @Test
    fun `rejected and bad_argument are permanent`() {
        updater.submitReply = { updater.reply(true, IssueContract.REPLY_STATUS to "rejected") }
        assertEquals(Handoff.Permanent("rejected"), bridge().submit(report("r1")))
        updater.submitReply = { updater.reply(false, IssueContract.REPLY_ERROR to "bad_argument") }
        assertEquals(Handoff.Permanent("bad_argument"), bridge().submit(report("r1")))
    }

    @Test
    fun `sent and queued are accepted, a higher apiVersion too`() {
        updater.newStatus = IssueContract.STATUS_SENT
        assertEquals(Handoff.Accepted("sent"), bridge().submit(report("r1")))
        updater.submitReply = { mapOf(IssueContract.REPLY_API_VERSION to 2, IssueContract.REPLY_OK to true, IssueContract.REPLY_STATUS to "queued") }
        assertEquals(Handoff.Accepted("queued"), bridge().submit(report("r2")))
    }

    @Test
    fun `answers outside the contract keep the report (never dropped on an unknown answer)`() {
        val cases = listOf<Map<String, Any?>>(
            updater.reply(true, IssueContract.REPLY_STATUS to "unknown"),
            updater.reply(true),
            updater.reply(false, IssueContract.REPLY_ERROR to "something_new"),
            updater.reply(false),
            mapOf(IssueContract.REPLY_API_VERSION to 1),
        )
        for (c in cases) {
            updater.submitReply = { c }
            assertTrue(c.toString(), bridge().submit(report("r1")) is Handoff.Unavailable)
        }
    }

    @Test
    fun `getIssueStatus through the same checks`() {
        bridge().submit(report("r1"))
        assertEquals("queued", bridge().status("r1"))
        assertEquals("unknown", bridge().status("nope"))
        updater.certSha256 = OTHER_PIN
        assertNull(bridge().status("r1"))
        updater.certSha256 = TEST_PIN
        updater.statusScript.add("bogus")
        assertNull(bridge().status("r1"))
    }

    @Test
    fun `reportId and rustdeskId formats`() {
        assertTrue(IssueContract.isReportId("5d0c3a8e-0f7b-4c1e-9a65-2b7f4d1e8c90"))
        assertFalse(IssueContract.isReportId(""))
        assertFalse(IssueContract.isReportId("a".repeat(65)))
        assertFalse(IssueContract.isReportId("a\n"))
        assertFalse(IssueContract.isReportId("a_b"))
        assertEquals("123456789", IssueContract.rustdeskIdOrNull("123456789"))
        assertNull(IssueContract.rustdeskIdOrNull(""))
        assertNull(IssueContract.rustdeskIdOrNull("a b"))
        assertNull(IssueContract.rustdeskIdOrNull("x".repeat(33)))
        assertNull(IssueContract.rustdeskIdOrNull(null))
    }

    @Test
    fun `parsePin known answer`() {
        val hex = (0 until 32).joinToString("") { "%02x".format(it) }
        assertTrue(ByteArray(32) { it.toByte() }.contentEquals(IssueBridge.parsePin(hex)))
        assertTrue(ByteArray(32) { 0xAB.toByte() }.contentEquals(IssueBridge.parsePin("AB".repeat(32))))
        assertTrue(ByteArray(32) { 0xFF.toByte() }.contentEquals(IssueBridge.parsePin("fF".repeat(32))))
        assertNull(IssueBridge.parsePin("0".repeat(63)))
        assertNull(IssueBridge.parsePin("g".repeat(64)))
        assertNull(IssueBridge.parsePin(" " + "0".repeat(63)))
    }

    @Test
    fun `contract names match apply-config, both manifests and the harness`() {
        // The tests run in flutter/android/app (Gradle); walk up to the repository root.
        var root: File? = File("").absoluteFile
        while (root != null && !File(root, "newdays/apply-config.sh").isFile) root = root.parentFile
        assertTrue("repository root not found from ${File("").absolutePath}", root != null)
        fun read(path: String) = File(root, path).readText()
        val apply = read("newdays/apply-config.sh")
        assertTrue(apply.contains(
            "UPDATER_AUTHORITY, UPDATER_PACKAGE = \"${IssueContract.UPDATER_AUTHORITY}\", \"${IssueContract.UPDATER_PACKAGE}\""))
        assertTrue(apply.contains(
            "HARNESS_AUTHORITY, HARNESS_PACKAGE = \"${IssueContract.HARNESS_AUTHORITY}\", \"${IssueContract.HARNESS_PACKAGE}\""))
        for (flavor in listOf("pos", "dev")) {
            val m = read("flutter/android/app/src/$flavor/AndroidManifest.xml")
            assertTrue(flavor, m.contains("<uses-permission android:name=\"${IssueContract.PERMISSION}\" />"))
        }
        assertTrue(read("flutter/android/app/src/pos/AndroidManifest.xml")
            .contains("<package android:name=\"${IssueContract.UPDATER_PACKAGE}\" />"))
        assertTrue(read("flutter/android/app/src/dev/AndroidManifest.xml")
            .contains("<package android:name=\"${IssueContract.HARNESS_PACKAGE}\" />"))
        val harness = read("newdays/harness/app/src/main/AndroidManifest.xml")
        assertTrue(harness.contains("android:authorities=\"${IssueContract.HARNESS_AUTHORITY}\""))
        assertTrue(harness.contains("android:name=\"${IssueContract.PERMISSION}\""))
        assertTrue(read("newdays/harness/app/build.gradle").contains("applicationId \"${IssueContract.HARNESS_PACKAGE}\""))
    }
}
