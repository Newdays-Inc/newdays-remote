// NEWDAYS: password generation and the rotation state machine (spec PHASE5 s4.3, s4.4, s4.5; the updater's sequence
// PHASE4 s6.3). Pure Kotlin: the store, the core (JNI), the generator and the clock are injected; JVM-tested in
// PasswordControllerTest (every transition and error code). Called on ONE thread (NewdaysControl's worker); the methods
// are synchronized anyway. Passwords are never logged: logs carry rotationIds and outcomes only.
//
// Phases per rotation: none -> prepared -> committed -> none (finish); abort only from prepared.
//  - prepareRotation(R): none / prepared(other) -> new pending P2 (an older pending is discarded); prepared(R) -> the
//    same P2; committed(R) -> the same P2 (now active: "same id again = same password", so a lost commit reply can be
//    resumed as PHASE4 s6.3 step 4 does); committed(other) -> rotation_in_progress.
//  - commitRotation(R): prepared(R) -> install the grace for P1, set P2 in the core, persist committed (P1 still
//    accepted); committed(R) -> ok with the same committedAtMs; nothing open -> no_pending; another id -> rotation_mismatch;
//    the core refused -> apply_failed (stays prepared).
//  - finishRotation(R): committed(R) -> grace ends (P1 refused), none; nothing open -> ok; another id, or R still only
//    prepared -> rotation_mismatch.
//  - abortRotation(R): prepared(R) -> pending dropped, none; nothing open -> ok; committed(R) -> already_committed;
//    another id -> rotation_mismatch.
//  - The 24 h cap (RotationRules): once passed, P1 is wiped from the store and the core's grace cleared; the phase
//    stays `committed` until finishRotation (the updater still has to report the commit to the fleet).
//  - A store that cannot be read or written now -> busy (retry next cycle); nothing changed.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

import ca.newdays.remote.control.ControlContract as C

/** The Rust core, through JNI (NewdaysNative) in the app. Implementations never throw (failures = false). */
interface CoreAccess {
    /** FFI.startServer ran (the config dir is set): the permanent password can be read and set. */
    fun ready(): Boolean

    fun matches(password: String): Boolean

    fun setPassword(password: String): Boolean

    /** Accept [previous] too until [clearGrace] or the cap. The core keeps only its salted hash (s4.4). */
    fun setGrace(previous: String, committedAtMs: Long): Boolean

    fun clearGrace()
}

/** One reply of the provider (s4.5): `ok` with [fields], or an error code. toString never shows a field value. */
class Reply private constructor(val error: String?, val fields: Map<String, Any?>) {
    val ok: Boolean get() = error == null

    /** The reply Bundle's content: apiVersion, ok, error (when not ok), the fields. */
    fun toMap(): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(C.KEY_API_VERSION to C.API_VERSION, C.KEY_OK to ok)
        if (error != null) m[C.KEY_ERROR] = error
        m.putAll(fields)
        return m
    }

    override fun toString() = if (ok) "ok" else "error=$error"

    companion object {
        fun ok(vararg fields: Pair<String, Any?>) = Reply(null, linkedMapOf(*fields))
        fun error(code: String) = Reply(code, emptyMap())
    }
}

/** The password part of getStatus. */
class PasswordStatus(val passwordReady: Boolean, val rotationId: String?, val rotationPhase: String?)

