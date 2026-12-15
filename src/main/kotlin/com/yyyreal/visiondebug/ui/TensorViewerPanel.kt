package com.yyyreal.visiondebug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.yyyreal.visiondebug.model.*
import com.yyyreal.visiondebug.render.ImageRenderer
import com.yyyreal.visiondebug.render.RenderedResult
import com.yyyreal.visiondebug.settings.VisionDebugSettings
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import javax.swing.*

/**
 * Complete single-variable visualization workbench inside a Vision Debug tab or pop-out dialog.
 * All channel, layout, bit-depth, normalization, colormap, and batch changes re-render purely
 * from cached in-memory TensorData on a background thread (0 debugger round-trips).
 */
class TensorViewerPanel(
    private val project: Project,
    val expression: String,
    val typeHint: String?,
    private val onRefreshRequested: (() -> Unit)? = null,
    private val onPopOutRequested: ((TensorData, RenderOptions) -> Unit)? = null
) : JPanel(BorderLayout()) {

    var tensorData: TensorData? = null
        private set
    var renderOptions: RenderOptions = RenderOptions()
        private set
    var lastRendered: RenderedResult? = null
        private set

    private val renderGeneration = AtomicLong(0L)
    private var suppressControlEvents = false

    val canvas = ImageCanvas()
    private val histogramPanel = HistogramPanel()

    // Toolbar controls
    private val layoutCombo = ComboBox(DimLayout.entries.toTypedArray())
    private val channelOrderCombo = ComboBox(ChannelOrder.entries.toTypedArray())
    private val channelSelectCombo = ComboBox<String>()
    private val normModeCombo = ComboBox(NormMode.entries.toTypedArray())
    private val bitShiftSpinner = JSpinner(SpinnerNumberModel(8, 0, 24, 1))
    private val bitShiftPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val customMinSpinner = JSpinner(SpinnerNumberModel(0.0, -1e9, 1e9, 1.0))
    private val customMaxSpinner = JSpinner(SpinnerNumberModel(255.0, -1e9, 1e9, 1.0))
    private val customRangePanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val colormapCombo = ComboBox(ColormapType.entries.toTypedArray())

    // Batch controls (visible for 4D NCHW/NHWC tensors)
    private val batchPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val batchSlider = JSlider(0, 0, 0)
    private val batchLabel = JBLabel("Batch: 0/0")

    // Quick toggles
    private val hexCheck = JBCheckBox("Hex")
    private val gridCheck = JBCheckBox("Grid", true)
    private val autoRefreshCheck = JBCheckBox("Auto-Refresh")
    private val histCheck = JBCheckBox("Histogram", true)

    // Bottom status / telemetry labels
    private val metaLabel = JBLabel("Waiting for data...")
    private val statsLabel = JBLabel("")
    private val cursorLabel = JBLabel("Cursor: -")
    private val perfLabel = JBLabel("")
    private val statusMessageLabel = JBLabel("")

    private val bottomInfoContainer = JPanel(BorderLayout(8, 4))

    init {
        border = JBUI.Borders.empty(4)
        buildTopToolbars()
        buildCenterAndBottom()
        wireEvents()
    }

    fun isAutoRefreshEnabled(): Boolean = autoRefreshCheck.isSelected

    fun setLoading(message: String) {
        statusMessageLabel.foreground = JBColor.GRAY
        statusMessageLabel.text = message
    }

    fun showError(errorMessage: String) {
        statusMessageLabel.foreground = JBColor.RED
        statusMessageLabel.text = errorMessage
    }

    fun setTensorData(data: TensorData, preserveExistingOptions: Boolean = false) {
        val settings = VisionDebugSettings.getInstance().state
        this.tensorData = data

        if (!preserveExistingOptions || lastRendered == null) {
            val defaults = RenderOptions.defaultsFor(data, settings.defaultNumpyBgr)
            val savedColormap = runCatching { ColormapType.valueOf(settings.defaultColormap) }
                .getOrDefault(ColormapType.GRAY)
            this.renderOptions = defaults.copy(
                colormap = savedColormap,
                showPixelValues = settings.showPixelValuesOnZoom,
                autoRefresh = settings.defaultAutoRefresh
            )
        } else {
            val geom = data.resolveGeometry(renderOptions.dimLayout)
            val clampedBatch = renderOptions.batchIndex.coerceIn(0, (geom.batchCount - 1).coerceAtLeast(0))
            val clampedCh = if (renderOptions.selectedChannel in 0 until geom.channels) {
                renderOptions.selectedChannel
            } else {
                -1
            }
            this.renderOptions = renderOptions.copy(batchIndex = clampedBatch, selectedChannel = clampedCh)
        }

        statusMessageLabel.text = ""
        syncControlsFromOptions()
        triggerAsyncRender(resetViewIfNewSize = !preserveExistingOptions)
    }

    fun applyOptions(newOptions: RenderOptions) {
        this.renderOptions = newOptions
        syncControlsFromOptions()
        triggerAsyncRender(resetViewIfNewSize = false)
    }

    private fun buildTopToolbars() {
        val topWrapper = JPanel()
        topWrapper.layout = BoxLayout(topWrapper, BoxLayout.Y_AXIS)

        // Row 1: Layout, Channel Order, Channel Selection, Colormap, Quick Action Buttons
        val row1 = JPanel(FlowLayout(FlowLayout.LEFT, 6, 3))
        row1.add(JBLabel("Layout:"))
        layoutCombo.toolTipText = "Dimension layout (HWC/NHWC vs CHW/NCHW)"
        row1.add(layoutCombo)

        row1.add(JBLabel("Order:"))
        channelOrderCombo.toolTipText = "Color channel ordering (BGR <-> RGB)"
        row1.add(channelOrderCombo)

        row1.add(JBLabel("Ch:"))
        channelSelectCombo.toolTipText = "Display all channels or inspect a single channel"
        row1.add(channelSelectCombo)

        row1.add(JBLabel("Colormap:"))
        colormapCombo.toolTipText = "Pseudo-color map (applied to single-channel views)"
        row1.add(colormapCombo)

        val fitBtn = JButton("Fit").apply {
            toolTipText = "Fit image to viewport (or double-click canvas)"
            margin = JBUI.insets(2, 6)
            addActionListener { canvas.fitToView() }
        }
        val actualBtn = JButton("1:1").apply {
            toolTipText = "Actual pixel size (100%)"
            margin = JBUI.insets(2, 6)
            addActionListener { canvas.resetToActualSize() }
        }
        val refreshBtn = JButton("Refresh").apply {
            toolTipText = "Re-extract variable from active debugger"
            margin = JBUI.insets(2, 6)
            isVisible = onRefreshRequested != null
            addActionListener { onRefreshRequested?.invoke() }
        }
        val exportBtn = JButton("Export").apply {
            toolTipText = "Save rendered image to PNG / BMP"
            margin = JBUI.insets(2, 6)
            addActionListener { exportRenderedImage() }
        }
        val copyBtn = JButton("Copy").apply {
            toolTipText = "Copy rendered image to clipboard"
            margin = JBUI.insets(2, 6)
            addActionListener { copyRenderedImageToClipboard() }
        }
        val popOutBtn = JButton("Pop-out").apply {
            toolTipText = "Open this view in a standalone floating window"
            margin = JBUI.insets(2, 6)
            isVisible = onPopOutRequested != null
            addActionListener {
                val d = tensorData ?: return@addActionListener
                onPopOutRequested?.invoke(d, renderOptions)
            }
        }

        row1.add(fitBtn)
        row1.add(actualBtn)
        row1.add(refreshBtn)
        row1.add(exportBtn)
        row1.add(copyBtn)
        row1.add(popOutBtn)

        // Row 2: Bit-Depth / Normalization, Bit-Shift / Custom Min-Max, Batch Slider, Toggles
        val row2 = JPanel(FlowLayout(FlowLayout.LEFT, 6, 3))
        row2.add(JBLabel("Bit/Norm:"))
        normModeCombo.toolTipText = "Bit-depth & value mapping mode"
        row2.add(normModeCombo)

        // Dynamic Bit-Shift controls (presets for 10/12/14/16-bit + spinner)
        bitShiftPanel.isOpaque = false
        bitShiftPanel.add(JBLabel("Shift >>"))
        (bitShiftSpinner.editor as? JSpinner.DefaultEditor)?.textField?.columns = 2
        bitShiftPanel.add(bitShiftSpinner)
        val presetShiftBtn = JButton("12b(>>4)").apply {
            margin = JBUI.insets(1, 4)
            toolTipText = "12-bit to 8-bit (>> 4)"
            addActionListener { bitShiftSpinner.value = 4 }
        }
        val preset16Btn = JButton("16b(>>8)").apply {
            margin = JBUI.insets(1, 4)
            toolTipText = "16-bit to 8-bit (>> 8)"
            addActionListener { bitShiftSpinner.value = 8 }
        }
        bitShiftPanel.add(presetShiftBtn)
        bitShiftPanel.add(preset16Btn)
        bitShiftPanel.isVisible = false
        row2.add(bitShiftPanel)

        // Dynamic Custom Window [min, max]
        customRangePanel.isOpaque = false
        customRangePanel.add(JBLabel("Min:"))
        (customMinSpinner.editor as? JSpinner.DefaultEditor)?.textField?.columns = 5
        customRangePanel.add(customMinSpinner)
        customRangePanel.add(JBLabel("Max:"))
        (customMaxSpinner.editor as? JSpinner.DefaultEditor)?.textField?.columns = 5
        customRangePanel.add(customMaxSpinner)
        customRangePanel.isVisible = false
        row2.add(customRangePanel)

        // Dynamic Batch controls
        batchPanel.isOpaque = false
        val prevBatchBtn = JButton("<").apply {
            margin = JBUI.insets(1, 5)
            addActionListener {
                if (batchSlider.value > batchSlider.minimum) batchSlider.value = batchSlider.value - 1
            }
        }
        val nextBatchBtn = JButton(">").apply {
            margin = JBUI.insets(1, 5)
            addActionListener {
                if (batchSlider.value < batchSlider.maximum) batchSlider.value = batchSlider.value + 1
            }
        }
        batchSlider.preferredSize = Dimension(110, 22)
        batchPanel.add(batchLabel)
        batchPanel.add(prevBatchBtn)
        batchPanel.add(batchSlider)
        batchPanel.add(nextBatchBtn)
        batchPanel.isVisible = false
        row2.add(batchPanel)

        row2.add(hexCheck)
        row2.add(gridCheck)
        row2.add(histCheck)
        if (onRefreshRequested != null) {
            row2.add(autoRefreshCheck)
        }

        topWrapper.add(row1)
        topWrapper.add(row2)
        topWrapper.border = JBUI.Borders.customLineBottom(JBColor.border())
        add(topWrapper, BorderLayout.NORTH)
    }

    private fun buildCenterAndBottom() {
        add(canvas, BorderLayout.CENTER)

        val textInfoPanel = JPanel()
        textInfoPanel.layout = BoxLayout(textInfoPanel, BoxLayout.Y_AXIS)
        metaLabel.font = metaLabel.font.deriveFont(Font.BOLD, 11.5f)
        statsLabel.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
        cursorLabel.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
        perfLabel.font = perfLabel.font.deriveFont(Font.PLAIN, 10.5f)
        perfLabel.foreground = JBColor.GRAY
        statusMessageLabel.font = statusMessageLabel.font.deriveFont(Font.PLAIN, 11f)

        textInfoPanel.add(metaLabel)
        textInfoPanel.add(statsLabel)
        textInfoPanel.add(cursorLabel)
        textInfoPanel.add(perfLabel)
        textInfoPanel.add(statusMessageLabel)

        bottomInfoContainer.border = JBUI.Borders.compound(
            JBUI.Borders.customLineTop(JBColor.border()),
            JBUI.Borders.empty(6, 4, 2, 4)
        )
        bottomInfoContainer.add(textInfoPanel, BorderLayout.CENTER)
        bottomInfoContainer.add(histogramPanel, BorderLayout.EAST)

        add(bottomInfoContainer, BorderLayout.SOUTH)
    }

    private fun wireEvents() {
        layoutCombo.addActionListener {
            if (suppressControlEvents) return@addActionListener
            val sel = layoutCombo.selectedItem as? DimLayout ?: return@addActionListener
            renderOptions = renderOptions.copy(dimLayout = sel, selectedChannel = -1, batchIndex = 0)
            syncControlsFromOptions()
            triggerAsyncRender(resetViewIfNewSize = true)
        }

        channelOrderCombo.addActionListener {
            if (suppressControlEvents) return@addActionListener
            val sel = channelOrderCombo.selectedItem as? ChannelOrder ?: return@addActionListener
            renderOptions = renderOptions.copy(channelOrder = sel)
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        channelSelectCombo.addActionListener {
            if (suppressControlEvents) return@addActionListener
            val idx = channelSelectCombo.selectedIndex
            val selectedCh = if (idx <= 0) -1 else idx - 1
            renderOptions = renderOptions.copy(selectedChannel = selectedCh)
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        normModeCombo.addActionListener {
            if (suppressControlEvents) return@addActionListener
            val mode = normModeCombo.selectedItem as? NormMode ?: return@addActionListener
            var nextOpts = renderOptions.copy(normMode = mode)
            if (mode == NormMode.CUSTOM_RANGE) {
                lastRendered?.stats?.let { st ->
                    nextOpts = nextOpts.copy(customMin = st.min, customMax = st.max)
                }
            }
            renderOptions = nextOpts
            syncControlsFromOptions()
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        bitShiftSpinner.addChangeListener {
            if (suppressControlEvents) return@addChangeListener
            val shift = (bitShiftSpinner.value as? Number)?.toInt() ?: 8
            renderOptions = renderOptions.copy(bitShift = shift)
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        customMinSpinner.addChangeListener {
            if (suppressControlEvents) return@addChangeListener
            val v = (customMinSpinner.value as? Number)?.toDouble() ?: 0.0
            renderOptions = renderOptions.copy(customMin = v)
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        customMaxSpinner.addChangeListener {
            if (suppressControlEvents) return@addChangeListener
            val v = (customMaxSpinner.value as? Number)?.toDouble() ?: 255.0
            renderOptions = renderOptions.copy(customMax = v)
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        colormapCombo.addActionListener {
            if (suppressControlEvents) return@addActionListener
            val cm = colormapCombo.selectedItem as? ColormapType ?: return@addActionListener
            renderOptions = renderOptions.copy(colormap = cm)
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        batchSlider.addChangeListener {
            if (suppressControlEvents) return@addChangeListener
            val b = batchSlider.value
            val maxB = batchSlider.maximum
            batchLabel.text = "Batch: $b/$maxB"
            renderOptions = renderOptions.copy(batchIndex = b)
            triggerAsyncRender(resetViewIfNewSize = false)
        }

        hexCheck.addActionListener {
            if (suppressControlEvents) return@addActionListener
            renderOptions = renderOptions.copy(hexDisplay = hexCheck.isSelected)
            lastRendered?.let { res ->
                canvas.setContent(res.image, tensorData, res.geometry, renderOptions, resetViewIfNewSize = false)
            }
        }

        gridCheck.addActionListener {
            if (suppressControlEvents) return@addActionListener
            renderOptions = renderOptions.copy(
                showPixelGrid = gridCheck.isSelected,
                showPixelValues = gridCheck.isSelected
            )
            lastRendered?.let { res ->
                canvas.setContent(res.image, tensorData, res.geometry, renderOptions, resetViewIfNewSize = false)
            }
        }

        histCheck.addActionListener {
            histogramPanel.isVisible = histCheck.isSelected
            bottomInfoContainer.revalidate()
            bottomInfoContainer.repaint()
        }

        autoRefreshCheck.addActionListener {
            if (suppressControlEvents) return@addActionListener
            renderOptions = renderOptions.copy(autoRefresh = autoRefreshCheck.isSelected)
        }

        canvas.onPixelHovered = { x, y ->
            val data = tensorData
            val geom = lastRendered?.geometry
            if (data != null && geom != null) {
                val valStr = data.formatPixelValue(
                    geom = geom,
                    batch = renderOptions.batchIndex,
                    y = y,
                    x = x,
                    hex = renderOptions.hexDisplay,
                    selectedChannel = renderOptions.selectedChannel
                )
                cursorLabel.text = "Cursor: (x=$x, y=$y)  Value: $valStr"
            }
        }

        canvas.onPixelExited = {
            cursorLabel.text = "Cursor: -"
        }
    }

    private fun syncControlsFromOptions() {
        suppressControlEvents = true
        try {
            layoutCombo.selectedItem = renderOptions.dimLayout
            channelOrderCombo.selectedItem = renderOptions.channelOrder
            normModeCombo.selectedItem = renderOptions.normMode
            colormapCombo.selectedItem = renderOptions.colormap
            bitShiftSpinner.value = renderOptions.bitShift
            customMinSpinner.value = renderOptions.customMin
            customMaxSpinner.value = renderOptions.customMax
            hexCheck.isSelected = renderOptions.hexDisplay
            gridCheck.isSelected = renderOptions.showPixelGrid
            autoRefreshCheck.isSelected = renderOptions.autoRefresh

            bitShiftPanel.isVisible = renderOptions.normMode == NormMode.BIT_SHIFT
            customRangePanel.isVisible = renderOptions.normMode == NormMode.CUSTOM_RANGE

            val data = tensorData
            if (data != null) {
                val geom = data.resolveGeometry(renderOptions.dimLayout)
                channelSelectCombo.removeAllItems()
                channelSelectCombo.addItem("All (${geom.channels})")
                for (c in 0 until geom.channels.coerceAtMost(32)) {
                    channelSelectCombo.addItem("Ch $c")
                }
                val selIdx = if (renderOptions.selectedChannel in 0 until geom.channels.coerceAtMost(32)) {
                    renderOptions.selectedChannel + 1
                } else {
                    0
                }
                channelSelectCombo.selectedIndex = selIdx

                val hasBatch = geom.batchCount > 1
                batchPanel.isVisible = hasBatch
                if (hasBatch) {
                    batchSlider.minimum = 0
                    batchSlider.maximum = geom.batchCount - 1
                    batchSlider.value = renderOptions.batchIndex.coerceIn(0, geom.batchCount - 1)
                    batchLabel.text = "Batch: ${batchSlider.value}/${geom.batchCount - 1}"
                }

                // Only enable colormap when viewing single channel
                val isSingle = geom.channels == 1 || renderOptions.selectedChannel >= 0
                colormapCombo.isEnabled = isSingle
                channelOrderCombo.isEnabled = !isSingle && geom.channels >= 2
            }
        } finally {
            suppressControlEvents = false
        }
        revalidate()
        repaint()
    }

    private fun triggerAsyncRender(resetViewIfNewSize: Boolean) {
        val data = tensorData ?: return
        val opts = renderOptions
        val gen = renderGeneration.incrementAndGet()

        ApplicationManager.getApplication().executeOnPooledThread {
            val rendered = ImageRenderer.render(data, opts)
            if (renderGeneration.get() != gen) return@executeOnPooledThread
            SwingUtilities.invokeLater {
                if (renderGeneration.get() != gen) return@invokeLater
                lastRendered = rendered
                canvas.setContent(rendered.image, data, rendered.geometry, opts, resetViewIfNewSize)
                updateMetadataUi(data, rendered, opts)
            }
        }
    }

    private fun updateMetadataUi(data: TensorData, rendered: RenderedResult, opts: RenderOptions) {
        val g = rendered.geometry
        val st = rendered.stats
        val devStr = if (!data.device.isNullOrBlank()) " [${data.device}]" else ""
        val layoutStr = if (g.isChannelFirst) "CHW" else "HWC"
        val origNote = if (!data.shape.contentEquals(data.originalShape)) {
            " (sliced from ${data.originalShapeString()})"
        } else {
            ""
        }
        metaLabel.text = "${data.sourceKind.displayName}$devStr | ${data.dtype.displayName} | " +
            "shape=${data.shapeString()}$origNote | view=${g.width}x${g.height}x${g.channels} ($layoutStr)"

        val nonFinite = if (st.hasNonFinite) " | NaN=${st.nanCount}, Inf=${st.infCount}" else ""
        statsLabel.text = String.format(
            "min=%.4g  max=%.4g  mean=%.4g  std=%.4g%s",
            st.min, st.max, st.mean, st.std, nonFinite
        )

        val sizeKb = data.rawBytes.size / 1024.0
        val sizeStr = if (sizeKb >= 1024.0) String.format("%.2f MB", sizeKb / 1024.0) else String.format("%.1f KB", sizeKb)
        perfLabel.text = "Extract: ${data.extractionTimeMs} ms (${data.transportMode}, $sizeStr) | Render: ${rendered.renderTimeMs} ms"

        val wMin = if (opts.normMode == NormMode.CUSTOM_RANGE) opts.customMin else null
        val wMax = if (opts.normMode == NormMode.CUSTOM_RANGE) opts.customMax else null
        histogramPanel.updateStats(st, wMin, wMax)
    }

    private fun exportRenderedImage() {
        val img = lastRendered?.image ?: return
        val descriptor = FileSaverDescriptor("Export Vision Debug Image", "Save rendered image as PNG or BMP", "png", "bmp")
        val dialog = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
        val safeName = expression.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40).ifBlank { "vision_debug" }
        val wrapper = dialog.save(null as com.intellij.openapi.vfs.VirtualFile?, "$safeName.png") ?: return
        val file: File = wrapper.file
        val format = if (file.extension.equals("bmp", ignoreCase = true)) "bmp" else "png"

        try {
            val toWrite = if (format == "bmp") {
                // BMP does not support ARGB alpha channel cleanly in ImageIO; convert to TYPE_INT_RGB
                BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB).also { rgb ->
                    val g2 = rgb.createGraphics()
                    g2.color = Color.BLACK
                    g2.fillRect(0, 0, img.width, img.height)
                    g2.drawImage(img, 0, 0, null)
                    g2.dispose()
                }
            } else {
                img
            }
            ImageIO.write(toWrite, format, file)
            statusMessageLabel.foreground = JBColor(Color(0x16A34A), Color(0x4ADE80))
            statusMessageLabel.text = "Exported to ${file.absolutePath}"
        } catch (e: Exception) {
            showError("Export failed: ${e.message}")
        }
    }

    private fun copyRenderedImageToClipboard() {
        val img = lastRendered?.image ?: return
        try {
            val transferable = object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)
                override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.imageFlavor
                override fun getTransferData(flavor: DataFlavor): Any = img
            }
            Toolkit.getDefaultToolkit().systemClipboard.setContents(transferable, null)
            statusMessageLabel.foreground = JBColor(Color(0x16A34A), Color(0x4ADE80))
            statusMessageLabel.text = "Image copied to clipboard"
        } catch (e: Exception) {
            showError("Copy failed: ${e.message}")
        }
    }
}
