// NEWDAYS: the harness's fake issue outbox (wave 5.9): what the updater's IssueProvider answers (PHASE4 s6.5), driven
// by a mode the tester picks in HarnessActivity. First write wins per reportId, like the real outbox. Kept in memory
// (the harness process lives while the tester looks at it) and in SharedPreferences, so the received reports can be
// checked after the call (row 26a: exactly the cleaned text, reportId, createdAtMs and rustdeskId).
// Licence: AGPL-3.0, as the rest of this repository.
package ca.newdays.fleet.remote.harness

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The answers the tester can pick (s8 rows 26a, 28). */
enum class Mode(val label: String) {
    QUEUED_THEN_SENT("ok queued, sent after 3 s"),
    SENT("ok sent at once"),
    QUEUED("ok queued, stays queued"),
    REJECTED("ok rejected"),
    BAD_ARGUMENT("error bad_argument"),
    BUSY("error busy"),
    OUTBOX_FULL("error outbox_full"),
    API_VERSION_0("apiVersion 0"),
    THROW("throws (SecurityException)"),
}

class Received(
    val reportId: String,
    val message: String,
    val createdAtMs: Long,
    val rustdeskId: String?,
    val receivedAtMs: Long,
    val status: String,
)

class FakeOutbox(context: Context) {
    private val prefs = context.getSharedPreferences("fake_outbox", Context.MODE_PRIVATE)

    var mode: Mode
        get() = Mode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: Mode.QUEUED_THEN_SENT
        set(value) {
            prefs.edit().putString("mode", value.name).apply()
        }

    @Synchronized
    fun all(): List<Received> {
        val array = JSONArray(prefs.getString("received", "[]"))
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            Received(
                o.getString("reportId"), o.getString("message"), o.getLong("createdAtMs"),
                if (o.isNull("rustdeskId")) null else o.getString("rustdeskId"), o.getLong("receivedAtMs"),
                o.getString("status"),
            )
        }
    }

    /** First write wins: an existing reportId keeps its entry. Returns the entry's status. */
    @Synchronized
    fun submit(reportId: String, message: String, createdAtMs: Long, rustdeskId: String?, now: Long, status: String): String {
        all().firstOrNull { it.reportId == reportId }?.let { return statusOf(it, now) }
        val array = JSONArray(prefs.getString("received", "[]"))
        array.put(
            JSONObject().put("reportId", reportId).put("message", message).put("createdAtMs", createdAtMs)
                .put("rustdeskId", rustdeskId ?: JSONObject.NULL).put("receivedAtMs", now).put("status", status),
        )
        prefs.edit().putString("received", array.toString()).commit()
        return status
    }

    @Synchronized
    fun status(reportId: String, now: Long): String =
        all().firstOrNull { it.reportId == reportId }?.let { statusOf(it, now) } ?: "unknown"

    @Synchronized
    fun clear() {
        prefs.edit().remove("received").commit()
    }

    /** QUEUED_THEN_SENT entries are stored as "queued_then_sent" and read as sent 3 s after they arrived. */
    private fun statusOf(r: Received, now: Long): String = when (r.status) {
        STATUS_QUEUED_THEN_SENT -> if (now - r.receivedAtMs >= 3_000) "sent" else "queued"
        else -> r.status
    }

    companion object {
        const val STATUS_QUEUED_THEN_SENT = "queued_then_sent"
    }
}
