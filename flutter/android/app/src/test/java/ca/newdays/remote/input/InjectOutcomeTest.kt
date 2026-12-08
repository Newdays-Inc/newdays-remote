// NEWDAYS: JVM unit tests of the injection outcome decision (wave 5.5). Licence: AGPL-3.0.
package ca.newdays.remote.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InjectOutcomeTest {
    @Test
    fun anAcceptedEventNeverRefuses() {
        assertFalse(InjectOutcome.OK.refuses(selfTest = true))
        assertFalse(InjectOutcome.OK.refuses(selfTest = false))
    }

    @Test
    fun noPermissionOrNoMethodAlwaysRefuses() {
        // The self-test catches both, so pos reports `none` instead of half-working input.
        for (o in listOf(InjectOutcome.DENIED, InjectOutcome.UNAVAILABLE)) {
            assertTrue(o.name, o.refuses(selfTest = true))
            assertTrue(o.name, o.refuses(selfTest = false))
        }
    }

    @Test
    fun aRejectedOrFailedEventRefusesOnlyInTheSelfTest() {
        for (o in listOf(InjectOutcome.REJECTED, InjectOutcome.FAILED)) {
            assertTrue(o.name, o.refuses(selfTest = true))
            assertFalse(o.name, o.refuses(selfTest = false))
        }
    }
}
