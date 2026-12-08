// NEWDAYS: what InjectInputSink does with the result of one injection (wave 5.5). Pure Kotlin, unit-tested on the JVM
// (InjectOutcomeTest). The reflection itself is in InjectInputSink and is not unit-tested.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

/** Result of one `InputManager.injectInputEvent` call. */
enum class InjectOutcome {
    /** The system took the event. */
    OK,

    /** SecurityException: INJECT_EVENTS is not granted. */
    DENIED,

    /** The hidden injection method could not be reached (missing, hidden-API denial) or no InputManager. */
    UNAVAILABLE,

    /** The call returned false (the system did not take the event). */
    REJECTED,

    /** Any other RuntimeException. */
    FAILED;

    /**
     * True: injection cannot work in this session, so the sink stops and the session takes the fallback (pos `none`,
     * dev the accessibility service). A permission or reflection failure always does; a rejected or failed event does
     * during the self-test (nothing would work), otherwise it is logged and the next event is tried.
     */
    fun refuses(selfTest: Boolean): Boolean = when (this) {
        OK -> false
        DENIED, UNAVAILABLE -> true
        REJECTED, FAILED -> selfTest
    }
}
