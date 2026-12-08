// NEWDAYS: capture abstraction (spec PHASE5 s7.1, wave 5.5).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.capture

import ca.newdays.remote.CaptureMode

/**
 * A source of screen frames for the Rust core. Implementations deliver RGBA_8888 frames to the same
 * FFI.onVideoFrameUpdate path as upstream's MediaProjection ImageReader.
 *
 * Only [MirrorCapture] implements it: upstream's MediaProjection capture (CaptureMode.MEDIA_PROJECTION, dev) stays
 * where it is in MainService, untouched, and runs whenever NewdaysCapture.start returns null
 * (newdays/DEVIATIONS.md, wave 5.5: no stock code is moved).
 */
interface CaptureSource {
    val mode: CaptureMode

    /** Start producing frames of [width] x [height] at [dpi]; false when the source cannot run. */
    fun start(width: Int, height: Int, dpi: Int): Boolean

    /** Stop delivering frames; resources may be kept for a quick restart ([release] frees them). */
    fun stop()

    /** Free every resource. Safe to call more than once. */
    fun release()
}
