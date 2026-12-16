package com.yyyreal.visiondebug.render

import com.yyyreal.visiondebug.model.*
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.math.abs
import kotlin.math.roundToInt

data class RenderedResult(
    val image: BufferedImage,
    val geometry: ResolvedGeometry,
    val stats: TensorStats,
    val renderTimeMs: Long
)

data class DiffResult(
    val image: BufferedImage,
    val maxAbsDiff: Double,
    val meanAbsDiff: Double,
    val rmse: Double,
    val width: Int,
    val height: Int
)

/**
 * High-speed pure JVM renderer producing BufferedImage (TYPE_INT_ARGB) from cached TensorData.
 * Re-rendering on option changes (BGR<->RGB, single channel, bit-shift, normalization, colormap,
 * HWC<->CHW, batch index) never touches the debugger.
 */
object ImageRenderer {

    fun render(data: TensorData, options: RenderOptions, precomputedStats: TensorStats? = null): RenderedResult {
        val startNs = System.nanoTime()
        val geom = data.resolveGeometry(options.dimLayout)
        val w = geom.width
        val h = geom.height
        if (w <= 0 || h <= 0) {
            val empty = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
            return RenderedResult(empty, geom, TensorStats.EMPTY, 0L)
        }

        val stats = precomputedStats ?: StatsCalculator.compute(data, options)
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val pixels = (image.raster.dataBuffer as DataBufferInt).data

        val batch = options.batchIndex.coerceIn(0, (geom.batchCount - 1).coerceAtLeast(0))
        val singleChannel = if (options.selectedChannel in 0 until geom.channels) {
            options.selectedChannel
        } else if (geom.channels == 1) {
            0
        } else {
            -1
        }

        // Fast-path for standard 8-bit HWC BGR/RGB/BGRA/RGBA images with RAW_8BIT
        if (data.dtype == DType.UINT8 &&
            options.normMode == NormMode.RAW_8BIT &&
            !geom.isChannelFirst &&
            singleChannel < 0 &&
            (geom.channels == 3 || geom.channels == 4)
        ) {
            renderFastUInt8Hwc(data.rawBytes, pixels, geom, batch, options)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            return RenderedResult(image, geom, stats, elapsedMs)
        }

        // Determine scaling parameters
        val minVal: Double
        val scale: Double
        when (options.normMode) {
            NormMode.AUTO_MINMAX -> {
                minVal = stats.min
                val range = stats.max - stats.min
                scale = if (range > 1e-12) 255.0 / range else 0.0
            }
            NormMode.CUSTOM_RANGE -> {
                minVal = options.customMin
                val range = options.customMax - options.customMin
                scale = if (range > 1e-12) 255.0 / range else 0.0
            }
            NormMode.FLOAT_01 -> {
                minVal = 0.0
                scale = 255.0
            }
            NormMode.RAW_8BIT, NormMode.BIT_SHIFT -> {
                minVal = 0.0
                scale = 1.0
            }
        }

        val bytes = data.rawBytes
        val dtype = data.dtype
        val lut = Colormaps.lut(options.colormap)
        val isSingleChannelRender = singleChannel >= 0

        if (isSingleChannelRender) {
            var dst = 0
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val idx = geom.elementIndex(batch, y, x, singleChannel)
                    val v = mapToByte(bytes, dtype, idx, options, minVal, scale)
                    pixels[dst++] = lut[v]
                }
            }
        } else if (geom.channels == 2) {
            // 2-channel data (e.g. optical flow / UV / complex): map ch0 -> R, ch1 -> G, 0 -> B
            val (c0, c1) = when (options.channelOrder) {
                ChannelOrder.REVERSE, ChannelOrder.BGR -> 1 to 0
                ChannelOrder.RGB -> 0 to 1
            }
            var dst = 0
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val r = mapToByte(bytes, dtype, geom.elementIndex(batch, y, x, c0), options, minVal, scale)
                    val g = mapToByte(bytes, dtype, geom.elementIndex(batch, y, x, c1), options, minVal, scale)
                    pixels[dst++] = (0xFF shl 24) or (r shl 16) or (g shl 8)
                }
            }
        } else {
            // 3+ channels: map first 3 (or 4) channels according to channelOrder
            val hasAlpha = geom.channels >= 4 && options.applyAlpha
            val (cR, cG, cB, cA) = resolveChannelIndices(geom.channels, options.channelOrder)
            var dst = 0
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val r = mapToByte(bytes, dtype, geom.elementIndex(batch, y, x, cR), options, minVal, scale)
                    val g = mapToByte(bytes, dtype, geom.elementIndex(batch, y, x, cG), options, minVal, scale)
                    val b = mapToByte(bytes, dtype, geom.elementIndex(batch, y, x, cB), options, minVal, scale)
                    val a = if (hasAlpha && cA >= 0) {
                        mapToByte(bytes, dtype, geom.elementIndex(batch, y, x, cA), options, minVal, scale)
                    } else {
                        255
                    }
                    pixels[dst++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        return RenderedResult(image, geom, stats, elapsedMs)
    }

    private fun renderFastUInt8Hwc(
        bytes: ByteArray,
        pixels: IntArray,
        geom: ResolvedGeometry,
        batch: Int,
        options: RenderOptions
    ) {
        val cCount = geom.channels
        val pixelCount = geom.width * geom.height
        val baseByte = batch * pixelCount * cCount
        if (baseByte >= bytes.size) return
        val safePixels = minOf(pixelCount, (bytes.size - baseByte) / cCount)
        val (cR, cG, cB, cA) = resolveChannelIndices(cCount, options.channelOrder)
        val useAlpha = cCount >= 4 && options.applyAlpha && cA >= 0

        var src = baseByte
        if (!useAlpha && cCount == 3 && cR == 2 && cG == 1 && cB == 0) {
            // Specialized tight BGR24 -> ARGB32 loop (OpenCV default)
            for (i in 0 until safePixels) {
                val b = bytes[src].toInt() and 0xFF
                val g = bytes[src + 1].toInt() and 0xFF
                val r = bytes[src + 2].toInt() and 0xFF
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                src += 3
            }
        } else if (!useAlpha && cCount == 3 && cR == 0 && cG == 1 && cB == 2) {
            // Specialized tight RGB24 -> ARGB32 loop
            for (i in 0 until safePixels) {
                val r = bytes[src].toInt() and 0xFF
                val g = bytes[src + 1].toInt() and 0xFF
                val b = bytes[src + 2].toInt() and 0xFF
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                src += 3
            }
        } else if (!useAlpha) {
            for (i in 0 until safePixels) {
                val r = bytes[src + cR].toInt() and 0xFF
                val g = bytes[src + cG].toInt() and 0xFF
                val b = bytes[src + cB].toInt() and 0xFF
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                src += cCount
            }
        } else {
            for (i in 0 until safePixels) {
                val r = bytes[src + cR].toInt() and 0xFF
                val g = bytes[src + cG].toInt() and 0xFF
                val b = bytes[src + cB].toInt() and 0xFF
                val a = bytes[src + cA].toInt() and 0xFF
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                src += cCount
            }
        }
    }

    private fun resolveChannelIndices(channels: Int, order: ChannelOrder): IntArray {
        return when (order) {
            ChannelOrder.RGB -> intArrayOf(0, 1, 2, if (channels >= 4) 3 else -1)
            ChannelOrder.BGR -> intArrayOf(2, 1, 0, if (channels >= 4) 3 else -1)
            ChannelOrder.REVERSE -> {
                if (channels >= 4) {
                    intArrayOf(channels - 1, channels - 2, channels - 3, channels - 4)
                } else {
                    intArrayOf(2, 1, 0, -1)
                }
            }
        }
    }

    private fun mapToByte(
        bytes: ByteArray,
        dtype: DType,
        elementIndex: Int,
        options: RenderOptions,
        minVal: Double,
        scale: Double
    ): Int {
        return when (options.normMode) {
            NormMode.BIT_SHIFT -> {
                val shift = options.bitShift.coerceIn(0, 56)
                if (!dtype.isFloat) {
                    val raw = TensorDecoder.readRawBits(bytes, dtype, elementIndex)
                    val shifted = if (dtype.isSigned && raw < 0) 0L else raw ushr shift
                    shifted.coerceIn(0L, 255L).toInt()
                } else {
                    val v = TensorDecoder.readDouble(bytes, dtype, elementIndex)
                    if (!v.isFinite()) 0 else (v / (1L shl shift).toDouble()).roundToInt().coerceIn(0, 255)
                }
            }
            NormMode.RAW_8BIT -> {
                val v = TensorDecoder.readDouble(bytes, dtype, elementIndex)
                if (!v.isFinite()) 0 else v.roundToInt().coerceIn(0, 255)
            }
            NormMode.FLOAT_01 -> {
                val v = TensorDecoder.readDouble(bytes, dtype, elementIndex)
                if (!v.isFinite()) 0 else (v * 255.0).roundToInt().coerceIn(0, 255)
            }
            NormMode.AUTO_MINMAX, NormMode.CUSTOM_RANGE -> {
                val v = TensorDecoder.readDouble(bytes, dtype, elementIndex)
                if (!v.isFinite()) {
                    0
                } else if (scale == 0.0) {
                    0
                } else {
                    ((v - minVal) * scale).roundToInt().coerceIn(0, 255)
                }
            }
        }
    }

    /**
     * Renders an absolute-difference heatmap |A - B| across overlapping dimensions of two tensors.
     */
    fun renderDifference(
        dataA: TensorData,
        optA: RenderOptions,
        dataB: TensorData,
        optB: RenderOptions,
        colormap: ColormapType = ColormapType.INFERNO
    ): DiffResult {
        val gA = dataA.resolveGeometry(optA.dimLayout)
        val gB = dataB.resolveGeometry(optB.dimLayout)
        val w = minOf(gA.width, gB.width)
        val h = minOf(gA.height, gB.height)
        val cCount = minOf(gA.channels, gB.channels).coerceAtMost(4)

        if (w <= 0 || h <= 0 || cCount <= 0) {
            return DiffResult(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), 0.0, 0.0, 0.0, 0, 0)
        }

        val bA = optA.batchIndex.coerceIn(0, (gA.batchCount - 1).coerceAtLeast(0))
        val bB = optB.batchIndex.coerceIn(0, (gB.batchCount - 1).coerceAtLeast(0))

        val diffs = DoubleArray(w * h)
        var maxDiff = 0.0
        var sumDiff = 0.0
        var sumSqDiff = 0.0
        var count = 0L

        var p = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                var pixelDiff = 0.0
                for (c in 0 until cCount) {
                    val vA = dataA.readDouble(gA.elementIndex(bA, y, x, c))
                    val vB = dataB.readDouble(gB.elementIndex(bB, y, x, c))
                    val d = if (vA.isFinite() && vB.isFinite()) abs(vA - vB) else 0.0
                    pixelDiff += d
                    sumDiff += d
                    sumSqDiff += d * d
                    count++
                }
                pixelDiff /= cCount
                diffs[p++] = pixelDiff
                if (pixelDiff > maxDiff) maxDiff = pixelDiff
            }
        }

        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val pixels = (img.raster.dataBuffer as DataBufferInt).data
        val lut = Colormaps.lut(colormap)
        val scale = if (maxDiff > 1e-12) 255.0 / maxDiff else 0.0
        for (i in diffs.indices) {
            val idx = (diffs[i] * scale).roundToInt().coerceIn(0, 255)
            pixels[i] = lut[idx]
        }

        val meanAbs = if (count > 0) sumDiff / count else 0.0
        val rmse = if (count > 0) kotlin.math.sqrt(sumSqDiff / count) else 0.0
        return DiffResult(img, maxDiff, meanAbs, rmse, w, h)
    }
}
