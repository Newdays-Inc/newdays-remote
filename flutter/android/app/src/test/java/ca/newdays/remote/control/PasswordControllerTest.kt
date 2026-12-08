// NEWDAYS: the rotation state machine (spec PHASE5 s4.3-s4.5, PHASE4 s6.3): first run, every transition and every
// error code, crash/restart resume, the 24 h cap, and that no password is ever logged. Licence: AGPL-3.0.
package ca.newdays.remote.control

import ca.newdays.remote.control.ControlContract as C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordControllerTest {
    private val store = FakeStore()
    private val core = FakeCore()
    private val gen = SeqGenerator()
    private var now = 1_765_000_000_000L
    private val logs = mutableListOf<String>()
    private val c = PasswordController(store, core, { gen.next() }, { now }, { logs += it })

    private val p1 = "P1".padEnd(20, 'x')
    private val p2 = "P2".padEnd(20, 'x')
    private val p3 = "P3".padEnd(20, 'x')

    private fun Reply.password() = fields[C.KEY_PASSWORD] as String
    private fun assertError(code: String, r: Reply) = assertEquals(code, r.error)
    private fun assertOk(r: Reply) = assertTrue("expected ok, got $r", r.ok)

    /** A service start on a fresh install, then the state as the updater sees it. */
    private fun firstRun() {
        c.onCoreReady()
        assertEquals(p1, core.password)
    }

    // ---- first run, getPassword, re-apply

    @Test
    fun `before the first run getPassword is not_ready and status says not ready`() {
        core.ready = false
        assertError(C.ERR_NOT_READY, c.getPassword())
        val s = c.status()!!
        assertFalse(s.passwordReady)
        assertNull(s.rotationId)
        assertNull(s.rotationPhase)
    }

    @Test
    fun `first run generates, stores before applying, applies and reports ready`() {
        firstRun()
        assertEquals(p1, store.saved.first().active) // stored first ...
        assertFalse(store.saved.first().activeApplied) // ... then applied
        assertTrue(store.state.passwordReady)
        assertEquals(p1, c.getPassword().password())
        assertTrue(c.status()!!.passwordReady)
        assertNull(core.grace)
    }

    @Test
    fun `nothing happens while the core is not ready (pos with failed locks, or before FFI startServer)`() {
        core.ready = false
        c.onCoreReady()
        assertNull(store.state.active)
        assertEquals(0, core.sets)
        assertError(C.ERR_NOT_READY, c.getPassword())
    }

    @Test
    fun `core ready only after the service start - getPassword runs the first run then`() {
        core.ready = false
        c.onCoreReady()
        assertError(C.ERR_NOT_READY, c.getPassword())
        core.ready = true
        assertEquals(p1, c.getPassword().password())
        assertEquals(p1, core.password)
        assertTrue(c.status()!!.passwordReady)
    }

    @Test
    fun `core password changed underneath - getPassword and getStatus set ours again first`() {
        firstRun()
        core.password = "typed on the Share screen"
        assertEquals(p1, c.getPassword().password())
        assertEquals(p1, core.password)
        core.password = "again"
        assertTrue(c.status()!!.passwordReady)
        assertEquals(p1, core.password)
    }

    @Test
    fun `core refuses after a change underneath - not_ready, never a password the core does not hold`() {
        firstRun()
        core.password = "other"
        core.refuseSet = true
        assertError(C.ERR_NOT_READY, c.getPassword())
        assertFalse(c.status()!!.passwordReady)
        core.refuseSet = false
        assertEquals(p1, c.getPassword().password())
    }

    @Test
    fun `core not ready although the store says applied - getPassword is not_ready (never a password the core lacks)`() {
        firstRun()
        assertTrue(store.state.activeApplied)
        core.ready = false // e.g. a new process before FFI.startServer, or pos with failed locks
        assertError(C.ERR_NOT_READY, c.getPassword())
        assertFalse(c.status()!!.passwordReady) // getStatus agrees
        core.ready = true
        assertEquals(p1, c.getPassword().password())
        assertTrue(c.status()!!.passwordReady)
    }

    @Test
    fun `getPassword and getStatus read the store once per call, also when they sync first`() {
        firstRun()
        store.loads = 0
        assertEquals(p1, c.getPassword().password())
        assertEquals(1, store.loads)
        store.loads = 0
        assertTrue(c.status()!!.passwordReady)
        assertEquals(1, store.loads)
        core.password = "changed".padEnd(20, 'x') // the core changed underneath: sync, still one read
        store.loads = 0
        assertEquals(p1, c.getPassword().password())
        assertEquals(1, store.loads)
        assertEquals(p1, core.password)
        store.loads = 0
        c.onCoreReady()
        assertEquals(1, store.loads)
    }

    @Test
    fun `in sync - getPassword does not set the core again`() {
        firstRun()
        val sets = core.sets
        repeat(3) { c.getPassword(); c.status() }
        assertEquals(sets, core.sets)
    }

    @Test
    fun `first-run password that cannot be stored is never applied`() {
        store.failSaves = true
        c.onCoreReady()
        assertNull(core.password)
        assertError(C.ERR_NOT_READY, c.getPassword())
    }

    @Test
    fun `a refused core keeps passwordReady false`() {
        core.refuseSet = true
        c.onCoreReady()
        assertEquals(p1, store.state.active)
        assertFalse(store.state.activeApplied)
        assertError(C.ERR_NOT_READY, c.getPassword())
    }

    @Test
    fun `restart re-applies only when the core holds another password`() {
        firstRun()
        val sets = core.sets
        c.onCoreReady()
        assertEquals(sets, core.sets) // same password: not set again
        core.password = "changed on the Share screen (dev)"
        c.onCoreReady()
        assertEquals(p1, core.password)
        assertEquals(1, gen.n) // never a second first-run password
    }

    @Test
    fun `store unavailable now - getPassword not_ready, status null, state ops busy`() {
        firstRun()
        store.unavailable = true
        assertError(C.ERR_NOT_READY, c.getPassword())
        assertNull(c.status())
        assertError(C.ERR_BUSY, c.prepare("r1"))
        assertError(C.ERR_BUSY, c.commit("r1"))
        assertError(C.ERR_BUSY, c.finish("r1"))
        assertError(C.ERR_BUSY, c.abort("r1"))
    }

    // ---- prepareRotation

    @Test
    fun `prepare stores a pending password that is NOT active`() {
        firstRun()
        val r = c.prepare("r1")
        assertOk(r)
        assertEquals(p2, r.password())
        assertEquals(p1, c.getPassword().password()) // getPassword is still the active P1
        assertEquals(p1, core.password)
        assertTrue(core.accepts(p1, now))
        assertFalse(core.accepts(p2, now))
        val s = c.status()!!
        assertEquals("r1", s.rotationId)
        assertEquals(C.PHASE_PREPARED, s.rotationPhase)
    }

    @Test
    fun `prepare with the same id again returns the same password`() {
        firstRun()
        val a = c.prepare("r1").password()
        val b = c.prepare("r1").password()
        assertEquals(a, b)
        assertEquals(2, gen.n)
    }

    @Test
    fun `prepare with another id while prepared discards the old pending`() {
        firstRun()
        c.prepare("r1")
        val r = c.prepare("r2")
        assertEquals(p3, r.password())
        assertEquals("r2", c.status()!!.rotationId)
        assertError(C.ERR_ROTATION_MISMATCH, c.commit("r1"))
    }

    @Test
    fun `prepare while another id is committed is rotation_in_progress`() {
        firstRun()
        c.prepare("r1")
        c.commit("r1")
        assertError(C.ERR_ROTATION_IN_PROGRESS, c.prepare("r2"))
        assertEquals("r1", c.status()!!.rotationId)
    }

    @Test
    fun `prepare with the committed id returns the same (now active) password`() {
        firstRun()
        val pending = c.prepare("r1").password()
        c.commit("r1")
        assertEquals(pending, c.prepare("r1").password())
        assertEquals(C.PHASE_COMMITTED, c.status()!!.rotationPhase)
    }

    @Test
    fun `prepare that cannot be stored is busy and changes nothing`() {
        firstRun()
        store.failSaves = true
        assertError(C.ERR_BUSY, c.prepare("r1"))
        assertNull(store.state.rotation)
    }

    @Test
    fun `prepare works before the first run (the pending is kept)`() {
        val r = c.prepare("r1")
        assertOk(r)
        c.onCoreReady() // the first run still makes an active password
        assertEquals(C.PHASE_PREPARED, c.status()!!.rotationPhase)
        assertNotEquals(r.password(), store.state.active)
    }

    // ---- commitRotation

    @Test
    fun `commit switches to P2 and keeps P1 accepted (grace)`() {
        firstRun()
        c.prepare("r1")
        val r = c.commit("r1")
        assertOk(r)
        assertEquals(now, r.fields[C.KEY_COMMITTED_AT_MS])
        assertEquals(p2, core.password)
        assertEquals(p1 to now, core.grace)
        assertTrue(core.accepts(p1, now))
        assertTrue(core.accepts(p2, now))
        assertEquals(p2, c.getPassword().password())
        assertEquals(C.PHASE_COMMITTED, c.status()!!.rotationPhase)
    }

    @Test
    fun `commit again with the same id is ok with the same committedAtMs`() {
        firstRun()
        c.prepare("r1")
        val first = c.commit("r1").fields[C.KEY_COMMITTED_AT_MS]
        now += 60_000
        assertEquals(first, c.commit("r1").fields[C.KEY_COMMITTED_AT_MS])
    }

    @Test
    fun `commit with nothing open is no_pending`() {
        firstRun()
        assertError(C.ERR_NO_PENDING, c.commit("r1"))
    }

    @Test
    fun `commit with another id is rotation_mismatch (prepared or committed)`() {
        firstRun()
        c.prepare("r1")
        assertError(C.ERR_ROTATION_MISMATCH, c.commit("r2"))
        c.commit("r1")
        assertError(C.ERR_ROTATION_MISMATCH, c.commit("r2"))
    }

    @Test
    fun `commit refused by the core is apply_failed and stays prepared with P1 only`() {
        firstRun()
        c.prepare("r1")
        core.refuseSet = true
        assertError(C.ERR_APPLY_FAILED, c.commit("r1"))
        assertEquals(C.PHASE_PREPARED, c.status()!!.rotationPhase)
        assertEquals(p1, core.password)
        assertNull(core.grace)
        assertEquals(p1, c.getPassword().password())
        // retry next cycle: same id, same password, then the commit works
        core.refuseSet = false
        assertEquals(p2, c.prepare("r1").password())
        assertOk(c.commit("r1"))
    }

    @Test
    fun `commit while the core is not ready is apply_failed`() {
        firstRun()
        c.prepare("r1")
        core.ready = false
        assertError(C.ERR_APPLY_FAILED, c.commit("r1"))
        assertEquals(C.PHASE_PREPARED, c.status()!!.rotationPhase)
    }

    @Test
    fun `commit without a grace for P1 is apply_failed (no lockout of P1 holders)`() {
        firstRun()
        c.prepare("r1")
        core.refuseGrace = true
        assertError(C.ERR_APPLY_FAILED, c.commit("r1"))
        assertEquals(p1, core.password)
    }

    @Test
    fun `commit re-installs the grace after the switch (salt in use after the change)`() {
        firstRun()
        c.prepare("r1")
        val before = core.graceCalls
        assertOk(c.commit("r1"))
        assertEquals(before + 2, core.graceCalls)
        assertEquals(p1 to now, core.grace)
    }

    @Test
    fun `grace refused after the switch - undone, P1 back, apply_failed, stays prepared`() {
        firstRun()
        c.prepare("r1")
        core.failGraceCall = core.graceCalls + 2
        assertError(C.ERR_APPLY_FAILED, c.commit("r1"))
        assertEquals(p1, core.password)
        assertNull(core.grace)
        assertEquals(C.PHASE_PREPARED, c.status()!!.rotationPhase)
    }

    @Test
    fun `commit with no active password yet (prepared before the first run) - no grace, pending becomes active`() {
        core.ready = false
        val pending = c.prepare("r1").password()
        core.ready = true
        assertOk(c.commit("r1"))
        assertEquals(pending, core.password)
        assertNull(core.grace)
        assertNull((store.state.rotation as Rotation.Committed).previous)
        assertEquals(pending, c.getPassword().password())
    }

    @Test
    fun `commit that cannot be stored is undone - apply_failed, core back to P1, no grace`() {
        firstRun()
        c.prepare("r1")
        store.failSaves = true
        assertError(C.ERR_APPLY_FAILED, c.commit("r1"))
        assertEquals(p1, core.password)
        assertNull(core.grace)
        store.failSaves = false
        assertEquals(C.PHASE_PREPARED, c.status()!!.rotationPhase)
    }

    // ---- finishRotation

    @Test
    fun `finish ends the grace - only P2 is accepted, no rotation open`() {
        firstRun()
        c.prepare("r1")
        c.commit("r1")
        assertOk(c.finish("r1"))
        assertFalse(core.accepts(p1, now))
        assertTrue(core.accepts(p2, now))
        assertNull(c.status()!!.rotationPhase)
        assertNull((store.state.rotation))
        assertEquals(p2, c.getPassword().password())
    }

    @Test
    fun `finish with nothing open is ok (idempotent)`() {
        firstRun()
        assertOk(c.finish("r1"))
        c.prepare("r1")
        c.commit("r1")
        assertOk(c.finish("r1"))
        assertOk(c.finish("r1"))
    }

    @Test
    fun `finish with another id is rotation_mismatch, the grace stays`() {
        firstRun()
        c.prepare("r1")
        c.commit("r1")
        assertError(C.ERR_ROTATION_MISMATCH, c.finish("r2"))
        assertTrue(core.accepts(p1, now))
    }

    @Test
    fun `finish of a rotation that is only prepared is rotation_mismatch and changes nothing`() {
        firstRun()
        c.prepare("r1")
        assertError(C.ERR_ROTATION_MISMATCH, c.finish("r1"))
        assertError(C.ERR_ROTATION_MISMATCH, c.finish("r2"))
        assertEquals(C.PHASE_PREPARED, c.status()!!.rotationPhase)
    }

    @Test
    fun `finish that cannot be stored is busy and keeps the grace`() {
        firstRun()
        c.prepare("r1")
        c.commit("r1")
        store.failSaves = true
        assertError(C.ERR_BUSY, c.finish("r1"))
        assertTrue(core.accepts(p1, now))
    }

    // ---- abortRotation

    @Test
    fun `abort from prepared drops the pending`() {
        firstRun()
        c.prepare("r1")
        assertOk(c.abort("r1"))
        assertNull(c.status()!!.rotationPhase)
        assertEquals(p1, core.password)
        assertError(C.ERR_NO_PENDING, c.commit("r1"))
    }

    @Test
    fun `abort with nothing open is ok`() {
        firstRun()
        assertOk(c.abort("r1"))
    }

    @Test
    fun `abort after commit is already_committed`() {
        firstRun()
        c.prepare("r1")
        c.commit("r1")
        assertError(C.ERR_ALREADY_COMMITTED, c.abort("r1"))
        assertEquals(C.PHASE_COMMITTED, c.status()!!.rotationPhase)
    }

    @Test
    fun `abort with another id is rotation_mismatch (prepared or committed)`() {
        firstRun()
        c.prepare("r1")
        assertError(C.ERR_ROTATION_MISMATCH, c.abort("r2"))
        c.commit("r1")
        assertError(C.ERR_ROTATION_MISMATCH, c.abort("r2"))
    }

    @Test
    fun `abort that cannot be stored is busy`() {
        firstRun()
        c.prepare("r1")
        store.failSaves = true
        assertError(C.ERR_BUSY, c.abort("r1"))
    }

    // ---- restart (process killed, reboot) and the 24 h cap

    @Test
    fun `restart while committed re-installs the grace with the original commit time`() {
        firstRun()
        c.prepare("r1")
        val at = c.commit("r1").fields[C.KEY_COMMITTED_AT_MS] as Long
        core.grace = null // the Rust state is lost with the process
        now += 3_600_000
        c.onCoreReady()
        assertEquals(p1 to at, core.grace)
        assertEquals(p2, core.password)
    }

    @Test
    fun `new process, core ready only later - getStatus re-installs the grace`() {
        firstRun()
        c.prepare("r1")
        val at = c.commit("r1").fields[C.KEY_COMMITTED_AT_MS] as Long
        core.grace = null
        core.ready = false
        val fresh = PasswordController(store, core, { gen.next() }, { now }, { logs += it })
        fresh.onCoreReady()
        assertNull(core.grace)
        core.ready = true
        assertEquals(C.PHASE_COMMITTED, fresh.status()!!.rotationPhase)
        assertEquals(p1 to at, core.grace)
    }

    @Test
    fun `grace refused at service start - retried at the next getStatus`() {
        firstRun()
        c.prepare("r1")
        val at = c.commit("r1").fields[C.KEY_COMMITTED_AT_MS] as Long
        core.grace = null
        core.refuseGrace = true
        val fresh = PasswordController(store, core, { gen.next() }, { now }, { logs += it })
        fresh.onCoreReady()
        assertNull(core.grace)
        assertTrue(logs.any { it.contains("grace for r1 not installed") })
        core.refuseGrace = false
        fresh.status()
        assertEquals(p1 to at, core.grace)
    }

    @Test
    fun `restart while prepared keeps P1 active and no grace`() {
        firstRun()
        c.prepare("r1")
        c.onCoreReady()
        assertEquals(p1, core.password)
        assertNull(core.grace)
        assertEquals(p2, c.prepare("r1").password())
    }

    @Test
    fun `restart after finish clears any grace`() {
        firstRun()
        c.prepare("r1")
        c.commit("r1")
        c.finish("r1")
        core.grace = p1 to now
        c.onCoreReady()
        assertNull(core.grace)
    }

    @Test
    fun `24 h after the commit P1 is wiped from the store and the core, the phase stays committed`() {
        firstRun()
        c.prepare("r1")
        c.commit("r1")
        now += RotationRules.GRACE_CAP_MS - 1
        assertTrue((store.state.rotation as Rotation.Committed).previous != null)
        c.status()
        assertTrue(core.grace != null)
        now += 1
        val s = c.status()!!
        assertEquals(C.PHASE_COMMITTED, s.rotationPhase)
        assertNull((store.state.rotation as Rotation.Committed).previous)
        assertNull(core.grace)
        assertFalse(core.accepts(p1, now))
        c.onCoreReady() // a restart does not bring it back
        assertNull(core.grace)
        assertOk(c.finish("r1"))
    }

    @Test
    fun `a full rotation, then the next one`() {
        firstRun()
        c.prepare("r1"); c.commit("r1"); c.finish("r1")
        val r = c.prepare("r2")
        assertEquals(p3, r.password())
        assertOk(c.commit("r2"))
        assertTrue(core.accepts(p2, now) && core.accepts(p3, now))
        assertFalse(core.accepts(p1, now))
        assertOk(c.finish("r2"))
        assertEquals(p3, c.getPassword().password())
    }

    @Test
    fun `no password ever appears in a log line or a reply's toString`() {
        firstRun()
        c.prepare("r1"); c.commit("r1"); c.finish("r1")
        c.prepare("r2"); c.abort("r2")
        core.refuseSet = true
        c.prepare("r3"); c.commit("r3")
        for (pw in listOf(p1, p2, p3, "P4".padEnd(20, 'x'))) {
            assertTrue(logs.none { it.contains(pw) })
        }
        assertEquals("ok", c.getPassword().toString())
        assertFalse(store.state.toString().contains(p2))
    }
}
