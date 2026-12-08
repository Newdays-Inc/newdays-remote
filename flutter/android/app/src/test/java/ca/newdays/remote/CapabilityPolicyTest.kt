// NEWDAYS: JVM unit tests of the capture/input choice (spec PHASE5 s7.1, s14.2 P2/P3; wave 5.5). Every branch.
// Licence: AGPL-3.0.
package ca.newdays.remote

import android.hardware.display.DisplayManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityPolicyTest {
    // ---- capture

    @Test
    fun captureGrantedUsesTheMirrorInBothFlavors() {
        assertEquals(CaptureMode.MIRROR, CapabilityPolicy.capture(pos = true, captureGranted = true, mirrorFailed = false))
        assertEquals(CaptureMode.MIRROR, CapabilityPolicy.capture(pos = false, captureGranted = true, mirrorFailed = false))
    }

    @Test
    fun posWithoutTheGrantCapturesNothingNeverMediaProjection() {
        assertEquals(CaptureMode.NONE, CapabilityPolicy.capture(pos = true, captureGranted = false, mirrorFailed = false))
        assertEquals(CaptureMode.NONE, CapabilityPolicy.capture(pos = true, captureGranted = false, mirrorFailed = true))
    }

    @Test
    fun posWithAFailedMirrorCapturesNothing() {
        assertEquals(CaptureMode.NONE, CapabilityPolicy.capture(pos = true, captureGranted = true, mirrorFailed = true))
    }

    @Test
    fun devWithoutTheGrantOrWithAFailedMirrorFallsBackToMediaProjection() {
        assertEquals(CaptureMode.MEDIA_PROJECTION, CapabilityPolicy.capture(pos = false, captureGranted = false, mirrorFailed = false))
        assertEquals(CaptureMode.MEDIA_PROJECTION, CapabilityPolicy.capture(pos = false, captureGranted = true, mirrorFailed = true))
        assertEquals(CaptureMode.MEDIA_PROJECTION, CapabilityPolicy.capture(pos = false, captureGranted = false, mirrorFailed = true))
    }

    @Test
    fun posNeverChoosesMediaProjection() {
        for (granted in listOf(true, false)) for (failed in listOf(true, false)) {
            assertTrue(CapabilityPolicy.capture(pos = true, captureGranted = granted, mirrorFailed = failed) != CaptureMode.MEDIA_PROJECTION)
        }
    }

    // ---- first-frame check

    @Test
    fun aNonBlackFrameKeepsTheMirror() {
        assertFalse(CapabilityPolicy.mirrorFailsOn(pos = true, check = MirrorCheck.NON_BLACK))
        assertFalse(CapabilityPolicy.mirrorFailsOn(pos = false, check = MirrorCheck.NON_BLACK))
    }

    @Test
    fun aFailedDisplayAlwaysFails() {
        assertTrue(CapabilityPolicy.mirrorFailsOn(pos = true, check = MirrorCheck.FAILED))
        assertTrue(CapabilityPolicy.mirrorFailsOn(pos = false, check = MirrorCheck.FAILED))
    }

    @Test
    fun blackOrNoFrameFailsInDevOnly() {
        assertTrue(CapabilityPolicy.mirrorFailsOn(pos = false, check = MirrorCheck.BLACK))
        assertTrue(CapabilityPolicy.mirrorFailsOn(pos = false, check = MirrorCheck.NO_FRAME))
        // pos has no picture to fall back to: a dark or off screen keeps the mirror (it lights up when the screen does).
        assertFalse(CapabilityPolicy.mirrorFailsOn(pos = true, check = MirrorCheck.BLACK))
        assertFalse(CapabilityPolicy.mirrorFailsOn(pos = true, check = MirrorCheck.NO_FRAME))
    }

    // ---- input

    @Test
    fun injectGrantedInjectsInBothFlavors() {
        for (pos in listOf(true, false)) for (a11y in listOf(true, false)) {
            assertEquals(InputMode.INJECT, CapabilityPolicy.input(pos, injectGranted = true, injectFailed = false, accessibilityConnected = a11y))
        }
    }

    @Test
    fun posWithoutInjectHasNoInputEvenWithAccessibility() {
        assertEquals(InputMode.NONE, CapabilityPolicy.input(pos = true, injectGranted = false, injectFailed = false, accessibilityConnected = false))
        assertEquals(InputMode.NONE, CapabilityPolicy.input(pos = true, injectGranted = false, injectFailed = false, accessibilityConnected = true))
        assertEquals(InputMode.NONE, CapabilityPolicy.input(pos = true, injectGranted = true, injectFailed = true, accessibilityConnected = true))
    }

    @Test
    fun devFallsBackToAccessibilityWhenConnected() {
        assertEquals(InputMode.ACCESSIBILITY, CapabilityPolicy.input(pos = false, injectGranted = false, injectFailed = false, accessibilityConnected = true))
        assertEquals(InputMode.ACCESSIBILITY, CapabilityPolicy.input(pos = false, injectGranted = true, injectFailed = true, accessibilityConnected = true))
    }

    @Test
    fun devWithoutInjectOrAccessibilityHasNoInput() {
        assertEquals(InputMode.NONE, CapabilityPolicy.input(pos = false, injectGranted = false, injectFailed = false, accessibilityConnected = false))
        assertEquals(InputMode.NONE, CapabilityPolicy.input(pos = false, injectGranted = true, injectFailed = true, accessibilityConnected = false))
    }

    @Test
    fun posNeverChoosesAccessibility() {
        for (g in listOf(true, false)) for (f in listOf(true, false)) for (a in listOf(true, false)) {
            assertTrue(CapabilityPolicy.input(pos = true, injectGranted = g, injectFailed = f, accessibilityConnected = a) != InputMode.ACCESSIBILITY)
        }
    }

    // ---- capture scale

    @Test
    fun posNeverHalvesTheCaptureDevFollowsRust() {
        // pos: capture and input stay at scale 1, so the supporter's coordinates are screen pixels (device test).
        assertFalse(CapabilityPolicy.halfScale(pos = true, requested = true))
        assertFalse(CapabilityPolicy.halfScale(pos = true, requested = false))
        assertTrue(CapabilityPolicy.halfScale(pos = false, requested = true))
        assertFalse(CapabilityPolicy.halfScale(pos = false, requested = false))
    }

    // ---- constants

    @Test
    fun mirrorFlagsAreAutoMirrorAndPublicWithoutSecure() {
        // The real DisplayManager constants (compile-time constants, inlined), and their public API values.
        assertEquals(DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC, CapabilityPolicy.MIRROR_FLAGS)
        assertEquals(16 or 1, CapabilityPolicy.MIRROR_FLAGS)
        // Provisional until open question 7 (s7.1, row 27): FLAG_SECURE windows must not be mirrored.
        assertEquals(0, CapabilityPolicy.MIRROR_FLAGS and DisplayManager.VIRTUAL_DISPLAY_FLAG_SECURE)
    }

    @Test
    fun timingAndPermissionsMatchTheSpec() {
        assertEquals(3_000L, CapabilityPolicy.MIRROR_CHECK_MS)
        assertEquals(30_000L, CapabilityPolicy.CAPTURE_LINGER_MS)
        assertEquals("android.permission.CAPTURE_VIDEO_OUTPUT", CapabilityPolicy.PERMISSION_CAPTURE)
        assertEquals("android.permission.INJECT_EVENTS", CapabilityPolicy.PERMISSION_INJECT)
    }

    @Test
    fun wireNamesMatchTheChecklist() {
        // Checklist rows 18/19 (captureMode=mirror, inputMode=inject) and getStatus (spec s5.3).
        assertEquals("mirror", CaptureMode.MIRROR.wire)
        assertEquals("media_projection", CaptureMode.MEDIA_PROJECTION.wire)
        assertEquals("none", CaptureMode.NONE.wire)
        assertEquals("inject", InputMode.INJECT.wire)
        assertEquals("accessibility", InputMode.ACCESSIBILITY.wire)
        assertEquals("none", InputMode.NONE.wire)
    }

    // ---- overlay (wave 5.4, spec s6.2)

    @Test
    fun overlayDevPrefersTheTrustedAccessibilityOverlay() {
        assertEquals(OverlayMode.ACCESSIBILITY, CapabilityPolicy.overlay(pos = false, accessibilityConnected = true, canDrawOverlays = true))
        assertEquals(OverlayMode.ACCESSIBILITY, CapabilityPolicy.overlay(pos = false, accessibilityConnected = true, canDrawOverlays = false))
    }

    @Test
    fun overlayElseTheApplicationOverlayWhenAllowed() {
        assertEquals(OverlayMode.APPLICATION, CapabilityPolicy.overlay(pos = false, accessibilityConnected = false, canDrawOverlays = true))
        assertEquals(OverlayMode.APPLICATION, CapabilityPolicy.overlay(pos = true, accessibilityConnected = false, canDrawOverlays = true))
    }

    @Test
    fun overlayPosNeverUsesAccessibility() {
        // pos has no accessibility service (P3); even if one reported connected, pos stays on the application overlay.
        assertEquals(OverlayMode.APPLICATION, CapabilityPolicy.overlay(pos = true, accessibilityConnected = true, canDrawOverlays = true))
        assertEquals(OverlayMode.NONE, CapabilityPolicy.overlay(pos = true, accessibilityConnected = true, canDrawOverlays = false))
    }

    @Test
    fun overlayNoneWithoutAnyGrant() {
        assertEquals(OverlayMode.NONE, CapabilityPolicy.overlay(pos = false, accessibilityConnected = false, canDrawOverlays = false))
        assertEquals(OverlayMode.NONE, CapabilityPolicy.overlay(pos = true, accessibilityConnected = false, canDrawOverlays = false))
    }

    @Test
    fun applicationOverlayOpacityLetsTouchesThroughOnAndroid12() {
        // s2.6: an untrusted overlay lets touches pass only at a combined opacity <= 0.8.
        assertEquals(0.8f, CapabilityPolicy.APP_OVERLAY_ALPHA, 0f)
        assertEquals("accessibility_overlay", OverlayMode.ACCESSIBILITY.wire)
        assertEquals("app_overlay", OverlayMode.APPLICATION.wire)
        assertEquals("none", OverlayMode.NONE.wire)
    }
}
