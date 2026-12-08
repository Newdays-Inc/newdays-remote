// NEWDAYS: JVM unit tests of the capture lifecycle (spec PHASE5 s7.1, wave 5.5): decision, reuse, linger, failure,
// rotation, end of the sessions. A fake clock (plain longs). Licence: AGPL-3.0.
package ca.newdays.remote.capture

import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.CaptureMode
import ca.newdays.remote.MirrorCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureLifecycleTest {
    private val landscape = MirrorSize(1920, 1080, 240)
    private val portrait = MirrorSize(1080, 1920, 240)
    private val linger = CapabilityPolicy.CAPTURE_LINGER_MS

    /** A pos or dev lifecycle with a delivering mirror (first session, granted). */
    private fun running(pos: Boolean): CaptureLifecycle {
        val l = CaptureLifecycle(pos)
        assertEquals(StartPlan.Create(releaseOld = false), l.start(granted = true, size = landscape))
        l.created(landscape)
        return l
    }

    @Test
    fun firstSessionCreatesTheMirror() {
        val l = running(pos = true)
        assertEquals(landscape, l.mirror)
        assertNull(l.releaseAt)
        assertFalse(l.mirrorFailed)
    }

    @Test
    fun withoutTheGrantPosCapturesNothingAndDevTakesMediaProjection() {
        assertEquals(StartPlan.Other(CaptureMode.NONE, releaseOld = false), CaptureLifecycle(true).start(false, landscape))
        assertEquals(StartPlan.Other(CaptureMode.MEDIA_PROJECTION, releaseOld = false), CaptureLifecycle(false).start(false, landscape))
    }

    @Test
    fun stopLingersAndAReconnectWithinTheLingerResumes() {
        val l = running(pos = true)
        assertEquals(1_000L + linger, l.stop(nowMs = 1_000L))
        assertEquals(landscape, l.mirror)
        // Reconnect before the deadline: the same mirror, resumed (no new display).
        assertEquals(StartPlan.Resume, l.start(granted = true, size = landscape))
        assertNull(l.releaseAt)
        // The timer that was scheduled fires later: nothing to free.
        assertFalse(l.releaseDue(nowMs = 1_000L + linger))
        assertEquals(landscape, l.mirror)
    }

    @Test
    fun theMirrorIsFreedOnlyWhenTheLingerHasPassed() {
        val l = running(pos = false)
        l.stop(nowMs = 0L)
        assertFalse(l.releaseDue(nowMs = linger - 1))
        assertTrue(l.releaseDue(nowMs = linger))
        assertNull(l.mirror)
        assertFalse(l.releaseDue(nowMs = linger + 1)) // once
        // The next session creates a new mirror.
        assertEquals(StartPlan.Create(releaseOld = false), l.start(granted = true, size = landscape))
    }

    @Test
    fun stopWithoutAMirrorHasNothingToFree() {
        val l = CaptureLifecycle(true)
        l.start(granted = false, size = landscape)
        assertNull(l.stop(nowMs = 0L))
    }

    @Test
    fun aRotationRestartCreatesANewMirrorAtTheNewSize() {
        val l = running(pos = true)
        l.stop(nowMs = 0L) // upstream's updateScreenInfo: stopCapture, then startCapture at the new size
        assertEquals(StartPlan.Create(releaseOld = true), l.start(granted = true, size = portrait))
        l.created(portrait)
        assertEquals(portrait, l.mirror)
    }

    @Test
    fun aFailedCreateFallsBackPosToNoneAndDevToMediaProjection() {
        val pos = CaptureLifecycle(true)
        pos.start(granted = true, size = landscape)
        assertEquals(CaptureMode.NONE, pos.createFailed(granted = true))
        assertTrue(pos.mirrorFailed)
        val dev = CaptureLifecycle(false)
        dev.start(granted = true, size = landscape)
        assertEquals(CaptureMode.MEDIA_PROJECTION, dev.createFailed(granted = true))
    }

    @Test
    fun aBlackMirrorFallsBackInDevAndStaysThereUntilTheSessionsEnd() {
        val l = running(pos = false)
        assertTrue(l.checked(MirrorCheck.BLACK))
        assertNull(l.mirror)
        // The fallback restart (stopCapture, startCapture) takes MediaProjection.
        assertNull(l.stop(nowMs = 0L))
        assertEquals(StartPlan.Other(CaptureMode.MEDIA_PROJECTION, releaseOld = false), l.start(true, landscape))
        // A rotation restart does not retry the mirror (no flapping between the two paths).
        l.stop(nowMs = 10L)
        assertEquals(StartPlan.Other(CaptureMode.MEDIA_PROJECTION, releaseOld = false), l.start(true, portrait))
        // Every session ended: the next session tries the mirror again.
        l.sessionsEnded()
        assertFalse(l.mirrorFailed)
        assertEquals(StartPlan.Create(releaseOld = false), l.start(true, landscape))
    }

    @Test
    fun posKeepsABlackOrSilentMirror() {
        val l = running(pos = true)
        assertFalse(l.checked(MirrorCheck.BLACK))
        assertFalse(l.checked(MirrorCheck.NO_FRAME))
        assertEquals(landscape, l.mirror)
        assertFalse(l.mirrorFailed)
    }

    @Test
    fun aNonBlackMirrorIsKeptInBothFlavors() {
        for (pos in listOf(true, false)) {
            val l = running(pos)
            assertFalse(l.checked(MirrorCheck.NON_BLACK))
            assertEquals(landscape, l.mirror)
        }
    }

    @Test
    fun aMirrorThatFailsInPosLeavesNoneUntilTheSessionsEnd() {
        val l = running(pos = true)
        assertTrue(l.checked(MirrorCheck.FAILED))
        assertEquals(StartPlan.Other(CaptureMode.NONE, releaseOld = false), l.start(true, landscape))
        l.sessionsEnded()
        assertEquals(StartPlan.Create(releaseOld = false), l.start(true, landscape))
    }

    @Test
    fun losingTheGrantWhileAMirrorLingersFreesIt() {
        val l = running(pos = false)
        l.stop(nowMs = 0L)
        assertEquals(StartPlan.Other(CaptureMode.MEDIA_PROJECTION, releaseOld = true), l.start(granted = false, size = landscape))
        assertNull(l.mirror)
    }

    @Test
    fun releaseForgetsEverything() {
        val l = running(pos = true)
        l.stop(nowMs = 0L)
        l.released()
        assertNull(l.mirror)
        assertNull(l.releaseAt)
        assertFalse(l.releaseDue(nowMs = linger))
    }
}