class PasswordController(
    private val store: StateStore,
    private val core: CoreAccess,
    private val generate: () -> String,
    private val nowMs: () -> Long,
    private val log: (String) -> Unit,
) {
    /** The core was brought in line with the store (password and grace) in this process; the Rust state is per process. */
    private var synced = false

    /**
     * MainService start (after FFI.startServer): the first-run password (s4.3), the core set to the active password
     * when it holds another one (or none), and the grace of a committed rotation installed again (the Rust state does
     * not survive the process). Nothing happens while the core is not ready (pos with failed locks: no server).
     */
    @Synchronized
    fun onCoreReady() {
        if (!core.ready()) return
        val s = loadExpired() ?: run {
            log("control: store unavailable at service start")
            return
        }
        sync(s)
    }

    /**
     * The idempotent apply step of [onCoreReady], also run before getStatus / getPassword answer when this process has
     * not synced yet (the core became ready after the service start) or the core no longer holds the active password
     * (changed underneath, e.g. from the dev Share screen). One JNI hash check per call otherwise. Works on the state
     * its caller loaded ([s]; one store read per call) and returns the resulting state.
     */
    private fun syncIfNeeded(s: ControlState): ControlState {
        if (!core.ready()) return s
        val active = s.active
        if (synced && active != null && s.activeApplied && core.matches(active)) return s
        return sync(s)
    }

    /** Brings the core in line with [loaded]; returns the resulting state (activeApplied = whether the core holds it). */
    private fun sync(loaded: ControlState): ControlState {
        if (!core.ready()) return loaded
        var state = loaded
        val active = state.active ?: run {
            val pw = generate()
            val fresh = state.copy(active = pw, activeApplied = false)
            // Never set a password in the core that is not stored first (it could not be handed to the updater).
            if (!store.save(fresh)) {
                log("control: first-run password not stored; retried at the next start")
                return loaded
            }
            log("control: first-run password generated")
            state = fresh
            pw
        }
        val applied = core.matches(active) || core.setPassword(active)
        log("control: active password in the core: $applied")
        if (applied != state.activeApplied) {
            // The returned state follows the core even if the flag cannot be stored now (retried at the next call).
            state = state.copy(activeApplied = applied)
            if (!store.save(state)) log("control: applied flag not stored")
        }
        val r = state.rotation
        var graceOk = true
        if (r is Rotation.Committed && r.previous != null) {
            graceOk = core.setGrace(r.previous, r.committedAtMs)
            if (!graceOk) log("control: grace for ${r.id} not installed")
        } else {
            core.clearGrace()
        }
        synced = applied && graceOk
        return state
    }

    /** getStatus' password fields, or null when the store is unavailable now (`busy`). */
    @Synchronized
    fun status(): PasswordStatus? {
        val s = syncIfNeeded(loadExpired() ?: return null)
        // Ready only while the core holds it too (wave 5.4 review): a stored, applied password of a core that is not
        // running (yet) cannot be used to log in.
        return PasswordStatus(s.passwordReady && core.ready(), s.rotation?.id, s.rotation?.phase)
    }

    /**
     * getPassword: the ACTIVE password; `not_ready` while the core is not ready (it holds no password then: never claim
     * one it does not hold, wave 5.4), before the first run finished, or while the store is unavailable.
     */
    @Synchronized
    fun getPassword(): Reply {
        if (!core.ready()) return Reply.error(C.ERR_NOT_READY)
        val s = syncIfNeeded(loadExpired() ?: return Reply.error(C.ERR_NOT_READY))
        val active = s.active
        if (active == null || !s.activeApplied) return Reply.error(C.ERR_NOT_READY)
        return Reply.ok(C.KEY_PASSWORD to active)
    }

    @Synchronized
    fun prepare(id: String): Reply {
        val s = loadExpired() ?: return Reply.error(C.ERR_BUSY)
        when (val r = s.rotation) {
            is Rotation.Committed -> {
                if (r.id != id) return Reply.error(C.ERR_ROTATION_IN_PROGRESS)
                val active = s.active ?: return Reply.error(C.ERR_BUSY)
                log("control: prepare $id: already committed, same password")
                return Reply.ok(C.KEY_PASSWORD to active)
            }
            is Rotation.Prepared -> if (r.id == id) {
                log("control: prepare $id: same pending password")
                return Reply.ok(C.KEY_PASSWORD to r.pending)
            }
            null -> {}
        }
        val discarded = (s.rotation as? Rotation.Prepared)?.id
        val pending = generate()
        if (!store.save(s.copy(rotation = Rotation.Prepared(id, pending)))) return Reply.error(C.ERR_BUSY)
        log("control: prepare $id: pending stored" + (discarded?.let { " (discarded $it)" } ?: ""))
        return Reply.ok(C.KEY_PASSWORD to pending)
    }

    @Synchronized
    fun commit(id: String): Reply {
        val s = loadExpired() ?: return Reply.error(C.ERR_BUSY)
        val r = s.rotation
        when {
            r == null -> return Reply.error(C.ERR_NO_PENDING)
            r.id != id -> return Reply.error(C.ERR_ROTATION_MISMATCH)
            r is Rotation.Committed -> return Reply.ok(C.KEY_COMMITTED_AT_MS to r.committedAtMs)
        }
        val pending = (r as Rotation.Prepared).pending
        if (!core.ready()) {
            log("control: commit $id: core not ready")
            return Reply.error(C.ERR_APPLY_FAILED)
        }
        val previous = s.active?.takeIf { it != pending }
        val now = nowMs()
        // The old password is accepted by the grace BEFORE the switch: no moment where neither is accepted for P1.
        if (previous != null && !core.setGrace(previous, now)) {
            log("control: commit $id: grace not installed")
            return Reply.error(C.ERR_APPLY_FAILED)
        }
        if (!(core.matches(pending) || core.setPassword(pending))) {
            core.clearGrace()
            log("control: commit $id: core refused the password")
            return Reply.error(C.ERR_APPLY_FAILED)
        }
        // Installed again now that the new password is set: the core hashes P1 with the salt in use after the change.
        if (previous != null && !core.setGrace(previous, now)) {
            val restored = core.setPassword(previous)
            core.clearGrace()
            log("control: commit $id: grace not installed after the switch, undone (restored=$restored)")
            return Reply.error(C.ERR_APPLY_FAILED)
        }
        val committed = ControlState(active = pending, activeApplied = true, rotation = Rotation.Committed(id, previous, now))
        if (!store.save(committed)) {
            // Undo: the core goes back to the stored active password; the rotation stays prepared.
            val restored = s.active?.let { core.setPassword(it) } ?: true
            core.clearGrace()
            log("control: commit $id: not stored, undone (restored=$restored)")
            return Reply.error(C.ERR_APPLY_FAILED)
        }
        log("control: commit $id: committed")
        return Reply.ok(C.KEY_COMMITTED_AT_MS to now)
    }

    @Synchronized
    fun finish(id: String): Reply {
        val s = loadExpired() ?: return Reply.error(C.ERR_BUSY)
        val r = s.rotation ?: return Reply.ok()
        if (r.id != id || r !is Rotation.Committed) return Reply.error(C.ERR_ROTATION_MISMATCH)
        if (!store.save(s.copy(rotation = null))) return Reply.error(C.ERR_BUSY)
        core.clearGrace()
        log("control: finish $id: previous password refused from now on")
        return Reply.ok()
    }

    @Synchronized
    fun abort(id: String): Reply {
        val s = loadExpired() ?: return Reply.error(C.ERR_BUSY)
        val r = s.rotation ?: return Reply.ok()
        if (r.id != id) return Reply.error(C.ERR_ROTATION_MISMATCH)
        if (r is Rotation.Committed) return Reply.error(C.ERR_ALREADY_COMMITTED)
        if (!store.save(s.copy(rotation = null))) return Reply.error(C.ERR_BUSY)
        log("control: abort $id: pending dropped")
        return Reply.ok()
    }

    /** The state, with the previous password wiped once the 24 h cap passed (the core's grace cleared as well). */
    private fun loadExpired(): ControlState? {
        val s = store.load() ?: return null
        val r = s.rotation
        if (r is Rotation.Committed && r.previous != null && RotationRules.graceExpired(r.committedAtMs, nowMs())) {
            val wiped = s.copy(rotation = Rotation.Committed(r.id, null, r.committedAtMs))
            core.clearGrace()
            if (!store.save(wiped)) log("control: expired grace of ${r.id} not wiped from the store")
            log("control: grace of ${r.id} ended (24 h cap)")
            return wiped
        }
        return s
    }
}
