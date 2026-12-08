// NEWDAYS: JVM unit tests of the mirror's first-frame check (spec PHASE5 s7.1). Licence: AGPL-3.0.
package ca.newdays.remote.capture

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCheckTest {
    private fun frame(w: Int, h: Int, rowStride: Int = w * 4, fill: (Int, Int) -> Int = { _, _ -> 0 }): ByteBuffer {
        val b = ByteBuffer.allocate(rowStride * h)
        for (y in 0 until h) for (x in 0 until w) {
            val rgb = fill(x, y)
            val i = y * rowStride + x * 4
            b.put(i, (rgb shr 16).toByte())
            b.put(i + 1, (rgb shr 8).toByte())
            b.put(i + 2, rgb.toByte())
            b.put(i + 3, 0xff.toByte())
        }
        return b
    }

    @Test
    fun allBlackIsBlack() {
        assertFalse(FrameCheck.looksNonBlack(frame(64, 48), 64, 48, 64 * 4, 4))
    }

    @Test
    fun nearBlackNoiseIsBlack() {
        // r+g+b = 30 is not above the threshold.
        assertFalse(FrameCheck.looksNonBlack(frame(64, 48) { _, _ -> 0x0a0a0a }, 64, 48, 64 * 4, 4))
    }

    @Test
    fun aBrightScreenIsNonBlack() {
        assertTrue(FrameCheck.looksNonBlack(frame(64, 48) { _, _ -> 0xFFFBF6 }, 64, 48, 64 * 4, 4))
    }

    @Test
    fun aSmallBrightAreaCounts() {
        // Top-left quarter bright: far more than 1% of the 256 samples.
        assertTrue(FrameCheck.looksNonBlack(frame(64, 48) { x, y -> if (x < 16 && y < 12) 0xffffff else 0 }, 64, 48, 64 * 4, 4))
    }

    @Test
    fun rowPaddingIsRespected() {
        // Bright content, padded rows (rowStride > width * 4): still read at the right offsets.
        val buf = frame(60, 40, rowStride = 256) { _, _ -> 0x204060 }
        assertTrue(FrameCheck.looksNonBlack(buf, 60, 40, 256, 4))
    }

    @Test
    fun theBufferPositionIsUntouched() {
        val buf = frame(32, 32) { _, _ -> 0xffffff }
        buf.position(7)
        FrameCheck.looksNonBlack(buf, 32, 32, 32 * 4, 4)
        assertEquals(7, buf.position())
    }

    @Test
    fun malformedFramesAreBlack() {
        val buf = frame(16, 16) { _, _ -> 0xffffff }
        assertFalse(FrameCheck.looksNonBlack(buf, 0, 16, 64, 4))
        assertFalse(FrameCheck.looksNonBlack(buf, 16, 0, 64, 4))
        assertFalse(FrameCheck.looksNonBlack(buf, 16, 16, 32, 4)) // rowStride smaller than a row
        assertFalse(FrameCheck.looksNonBlack(buf, 16, 16, 64, 2)) // not RGBA
        assertFalse(FrameCheck.looksNonBlack(ByteBuffer.allocate(0), 16, 16, 64, 4))
    }

    @Test
    fun aShortBufferOnlyUsesTheSamplesInside() {
        // Only the first rows exist and they are bright: the samples that exist decide.
        val full = frame(16, 16) { _, _ -> 0xffffff }
        val short = ByteBuffer.wrap(full.array(), 0, 64 * 4)
        assertTrue(FrameCheck.looksNonBlack(short.slice(), 16, 16, 64, 4))
    }
}
