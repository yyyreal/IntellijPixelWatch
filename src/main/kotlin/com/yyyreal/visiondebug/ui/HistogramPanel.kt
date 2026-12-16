package com.yyyreal.visiondebug.ui

import com.intellij.ide.ui.UISettings
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import com.yyyreal.visiondebug.model.TensorStats
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JPanel
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToLong

/**
 * Compact 256-bin value distribution histogram card.
 * Click to toggle between Linear and Log1p vertical scaling.
 */
class HistogramPanel : JPanel() {

    private var stats: TensorStats = TensorStats.EMPTY
    private var logScale: Boolean = true
    private var windowMin: Double? = null
    private var windowMax: Double? = null
    private var integerDtype: Boolean = false

    init {
        isOpaque = false
        preferredSize = Dimension(210, 78)
        minimumSize = Dimension(160, 72)
        toolTipText = VisionDebugBundle.message("info.hist.tooltip")
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                logScale = !logScale
                repaint()
            }
        })
    }

    fun updateStats(
        stats: TensorStats,
        customWindowMin: Double? = null,
        customWindowMax: Double? = null,
        isIntegerDtype: Boolean = false
    ) {
        this.stats = stats
        this.windowMin = customWindowMin
        this.windowMax = customWindowMax
        this.integerDtype = isIntegerDtype
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g.create() as Graphics2D
        try {
            UISettings.setupAntialiasing(g2)
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val w = width
            val h = height
            val padL = 8
            val padR = 8
            val padT = 18
            val padB = 15
            val plotW = (w - padL - padR).coerceAtLeast(1)
            val plotH = (h - padT - padB).coerceAtLeast(1)

            // Background card matching bottom inspector cards
            g2.color = JBColor(Color(0xF7F8FA), Color(0x2B2D30))
            g2.fillRoundRect(0, 0, w - 1, h - 1, 8, 8)
            g2.color = JBColor(Color(0xD8DCE3), Color(0x3E4147))
            g2.drawRoundRect(0, 0, w - 1, h - 1, 8, 8)

            // Header label
            val smallFont = JBUI.Fonts.smallFont()
            g2.font = smallFont
            g2.color = JBColor.GRAY
            val title = if (logScale) {
                VisionDebugBundle.message("info.hist.log")
            } else {
                VisionDebugBundle.message("info.hist.linear")
            }
            g2.drawString(title, padL, 13)

            val hist = stats.histogram
            var maxCount = 0
            for (c in hist) if (c > maxCount) maxCount = c
            if (maxCount <= 0) return

            val denom = if (logScale) ln(1.0 + maxCount) else maxCount.toDouble()
            g2.color = JBColor(Color(0x3574F0), Color(0x548AF7))

            val binWidth = plotW / 256.0
            for (i in 0 until 256) {
                val c = hist[i]
                if (c <= 0) continue
                val norm = if (logScale) ln(1.0 + c) / denom else c / denom
                val barH = (norm * plotH).toInt().coerceAtLeast(1)
                val x0 = padL + (i * binWidth).toInt()
                val bw = (binWidth + 0.8).toInt().coerceAtLeast(1)
                g2.fillRect(x0, padT + plotH - barH, bw, barH)
            }

            // Optional custom window bounds markers
            val range = stats.max - stats.min
            if (range > 1e-12) {
                g2.color = JBColor(Color(0xD97706), Color(0xF59E0B))
                windowMin?.let { wMin ->
                    val frac = ((wMin - stats.min) / range).coerceIn(0.0, 1.0)
                    val x = padL + (frac * plotW).toInt()
                    g2.drawLine(x, padT, x, padT + plotH)
                }
                windowMax?.let { wMax ->
                    val frac = ((wMax - stats.min) / range).coerceIn(0.0, 1.0)
                    val x = padL + (frac * plotW).toInt()
                    g2.drawLine(x, padT, x, padT + plotH)
                }
            }

            // Min / Max tick labels
            g2.color = JBColor.GRAY
            g2.font = smallFont
            val minLabel = formatTick(stats.min, integerDtype)
            val maxLabel = formatTick(stats.max, integerDtype)
            val fm = g2.fontMetrics
            g2.drawString(minLabel, padL, h - 3)
            g2.drawString(maxLabel, w - padR - fm.stringWidth(maxLabel), h - 3)
        } finally {
            g2.dispose()
        }
    }

    private fun formatTick(v: Double, isInt: Boolean): String {
        if (!v.isFinite()) return "-"
        return if (isInt && abs(v - v.roundToLong()) < 1e-9) {
            v.roundToLong().toString()
        } else {
            String.format("%.4g", v)
        }
    }
}
