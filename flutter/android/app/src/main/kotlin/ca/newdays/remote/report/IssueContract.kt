// NEWDAYS: the updater's issue hand-off interface as seen by its client, this app (spec PHASE4 s6.5, binding; PHASE5
// s4.6, s14.4). Names, error codes and the reply rules only; pure Kotlin, unit-tested (IssueBridgeTest).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

object IssueContract {
    /** The updater's provider authority and package (pos; dev points at the test harness, BuildConfig). */
    const val UPDATER_AUTHORITY = "ca.newdays.fleet.updater.issues"
    const val UPDATER_PACKAGE = "ca.newdays.fleet.updater"

    /** dev only: the test harness app's fake provider (newdays/harness), same dev key. */
    const val HARNESS_AUTHORITY = "ca.newdays.fleet.remote.harness.issues"
    const val HARNESS_PACKAGE = "ca.newdays.fleet.remote.harness"

    /** Signature permission, declared in both manifests. */
    const val PERMISSION = "ca.newdays.fleet.permission.SUBMIT_ISSUE"

    const val METHOD_SUBMIT = "submitIssue"
    const val METHOD_STATUS = "getIssueStatus"

    const val EXTRA_MESSAGE = "message"
    const val EXTRA_CREATED_AT_MS = "createdAtMs"
    const val EXTRA_RUSTDESK_ID = "rustdeskId"

    const val REPLY_API_VERSION = "apiVersion"
    const val REPLY_OK = "ok"
    const val REPLY_ERROR = "error"
    const val REPLY_STATUS = "status"

    const val ERROR_BAD_ARGUMENT = "bad_argument"
    const val ERROR_OUTBOX_FULL = "outbox_full"
    const val ERROR_BUSY = "busy"

    const val STATUS_QUEUED = "queued"
    const val STATUS_SENT = "sent"
    const val STATUS_REJECTED = "rejected"
    const val STATUS_UNKNOWN = "unknown"

    /** reportId: full-string match (s6.5); this app makes a lowercase UUID v4. */
    private val REPORT_ID = Regex("[A-Za-z0-9-]{1,64}")

    /** rustdeskId as the fleet accepts it (PHASE3 s5, check-in rule); anything else is sent as null. */
    private val RUSTDESK_ID = Regex("[A-Za-z0-9_-]{1,32}")

    fun isReportId(s: String): Boolean = REPORT_ID.matches(s)

    fun rustdeskIdOrNull(s: String?): String? = s?.takeIf { RUSTDESK_ID.matches(it) }
}

/** What one `submitIssue` hand-off means for the pending copy (s14.4 steps 3-5). */
sealed class Handoff {
    /** `ok` with status `queued` or `sent`: delete the pending copy. */
    data class Accepted(val status: String) : Handoff()

    /** `ok` with status `rejected`, or error `bad_argument`: delete the pending copy, log the reportId only. */
    data class Permanent(val reason: String) : Handoff()

    /** Not installed, wrong package or signer, a throw, `busy`, `outbox_full`, `apiVersion < 1`: keep and retry. */
    data class Unavailable(val reason: String) : Handoff() {
        /**
         * True for an answer about THIS report that the contract does not define (a reply without a valid status or
         * error, or no reply): a retry run keeps it and goes on. False for bridge-level failures (no pin, not
         * installed, wrong package or signer, a throw, busy, outbox_full, apiVersion): the run stops.
         */
        val perReport: Boolean get() = reason in PER_REPORT

        companion object {
            val PER_REPORT = setOf("bad_status", "unknown_error", "bad_reply", "no_reply")
        }
    }
}

/** The reply rules (s6.5): every reply has `apiVersion: Int` and `ok: Boolean`; `error: String` when not ok. */
object IssueReplies {
    fun submit(reply: Map<String, Any?>?): Handoff {
        if (reply == null) return Handoff.Unavailable("no_reply")
        val api = reply[IssueContract.REPLY_API_VERSION]
        if (api !is Int || api < 1) return Handoff.Unavailable("api_version")
        return when (reply[IssueContract.REPLY_OK]) {
            true -> when (val status = reply[IssueContract.REPLY_STATUS]) {
                IssueContract.STATUS_QUEUED, IssueContract.STATUS_SENT -> Handoff.Accepted(status as String)
                IssueContract.STATUS_REJECTED -> Handoff.Permanent(IssueContract.STATUS_REJECTED)
                // Not in the contract: keep the copy; a resubmit of the same reportId is harmless (first write wins).
                else -> Handoff.Unavailable("bad_status")
            }
            false -> when (val error = reply[IssueContract.REPLY_ERROR]) {
                IssueContract.ERROR_BAD_ARGUMENT -> Handoff.Permanent(IssueContract.ERROR_BAD_ARGUMENT)
                IssueContract.ERROR_BUSY, IssueContract.ERROR_OUTBOX_FULL -> Handoff.Unavailable(error as String)
                // Not in the contract: keep and retry (never drop a report on an unknown answer).
                else -> Handoff.Unavailable("unknown_error")
            }
            else -> Handoff.Unavailable("bad_reply")
        }
    }

    /** `getIssueStatus`: the status, or null for any failure (not `ok`, a bad reply, `apiVersion < 1`). */
    fun status(reply: Map<String, Any?>?): String? {
        if (reply == null) return null
        val api = reply[IssueContract.REPLY_API_VERSION]
        if (api !is Int || api < 1 || reply[IssueContract.REPLY_OK] != true) return null
        return when (val status = reply[IssueContract.REPLY_STATUS]) {
            IssueContract.STATUS_QUEUED, IssueContract.STATUS_SENT, IssueContract.STATUS_REJECTED,
            IssueContract.STATUS_UNKNOWN -> status as String
            else -> null
        }
    }
}
