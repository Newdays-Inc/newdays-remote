// NEWDAYS: retry triggers (spec PHASE5 s14.4 "Pending hand-offs"): service start, the Support screen opening and the
// 15-minute timer each retry pending reports; triggers never block and collapse while one is waiting; with the real
// ReportSender only one hand-off runs at a time. Licence: AGPL-3.0.
package ca.newdays.remote.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RetryTriggersTest {
    @get:Rule
    val dir = TemporaryFolder()

    private class FakeTimer : PeriodicTimer {
        var period: Long? = null
        var task: (() -> Unit)? = null
        var stops = 0

        override fun start(periodMs: Long, task: () -> Unit) {
            period = periodMs
            this.task = task
        }

        override fun stop() {
            stops++
            period = null
            task = null
        }

        fun fire() = task!!.invoke()
    }

    private val queue = ArrayDeque<() -> Unit>()
    private val timer = FakeTimer()
    private var retries = 0
    private val triggers = RetryTriggers({ queue.add(it) }, { retries++ }, timer, {})

    private fun runQueued() {
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
    }

    @Test
    fun `service start retries now and every 15 minutes until the service stops`() {
        triggers.onServiceStart()
        runQueued()
        assertEquals(1, retries)
        assertEquals(15 * 60 * 1000L, timer.period)
        timer.fire()
        runQueued()
        timer.fire()
        runQueued()
        assertEquals(3, retries)
        triggers.onServiceStop()
        assertEquals(1, timer.stops)
        assertEquals(null, timer.task)
    }

    @Test
    fun `opening the Support screen retries`() {
        triggers.onScreenOpened()
        runQueued()
        assertEquals(1, retries)
        triggers.onScreenOpened()
        runQueued()
        assertEquals(2, retries)
    }

    @Test
    fun `triggers never run the retry on the caller's thread and collapse while one waits`() {
        triggers.onScreenOpened()
        triggers.onServiceStart()
        timer.fire()
        assertEquals(0, retries)
        assertEquals(1, queue.size)
        runQueued()
        assertEquals(1, retries)
        triggers.onScreenOpened()
        assertEquals(1, queue.size)
    }

    @Test
    fun `a failing retry is logged by class name and later triggers still run`() {
        val logs = mutableListOf<String>()
        var n = 0
        val t = RetryTriggers({ it() }, { n++; throw IllegalStateException("secret text") }, timer) { logs += it }
        t.onScreenOpened()
        t.onScreenOpened()
        assertEquals(2, n)
        assertTrue(logs.all { it.contains("IllegalStateException") && !it.contains("secret") })
    }

    @Test
    fun `all three triggers with the real sender - one hand-off at a time, each report once`() {
        val file = File(dir.root, "pending.json")
        val store = PendingReports(file, {})
        for (i in 1..5) store.add(report("r$i"))
        val updater = FakeUpdater()
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        updater.onSubmit = {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
            inside.countDown()
            // The first hand-off holds until every other trigger has had its chance to run.
            release.await(5, TimeUnit.SECONDS)
            inFlight.decrementAndGet()
        }
        val sender = ReportSender(
            store,
            IssueBridge(updater, IssueContract.UPDATER_AUTHORITY, IssueContract.UPDATER_PACKAGE, TEST_PIN) {},
            { 0L }, {}, {},
        )
        // Each trigger on its own thread (worst case: no shared worker), all at once.
        val pool = Executors.newFixedThreadPool(3)
        val start = CountDownLatch(1)
        val t = RetryTriggers({ task -> pool.execute { start.await(); task() } }, { sender.retryPending() }, timer, {})
        t.onServiceStart()
        t.onScreenOpened()
        start.countDown()
        assertTrue(inside.await(5, TimeUnit.SECONDS)) // a hand-off is running now
        t.trigger("timer")
        t.trigger("screen opened again")
        release.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        // A trigger that found a hand-off running was skipped; the one running handed off every report.
        assertEquals(1, maxInFlight.get())
        assertEquals((1..5).map { "r$it" }, updater.outbox.keys.toList())
        assertEquals(5, updater.calls.count { it == "call:submitIssue" })
        assertTrue(store.all().isEmpty())
        assertFalse(sender.busy)
    }
}
