// NEWDAYS: test doubles for the control package (wave 5.3). Licence: AGPL-3.0.
package ca.newdays.remote.control

/** In-memory store; can be made unavailable or refuse writes. Every successful save is recorded. */
class FakeStore(var state: ControlState = ControlState.EMPTY) : StateStore {
    var unavailable = false
    var failSaves = false
    val saved = mutableListOf<ControlState>()
    var loads = 0

    override fun load(): ControlState? {
        loads++
        return if (unavailable) null else state
    }

    override fun save(state: ControlState): Boolean {
        if (failSaves) return false
        this.state = state
        saved += state
        return true
    }
}

/** The Rust core: its permanent password and its grace. */
class FakeCore(var ready: Boolean = true) : CoreAccess {
    var password: String? = null
    var grace: Pair<String, Long>? = null
    var refuseSet = false
    var refuseGrace = false
    /** Refuse only the n-th setGrace call (1-based). */
    var failGraceCall: Int? = null
    var graceCalls = 0
    var sets = 0

    override fun ready() = ready
    override fun matches(password: String) = ready && this.password == password
    override fun setPassword(password: String): Boolean {
        if (!ready || refuseSet) return false
        sets++
        this.password = password
        return true
    }

    override fun setGrace(previous: String, committedAtMs: Long): Boolean {
        graceCalls++
        if (refuseGrace || graceCalls == failGraceCall) return false
        grace = previous to committedAtMs
        return true
    }

    override fun clearGrace() {
        grace = null
    }

    /** What a login with [pw] would get: the core's password, or the previous one within the grace. */
    fun accepts(pw: String, nowMs: Long): Boolean {
        if (password == pw) return true
        val g = grace ?: return false
        return g.first == pw && nowMs - g.second < RotationRules.GRACE_CAP_MS
    }
}

/** P1, P2, ... in order. */
class SeqGenerator {
    var n = 0
    fun next(): String = "P${++n}".padEnd(PasswordGenerator.LENGTH, 'x')
}
