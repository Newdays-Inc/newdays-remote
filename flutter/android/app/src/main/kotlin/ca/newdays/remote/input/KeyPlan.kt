// NEWDAYS: what to inject for one RustDesk key event (spec PHASE5 s7.1, wave 5.5). Pure Kotlin, unit-tested on the
// JVM (KeyPlanTest; the KeyEvent.KEYCODE_* constants are compile-time constants, inlined). InjectInputSink reads the
// protobuf fields and builds the Android events.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import android.view.KeyEvent

sealed class KeyPlan {
    /** Type this text (KeyCharacterMap events, s7.1). */
    data class Text(val text: String) : KeyPlan()

    /** Inject the converted key event; [pressAndRelease]: the event is a click (press), so inject down then up. */
    data class Key(val pressAndRelease: Boolean) : KeyPlan()

    /** Nothing to inject. */
    object Ignore : KeyPlan()

    companion object {
        /**
         * Same split as upstream's InputService.onKeyEvent: a `seq` is text; in Legacy mode a `chr` on key down (or
         * press) is text; every other event is a key event (Map/Translate `chr`, or a control key), converted by
         * upstream's KeyEventConverter. One difference (newdays/DEVIATIONS.md, wave 5.5): the key up of a Legacy
         * `chr` is dropped, because the typed text's events already contain the release (upstream sends a converted
         * key up as well).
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
         * Key codes never injected, whatever else happens (also outside [ALLOWED], listed so the tests pin each class):
         * power and sleep (with INJECT_EVENTS they act like the real button; upstream's accessibility path only opened
         * the power menu), wake-up, the assistants and search, settings and notifications, telephony, SysRq, and
         * the TV / set-top box / receiver power keys.
         */
        val BLOCKED: Set<Int> = setOf(
            KeyEvent.KEYCODE_UNKNOWN,
            KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_SOFT_SLEEP, KeyEvent.KEYCODE_WAKEUP,
            KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH,
            KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_NOTIFICATION, KeyEvent.KEYCODE_SYSRQ,
            KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_ENDCALL,
            KeyEvent.KEYCODE_TV_POWER, KeyEvent.KEYCODE_STB_POWER, KeyEvent.KEYCODE_AVR_POWER,
        )

        /**
         * The only key codes injected (an allowlist: anything else, including codes above KEYCODE_MAX and vendor
         * codes, is dropped): letters, digits, the number pad, punctuation, editing and navigation keys, BACK, HOME,
         * APP_SWITCH (recents), F1-F12, modifiers and locks, and volume.
         */
        val ALLOWED: Set<Int> = HashSet<Int>().apply {
            addAll(KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z)
            addAll(KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9)
            addAll(KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN) // digits, operators, ENTER, ...
            addAll(KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12)
            addAll(KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER) // arrows and the centre (OK) key
            addAll(listOf(
                // punctuation
                KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_POUND, KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD,
                KeyEvent.KEYCODE_GRAVE, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_LEFT_BRACKET,
                KeyEvent.KEYCODE_RIGHT_BRACKET, KeyEvent.KEYCODE_BACKSLASH, KeyEvent.KEYCODE_SEMICOLON,
                KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_AT, KeyEvent.KEYCODE_PLUS,
                // editing and navigation
                KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DEL,
                KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_INSERT,
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
                // system navigation (as upstream's mouse buttons: back, home, recents)
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH,
                // modifiers and locks
                KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_CTRL_LEFT,
                KeyEvent.KEYCODE_CTRL_RIGHT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
                KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT, KeyEvent.KEYCODE_CAPS_LOCK,
                KeyEvent.KEYCODE_NUM_LOCK,
                // volume (upstream changed the volume through AudioManager; injected, the system does the same)
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            ))
            removeAll(BLOCKED)
        }

        /** True when [keyCode] may be injected: in [ALLOWED] and not in [BLOCKED]. */
        fun isAllowed(keyCode: Int): Boolean = keyCode !in BLOCKED && keyCode in ALLOWED
    }
}
