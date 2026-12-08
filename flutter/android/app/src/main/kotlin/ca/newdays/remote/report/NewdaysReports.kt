// NEWDAYS: "Report an issue" wiring (spec PHASE5 s14.4, s4.6): the pending store, the bridge to the updater, the
// sender and the retry triggers, built once per process from BuildConfig (ISSUE_AUTHORITY / ISSUE_PACKAGE: the updater
// in pos, the test harness in dev; OWN_CERT_SHA256: the pin, empty = every hand-off fails closed and reports stay
// pending). Called from two `// NEWDAYS` hooks in MainService (start, destroy; both flavors) and from ReportChannel.
// Logs (tag NewdaysReport): reportId, outcome, reason and exception class names only, never the text.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

import android.content.Context
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import ca.newdays.remote.NewdaysNative
import com.carriez.flutter_hbb.BuildConfig
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

object NewdaysReports {
    private const val TAG = "NewdaysReport"

    /** App-private (filesDir); the app has allowBackup=false (flavor manifests). */
    private const val STORE_FILE = "newdays_pending_reports.json"

    const val SHOWN_SENT = "sent"
    const val SHOWN_SAVED = "saved"
    const val SHOWN_INVALID = "invalid"

    /** Nothing stored and nothing handed off (the screen keeps the text, Send stays enabled). Never "saved". */
    const val SHOWN_FAILED = "failed"

    private val log: (String) -> Unit = { Log.i(TAG, it) }

    // Retries run here, one after another (the sender is single-flight as well).
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "newdays-report").apply { isDaemon = true } }

    private class Parts(val sender: ReportSender, val triggers: RetryTriggers)

    @Volatile
    private var parts: Parts? = null

    private fun parts(context: Context): Parts =
        parts ?: synchronized(this) { parts ?: build(context.applicationContext).also { parts = it } }

    private fun build(app: Context): Parts {
        val pin = BuildConfig.OWN_CERT_SHA256
        if (IssueBridge.parsePin(pin) == null) log("no certificate pin in this build: reports stay pending")
        val store = PendingReports(File(app.filesDir, STORE_FILE), log, syncDir = ::syncDir)
        val bridge = IssueBridge(AndroidProviderAccess(app), BuildConfig.ISSUE_AUTHORITY, BuildConfig.ISSUE_PACKAGE, pin, log)
        val sender = ReportSender(store, bridge, { SystemClock.elapsedRealtime() }, { Thread.sleep(it) }, log)
        val triggers = RetryTriggers({ worker.execute(it) }, { sender.retryPending() }, ExecutorTimer(), log)
        return Parts(sender, triggers)
    }

    /** MainService.onCreate (both flavors): retry now, then every 15 min while the service runs. */
    fun onServiceStart(context: Context) = guarded { parts(context).triggers.onServiceStart() }

    /** MainService.onDestroy: stop the 15-min timer. */
    fun onServiceStop() = guarded { parts?.triggers?.onServiceStop() }

    /** The Support screen (pos) or the report screen (dev) opened (ReportChannel `report.retry`). */
    fun onScreenOpened(context: Context) = guarded { parts(context).triggers.onScreenOpened() }

    /**
     * Send (s14.4 steps 1-6) on its own thread; [done] receives "sent", "saved", "invalid" (the text does not pass
     * ReportText; the screen keeps Send disabled then) or "failed" (nothing stored and nothing handed off, e.g. a
     * failure before the write-ahead). "saved" only once the report is stored (file or in-memory copy) or dropped by a
     * permanent answer (s14.4).
     */
    fun send(context: Context, text: String, done: (String) -> Unit) {
        val app = context.applicationContext
        Thread({
            val shown = try {
                sendNow(app, text)
            } catch (e: Exception) {
                // ReportSender catches everything after the write-ahead, so this is before it: nothing stored.
                log("report send failed: ${e.javaClass.simpleName}")
                SHOWN_FAILED
            }
            done(shown)
        }, "newdays-report-send").start()
    }

    private fun sendNow(app: Context, text: String): String {
        val cleaned = ReportText.check(text)
        if (!cleaned.accepted) return SHOWN_INVALID
        val report = PendingReport(
            reportId = UUID.randomUUID().toString(), // random, lowercase UUID v4
            message = cleaned.cleaned,
            createdAtMs = System.currentTimeMillis(), // the device clock when Send was pressed
            rustdeskId = rustdeskId(),
        )
        return when (parts(app).sender.send(report)) {
            ReportSender.Shown.SENT -> SHOWN_SENT
            ReportSender.Shown.SAVED -> SHOWN_SAVED
            ReportSender.Shown.NOT_SAVED -> SHOWN_FAILED
        }
    }

    /** The core's ID (main_get_my_id), null until the server has its config dir or when not a valid ID. */
    private fun rustdeskId(): String? = try {
        IssueContract.rustdeskIdOrNull(NewdaysNative.getMyId())
    } catch (e: LinkageError) { // UnsatisfiedLinkError, ExceptionInInitializerError
        log("getMyId missing in librustdesk.so")
        null
    }

    /** fsync the store's directory after a rename (the rename itself durable). Best effort: a failure is logged. */
    private fun syncDir(dir: File) {
        try {
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        } catch (e: ErrnoException) {
            log("pending store: directory fsync failed: ${e.javaClass.simpleName}")
        }
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log("report trigger failed: ${e.javaClass.simpleName}")
        }
    }

    private class ExecutorTimer : PeriodicTimer {
        private val scheduler: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "newdays-report-timer").apply { isDaemon = true } }
        private var future: ScheduledFuture<*>? = null

        @Synchronized
        override fun start(periodMs: Long, task: () -> Unit) {
            future?.cancel(false)
            future = scheduler.scheduleWithFixedDelay({ task() }, periodMs, periodMs, TimeUnit.MILLISECONDS)
        }

        @Synchronized
        override fun stop() {
            future?.cancel(false)
            future = null
        }
    }
}
