// NEWDAYS: the input lifecycle's decisions (spec PHASE5 s7.1, wave 5.5), without Android types so the JVM tests cover
// them (InputLifecycleTest). NewdaysInput owns one, under its lock, and does the Android work each answer asks for.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.InputMode

/** A decision for one input event: the [mode] to use and whether the inject self-test must be queued first. */
data class InputDecision(val mode: InputMode, val selfTest: Boolean)

class InputLifecycle(private val pos: Boolean) {
    /** The mode of the current sessions, null until the first event (or after a refusal / the end of the sessions). */
    var decided: InputMode? = null
        private set

    /** An injection was refused (SecurityException): the rest of the sessions take the fallback. */
    var injectFailed = false
        private set

    /** The inject sink has been used (it may hold a finger or a key): it must be released at a session end. */
    var sinkUsed = false
        private set

    /** An input event. [granted]: INJECT_EVENTS is granted; [accessibilityConnected]: upstream's InputService is on. */
    fun decide(granted: Boolean, accessibilityConnected: Boolean): InputDecision {
        decided?.let { return InputDecision(it, selfTest = false) }
        val m = CapabilityPolicy.input(pos, granted, injectFailed, accessibilityConnected)
        decided = m
        if (m == InputMode.INJECT) sinkUsed = true
        return InputDecision(m, selfTest = m == InputMode.INJECT)
    }

    /** The system refused an injection: decide again (now without inject) at the next event. */
    fun refused() {
        injectFailed = true
        decided = null
    }

    /**
     * One session ended (every remove_connection) or capture restarted: true when the sink must release a held finger
     * or key. The decision stays: other sessions may still be connected.
     */
    fun sessionEnded(): Boolean = sinkUsed

    /** Every session has ended (Rust stop_capture) or the service stops: true when the sink must release; then reset. */
    fun allSessionsEnded(): Boolean {
        val release = sinkUsed
        decided = null
        injectFailed = false
        return release
    }
}
