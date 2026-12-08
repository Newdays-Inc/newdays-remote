// NEWDAYS: JVM unit tests of the input lifecycle (spec PHASE5 s7.1, wave 5.5): decision, self-test, refusal, session
// ends. Licence: AGPL-3.0.
package ca.newdays.remote.input

import ca.newdays.remote.InputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputLifecycleTest {
    @Test
    fun theFirstEventDecidesAndQueuesTheSelfTestOnce() {
        val l = InputLifecycle(pos = true)
        assertEquals(InputDecision(InputMode.INJECT, selfTest = true), l.decide(granted = true, accessibilityConnected = false))
        assertEquals(InputDecision(InputMode.INJECT, selfTest = false), l.decide(granted = true, accessibilityConnected = false))
        assertTrue(l.sinkUsed)
    }

    @Test
    fun aRefusalSwitchesPosToNoneAndDevToAccessibility() {
        val pos = InputLifecycle(pos = true)
        pos.decide(true, true)
        pos.refused()
        assertEquals(InputDecision(InputMode.NONE, selfTest = false), pos.decide(true, true))
        val dev = InputLifecycle(pos = false)
        dev.decide(true, true)
        dev.refused()
        assertEquals(InputDecision(InputMode.ACCESSIBILITY, selfTest = false), dev.decide(true, true))
    }

    @Test
    fun withoutTheGrantNoSinkIsUsed() {
        val l = InputLifecycle(pos = true)
        assertEquals(InputDecision(InputMode.NONE, selfTest = false), l.decide(granted = false, accessibilityConnected = false))
        assertFalse(l.sinkUsed)
        assertFalse(l.sessionEnded())
        assertFalse(l.allSessionsEnded())
    }

    @Test
    fun oneSessionEndingReleasesHeldInputButKeepsTheDecision() {
        val l = InputLifecycle(pos = true)
        l.decide(true, false)
        // Another session may still be connected: release what is held, keep injecting.
        assertTrue(l.sessionEnded())
        assertEquals(InputMode.INJECT, l.decided)
        assertEquals(InputDecision(InputMode.INJECT, selfTest = false), l.decide(true, false))
    }

    @Test
    fun allSessionsEndingReleasesAndDecidesAgainNextTime() {
        val l = InputLifecycle(pos = true)
        l.decide(true, false)
        l.refused()
        assertTrue(l.injectFailed)
        // The sink was used (and refused): it is still released, then everything is forgotten.
        assertTrue(l.allSessionsEnded())
        assertNull(l.decided)
        assertFalse(l.injectFailed)
        assertEquals(InputDecision(InputMode.INJECT, selfTest = true), l.decide(true, false))
    }
}
