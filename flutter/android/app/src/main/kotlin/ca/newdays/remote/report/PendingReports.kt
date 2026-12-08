// NEWDAYS: reports not yet handed to the updater (spec PHASE5 s14.4 step 2 and "Pending hand-offs"). One app-private
// JSON file (filesDir; the app has allowBackup=false), written atomically: temp file + fsync + rename, so a kill at any
// moment leaves either the old or the new file, never a torn one. An unreadable file is moved aside (`.bad`) and a fresh
// store starts. At most CAP reports, oldest first; a report over the cap drops the oldest (logged without the text).
// Pure Kotlin + java.io + org.json (on the device: the platform's; JVM tests: the org.json artifact). The message text
// is never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** One report as handed to the updater (s14.4 step 1; PHASE4 s6.5 `submitIssue` arguments). */
data class PendingReport(
    val reportId: String,
    /** The CLEANED text (ReportText). Never logged. */
    val message: String,
    val createdAtMs: Long,
    val rustdeskId: String?,
) {
    override fun toString(): String = "PendingReport($reportId)" // never the text
}

class PendingReports(
    private val file: File,
    private val log: (String) -> Unit,
    /** Replaces [file] by the temp file. Must be atomic (POSIX rename); injectable so tests can simulate a kill. */
    private val rename: (from: File, to: File) -> Boolean = { from, to -> from.renameTo(to) },
) {
    companion object {
        const val CAP = 20
        const val SCHEMA_VERSION = 1
        private const val KEY_SCHEMA = "schemaVersion"
        private const val KEY_REPORTS = "reports"
        private const val KEY_ID = "reportId"
        private const val KEY_MESSAGE = "message"
        private const val KEY_CREATED = "createdAtMs"
        private const val KEY_RUSTDESK_ID = "rustdeskId"
    }

    private val tmp = File(file.path + ".tmp")
    private val bad = File(file.path + ".bad")
    private val lock = Any()
    private var reports: MutableList<PendingReport>? = null

    /** Oldest first. */
    fun all(): List<PendingReport> = synchronized(lock) { loaded().toList() }

    fun contains(reportId: String): Boolean = synchronized(lock) { loaded().any { it.reportId == reportId } }

    /**
     * Write-ahead (s14.4 step 2): store [report] before any hand-off. Returns false when the file could not be written
     * (the report then lives only in memory until the process ends) or the reportId is not valid (never stored: one
     * bad entry would make the whole file unreadable). The same reportId again changes nothing.
     */
    fun add(report: PendingReport): Boolean = synchronized(lock) {
        if (!IssueContract.isReportId(report.reportId)) {
            log("pending report refused: invalid reportId")
            return false
        }
        val list = loaded()
        if (list.any { it.reportId == report.reportId }) return true
        list.add(report)
        while (list.size > CAP) {
            val dropped = list.removeAt(0)
            log("pending report dropped (over $CAP): ${dropped.reportId}")
        }
        save(list)
    }

    /** Deletes the pending copy (after `ok`, or a permanent answer). False when the file could not be written. */
    fun remove(reportId: String): Boolean = synchronized(lock) {
        val list = loaded()
        if (!list.removeAll { it.reportId == reportId }) return true
        save(list)
    }

    private fun loaded(): MutableList<PendingReport> {
        reports?.let { return it }
        val list = read()
        reports = list
        return list
    }

    private fun read(): MutableList<PendingReport> {
        // A temp file left by a kill before its rename is never read: the real file is the last complete write.
        if (tmp.exists() && !tmp.delete()) log("pending store: stale temp file not deleted")
        if (!file.exists()) return mutableListOf()
        return try {
            parse(file.readText(Charsets.UTF_8))
        } catch (e: Exception) { // IOException, JSONException, IllegalArgumentException
            moveAside(e)
            mutableListOf()
        }
    }

    private fun moveAside(e: Exception) {
        if (bad.exists()) bad.delete()
        val moved = rename(file, bad)
        if (!moved) file.delete()
        log("pending store unreadable (${e.javaClass.simpleName}): moved aside=$moved, fresh store")
    }

    private fun parse(text: String): MutableList<PendingReport> {
        val root = JSONObject(text)
        require(root.getInt(KEY_SCHEMA) == SCHEMA_VERSION) { "schemaVersion" }
        val array = root.getJSONArray(KEY_REPORTS)
        val list = mutableListOf<PendingReport>()
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            val id = o.getString(KEY_ID)
            require(IssueContract.isReportId(id)) { "reportId" }
            val message = o.getString(KEY_MESSAGE)
            val created = o.getLong(KEY_CREATED)
            val rustdeskId = if (o.isNull(KEY_RUSTDESK_ID)) null else o.getString(KEY_RUSTDESK_ID)
            if (list.none { it.reportId == id }) list.add(PendingReport(id, message, created, rustdeskId))
        }
        while (list.size > CAP) list.removeAt(0)
        return list
    }

    private fun serialize(list: List<PendingReport>): String {
        val array = JSONArray()
        for (r in list) {
            array.put(
                JSONObject()
                    .put(KEY_ID, r.reportId)
                    .put(KEY_MESSAGE, r.message)
                    .put(KEY_CREATED, r.createdAtMs)
                    .put(KEY_RUSTDESK_ID, r.rustdeskId ?: JSONObject.NULL),
            )
        }
        return JSONObject().put(KEY_SCHEMA, SCHEMA_VERSION).put(KEY_REPORTS, array).toString()
    }

    /** Temp file, fsync, rename over the real file. A failure leaves the previous file as it was. */
    private fun save(list: List<PendingReport>): Boolean {
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(tmp).use { out ->
                out.write(serialize(list).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!rename(tmp, file)) throw IOException("rename")
            true
        } catch (e: IOException) {
            log("pending store not written: ${e.javaClass.simpleName}")
            false
        }
    }
}
