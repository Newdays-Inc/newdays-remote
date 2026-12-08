// NEWDAYS: "does this frame show anything?" for the mirror's first-frame check (spec PHASE5 s7.1). Pure Kotlin
// (java.nio only), unit-tested on the JVM. Same rule as the probe that passed on the D3 Pro (PixelStats): a pixel is
// non-black when r+g+b > 30, a frame is non-black when at least 1% of the sampled pixels are.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.capture

import java.nio.ByteBuffer

object FrameCheck {
    const val PIXEL_THRESHOLD = 30
    const val GRID = 16

    /** True when an RGBA_8888 pixel (bytes r, g, b, a) counts as non-black. */
    fun isNonBlack(r: Int, g: Int, b: Int): Boolean = r + g + b > PIXEL_THRESHOLD

    /**
     * Samples a [GRID] x [GRID] grid of the RGBA_8888 image in [buffer] (one ImageReader plane: [rowStride] bytes per
     * row, [pixelStride] bytes per pixel) with absolute reads, so the buffer's position is left as it was. Samples
     * outside the buffer are skipped; an empty or malformed frame is black.
     */
    fun looksNonBlack(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Boolean {
        if (width <= 0 || height <= 0 || pixelStride < 3 || rowStride < width * pixelStride) return false
        val limit = buffer.limit()
        var samples = 0
        var nonBlack = 0
        for (gy in 0 until GRID) {
            val y = (gy.toLong() * (height - 1) / (GRID - 1)).toInt()
            for (gx in 0 until GRID) {
                val x = (gx.toLong() * (width - 1) / (GRID - 1)).toInt()
                val i = y.toLong() * rowStride + x.toLong() * pixelStride
                if (i < 0 || i + 2 >= limit) continue
                val at = i.toInt()
                samples++
                val r = buffer.get(at).toInt() and 0xff
                val g = buffer.get(at + 1).toInt() and 0xff
                val b = buffer.get(at + 2).toInt() and 0xff
                if (isNonBlack(r, g, b)) nonBlack++
            }
        }
        // At least 1% of the samples (nonBlack / samples >= 0.01).
        return samples > 0 && nonBlack * 100 >= samples
    }
}
