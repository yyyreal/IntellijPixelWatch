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
}
