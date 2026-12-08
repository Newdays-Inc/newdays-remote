// NEWDAYS: which capture and input path a session uses (spec PHASE5 s7.1, s14.2 P2/P3; wave 5.5). Pure Kotlin (only
// Android compile-time constants, which the compiler inlines), unit-tested on the JVM (CapabilityPolicyTest). The Android glue (permission checks, the mirror,
// the injector) is in ca.newdays.remote.capture and ca.newdays.remote.input.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote

import android.hardware.display.DisplayManager

/** Capture path of a session; [wire] is the name reported in logs and by getStatus (spec s5.3, wave 5.3). */
enum class CaptureMode(val wire: String) {
    /** DisplayManager mirror (SUNMI CAPTURE_VIDEO_OUTPUT): no consent, no MediaProjection. */
    MIRROR("mirror"),

    /** Upstream's MediaProjection path, unchanged (dev only; it needs the consent the stock UI asks for). */
    MEDIA_PROJECTION("media_projection"),

    /** No capture: the supporter sees no picture (pos without the grant; never a consent dialog). */
    NONE("none"),
}

/** Input path of a session. */
enum class InputMode(val wire: String) {
    /** Injected MotionEvents/KeyEvents (SUNMI INJECT_EVENTS), untargeted through InputManager.injectInputEvent. */
    INJECT("inject"),

    /** Upstream's accessibility InputService, unchanged (dev only; pos removes the service). */
    ACCESSIBILITY("accessibility"),

    /** No input. */
    NONE("none"),
}

/** The supporter overlay window of a session (spec s6.2, wave 5.4); [wire] is getStatus' `overlay` value (s4.5). */
enum class OverlayMode(val wire: String) {
    /** TYPE_ACCESSIBILITY_OVERLAY through upstream's accessibility service (dev only): trusted, full opacity. */
    ACCESSIBILITY("accessibility_overlay"),

    /** TYPE_APPLICATION_OVERLAY ("display over other apps"; SUNMI Alert Window in pos) at [CapabilityPolicy.APP_OVERLAY_ALPHA]. */
    APPLICATION("app_overlay"),

    /** No overlay window: the session works without cursor, ping and ink. */
    NONE("none"),
}

/** Result of the mirror's first-frame check ([CapabilityPolicy.MIRROR_CHECK_MS] after it started). */
enum class MirrorCheck {
    /** A frame with picture content arrived. */
    NON_BLACK,

    /** Frames arrived, all black (screen off, a black screen, or a mirror that shows nothing). */
    BLACK,

    /** No frame at all. */
    NO_FRAME,

    /** The virtual display could not be created (SecurityException without the grant, or null). */
    FAILED,
}

object CapabilityPolicy {
    const val PERMISSION_CAPTURE = "android.permission.CAPTURE_VIDEO_OUTPUT"
    const val PERMISSION_INJECT = "android.permission.INJECT_EVENTS"

    /**
     * The mirror's virtual display flags, in this one place (s7.1): AUTO_MIRROR | PUBLIC are fixed (the probe's
     * method A, passed on the D3 Pro 2026-12-07). VIRTUAL_DISPLAY_FLAG_SECURE is deliberately NOT set, although the
     * SUNMI profile also grants CAPTURE_SECURE_VIDEO_OUTPUT: without it, windows marked FLAG_SECURE (a payment or PIN
     * screen) are not mirrored, the privacy-preserving default. **Provisional until open question 7** (spec s13);
     * checklist row 27 verifies it on the device. Changing it means changing this constant and its test.
     */
    const val MIRROR_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC

    /**
     * Whether MainService may halve the capture size when Rust asks for it ("half_scale", software encoding). pos never
     * does: capture and input stay at the real screen size, scale 1. Halving changes the coordinate space in the middle
     * of a session (scale 1 -> 2 after the first frames), and on the D3 Pro the supporter's client kept the first,
     * full-size display rect: it sent 1920x1080 coordinates that injection then multiplied by 2, so every click landed
     * at the bottom-right corner (clamped) or on the status bar (wave 5.5 device test). At scale 1 the client's
     * coordinates are screen pixels, whatever rect it holds. dev keeps upstream's behaviour.
     */
    fun halfScale(pos: Boolean, requested: Boolean): Boolean = requested && !pos

