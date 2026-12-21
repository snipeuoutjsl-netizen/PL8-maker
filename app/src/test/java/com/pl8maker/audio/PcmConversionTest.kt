package com.pl8maker.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmConversionTest {
    private fun bytes(vararg b: Int): ByteBuffer =
        ByteBuffer.wrap(ByteArray(b.size) { b[it].toByte() }).order(ByteOrder.LITTLE_ENDIAN)

    @Test
    fun sixteenBit() {
        val out = FloatArray(3)
        // 16384 (0.5), -32768 (-1.0), 0
        SampleDecoder.readPcm(bytes(0x00, 0x40, 0x00, 0x80, 0, 0), 2, out, 0, 3)
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(-1f, out[1], 1e-6f)
        assertEquals(0f, out[2], 1e-6f)
    }

    @Test
    fun twentyFourBitPacked() {
        val out = FloatArray(2)
        // 0x400000 (0.5), 0xC00000 (-0.5)
        SampleDecoder.readPcm(bytes(0, 0, 0x40, 0, 0, 0xC0), 21, out, 0, 2)
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(-0.5f, out[1], 1e-6f)
    }

    @Test
    fun floatAndEightBit() {
        val fb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.25f).putFloat(-0.75f)
        fb.flip()
        val out = FloatArray(2)
        SampleDecoder.readPcm(fb, 4, out, 0, 2)
        assertEquals(0.25f, out[0], 1e-6f)
        assertEquals(-0.75f, out[1], 1e-6f)

        val out8 = FloatArray(2)
        SampleDecoder.readPcm(bytes(192, 64), 3, out8, 0, 2)
        assertEquals(0.5f, out8[0], 1e-6f)
        assertEquals(-0.5f, out8[1], 1e-6f)
    }

    @Test
    fun honoursBufferPositionAndOutputOffset() {
        val buf = bytes(0x11, 0x22, 0x00, 0x40)
        buf.position(2)
        val out = FloatArray(3)
        SampleDecoder.readPcm(buf, 2, out, 2, 1)
        assertEquals(0.5f, out[2], 1e-6f)
    }
}
