package com.yyyreal.visiondebug

import com.yyyreal.visiondebug.model.*
import com.yyyreal.visiondebug.render.TensorDecoder
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.Deflater

class TensorDecoderTest {

    @Test
    fun `decodes IEEE 754 float16 normal, subnormal, zero, inf, and NaN`() {
        assertEquals(0.0f, TensorDecoder.halfToFloat(0x0000))
        assertEquals(-0.0f, TensorDecoder.halfToFloat(0x8000))
        assertEquals(1.0f, TensorDecoder.halfToFloat(0x3C00), 1e-6f)
        assertEquals(-2.0f, TensorDecoder.halfToFloat(0xC000), 1e-6f)
        assertEquals(65504.0f, TensorDecoder.halfToFloat(0x7BFF), 1e-2f)
        assertEquals(0.5f, TensorDecoder.halfToFloat(0x3800), 1e-6f)
        // Smallest positive subnormal = 2^-24 ~= 5.9604645e-8
        assertEquals(5.9604645e-8f, TensorDecoder.halfToFloat(0x0001), 1e-11f)
        assertTrue(TensorDecoder.halfToFloat(0x7C00).isInfinite() && TensorDecoder.halfToFloat(0x7C00) > 0)
        assertTrue(TensorDecoder.halfToFloat(0xFC00).isInfinite() && TensorDecoder.halfToFloat(0xFC00) < 0)
        assertTrue(TensorDecoder.halfToFloat(0x7E00).isNaN())
    }

    @Test
    fun `decodes OpenCV CV_MAT flags for depth and channels`() {
        // CV_8UC3: depth=0, cn=3 => flags = 0 + ((3-1) << 3) = 16
        val (d1, c1) = TensorDecoder.parseOpenCvFlags(0x42FF0000 or 16)
        assertEquals(DType.UINT8, d1)
        assertEquals(3, c1)

        // CV_16UC1: depth=2, cn=1 => flags = 2
        val (d2, c2) = TensorDecoder.parseOpenCvFlags(0x42FF0000 or 2)
        assertEquals(DType.UINT16, d2)
        assertEquals(1, c2)

        // CV_32FC4: depth=5, cn=4 => flags = 5 + (3 << 3) = 29
        val (d3, c3) = TensorDecoder.parseOpenCvFlags(0x42FF0000 or 29)
        assertEquals(DType.FLOAT32, d3)
        assertEquals(4, c3)

        // CV_16FC2: depth=7, cn=2 => flags = 7 + (1 << 3) = 15
        val (d4, c4) = TensorDecoder.parseOpenCvFlags(0x42FF0000 or 15)
        assertEquals(DType.FLOAT16, d4)
        assertEquals(2, c4)
    }

    @Test
    fun `strips OpenCV row padding correctly when step exceeds row payload`() {
        // 2 rows x 3 cols x 1 ch uint8, row payload = 3 bytes, step = 8 bytes (padded)
        val raw = byteArrayOf(
            10, 20, 30, 99, 99, 99, 99, 99,
            40, 50, 60, 88, 88, 88, 88, 88
        )
        val packed = TensorDecoder.stripRowPadding(raw, rows = 2, cols = 3, channels = 1, dtype = DType.UINT8, stepBytes = 8)
        assertArrayEquals(byteArrayOf(10, 20, 30, 40, 50, 60), packed)
    }

    @Test
    fun `resolves HWC, CHW, NCHW, and NHWC geometry accurately`() {
        val dummy = ByteArray(4 * 3 * 16 * 20)

        // PyTorch 4D NCHW: (4, 3, 16, 20)
        val torchBatch = TensorData("t", SourceKind.PYTORCH, DType.UINT8, intArrayOf(4, 3, 16, 20), rawBytes = dummy)
        val gAuto = torchBatch.resolveGeometry(DimLayout.AUTO)
        assertTrue(gAuto.isChannelFirst)
        assertEquals(4, gAuto.batchCount)
        assertEquals(3, gAuto.channels)
        assertEquals(16, gAuto.height)
        assertEquals(20, gAuto.width)

        // Forced HWC on (4, 16, 20, 3)
        val nhwc = TensorData("n", SourceKind.NUMPY, DType.UINT8, intArrayOf(4, 16, 20, 3), rawBytes = dummy)
        val gNhwc = nhwc.resolveGeometry(DimLayout.AUTO)
        assertFalse(gNhwc.isChannelFirst)
        assertEquals(4, gNhwc.batchCount)
        assertEquals(16, gNhwc.height)
        assertEquals(20, gNhwc.width)
        assertEquals(3, gNhwc.channels)
    }

    @Test
    fun `reads little-endian multi-byte dtypes and decompresses zlib base64`() {
        val bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        bb.putFloat(3.5f)
        bb.putFloat(-1.25f)
        val bytes = bb.array()
        assertEquals(3.5, TensorDecoder.readDouble(bytes, DType.FLOAT32, 0), 1e-6)
        assertEquals(-1.25, TensorDecoder.readDouble(bytes, DType.FLOAT32, 1), 1e-6)

        val deflater = Deflater(1)
        deflater.setInput(bytes)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(128)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        val b64 = Base64.getEncoder().encodeToString(out.toByteArray())
        assertArrayEquals(bytes, TensorDecoder.decompressZlibBase64(b64))
    }
}