    /** s7.1: no non-black frame within 3 s counts as a mirror failure (dev falls back; see [mirrorFailsOn]). */
    const val MIRROR_CHECK_MS = 3_000L

    /** s7.1: capture stops 30 s after the last session ends (a reconnect within that time reuses the mirror). */
    const val CAPTURE_LINGER_MS = 30_000L

    /**
     * Capture for a session. [captureGranted]: CAPTURE_VIDEO_OUTPUT is granted (checkSelfPermission). [mirrorFailed]:
     * the mirror already failed for the current sessions ([mirrorFailsOn]).
     *  - granted and not failed: MIRROR, in both flavors;
     *  - otherwise pos: NONE (never the MediaProjection consent, P2);
     *  - otherwise dev: MEDIA_PROJECTION (upstream's path, as stock).
     */
    fun capture(pos: Boolean, captureGranted: Boolean, mirrorFailed: Boolean): CaptureMode = when {
        captureGranted && !mirrorFailed -> CaptureMode.MIRROR
        pos -> CaptureMode.NONE
        else -> CaptureMode.MEDIA_PROJECTION
    }

    /**
     * Whether the mirror counts as failed after its first-frame check, so the session falls back ([capture] with
     * mirrorFailed = true). FAILED always does. BLACK and NO_FRAME fail only in dev, which has a real fallback
     * (MediaProjection); pos would fall back to NONE, which shows nothing either, while a black or silent mirror may
     * simply be an off or dark screen that lights up a moment later (newdays/DEVIATIONS.md, wave 5.5).
     */
    fun mirrorFailsOn(pos: Boolean, check: MirrorCheck): Boolean = when (check) {
        MirrorCheck.NON_BLACK -> false
        MirrorCheck.FAILED -> true
        MirrorCheck.BLACK, MirrorCheck.NO_FRAME -> !pos
    }

    /**
     * Opacity of the TYPE_APPLICATION_OVERLAY window (s6.2, s2.6): Android 12+ lets a touch pass through an untrusted
     * overlay only when the combined opacity of the app's overlays at that point is at most 0.8 (else the touch is
     * blocked: "Untrusted touch due to occlusion"). The accessibility overlay is trusted and stays at full opacity.
     */
    const val APP_OVERLAY_ALPHA = 0.8f

    /**
     * The overlay window of a session (s6.2). [accessibilityConnected]: upstream's InputService is bound (dev only);
     * [canDrawOverlays]: "display over other apps" is granted (SUNMI Alert Window in pos; appops in dev).
     *  - dev with the accessibility service: ACCESSIBILITY (trusted, full opacity);
     *  - otherwise, when overlays are allowed: APPLICATION (alpha [APP_OVERLAY_ALPHA]); pos always lands here, it never
     *    has an accessibility service (P3) and never asks for the overlay permission (P6);
     *  - otherwise NONE.
     */
    fun overlay(pos: Boolean, accessibilityConnected: Boolean, canDrawOverlays: Boolean): OverlayMode = when {
        !pos && accessibilityConnected -> OverlayMode.ACCESSIBILITY
        canDrawOverlays -> OverlayMode.APPLICATION
        else -> OverlayMode.NONE
    }

    /**
     * Input for a session. [injectGranted]: INJECT_EVENTS is granted. [injectFailed]: the self-test injection (or a
     * later injection) was refused. [accessibilityConnected]: upstream's InputService is bound (dev only).
     *  - granted and not failed: INJECT, in both flavors;
     *  - otherwise pos: NONE (pos has no accessibility service and never opens its settings, P3);
     *  - otherwise dev: ACCESSIBILITY when connected, else NONE (both mean: upstream's path handles the event).
     */
    fun input(pos: Boolean, injectGranted: Boolean, injectFailed: Boolean, accessibilityConnected: Boolean): InputMode =
        when {
            injectGranted && !injectFailed -> InputMode.INJECT
            pos -> InputMode.NONE
            accessibilityConnected -> InputMode.ACCESSIBILITY
            else -> InputMode.NONE
        }
}
