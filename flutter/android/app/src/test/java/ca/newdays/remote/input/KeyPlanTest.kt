// NEWDAYS: JVM unit tests of the key-event plan for injected input (spec PHASE5 s7.1). Licence: AGPL-3.0.
package ca.newdays.remote.input

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPlanTest {
    @Test
    fun aSequenceIsText() {
        assertEquals(KeyPlan.Text("hello"), KeyPlan.of(seq = "hello", legacy = false, chr = null, down = false, press = false))
        assertEquals(KeyPlan.Text("hello"), KeyPlan.of(seq = "hello", legacy = true, chr = 65, down = true, press = false))
    }

    @Test
    fun anEmptySequenceIsIgnored() {
        assertEquals(KeyPlan.Ignore, KeyPlan.of(seq = "", legacy = false, chr = null, down = true, press = false))
    }

    @Test
    fun legacyCharacterOnDownOrPressIsText() {
        assertEquals(KeyPlan.Text("a"), KeyPlan.of(seq = null, legacy = true, chr = 'a'.code, down = true, press = false))
        assertEquals(KeyPlan.Text("A"), KeyPlan.of(seq = null, legacy = true, chr = 'A'.code, down = false, press = true))
        // Outside the BMP: a surrogate pair.
        assertEquals(KeyPlan.Text(String(Character.toChars(0x1F600))), KeyPlan.of(null, true, 0x1F600, true, false))
    }

    @Test
    fun legacyCharacterReleaseIsDropped() {
        // The text events already contain the key release (upstream also sends a converted key up: DEVIATIONS.md).
        assertEquals(KeyPlan.Ignore, KeyPlan.of(seq = null, legacy = true, chr = 'a'.code, down = false, press = false))
    }

    @Test
    fun legacyCarriageReturnTypesANewLine() {
        assertEquals(KeyPlan.Text("\n"), KeyPlan.of(seq = null, legacy = true, chr = 13, down = true, press = false))
    }

    @Test
    fun invalidLegacyCharactersAreIgnored() {
        assertEquals(KeyPlan.Ignore, KeyPlan.of(null, true, 0, true, false))
        assertEquals(KeyPlan.Ignore, KeyPlan.of(null, true, -1, true, false))
        assertEquals(KeyPlan.Ignore, KeyPlan.of(null, true, 0x110000, true, false))
    }

    @Test
    fun everythingElseIsAKeyEvent() {
        // Map/Translate character, or a control key (no chr): converted by upstream's KeyEventConverter.
        assertEquals(KeyPlan.Key(pressAndRelease = false), KeyPlan.of(null, legacy = false, chr = 30, down = true, press = false))
        assertEquals(KeyPlan.Key(pressAndRelease = false), KeyPlan.of(null, legacy = false, chr = 30, down = false, press = false))
        assertEquals(KeyPlan.Key(pressAndRelease = true), KeyPlan.of(null, legacy = false, chr = null, down = false, press = true))
        assertEquals(KeyPlan.Key(pressAndRelease = false), KeyPlan.of(null, legacy = true, chr = null, down = true, press = false))
    }

    private fun assertBlocked(vararg codes: Int) {
        for (code in codes) assertFalse("key $code must not be injected", KeyPlan.isAllowed(code))
    }

    @Test
    fun powerSleepAndWakeKeysAreNeverInjected() {
        assertBlocked(KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_SOFT_SLEEP, KeyEvent.KEYCODE_WAKEUP)
        // Public API values (the constants are inlined from android.jar).
        assertBlocked(26, 223, 276, 224)
    }

    @Test
    fun assistantAndSearchKeysAreNeverInjected() {
        assertBlocked(KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH)
    }

    @Test
    fun settingsNotificationAndSysRqKeysAreNeverInjected() {
        assertBlocked(KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_NOTIFICATION, KeyEvent.KEYCODE_SYSRQ)
    }

    @Test
    fun telephonyKeysAreNeverInjected() {
        assertBlocked(KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_ENDCALL)
    }

    @Test
    fun tvSetTopBoxAndReceiverPowerKeysAreNeverInjected() {
        assertBlocked(KeyEvent.KEYCODE_TV_POWER, KeyEvent.KEYCODE_STB_POWER, KeyEvent.KEYCODE_AVR_POWER)
    }

    @Test
    fun unknownNegativeAndOutOfRangeCodesAreNeverInjected() {
        assertBlocked(KeyEvent.KEYCODE_UNKNOWN, -1, Int.MIN_VALUE)
        // Above KEYCODE_MAX (getMaxKeyCode() is not callable on the JVM; newer Android versions keep adding codes,
        // which the allowlist does not know) and vendor codes.
        assertBlocked(330, 400, 1000, 0x10000, 0x7fff_ffff)
    }

    @Test
    fun keysOutsideTheAllowlistAreNeverInjected() {
        // Media, camera, brightness, app launchers, the menu key: not in the allowlist.
        assertBlocked(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_BRIGHTNESS_UP,
            KeyEvent.KEYCODE_EXPLORER, KeyEvent.KEYCODE_ENVELOPE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_ALL_APPS,
        )
    }

    @Test
    fun everyBlockedKeyIsOutsideTheAllowlist() {
        for (code in KeyPlan.BLOCKED) assertFalse("blocked key $code is in ALLOWED", code in KeyPlan.ALLOWED)
    }

    @Test
    fun typingEditingAndNavigationKeysAreInjected() {
        val allowed = mutableListOf<Int>()
        allowed += KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
        allowed += KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9
        allowed += KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9
        allowed += KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12
        allowed += listOf(
            KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS,
            KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_SEMICOLON, KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_AT,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT, KeyEvent.KEYCODE_CAPS_LOCK,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        )
        for (code in allowed) assertTrue("key $code", KeyPlan.isAllowed(code))
        // Public API values of a few (HOME 3, BACK 4, A 29, ENTER 66, DEL 67).
        for (code in listOf(3, 4, 29, 66, 67)) assertTrue("key $code", KeyPlan.isAllowed(code))
    }
}
