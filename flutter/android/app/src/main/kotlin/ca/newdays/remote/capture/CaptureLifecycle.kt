// NEWDAYS: the capture lifecycle's decisions (spec PHASE5 s7.1, wave 5.5), without Android types or timers so the JVM
// tests drive it with a fake clock (CaptureLifecycleTest). NewdaysCapture owns one, under its lock, and does the
// Android work (the MirrorCapture, the linger timer) that each answer asks for.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.capture

import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.CaptureMode
import ca.newdays.remote.MirrorCheck

/** Size of a mirror: a new size (rotation, half scale) needs a new virtual display and reader. */
data class MirrorSize(val width: Int, val height: Int, val dpi: Int)

/** What [CaptureLifecycle.start] asks NewdaysCapture to do. */
sealed class StartPlan {
    /** The lingering mirror has this size: resume it (no new display). */
    object Resume : StartPlan()

    /** Create a mirror; [releaseOld]: a mirror of another size exists and must be freed first. */
    data class Create(val releaseOld: Boolean) : StartPlan()

    /** Not the mirror: [mode] is NONE (pos) or MEDIA_PROJECTION (dev, upstream's path). Any mirror is freed. */
    data class Other(val mode: CaptureMode, val releaseOld: Boolean) : StartPlan()
}

class CaptureLifecycle(private val pos: Boolean) {
    /** The mirror failed for the current sessions; cleared only when every session has ended ([sessionsEnded]). */
    var mirrorFailed = false
        private set

    /** Size of the existing mirror (delivering or lingering), null when there is none. */
    var mirror: MirrorSize? = null
        private set

    /** Linger deadline (monotonic ms) after [stop], null while delivering or with no mirror. */
    var releaseAt: Long? = null
        private set

    /** A capture start (MainService.startCapture). [granted]: CAPTURE_VIDEO_OUTPUT is granted. */
    fun start(granted: Boolean, size: MirrorSize): StartPlan {
        releaseAt = null
        val had = mirror != null
        val decided = CapabilityPolicy.capture(pos, granted, mirrorFailed)
        if (decided != CaptureMode.MIRROR) {
            mirror = null
            return StartPlan.Other(decided, releaseOld = had)
        }
        if (mirror == size) return StartPlan.Resume
        mirror = null
        return StartPlan.Create(releaseOld = had)
    }

    /** The mirror of [size] was created and delivers frames. */
    fun created(size: MirrorSize) {
        mirror = size
        releaseAt = null
    }

    /** Creating the mirror failed (SecurityException without the grant, or null): the fallback mode to use now. */
    fun createFailed(granted: Boolean): CaptureMode {
        mirrorFailed = true
        mirror = null
        return CapabilityPolicy.capture(pos, granted, mirrorFailed = true)
    }

    /** First-frame check of the current mirror. True: it failed, free it and restart capture on the fallback. */
    fun checked(check: MirrorCheck): Boolean {
        if (!CapabilityPolicy.mirrorFailsOn(pos, check)) return false
        mirrorFailed = true
        mirror = null
        releaseAt = null
        return true
    }

    /**
     * A capture stop (MainService.stopCapture: the last session ended, a rotation restart or a fallback restart).
     * Returns the linger deadline when a mirror is kept, null when there is nothing to free.
     */
    fun stop(nowMs: Long): Long? {
        if (mirror == null) return null
        val at = nowMs + CapabilityPolicy.CAPTURE_LINGER_MS
        releaseAt = at
        return at
    }

    /** The linger timer fired at [nowMs]: true when the mirror must be freed now (no start came back since). */
    fun releaseDue(nowMs: Long): Boolean {
        val at = releaseAt ?: return false
        if (nowMs < at) return false
        releaseAt = null
        mirror = null
        return true
    }

    /**
     * Every session has ended (Rust stop_capture, before MainService.stopCapture). The next session tries the mirror
     * again. A capture restart for a rotation or a half-scale change does not come here, so a dev session that fell
     * back to MediaProjection stays on it until its sessions end (no retry flapping at each rotation).
     */
    fun sessionsEnded() {
        mirrorFailed = false
    }

    /** The service is destroyed: everything is freed. */
    fun released() {
        mirror = null
        releaseAt = null
    }
}
