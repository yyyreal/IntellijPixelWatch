package com.yyyreal.visiondebug.render

import com.yyyreal.visiondebug.model.DType
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Inflater

data class OpenCvMatHeader(
    val rows: Int,
    val cols: Int,
    val dtype: DType,
    val channels: Int,
    val stepBytes: Long,
    val dataAddress: Long,
    val flags: Int
) {
    val rowPayloadBytes: Int get() = cols * channels * dtype.byteSize
    val effectiveStepBytes: Int
        get() = if (stepBytes >= rowPayloadBytes && stepBytes <= Int.MAX_VALUE) {
            stepBytes.toInt()
        } else {
            rowPayloadBytes
        }
    val totalReadBytes: Long
        get() = if (rows <= 0) 0L else (rows - 1).toLong() * effectiveStepBytes.toLong() + rowPayloadBytes.toLong()
}

/**
 * Low-level little-endian binary decoding utilities for NumPy, PyTorch, and OpenCV cv::Mat buffers.
 */
object TensorDecoder {

    private const val CV_MAT_DEPTH_MASK = 7
    private const val CV_CN_SHIFT = 3
    private const val CV_MAT_CN_MASK = 511 shl CV_CN_SHIFT

    fun parseOpenCvFlags(flags: Int): Pair<DType, Int> {
        val depth = flags and CV_MAT_DEPTH_MASK
        val channels = ((flags and CV_MAT_CN_MASK) ushr CV_CN_SHIFT) + 1
        return DType.fromOpenCvDepth(depth) to channels
    }

    /**
     * Strips OpenCV row padding when `stepBytes > cols * channels * elemSize1`,
     * returning tightly packed C-contiguous bytes.
     */
    fun stripRowPadding(
        rawWithStep: ByteArray,
        rows: Int,
        cols: Int,
        channels: Int,
        dtype: DType,
        stepBytes: Int
    ): ByteArray {
        val rowBytes = cols * channels * dtype.byteSize
        if (rows <= 0 || rowBytes <= 0) return ByteArray(0)
        if (stepBytes <= rowBytes) {
            val expected = rows * rowBytes
            return if (rawWithStep.size == expected) rawWithStep else rawWithStep.copyOf(expected)
        }
        val packed = ByteArray(rows * rowBytes)
        for (r in 0 until rows) {
            val srcOffset = r * stepBytes
            val dstOffset = r * rowBytes
            if (srcOffset >= rawWithStep.size) break
            val copyLen = minOf(rowBytes, rawWithStep.size - srcOffset)
            System.arraycopy(rawWithStep, srcOffset, packed, dstOffset, copyLen)
        }
        return packed
    }

    fun readDouble(bytes: ByteArray, dtype: DType, elementIndex: Int): Double {
        val off = elementIndex * dtype.byteSize
        if (off < 0 || off + dtype.byteSize > bytes.size) return 0.0
        return when (dtype) {
            DType.BOOL -> if (bytes[off].toInt() != 0) 1.0 else 0.0
            DType.UINT8 -> (bytes[off].toInt() and 0xFF).toDouble()
            DType.INT8 -> bytes[off].toInt().toDouble()
            DType.UINT16 -> readUInt16LE(bytes, off).toDouble()
            DType.INT16 -> readInt16LE(bytes, off).toDouble()
            DType.INT32 -> readInt32LE(bytes, off).toDouble()
            DType.INT64 -> readInt64LE(bytes, off).toDouble()
            DType.FLOAT16 -> halfToFloat(readUInt16LE(bytes, off)).toDouble()
            DType.FLOAT32 -> Float.fromBits(readInt32LE(bytes, off)).toDouble()
            DType.FLOAT64 -> Double.fromBits(readInt64LE(bytes, off))
        }
    }

    /**
     * Returns raw integer value (for integers) or raw IEEE bit pattern (for floats) for exact hex display.
     */
    fun readRawBits(bytes: ByteArray, dtype: DType, elementIndex: Int): Long {
        val off = elementIndex * dtype.byteSize
        if (off < 0 || off + dtype.byteSize > bytes.size) return 0L
        return when (dtype) {
            DType.BOOL -> if (bytes[off].toInt() != 0) 1L else 0L
            DType.UINT8 -> (bytes[off].toInt() and 0xFF).toLong()
            DType.INT8 -> bytes[off].toLong()
            DType.UINT16, DType.FLOAT16 -> readUInt16LE(bytes, off).toLong()
            DType.INT16 -> readInt16LE(bytes, off).toLong()
            DType.INT32, DType.FLOAT32 -> readInt32LE(bytes, off).toLong()
            DType.INT64, DType.FLOAT64 -> readInt64LE(bytes, off)
        }
    }

    fun readUInt16LE(bytes: ByteArray, off: Int): Int {
        return (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8)
    }

    fun readInt16LE(bytes: ByteArray, off: Int): Int {
        return ((bytes[off].toInt() and 0xFF) or
            (bytes[off + 1].toInt() shl 8)).toShort().toInt()
    }

    fun readInt32LE(bytes: ByteArray, off: Int): Int {
        return (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)
    }

    fun readInt64LE(bytes: ByteArray, off: Int): Long {
        return (bytes[off].toLong() and 0xFFL) or
            ((bytes[off + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[off + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[off + 3].toLong() and 0xFFL) shl 24) or
            ((bytes[off + 4].toLong() and 0xFFL) shl 32) or
            ((bytes[off + 5].toLong() and 0xFFL) shl 40) or
            ((bytes[off + 6].toLong() and 0xFFL) shl 48) or
            ((bytes[off + 7].toLong() and 0xFFL) shl 56)
    }

    /**
     * Exact IEEE 754 binary16 (float16) to binary32 (float32) decoder.
     */
    fun halfToFloat(halfBits: Int): Float {
        val h = halfBits and 0xFFFF
        val sign = (h ushr 15) and 0x1
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x3FF

        val fBits = when (exp) {
            0 -> {
                if (mant == 0) {
                    sign shl 31
                } else {
                    // Subnormal float16 -> normalize to float32
                    var m = mant
                    var e = -14
                    while ((m and 0x400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x3FF
                    (sign shl 31) or ((e + 127) shl 23) or (m shl 13)
                }
            }
            31 -> {
                // Inf or NaN
                (sign shl 31) or (0xFF shl 23) or (mant shl 13)
            }
            else -> {
                // Normal number
                (sign shl 31) or ((exp - 15 + 127) shl 23) or (mant shl 13)
            }
        }
        return Float.fromBits(fBits)
    }

    fun decompressZlibBase64(b64: String): ByteArray {
        val compressed = Base64.getDecoder().decode(b64)
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 2)
            val buf = ByteArray(16384)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    fun decodeHexBytes(hex: String): ByteArray {
        val clean = buildString(hex.length) {
            for (ch in hex) {
                if (ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F') append(ch)
            }
        }
        val len = clean.length / 2
        val result = ByteArray(len)
        for (i in 0 until len) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            result[i] = ((hi shl 4) or lo).toByte()
        }
        return result
    }
}
