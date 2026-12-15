package com.yyyreal.visiondebug.render

import com.yyyreal.visiondebug.model.RenderOptions
import com.yyyreal.visiondebug.model.TensorData
import com.yyyreal.visiondebug.model.TensorStats
import kotlin.math.sqrt

/**
 * Computes fast statistics (min, max, mean, std, NaN/Inf counts) and a 256-bin histogram
 * for the currently active batch slice and channel selection.
 */
object StatsCalculator {

    fun compute(data: TensorData, options: RenderOptions): TensorStats {
        val geom = data.resolveGeometry(options.dimLayout)
        if (geom.width <= 0 || geom.height <= 0 || geom.channels <= 0) {
            return TensorStats.EMPTY
        }
        val batch = options.batchIndex.coerceIn(0, (geom.batchCount - 1).coerceAtLeast(0))
        val singleCh = if (options.selectedChannel in 0 until geom.channels) options.selectedChannel else -1

        var minVal = Double.POSITIVE_INFINITY
        var maxVal = Double.NEGATIVE_INFINITY
        var sum = 0.0
        var sumSq = 0.0
        var validCount = 0L
        var nanCount = 0L
        var infCount = 0L

        val h = geom.height
        val w = geom.width
        val cCount = geom.channels
        val bytes = data.rawBytes
        val dtype = data.dtype

        // Pass 1: min, max, mean, variance (shifted / Welford or direct sum/sumSq)
        // Use Welford's online algorithm for numerical stability even on large float64 values.
        var mean = 0.0
        var m2 = 0.0

        val cStart = if (singleCh >= 0) singleCh else 0
        val cEnd = if (singleCh >= 0) singleCh + 1 else minOf(cCount, 4)

        for (y in 0 until h) {
            for (x in 0 until w) {
                for (c in cStart until cEnd) {
                    val idx = geom.elementIndex(batch, y, x, c)
                    val v = TensorDecoder.readDouble(bytes, dtype, idx)
                    if (v.isNaN()) {
                        nanCount++
                    } else if (v.isInfinite()) {
                        infCount++
                    } else {
                        validCount++
                        if (v < minVal) minVal = v
                        if (v > maxVal) maxVal = v
                        val delta = v - mean
                        mean += delta / validCount
                        val delta2 = v - mean
                        m2 += delta * delta2
                        sum += v
                        sumSq += v * v
                    }
                }
            }
        }

        if (validCount == 0L) {
            return TensorStats(
                min = 0.0,
                max = 0.0,
                mean = 0.0,
                std = 0.0,
                validCount = 0L,
                nanCount = nanCount,
                infCount = infCount,
                histogram = IntArray(256)
            )
        }

        val variance = (m2 / validCount).coerceAtLeast(0.0)
        val std = sqrt(variance)

        // Pass 2: 256-bin histogram over [minVal, maxVal]
        val hist = IntArray(256)
        val range = maxVal - minVal
        val invRange = if (range > 0.0) 255.0 / range else 0.0

        for (y in 0 until h) {
            for (x in 0 until w) {
                for (c in cStart until cEnd) {
                    val idx = geom.elementIndex(batch, y, x, c)
                    val v = TensorDecoder.readDouble(bytes, dtype, idx)
                    if (v.isFinite()) {
                        val bin = if (range > 0.0) {
                            ((v - minVal) * invRange).toInt().coerceIn(0, 255)
                        } else {
                            128
                        }
                        hist[bin]++
                    }
                }
            }
        }

        return TensorStats(
            min = minVal,
            max = maxVal,
            mean = mean,
            std = std,
            validCount = validCount,
            nanCount = nanCount,
            infCount = infCount,
            histogram = hist
        )
    }
}
