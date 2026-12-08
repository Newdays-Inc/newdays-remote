// NEWDAYS: the persisted password and rotation state (spec PHASE5 s4.3, s4.4; wave 5.3). Pure Kotlin. toString never
// shows a password. Rotation phases: none -> prepared (new password stored as pending, NOT active) -> committed (new
// active, old still accepted: the grace) -> none (finishRotation). abort only from prepared.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

/** The rotation grace window; the SAME rule as newdays/auth (Rust), which enforces it at login. */
object RotationRules {
    /** 24 h after the commit (Q4). Mirrors newdays/auth GRACE_CAP_MS (RotationRulesTest compares the two). */
    const val GRACE_CAP_MS = 86_400_000L

    /** Clock step back tolerated after the commit. Mirrors newdays/auth CLOCK_BACK_TOLERANCE_MS. */
    const val CLOCK_BACK_TOLERANCE_MS = 600_000L

    /** The cap has passed for good: the previous password is wiped from the store. */
    fun graceExpired(committedAtMs: Long, nowMs: Long): Boolean = nowMs - committedAtMs >= GRACE_CAP_MS
}

sealed class Rotation {
    abstract val id: String
    abstract val phase: String

    /** prepareRotation(id): [pending] is generated and stored, NOT active (only the active password is accepted). */
    class Prepared(override val id: String, val pending: String) : Rotation() {
        override val phase: String get() = ControlContract.PHASE_PREPARED
        override fun equals(other: Any?) = other is Prepared && other.id == id && other.pending == pending
        override fun hashCode() = id.hashCode()
        override fun toString() = "Prepared($id)"
    }

    /**
     * commitRotation(id) at [committedAtMs] (device wall clock): the pending password became active; [previous] (the
     * password active before, null when there was none or once the 24 h cap passed) is still accepted.
     */
    class Committed(override val id: String, val previous: String?, val committedAtMs: Long) : Rotation() {
        override val phase: String get() = ControlContract.PHASE_COMMITTED
        override fun equals(other: Any?) =
            other is Committed && other.id == id && other.previous == previous && other.committedAtMs == committedAtMs
        override fun hashCode() = id.hashCode()
        override fun toString() = "Committed($id, previous=${previous != null}, at=$committedAtMs)"
    }
}

/**
 * [active]: the password RustDesk accepts (null before the first run). [activeApplied]: it was set in the core
 * (`passwordReady` = active != null && activeApplied). [rotation]: the open rotation, if any.
 */
data class ControlState(
    val active: String? = null,
    val activeApplied: Boolean = false,
    val rotation: Rotation? = null,
) {
    val passwordReady: Boolean get() = active != null && activeApplied

    override fun toString() = "ControlState(active=${active != null}, applied=$activeApplied, rotation=$rotation)"

    companion object {
        val EMPTY = ControlState()
    }
}

/** What [PasswordController] needs from the store (a fake in tests). */
interface StateStore {
    /** The state, [ControlState.EMPTY] when there is none (or it was unusable and moved aside), null = unavailable now. */
    fun load(): ControlState?

    /** False when it could not be written (the previous file stays as it was). */
    fun save(state: ControlState): Boolean
}
