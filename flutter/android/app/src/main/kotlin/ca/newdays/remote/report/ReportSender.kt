// NEWDAYS: hands reports to the updater and decides what the merchant sees (spec PHASE5 s14.4 steps 2-6 and "Pending
// hand-offs"). Pure Kotlin (clock and sleep injected), unit-tested (ReportSenderTest).
//  - Send: write-ahead into PendingReports, then one hand-off; `ok` deletes the pending copy; status `sent` -> SENT,
//    `queued` -> poll getIssueStatus every 1 s for at most 10 s: `sent` -> SENT, anything else -> SAVED.
//  - Unavailable (not installed, wrong package/signer, a throw, busy, outbox_full, apiVersion < 1): keep, SAVED.
//  - Permanent (`rejected`, `bad_argument`): delete the pending copy, log the reportId only, SAVED.
//  - Nothing stored (the write-ahead failed and no in-memory copy) and not handed off: NOT_SAVED (the screen keeps
//    the text; never "Saved" for a report that is nowhere).
//  - Retry: oldest first, one hand-off at a time (single-flight: a retry that finds a hand-off running is skipped;
//    the running one or the next trigger covers it). It stops at the first BRIDGE-level failure (the updater is not
//    reachable now: the next reports would fail the same way); a per-report anomaly (bad_status, unknown_error,
//    bad_reply, no_reply) keeps that report and goes on, so one poison report never blocks the others.
// A crash between `ok` and the delete leaves the copy; the next retry resubmits the same reportId and the updater
// answers `ok` with its existing entry (first write wins), so no duplicate issue. Logs: reportId, outcome, reason.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class ReportSender(
    private val store: PendingReports,
    private val bridge: IssueBridge,
    private val clock: () -> Long,
    private val sleep: (Long) -> Unit,
    private val log: (String) -> Unit,
) {
    companion object {
        const val POLL_INTERVAL_MS = 1_000L
        const val POLL_WINDOW_MS = 10_000L
    }

    /**
     * The one text the merchant sees (s14.4 step 6): "Sent" or "Saved, will send when online". NOT_SAVED: the report is
     * neither handed off nor stored anywhere; the screen stays on the form with the text (Send again).
     */
    enum class Shown { SENT, SAVED, NOT_SAVED }

    enum class RetryRun { DONE, SKIPPED_BUSY }

    private val handOff = ReentrantLock()

    /** Steps 2-5 for a report made by the report screen (already cleaned and accepted by ReportText). */
    fun send(report: PendingReport): Shown {
        // The in-memory copy counts: add() keeps the report in memory when only the file write failed.
        val stored = store.add(report) || store.contains(report.reportId)
        if (!stored) log("report ${report.reportId}: write-ahead failed, handing off anyway")
        val result = try {
            handOff.withLock { handOffOne(report) }
        } catch (e: Exception) {
            log("report ${report.reportId}: hand-off failed: ${e.javaClass.simpleName}")
            Handoff.Unavailable(e.javaClass.simpleName)
        }
        return when {
            result is Handoff.Accepted && result.status == IssueContract.STATUS_SENT -> Shown.SENT
            result is Handoff.Accepted -> try {
                poll(report.reportId)
            } catch (e: Exception) {
                log("report ${report.reportId}: status poll failed: ${e.javaClass.simpleName}")
                Shown.SAVED // handed off: the updater has it
            }
            result is Handoff.Permanent -> Shown.SAVED // s14.4: dropped, the merchant still sees "Saved"
            stored -> Shown.SAVED
            else -> Shown.NOT_SAVED
        }
    }

    /** Every pending report, oldest first, one at a time. Skipped when a hand-off is already running. */
    fun retryPending(): RetryRun {
        if (!handOff.tryLock()) return RetryRun.SKIPPED_BUSY
        try {
            for (report in store.all()) {
                val result = handOffOne(report)
                if (result is Handoff.Unavailable && !result.perReport) break
            }
        } finally {
            handOff.unlock()
        }
        return RetryRun.DONE
    }

    /** True while a hand-off runs (tests: single-flight). */
    val busy: Boolean get() = handOff.isLocked

    private fun handOffOne(report: PendingReport): Handoff {
        val result = bridge.submit(report)
        when (result) {
            is Handoff.Accepted -> {
                store.remove(report.reportId)
                log("report ${report.reportId}: handed off (${result.status})")
            }
            is Handoff.Permanent -> {
                store.remove(report.reportId)
                log("report ${report.reportId}: dropped, permanent answer (${result.reason})")
            }
            is Handoff.Unavailable -> log("report ${report.reportId}: kept, updater unavailable (${result.reason})")
        }
        return result
    }

    /** getIssueStatus every second for at most 10 s in total after the `ok`: `sent` -> SENT, else SAVED. */
    private fun poll(reportId: String): Shown {
        val deadline = clock() + POLL_WINDOW_MS
        while (true) {
            val left = deadline - clock()
            if (left <= 0) break
            sleep(minOf(POLL_INTERVAL_MS, left))
            when (bridge.status(reportId)) {
                IssueContract.STATUS_SENT -> return Shown.SENT
                IssueContract.STATUS_REJECTED -> {
                    log("report $reportId: rejected by the updater")
                    return Shown.SAVED
                }
            }
        }
        return Shown.SAVED
    }
}
