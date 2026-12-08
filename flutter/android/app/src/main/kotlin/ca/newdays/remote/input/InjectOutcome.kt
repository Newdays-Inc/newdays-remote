// NEWDAYS: what InjectInputSink does with the result of one injection (wave 5.5). Pure Kotlin, unit-tested on the JVM
// (InjectOutcomeTest): the mapping of the reflective call's result or exception, and the refuse decision. The
// reflective call itself is in InjectInputSink.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import java.lang.reflect.InvocationTargetException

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

    companion object {
        /**
         * The outcome of `Method.invoke(inputManager, event, mode)`: [result] is its return value when it returned,
         * [error] what it threw (null when it returned). The system's own exception arrives wrapped in an
         * InvocationTargetException. An Error is never passed here (InjectInputSink rethrows it).
         */
        fun of(result: Any?, error: Throwable?): InjectOutcome = when (error) {
            null -> if (result == true) OK else REJECTED
            is InvocationTargetException -> if (error.targetException is SecurityException) DENIED else FAILED
            is SecurityException -> DENIED
            // NoSuchMethodException, IllegalAccessException (hidden-API denial): the method cannot be used.
            is ReflectiveOperationException -> UNAVAILABLE
            else -> FAILED
        }

        /** The exception to name in a log line (class only): the system's own one when it was wrapped. */
        fun cause(error: Throwable?): Throwable? =
            if (error is InvocationTargetException) error.targetException ?: error else error
    }
}
