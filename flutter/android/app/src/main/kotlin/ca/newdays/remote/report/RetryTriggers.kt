// NEWDAYS: when pending reports are retried (spec PHASE5 s14.4 "Pending hand-offs"): at service start, whenever the
// Support screen opens, and every 15 min while the service runs. Triggers never block their caller: the retry runs on
// [runAsync] (one background thread in the app), and triggers that arrive while one is waiting to run collapse into
// it. Only one hand-off runs at a time (ReportSender.retryPending is single-flight). Pure Kotlin, unit-tested.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

import java.util.concurrent.atomic.AtomicBoolean

/** A repeating timer (the app: a ScheduledExecutorService; tests: a fake). */
interface PeriodicTimer {
    /** Runs [task] every [periodMs], first after one period. Replaces a running schedule. */
    fun start(periodMs: Long, task: () -> Unit)

    fun stop()
}

class RetryTriggers(
    private val runAsync: (() -> Unit) -> Unit,
    private val retry: () -> Unit,
    private val timer: PeriodicTimer,
    private val log: (String) -> Unit,
) {
    companion object {
        const val PERIOD_MS = 15 * 60 * 1000L
    }

    private val queued = AtomicBoolean(false)

    /** MainService start (both flavors): retry now, then every 15 min until [onServiceStop]. */
    fun onServiceStart() {
        trigger("service start")
        timer.start(PERIOD_MS) { trigger("timer") }
    }

    fun onServiceStop() = timer.stop()

    /** The Support screen (pos) or the report screen (dev) opened. */
    fun onScreenOpened() = trigger("screen opened")

    fun trigger(reason: String) {
        if (!queued.compareAndSet(false, true)) return
        runAsync {
            queued.set(false)
            try {
                retry()
            } catch (e: Exception) {
                log("report retry ($reason) failed: ${e.javaClass.simpleName}")
            }
        }
    }
}
