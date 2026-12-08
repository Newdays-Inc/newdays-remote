// NEWDAYS: the harness's stand-in for the updater's IssueProvider (spec PHASE4 s6.5), for the dev build of the Newdays
// Support app (its ISSUE_AUTHORITY/ISSUE_PACKAGE point here). Same methods, arguments and reply fields; the answer is
// the mode picked in HarnessActivity. Protected by the signature permission SUBMIT_ISSUE (manifest); the caller must
// also be ca.newdays.fleet.remote. Nothing is logged.
// Licence: AGPL-3.0, as the rest of this repository.
package ca.newdays.fleet.remote.harness

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock

class FakeIssueProvider : ContentProvider() {
    private lateinit var outbox: FakeOutbox

    override fun onCreate(): Boolean {
        outbox = FakeOutbox(context!!)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        // getCallingPackage: the caller's package as the system verified it against the calling uid (no <queries>
        // needed, unlike looking the uid up in the PackageManager).
        if (callingPackage != REMOTE_PACKAGE) throw SecurityException("caller not allowed")
        val mode = outbox.mode
        if (mode == Mode.THROW) throw SecurityException("harness mode: throw")
        val now = SystemClock.elapsedRealtime()
        return when (method) {
            "submitIssue" -> {
                val id = arg.orEmpty()
                val message = extras?.getString("message")
                val createdAtMs = extras?.takeIf { it.containsKey("createdAtMs") }?.getLong("createdAtMs")
                when {
                    mode == Mode.API_VERSION_0 -> reply(0, ok = true).apply { putString("status", "sent") }
                    mode == Mode.BUSY -> reply(error = "busy")
                    mode == Mode.OUTBOX_FULL -> reply(error = "outbox_full")
                    mode == Mode.BAD_ARGUMENT -> reply(error = "bad_argument")
                    !REPORT_ID.matches(id) || message == null || createdAtMs == null -> reply(error = "bad_argument")
                    else -> {
                        val status = when (mode) {
                            Mode.SENT -> "sent"
                            Mode.QUEUED -> "queued"
                            Mode.REJECTED -> "rejected"
                            else -> FakeOutbox.STATUS_QUEUED_THEN_SENT
                        }
                        val stored = outbox.submit(id, message, createdAtMs, extras?.getString("rustdeskId"), now, status)
                        reply(ok = true).apply { putString("status", if (stored == FakeOutbox.STATUS_QUEUED_THEN_SENT) "queued" else stored) }
                    }
                }
            }
            "getIssueStatus" -> {
                val id = arg.orEmpty()
                if (!REPORT_ID.matches(id)) reply(error = "bad_argument")
                else reply(ok = true).apply { putString("status", outbox.status(id, now)) }
            }
            else -> reply(error = "bad_argument")
        }
    }

    private fun reply(apiVersion: Int = 1, ok: Boolean = false, error: String? = null): Bundle = Bundle().apply {
        putInt("apiVersion", apiVersion)
        putBoolean("ok", ok)
        if (!ok) putString("error", error)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val REMOTE_PACKAGE = "ca.newdays.fleet.remote"
        private val REPORT_ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}
