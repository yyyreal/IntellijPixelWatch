package com.yyyreal.visiondebug.render

import com.yyyreal.visiondebug.model.ColormapType
import kotlin.math.roundToInt

/**
 * Precomputed 256-entry ARGB lookup tables (0xFFRRGGBB) for single-channel / heatmap visualization.
 */
object Colormaps {

    private val tables: Map<ColormapType, IntArray> = mapOf(
        ColormapType.GRAY to buildGray(),
        ColormapType.JET to buildFromStops(
            doubleArrayOf(0.0, 0.125, 0.375, 0.625, 0.875, 1.0),
            arrayOf(
                intArrayOf(0, 0, 128),
                intArrayOf(0, 0, 255),
                intArrayOf(0, 255, 255),
                intArrayOf(255, 255, 0),
                intArrayOf(255, 0, 0),
                intArrayOf(128, 0, 0)
            )
        ),
        ColormapType.VIRIDIS to buildFromStops(
            doubleArrayOf(0.0, 0.25, 0.5, 0.75, 1.0),
            arrayOf(
                intArrayOf(68, 1, 84),
                intArrayOf(59, 82, 139),
                intArrayOf(33, 145, 140),
                intArrayOf(94, 201, 98),
                intArrayOf(253, 231, 37)
            )
        ),
        ColormapType.TURBO to buildFromStops(
            doubleArrayOf(0.0, 0.15, 0.35, 0.5, 0.65, 0.85, 1.0),
            arrayOf(
                intArrayOf(48, 18, 59),
                intArrayOf(70, 107, 227),
                intArrayOf(27, 208, 213),
                intArrayOf(122, 240, 113),
                intArrayOf(238, 207, 58),
                intArrayOf(246, 107, 25),
                intArrayOf(122, 4, 3)
            )
        ),
        ColormapType.INFERNO to buildFromStops(
            doubleArrayOf(0.0, 0.25, 0.5, 0.75, 1.0),
            arrayOf(
                intArrayOf(0, 0, 4),
                intArrayOf(87, 16, 110),
                intArrayOf(188, 55, 84),
                intArrayOf(249, 142, 9),
                intArrayOf(252, 255, 164)
            )
        ),
        ColormapType.PLASMA to buildFromStops(
            doubleArrayOf(0.0, 0.25, 0.5, 0.75, 1.0),
            arrayOf(
                intArrayOf(13, 8, 135),
                intArrayOf(126, 3, 168),
                intArrayOf(204, 71, 120),
                intArrayOf(248, 149, 64),
                intArrayOf(240, 249, 33)
            )
        ),
        ColormapType.HOT to buildFromStops(
            doubleArrayOf(0.0, 0.375, 0.75, 1.0),
            arrayOf(
                intArrayOf(11, 0, 0),
                intArrayOf(255, 0, 0),
                intArrayOf(255, 255, 0),
                intArrayOf(255, 255, 255)
            )
        ),
        ColormapType.BONE to buildFromStops(
            doubleArrayOf(0.0, 0.375, 0.75, 1.0),
            arrayOf(
                intArrayOf(0, 0, 0),
                intArrayOf(84, 84, 116),
                intArrayOf(168, 198, 200),
                intArrayOf(255, 255, 255)
            )
        )
    )

    fun lut(type: ColormapType): IntArray = tables[type] ?: tables.getValue(ColormapType.GRAY)

    private fun buildGray(): IntArray = IntArray(256) { i ->
        (0xFF shl 24) or (i shl 16) or (i shl 8) or i
    }

    private fun buildFromStops(positions: DoubleArray, colors: Array<IntArray>): IntArray {
        val out = IntArray(256)
        for (i in 0 until 256) {
            val t = i / 255.0
            var seg = 0
            while (seg < positions.size - 2 && t > positions[seg + 1]) {
                seg++
            }
            val p0 = positions[seg]
            val p1 = positions[seg + 1]
            val frac = if (p1 > p0) ((t - p0) / (p1 - p0)).coerceIn(0.0, 1.0) else 0.0
            val c0 = colors[seg]
            val c1 = colors[seg + 1]
            val r = (c0[0] + (c1[0] - c0[0]) * frac).roundToInt().coerceIn(0, 255)
            val g = (c0[1] + (c1[1] - c0[1]) * frac).roundToInt().coerceIn(0, 255)
            val b = (c0[2] + (c1[2] - c0[2]) * frac).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }
}
