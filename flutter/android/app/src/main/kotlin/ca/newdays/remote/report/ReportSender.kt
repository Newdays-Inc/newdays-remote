// NEWDAYS: hands reports to the updater and decides what the merchant sees (spec PHASE5 s14.4 steps 2-6 and "Pending
// hand-offs"). Pure Kotlin (clock and sleep injected), unit-tested (ReportSenderTest).
//  - Send: write-ahead into PendingReports, then one hand-off; `ok` deletes the pending copy; status `sent` -> SENT,
//    `queued` -> poll getIssueStatus every 1 s for at most 10 s: `sent` -> SENT, anything else -> SAVED.
//  - Unavailable (not installed, wrong package/signer, a throw, busy, outbox_full, apiVersion < 1): keep, SAVED.
//  - Permanent (`rejected`, `bad_argument`): delete the pending copy, log the reportId only, SAVED.
//  - Retry: oldest first, one hand-off at a time (single-flight: a retry that finds a hand-off running is skipped;
//    the running one or the next trigger covers it); stops at the first unavailable answer.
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

    /** The one text the merchant sees (s14.4 step 6): "Sent" or "Saved, will send when online". */
    enum class Shown { SENT, SAVED }

    enum class RetryRun { DONE, SKIPPED_BUSY }

    private val handOff = ReentrantLock()

    /** Steps 2-5 for a report made by the report screen (already cleaned and accepted by ReportText). */
    fun send(report: PendingReport): Shown {
        if (!store.add(report)) log("report ${report.reportId}: write-ahead failed, handing off anyway")
        val result = handOff.withLock { handOffOne(report) }
        return when {
            result is Handoff.Accepted && result.status == IssueContract.STATUS_SENT -> Shown.SENT
            result is Handoff.Accepted -> poll(report.reportId)
            else -> Shown.SAVED
        }
    }

    /** Every pending report, oldest first, one at a time. Skipped when a hand-off is already running. */
    fun retryPending(): RetryRun {
        if (!handOff.tryLock()) return RetryRun.SKIPPED_BUSY
        try {
            for (report in store.all()) {
                if (handOffOne(report) is Handoff.Unavailable) break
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
