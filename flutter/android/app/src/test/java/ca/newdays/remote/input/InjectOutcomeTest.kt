// NEWDAYS: JVM unit tests of the injection outcome mapping and decision (wave 5.5). Licence: AGPL-3.0.
package ca.newdays.remote.input

import java.lang.reflect.InvocationTargetException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InjectOutcomeTest {
    @Test
    fun aReturnedTrueIsOkAnythingElseIsRejected() {
        assertEquals(InjectOutcome.OK, InjectOutcome.of(true, null))
        assertEquals(InjectOutcome.REJECTED, InjectOutcome.of(false, null))
        assertEquals(InjectOutcome.REJECTED, InjectOutcome.of(null, null))
    }

    @Test
    fun aSecurityExceptionIsDeniedWrappedOrNot() {
        assertEquals(InjectOutcome.DENIED, InjectOutcome.of(null, SecurityException()))
        assertEquals(InjectOutcome.DENIED, InjectOutcome.of(null, InvocationTargetException(SecurityException())))
    }

    @Test
    fun anyOtherExceptionOfTheSystemIsFailed() {
        val wrapped = InvocationTargetException(IllegalArgumentException())
        assertEquals(InjectOutcome.FAILED, InjectOutcome.of(null, wrapped))
        assertEquals(InjectOutcome.FAILED, InjectOutcome.of(null, InvocationTargetException(null)))
        assertEquals(InjectOutcome.FAILED, InjectOutcome.of(null, IllegalStateException()))
    }

    @Test
    fun aMissingOrDeniedMethodIsUnavailable() {
        assertEquals(InjectOutcome.UNAVAILABLE, InjectOutcome.of(null, NoSuchMethodException()))
        assertEquals(InjectOutcome.UNAVAILABLE, InjectOutcome.of(null, IllegalAccessException()))
    }

    @Test
    fun theLoggedCauseIsTheSystemsOwnException() {
        val inner = IllegalArgumentException()
        assertSame(inner, InjectOutcome.cause(InvocationTargetException(inner)))
        val plain = IllegalStateException()
        assertSame(plain, InjectOutcome.cause(plain))
        assertNull(InjectOutcome.cause(null))
    }

    @Test
    fun noPermissionOrNoMethodAlwaysRefusesOtherFailuresOnlyInTheSelfTest() {
        // The self-test refuses on every failure, so pos reports `none` instead of half-working input.
        for (o in InjectOutcome.values()) assertEquals(o.name, o != InjectOutcome.OK, o.refuses(selfTest = true))
        assertTrue(InjectOutcome.DENIED.refuses(selfTest = false))
        assertTrue(InjectOutcome.UNAVAILABLE.refuses(selfTest = false))
        assertFalse(InjectOutcome.REJECTED.refuses(selfTest = false))
        assertFalse(InjectOutcome.FAILED.refuses(selfTest = false))
        assertFalse(InjectOutcome.OK.refuses(selfTest = false))
    }
}
