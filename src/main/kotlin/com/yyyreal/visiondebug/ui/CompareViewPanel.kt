package com.yyyreal.visiondebug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import com.yyyreal.visiondebug.model.ColormapType
import com.yyyreal.visiondebug.model.RenderOptions
import com.yyyreal.visiondebug.model.TensorData
import com.yyyreal.visiondebug.render.ImageRenderer
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Side-by-side synchronized comparison panel with live |A - B| absolute difference heatmap,
 * Max Abs Diff, Mean Abs Diff, and RMSE metrics.
 */
class CompareViewPanel(
    private val labelA: String,
    private val dataA: TensorData,
    private val optA: RenderOptions,
    private val labelB: String,
    private val dataB: TensorData,
    private val optB: RenderOptions
) : JPanel(BorderLayout()) {

    private val canvasA = ImageCanvas()
    private val canvasB = ImageCanvas()
    private val canvasDiff = ImageCanvas()
    private val syncZoomCheck = JBCheckBox(VisionDebugBundle.message("compare.syncPanZoom"), true)
    private val diffColormapCombo = ComboBox(ColormapType.entries.toTypedArray()).apply {
        renderer = SimpleListCellRenderer.create("") { cm ->
            if (cm != null) VisionDebugBundle.displayName(cm) else ""
        }
        selectedItem = ColormapType.INFERNO
    }
    private val metricsLabel = JBLabel(VisionDebugBundle.message("compare.computing"))
    private val cursorLabel = JBLabel(VisionDebugBundle.message("compare.cursor.empty"))

    init {
        border = JBUI.Borders.empty(4)

        val topBar = JPanel(ResponsiveWrapLayout(FlowLayout.LEFT, 8, 3))
        topBar.add(JBLabel(VisionDebugBundle.message("compare.diffColormap")))
        topBar.add(diffColormapCombo)
        topBar.add(syncZoomCheck)
        val fitAllBtn = JButton(VisionDebugBundle.message("compare.fitAll")).apply {
            margin = JBUI.insets(2, 6)
            addActionListener {
                canvasA.setAutoFit(true)
                canvasB.setAutoFit(true)
                canvasDiff.setAutoFit(true)
            }
        }
        topBar.add(fitAllBtn)
        topBar.border = JBUI.Borders.customLineBottom(JBColor.border())
        add(topBar, BorderLayout.NORTH)
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                topBar.revalidate()
            }
        })

        val grid = JPanel(GridLayout(1, 3, 6, 0))
        grid.add(wrapCanvas("A: $labelA", canvasA))
        grid.add(wrapCanvas("B: $labelB", canvasB))
        grid.add(wrapCanvas(VisionDebugBundle.message("compare.panel.diff"), canvasDiff))
        add(grid, BorderLayout.CENTER)

        val bottomBar = JPanel(BorderLayout(8, 2))
        bottomBar.border = JBUI.Borders.compound(
            JBUI.Borders.customLineTop(JBColor.border()),
            JBUI.Borders.empty(6, 4, 2, 4)
        )
        metricsLabel.font = JBUI.Fonts.label().asBold()
        cursorLabel.font = JBUI.Fonts.label()
        bottomBar.add(metricsLabel, BorderLayout.NORTH)
        bottomBar.add(cursorLabel, BorderLayout.SOUTH)
        add(bottomBar, BorderLayout.SOUTH)

        wireSync()
        diffColormapCombo.addActionListener { renderAll() }
        renderAll()
    }

    private fun wrapCanvas(title: String, canvas: ImageCanvas): JPanel {
        val p = JPanel(BorderLayout())
        val lbl = JBLabel(title).apply {
            font = JBUI.Fonts.label().asBold()
            border = JBUI.Borders.empty(2, 4)
        }
        p.add(lbl, BorderLayout.NORTH)
        p.add(canvas, BorderLayout.CENTER)
        p.border = JBUI.Borders.customLine(JBColor.border())
        return p
    }

    private fun wireSync() {
        val all = listOf(canvasA, canvasB, canvasDiff)
        for (src in all) {
            src.onViewChanged = { z, ox, oy ->
                if (syncZoomCheck.isSelected) {
                    for (dst in all) {
                        if (dst !== src) dst.syncViewFrom(z, ox, oy)
                    }
                }
            }
            src.onPixelHovered = { x, y ->
                val gA = dataA.resolveGeometry(optA.dimLayout)
                val gB = dataB.resolveGeometry(optB.dimLayout)
                val vA = dataA.formatPixelValue(gA, optA.batchIndex, y, x, optA.hexDisplay, optA.selectedChannel)
                val vB = dataB.formatPixelValue(gB, optB.batchIndex, y, x, optB.hexDisplay, optB.selectedChannel)
                cursorLabel.text = VisionDebugBundle.message("compare.cursor.value", x, y, vA, vB)
            }
        }
    }

    private fun renderAll() {
        val diffCm = diffColormapCombo.selectedItem as? ColormapType ?: ColormapType.INFERNO
        ApplicationManager.getApplication().executeOnPooledThread {
            val resA = ImageRenderer.render(dataA, optA)
            val resB = ImageRenderer.render(dataB, optB)
            val diff = ImageRenderer.renderDifference(dataA, optA, dataB, optB, diffCm)

            SwingUtilities.invokeLater {
                canvasA.setContent(resA.image, dataA, resA.geometry, optA, resetViewIfNewSize = true)
                canvasB.setContent(resB.image, dataB, resB.geometry, optB, resetViewIfNewSize = true)
                canvasDiff.setContent(diff.image, null, null, optA, resetViewIfNewSize = true)
                metricsLabel.text = VisionDebugBundle.message(
                    "compare.metrics",
                    diff.width,
                    diff.height,
                    String.format("%.5g", diff.maxAbsDiff),
                    String.format("%.5g", diff.meanAbsDiff),
                    String.format("%.5g", diff.rmse)
                )
            }
        }
    }
}
