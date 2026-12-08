// NEWDAYS: what to inject for one RustDesk key event (spec PHASE5 s7.1, wave 5.5). Pure Kotlin, unit-tested on the
// JVM (KeyPlanTest). InjectInputSink reads the protobuf fields and builds the Android events.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

sealed class KeyPlan {
    /** Type this text (KeyCharacterMap events, s7.1). */
    data class Text(val text: String) : KeyPlan()

    /** Inject the converted key event; [pressAndRelease]: the event is a click (press), so inject down then up. */
    data class Key(val pressAndRelease: Boolean) : KeyPlan()

    /** Nothing to inject. */
    object Ignore : KeyPlan()

    companion object {
        // android.view.KeyEvent key codes (literal for the JVM tests).
        const val KEYCODE_UNKNOWN = 0
        const val KEYCODE_POWER = 26
        const val KEYCODE_SLEEP = 223
        const val KEYCODE_SOFT_SLEEP = 276

        /**
         * Same split as upstream's InputService.onKeyEvent: a `seq` is text; in Legacy mode a `chr` on key down (or
         * press) is text, and its key up is dropped (the text events already contain the release); every other event
         * is a key event (Map/Translate `chr`, or a control key), converted by upstream's KeyEventConverter.
         * [seq]/[chr] are null when the field is not set.
         */
        fun of(seq: String?, legacy: Boolean, chr: Int?, down: Boolean, press: Boolean): KeyPlan {
            if (seq != null) return if (seq.isEmpty()) Ignore else Text(seq)
            if (legacy && chr != null) {
                if (!(down || press) || chr <= 0 || !Character.isValidCodePoint(chr)) return Ignore
                // A carriage return types as a new line (the virtual keyboard map has no '\r').
                return Text(if (chr == '\r'.code) "\n" else String(Character.toChars(chr)))
            }
            return Key(pressAndRelease = press)
        }

        /**
         * Keys never injected: unknown, and power/sleep, which would put the POS to sleep (with INJECT_EVENTS they act
         * like the real button; upstream's accessibility path only opened the power menu).
         */
        fun isBlocked(keyCode: Int): Boolean =
            keyCode == KEYCODE_UNKNOWN || keyCode == KEYCODE_POWER || keyCode == KEYCODE_SLEEP || keyCode == KEYCODE_SOFT_SLEEP
    }
}
