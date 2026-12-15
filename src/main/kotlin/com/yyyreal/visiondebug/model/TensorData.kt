package com.yyyreal.visiondebug.model

import com.yyyreal.visiondebug.render.TensorDecoder

/**
 * Resolved 2D/3D/4D view geometry for a cached tensor buffer.
 */
data class ResolvedGeometry(
    val batchCount: Int,
    val height: Int,
    val width: Int,
    val channels: Int,
    /** True if layout is CHW/NCHW, false if HWC/NHWC (or 2D grayscale) */
    val isChannelFirst: Boolean
) {
    /**
     * Computes the flat element index inside C-contiguous [batch, ...] storage.
     */
    fun elementIndex(batch: Int, y: Int, x: Int, c: Int): Int {
        val bOffset = batch * height * width * channels
        return if (isChannelFirst) {
            bOffset + (c * height + y) * width + x
        } else {
            bOffset + (y * width + x) * channels + c
        }
    }
}

/**
 * Immutable cached tensor / image payload extracted from a debugger session.
 * All UI transformations (channel swap, bit-shift, normalization, colormap, HWC<->CHW, batch slicing)
 * operate on this in-memory buffer with zero debugger round-trips.
 */
data class TensorData(
    val expression: String,
    val sourceKind: SourceKind,
    val dtype: DType,
    /** Shape of the transferred buffer (1D..4D) */
    val shape: IntArray,
    /** Original shape before any >4D leading-dimension slicing */
    val originalShape: IntArray = shape,
    /** Little-endian tightly packed C-contiguous raw bytes */
    val rawBytes: ByteArray,
    val device: String? = null,
    val extractionTimeMs: Long = 0L,
    val transportMode: String = "local",
    val timestampMs: Long = System.currentTimeMillis()
) {
    val totalElements: Int
        get() {
            if (shape.isEmpty()) return 0
            var acc = 1L
            for (d in shape) acc *= d.toLong()
            return acc.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

    fun shapeString(): String = shape.joinToString(prefix = "(", postfix = ")", separator = ", ")

    fun originalShapeString(): String = originalShape.joinToString(prefix = "(", postfix = ")", separator = ", ")

    fun resolveGeometry(layout: DimLayout): ResolvedGeometry {
        return when (shape.size) {
            0 -> ResolvedGeometry(1, 0, 0, 1, false)
            1 -> ResolvedGeometry(1, 1, shape[0], 1, false)
            2 -> ResolvedGeometry(1, shape[0], shape[1], 1, false)
            3 -> {
                val (d0, d1, d2) = Triple(shape[0], shape[1], shape[2])
                val channelFirst = when (layout) {
                    DimLayout.CHW -> true
                    DimLayout.HWC -> false
                    DimLayout.AUTO -> inferChannelFirst(d0, d1, d2)
                }
                if (channelFirst) {
                    ResolvedGeometry(1, d1, d2, d0, true)
                } else {
                    ResolvedGeometry(1, d0, d1, d2, false)
                }
            }
            else -> {
                // 4D: NCHW or NHWC
                val n = shape[0]
                val d1 = shape[1]
                val d2 = shape[2]
                val d3 = shape[3]
                val channelFirst = when (layout) {
                    DimLayout.CHW -> true
                    DimLayout.HWC -> false
                    DimLayout.AUTO -> inferChannelFirst(d1, d2, d3)
                }
                if (channelFirst) {
                    ResolvedGeometry(n, d2, d3, d1, true)
                } else {
                    ResolvedGeometry(n, d1, d2, d3, false)
                }
            }
        }
    }

    private fun inferChannelFirst(d0: Int, d1: Int, d2: Int): Boolean {
        // Explicit OpenCV cv::Mat is always HWC
        if (sourceKind == SourceKind.OPENCV_MAT) return false
        val d0LooksLikeChannel = d0 in 1..4
        val d2LooksLikeChannel = d2 in 1..4
        return when {
            d0LooksLikeChannel && !d2LooksLikeChannel -> true
            !d0LooksLikeChannel && d2LooksLikeChannel -> false
            sourceKind == SourceKind.PYTORCH -> d0 <= d2
            else -> false
        }
    }

    fun readDouble(elementIndex: Int): Double = TensorDecoder.readDouble(rawBytes, dtype, elementIndex)

    fun readRawBits(elementIndex: Int): Long = TensorDecoder.readRawBits(rawBytes, dtype, elementIndex)

    fun formatPixelValue(
        geom: ResolvedGeometry,
        batch: Int,
        y: Int,
        x: Int,
        hex: Boolean,
        selectedChannel: Int = -1
    ): String {
        if (y !in 0 until geom.height || x !in 0 until geom.width) return ""
        val b = batch.coerceIn(0, (geom.batchCount - 1).coerceAtLeast(0))
        if (selectedChannel in 0 until geom.channels) {
            val idx = geom.elementIndex(b, y, x, selectedChannel)
            return formatSingleValue(idx, hex)
        }
        val maxShow = geom.channels.coerceAtMost(4)
        val parts = (0 until maxShow).map { c ->
            formatSingleValue(geom.elementIndex(b, y, x, c), hex)
        }
        val suffix = if (geom.channels > 4) ", ..." else ""
        return if (geom.channels == 1) parts[0] else "[${parts.joinToString(", ")}$suffix]"
    }

    fun formatSingleValue(elementIndex: Int, hex: Boolean): String {
        if (hex) {
            val bits = readRawBits(elementIndex)
            val width = dtype.byteSize * 2
            val mask = if (dtype.byteSize >= 8) -1L else (1L shl (dtype.byteSize * 8)) - 1L
            return "0x" + (bits and mask).toString(16).uppercase().padStart(width, '0')
        }
        return if (dtype.isFloat) {
            val v = readDouble(elementIndex)
            when {
                v.isNaN() -> "NaN"
                v.isInfinite() -> if (v > 0) "+Inf" else "-Inf"
                else -> String.format("%.4g", v)
            }
        } else {
            val v = readRawBits(elementIndex)
            if (dtype == DType.BOOL) {
                if (v != 0L) "1" else "0"
            } else {
                v.toString()
            }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TensorData) return false
        return expression == other.expression &&
            sourceKind == other.sourceKind &&
            dtype == other.dtype &&
            shape.contentEquals(other.shape) &&
            rawBytes.contentEquals(other.rawBytes)
    }

    override fun hashCode(): Int {
        var result = expression.hashCode()
        result = 31 * result + sourceKind.hashCode()
        result = 31 * result + dtype.hashCode()
        result = 31 * result + shape.contentHashCode()
        result = 31 * result + rawBytes.contentHashCode()
        return result
    }
}
