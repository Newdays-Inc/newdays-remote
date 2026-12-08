// NEWDAYS: the keys an injected session holds down (spec PHASE5 s7.1, wave 5.5). Pure Kotlin, unit-tested on the JVM
// (HeldKeysTest). InjectInputSink confines it to its input thread.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

/** Android key codes injected down and not yet up, so a session end never leaves a key (or a modifier) pressed. */
class HeldKeys {
    private val held = LinkedHashSet<Int>()

    /** An injected key event: [down] true for ACTION_DOWN, false for ACTION_UP. */
    fun injected(keyCode: Int, down: Boolean) {
        if (down) held.add(keyCode) else held.remove(keyCode)
    }

    /** True while [keyCode] is held. */
    fun isHeld(keyCode: Int): Boolean = keyCode in held

    /** The keys to release (newest first, so modifiers pressed first are released last), and forget them. */
    fun releaseAll(): List<Int> {
        val keys = held.toList().asReversed()
        held.clear()
        return keys
    }
}
