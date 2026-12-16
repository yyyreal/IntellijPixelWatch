package com.yyyreal.visiondebug

import com.yyyreal.visiondebug.model.*
import com.yyyreal.visiondebug.render.StatsCalculator
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class StatsCalculatorTest {

    @Test
    fun `computes min, max, mean, std, non-finite counts, and 256-bin histogram`() {
        val bb = ByteBuffer.allocate(6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putFloat(10f)
        bb.putFloat(20f)
        bb.putFloat(30f)
        bb.putFloat(40f)
        bb.putFloat(Float.NaN)
        bb.putFloat(Float.POSITIVE_INFINITY)

        val data = TensorData("f", SourceKind.NUMPY, DType.FLOAT32, intArrayOf(2, 3), rawBytes = bb.array())
        val stats = StatsCalculator.compute(data, RenderOptions())

        assertEquals(10.0, stats.min, 1e-6)
        assertEquals(40.0, stats.max, 1e-6)
        assertEquals(25.0, stats.mean, 1e-6)
        assertEquals(kotlin.math.sqrt(125.0), stats.std, 1e-5)
        assertEquals(4L, stats.validCount)
        assertEquals(1L, stats.nanCount)
        assertEquals(1L, stats.infCount)
        assertTrue(stats.hasNonFinite)
        assertEquals(256, stats.histogram.size)
        assertEquals(4, stats.histogram.sum())
    }

    @Test
    fun `computes exact fast single-pass stats for UINT8 and INT8`() {
        val u8 = byteArrayOf(10, 20, 30, 40, 200.toByte(), 250.toByte())
        val dataU8 = TensorData("img", SourceKind.OPENCV_MAT, DType.UINT8, intArrayOf(1, 2, 3), rawBytes = u8)
        val stU8 = StatsCalculator.compute(dataU8, RenderOptions(dimLayout = DimLayout.HWC))
        assertEquals(10.0, stU8.min, 1e-9)
        assertEquals(250.0, stU8.max, 1e-9)
        val expectedMean = (10 + 20 + 30 + 40 + 200 + 250) / 6.0
        assertEquals(expectedMean, stU8.mean, 1e-6)
        assertEquals(6L, stU8.validCount)
        assertEquals(6, stU8.histogram.sum())

        // Single channel (Ch 2 -> 30, 250)
        val stCh2 = StatsCalculator.compute(dataU8, RenderOptions(dimLayout = DimLayout.HWC, selectedChannel = 2))
        assertEquals(30.0, stCh2.min, 1e-9)
        assertEquals(250.0, stCh2.max, 1e-9)
        assertEquals(140.0, stCh2.mean, 1e-6)
        assertEquals(110.0, stCh2.std, 1e-6)
        assertEquals(2L, stCh2.validCount)

        // Signed INT8
        val i8 = byteArrayOf((-100).toByte(), 0, 100)
        val dataI8 = TensorData("s", SourceKind.NUMPY, DType.INT8, intArrayOf(1, 3), rawBytes = i8)
        val stI8 = StatsCalculator.compute(dataI8, RenderOptions())
        assertEquals(-100.0, stI8.min, 1e-9)
        assertEquals(100.0, stI8.max, 1e-9)
        assertEquals(0.0, stI8.mean, 1e-6)
        assertEquals(3L, stI8.validCount)
    }
}
