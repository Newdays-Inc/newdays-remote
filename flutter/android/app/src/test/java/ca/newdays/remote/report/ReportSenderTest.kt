// NEWDAYS: ReportSender (spec PHASE5 s14.4 steps 2-6): write-ahead before the bridge call, every keep/drop decision
// with the text the merchant sees, status polling (sent within 10 s vs not), the crash window (ok but killed before
// the delete -> same reportId resubmitted, first write wins, no duplicate), retry order and single-flight.
// Licence: AGPL-3.0.
package ca.newdays.remote.report

import ca.newdays.remote.report.ReportSender.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ReportSenderTest {
    @get:Rule
    val dir = TemporaryFolder()

    private val logs = mutableListOf<String>()
    private val updater = FakeUpdater()
    private var now = 0L
    private val sleeps = mutableListOf<Long>()
    private val file: File get() = File(dir.root, "pending.json")

    private fun store() = PendingReports(file, { synchronized(logs) { logs += it } })

    private fun sender(store: PendingReports = store()) = ReportSender(
        store,
        IssueBridge(updater, IssueContract.UPDATER_AUTHORITY, IssueContract.UPDATER_PACKAGE, TEST_PIN) { synchronized(logs) { logs += it } },
        clock = { now },
        sleep = { sleeps += it; now += it },
        log = { synchronized(logs) { logs += it } },
    )

    private val secret = "the back office password is hunter2"

    /** Counted down after a store write (single-flight test: Send's write-ahead is done). */
    @Volatile
    private var writeAhead: CountDownLatch? = null

    @Test
    fun `write-ahead - the report is on disk before the bridge is called`() {
        var onDiskAtCall = false
        updater.onSubmit = { onDiskAtCall = store().contains("r1") }
        sender().send(report("r1"))
        assertTrue(onDiskAtCall)
    }

    @Test
    fun `status sent at once = Sent, pending copy deleted, no polling`() {
        updater.newStatus = IssueContract.STATUS_SENT
        assertEquals(Shown.SENT, sender().send(report("r1")))
        assertTrue(store().all().isEmpty())
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun `queued then sent within 10 s = Sent, polled every second`() {
        updater.statusScript.addAll(listOf("queued", "queued", "queued", "sent"))
        assertEquals(Shown.SENT, sender().send(report("r1")))
        assertEquals(listOf(1000L, 1000L, 1000L, 1000L), sleeps)
        assertEquals(4, updater.calls.count { it == "call:getIssueStatus" })
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun `still queued after 10 s = Saved, at most 10 s of polling`() {
        assertEquals(Shown.SAVED, sender().send(report("r1")))
        assertEquals(10_000L, sleeps.sum())
        assertEquals(10, updater.calls.count { it == "call:getIssueStatus" })
        // ok = the updater has it: the pending copy is deleted even though the merchant sees "Saved".
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun `status rejected while polling = Saved, polling stops`() {
        updater.statusScript.addAll(listOf("queued", "rejected"))
        assertEquals(Shown.SAVED, sender().send(report("r1")))
        assertEquals(2, updater.calls.count { it == "call:getIssueStatus" })
    }

    @Test
    fun `unavailable during polling = Saved after 10 s`() {
        val s = sender()
        updater.onSubmit = { updater.throwOnCall = DeadObjectException() }
        assertEquals(Shown.SAVED, s.send(report("r1")))
        assertEquals(10_000L, sleeps.sum())
    }

    @Test
    fun `unavailable answers keep the pending copy and show Saved`() {
        val setups = listOf<Pair<String, () -> Unit>>(
            "not installed" to { updater.installed = false },
            "wrong package" to { updater.servingPackage = "com.other" },
            "wrong signer" to { updater.certSha256 = OTHER_PIN },
            "throw" to { updater.throwOnCall = IllegalStateException() },
            "DeadObjectException" to { updater.throwOnCall = DeadObjectException() },
            "busy" to { updater.submitReply = { updater.reply(false, IssueContract.REPLY_ERROR to "busy") } },
            "outbox_full" to { updater.submitReply = { updater.reply(false, IssueContract.REPLY_ERROR to "outbox_full") } },
            "apiVersion 0" to {
                updater.submitReply = { mapOf(IssueContract.REPLY_API_VERSION to 0, IssueContract.REPLY_OK to true, IssueContract.REPLY_STATUS to "sent") }
            },
        )
        for ((name, setup) in setups) {
            file.delete()
            val fresh = FakeUpdater()
            updater.installed = fresh.installed
            updater.servingPackage = fresh.servingPackage
            updater.certSha256 = fresh.certSha256
            updater.throwOnCall = null
            updater.submitReply = null
            setup()
            val id = "r-" + name.replace(Regex("[^A-Za-z0-9]"), "-")
            assertEquals(name, Shown.SAVED, sender().send(report(id, secret)))
            assertEquals(name, listOf(id), store().all().map { it.reportId })
            assertTrue(name, sleeps.isEmpty())
        }
        assertTrue(logs.none { it.contains(secret) })
    }

    @Test
    fun `rejected and bad_argument drop the pending copy, log the reportId only, show Saved`() {
        for (reply in listOf<() -> Map<String, Any?>>(
            { updater.reply(true, IssueContract.REPLY_STATUS to "rejected") },
            { updater.reply(false, IssueContract.REPLY_ERROR to "bad_argument") },
        )) {
            logs.clear()
            updater.submitReply = reply
            assertEquals(Shown.SAVED, sender().send(report("r1", secret)))
            assertTrue(store().all().isEmpty())
            assertTrue(logs.any { it.contains("r1") && it.contains("dropped") })
            assertTrue(logs.none { it.contains(secret) })
        }
    }

    @Test
    fun `crash window - ok but killed before the delete - resubmits the same reportId, first write wins`() {
        // The provider stored the report and answered ok, but the app died before deleting its copy.
        val s = store()
        s.add(report("r1", "original"))
        updater.outbox["r1"] = mapOf(IssueContract.EXTRA_MESSAGE to "original", IssueContract.REPLY_STATUS to "sent")
        // Restart, retry: the same reportId again; the updater answers ok with the existing entry, nothing duplicated.
        assertEquals(ReportSender.RetryRun.DONE, sender().retryPending())
        assertEquals(1, updater.calls.count { it == "call:submitIssue" })
        assertEquals(1, updater.outbox.size)
        assertEquals("original", updater.outbox.getValue("r1")[IssueContract.EXTRA_MESSAGE])
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun `crash window end to end - a kill between ok and delete, then a retry`() {
        // The first write (the write-ahead) lands; the second (the delete after ok) is "killed" before its rename.
        var writes = 0
        val s = PendingReports(file, { logs += it }, rename = { a, b -> if (++writes == 2) false else a.renameTo(b) })
        updater.newStatus = IssueContract.STATUS_SENT
        assertEquals(Shown.SENT, sender(s).send(report("r1")))
        // Restart: the copy is still on disk.
        assertEquals(listOf("r1"), store().all().map { it.reportId })
        assertEquals(ReportSender.RetryRun.DONE, sender().retryPending())
        assertEquals(2, updater.calls.count { it == "call:submitIssue" })
        assertEquals(1, updater.outbox.size)
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun `retry hands off oldest first and stops at the first unavailable answer`() {
        val s = store()
        for (id in listOf("a", "b", "c")) s.add(report(id))
        assertEquals(ReportSender.RetryRun.DONE, sender().retryPending())
        assertEquals(listOf("a", "b", "c"), updater.outbox.keys.toList())
        assertTrue(store().all().isEmpty())

        val s2 = store()
        for (id in listOf("d", "e", "f")) s2.add(report(id))
        var n = 0
        updater.submitReply = {
            n++
            if (n == 1) updater.reply(true, IssueContract.REPLY_STATUS to "queued") else updater.reply(false, IssueContract.REPLY_ERROR to "busy")
        }
        sender().retryPending()
        assertEquals(2, n) // d ok, e busy, f not tried
        assertEquals(listOf("e", "f"), store().all().map { it.reportId })
    }

    @Test
    fun `retry drops permanent answers and goes on`() {
        val s = store()
        s.add(report("a"))
        s.add(report("b"))
        var n = 0
        updater.submitReply = {
            n++
            if (n == 1) updater.reply(false, IssueContract.REPLY_ERROR to "bad_argument") else updater.reply(true, IssueContract.REPLY_STATUS to "queued")
        }
        sender().retryPending()
        assertEquals(2, n)
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun `single-flight - a retry while a hand-off runs is skipped, Send waits`() {
        val s = PendingReports(file, { synchronized(logs) { logs += it } }, { a, b -> a.renameTo(b).also { writeAhead?.countDown() } })
        s.add(report("old"))
        val sender = sender(s)
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        var concurrent = 0
        var maxConcurrent = 0
        updater.newStatus = IssueContract.STATUS_SENT
        updater.onSubmit = {
            synchronized(this) { concurrent++; maxConcurrent = maxOf(maxConcurrent, concurrent) }
            inside.countDown()
            release.await(5, TimeUnit.SECONDS)
            synchronized(this) { concurrent-- }
        }
        val first = Thread { sender.retryPending() }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertTrue(sender.busy)
        assertEquals(ReportSender.RetryRun.SKIPPED_BUSY, sender.retryPending())
        var shown: Shown? = null
        writeAhead = CountDownLatch(1)
        val send = Thread { shown = sender.send(report("new")) }.apply { start() }
        assertTrue(writeAhead!!.await(5, TimeUnit.SECONDS))
        // Send wrote ahead but waits for the running hand-off (the lock is held until release).
        assertTrue(store().contains("new"))
        assertEquals(1, updater.calls.count { it == "call:submitIssue" })
        release.countDown()
        first.join(5000)
        send.join(5000)
        assertEquals(Shown.SENT, shown)
        assertEquals(1, maxConcurrent)
        assertFalse(sender.busy)
        assertEquals(listOf("old", "new"), updater.outbox.keys.toList())
    }

    @Test
    fun `retry - a per-report anomaly keeps that report and goes on to the next`() {
        val s = store()
        for (id in listOf("a", "b", "c", "d", "e")) s.add(report(id))
        val tried = mutableListOf<String>()
        updater.submitReply = {
            val n = tried.size
            tried += "x$n"
            when (n) {
                0 -> updater.reply(true, IssueContract.REPLY_STATUS to "weird") // bad_status
                1 -> updater.reply(false, IssueContract.REPLY_ERROR to "new_error") // unknown_error
                2 -> mapOf(IssueContract.REPLY_API_VERSION to 1) // bad_reply (no ok)
                3 -> null // no_reply
                else -> updater.reply(true, IssueContract.REPLY_STATUS to "queued")
            }
        }
        assertEquals(ReportSender.RetryRun.DONE, sender().retryPending())
        assertEquals(5, tried.size)
        assertEquals(listOf("a", "b", "c", "d"), store().all().map { it.reportId })
    }

    @Test
    fun `retry - every bridge-level failure stops the run`() {
        val setups = listOf<Pair<String, () -> Unit>>(
            "not installed" to { updater.installed = false },
            "wrong package" to { updater.servingPackage = "com.other" },
            "wrong signer" to { updater.certSha256 = OTHER_PIN },
            "throw" to { updater.throwOnCall = DeadObjectException() },
            "busy" to { updater.submitReply = { updater.reply(false, IssueContract.REPLY_ERROR to "busy") } },
            "outbox_full" to { updater.submitReply = { updater.reply(false, IssueContract.REPLY_ERROR to "outbox_full") } },
            "apiVersion 0" to { updater.submitReply = { mapOf(IssueContract.REPLY_API_VERSION to 0, IssueContract.REPLY_OK to true) } },
        )
        for ((name, setup) in setups) {
            file.delete()
            val fresh = FakeUpdater()
            updater.installed = fresh.installed
            updater.servingPackage = fresh.servingPackage
            updater.certSha256 = fresh.certSha256
            updater.throwOnCall = null
            updater.submitReply = null
            updater.calls.clear()
            setup()
            val s = store()
            s.add(report("a"))
            s.add(report("b"))
            sender().retryPending()
            assertEquals(name, 1, updater.calls.count { it.startsWith("acquire:") })
            assertEquals(name, listOf("a", "b"), store().all().map { it.reportId })
        }
        // No pin: nothing acquired at all, the run stops too.
        file.delete()
        updater.installed = true
        updater.calls.clear()
        val s = store()
        s.add(report("a"))
        s.add(report("b"))
        ReportSender(s, IssueBridge(updater, IssueContract.UPDATER_AUTHORITY, IssueContract.UPDATER_PACKAGE, "") {}, { now }, {}, {}).retryPending()
        assertTrue(updater.calls.isEmpty())
    }

    @Test
    fun `never Saved when nothing is stored - store unreadable and updater unavailable = NOT_SAVED`() {
        file.mkdirs() // reading it is an IOException: the write-ahead stores nothing, not even in memory
        updater.installed = false
        assertEquals(Shown.NOT_SAVED, sender().send(report("r1")))
        // Handed off it is fine: Sent.
        updater.installed = true
        updater.newStatus = IssueContract.STATUS_SENT
        assertEquals(Shown.SENT, sender().send(report("r2")))
    }

    @Test
    fun `the in-memory copy counts - file write failed, updater unavailable = Saved`() {
        val s = PendingReports(file, { logs += it }, { _, _ -> false })
        updater.installed = false
        assertEquals(Shown.SAVED, sender(s).send(report("r1")))
        assertTrue(s.contains("r1"))
    }
}
