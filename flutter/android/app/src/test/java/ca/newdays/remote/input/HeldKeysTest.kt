// NEWDAYS: JVM unit tests of the held-key tracking for injected input (spec PHASE5 s7.1, wave 5.5). Licence: AGPL-3.0.
package ca.newdays.remote.input

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldKeysTest {
    @Test
    fun aPressedAndReleasedKeyIsNotHeld() {
        val h = HeldKeys()
        h.injected(KeyEvent.KEYCODE_A, down = true)
        assertTrue(h.isHeld(KeyEvent.KEYCODE_A))
        h.injected(KeyEvent.KEYCODE_A, down = false)
        assertFalse(h.isHeld(KeyEvent.KEYCODE_A))
        assertTrue(h.releaseAll().isEmpty())
    }

    @Test
    fun heldKeysAreReleasedNewestFirstAndOnce() {
        val h = HeldKeys()
        h.injected(KeyEvent.KEYCODE_SHIFT_LEFT, down = true)
        h.injected(KeyEvent.KEYCODE_CTRL_LEFT, down = true)
        h.injected(KeyEvent.KEYCODE_A, down = true)
        h.injected(KeyEvent.KEYCODE_A, down = true) // auto-repeat: still one key
        assertEquals(listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT), h.releaseAll())
        assertTrue(h.releaseAll().isEmpty())
        assertFalse(h.isHeld(KeyEvent.KEYCODE_SHIFT_LEFT))
    }

    @Test
    fun anUpWithoutADownChangesNothing() {
        val h = HeldKeys()
        h.injected(KeyEvent.KEYCODE_B, down = false)
        assertTrue(h.releaseAll().isEmpty())
    }
}
