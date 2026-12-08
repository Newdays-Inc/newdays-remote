// NEWDAYS: JVM unit tests of the key-event plan for injected input (spec PHASE5 s7.1). Licence: AGPL-3.0.
package ca.newdays.remote.input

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
        // The text events already contain the key release.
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

    @Test
    fun powerSleepAndUnknownKeysAreNeverInjected() {
        assertTrue(KeyPlan.isBlocked(0))
        assertTrue(KeyPlan.isBlocked(26))
        assertTrue(KeyPlan.isBlocked(223))
        assertTrue(KeyPlan.isBlocked(276))
        // HOME 3, BACK 4, ENTER 66, DEL 67, VOLUME_UP 24, A 29: allowed.
        for (code in listOf(3, 4, 66, 67, 24, 29)) assertFalse("key $code", KeyPlan.isBlocked(code))
    }
}
