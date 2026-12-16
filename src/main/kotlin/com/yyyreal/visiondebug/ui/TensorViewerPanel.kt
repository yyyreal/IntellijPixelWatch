package com.yyyreal.visiondebug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import com.yyyreal.visiondebug.model.*
import com.yyyreal.visiondebug.render.ImageRenderer
import com.yyyreal.visiondebug.render.RenderedResult
import com.yyyreal.visiondebug.settings.VisionDebugSettings
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import javax.swing.*
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Complete single-variable visualization workbench inside a Vision Debug card or pop-out dialog.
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
    @Volatile
    private var cachedStatsData: TensorData? = null
    @Volatile
    private var cachedStatsLayout: DimLayout? = null
    @Volatile
    private var cachedStatsBatch: Int = -1
    @Volatile
    private var cachedStatsChannel: Int = Int.MIN_VALUE
    @Volatile
    private var cachedStats: TensorStats? = null

    val canvas = ImageCanvas()
    private val histogramPanel = HistogramPanel()

    // Toolbar controls
    private val layoutCombo = ComboBox(DimLayout.entries.toTypedArray()).apply {
        renderer = SimpleListCellRenderer.create("") { v ->
            if (v != null) VisionDebugBundle.displayName(v) else ""
        }
    }
    private val channelOrderCombo = ComboBox(ChannelOrder.entries.toTypedArray()).apply {
        renderer = SimpleListCellRenderer.create("") { v ->
            if (v != null) VisionDebugBundle.displayName(v) else ""
        }
    }
    private val channelSelectCombo = ComboBox<String>()
    private val normModeCombo = ComboBox(NormMode.entries.toTypedArray()).apply {
        renderer = SimpleListCellRenderer.create("") { v ->
            if (v != null) VisionDebugBundle.displayName(v) else ""
        }
    }
    private val bitShiftSpinner = JSpinner(SpinnerNumberModel(8, 0, 24, 1))
    private val bitShiftPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val customMinSpinner = JSpinner(SpinnerNumberModel(0.0, -1e9, 1e9, 1.0))
    private val customMaxSpinner = JSpinner(SpinnerNumberModel(255.0, -1e9, 1e9, 1.0))
    private val customRangePanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val colormapCombo = ComboBox(ColormapType.entries.toTypedArray()).apply {
        renderer = SimpleListCellRenderer.create("") { v ->
            if (v != null) VisionDebugBundle.displayName(v) else ""
        }
    }

    // Batch controls (visible for 4D NCHW/NHWC tensors)
    private val batchPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val batchSlider = JSlider(0, 0, 0)
    private val batchLabel = JBLabel(VisionDebugBundle.message("viewer.batch.label", 0, 0))

    // Quick toggles
    private val fitToggleBtn = JToggleButton(VisionDebugBundle.message("viewer.btn.fit"), true)
    private val hexCheck = JBCheckBox(VisionDebugBundle.message("viewer.check.hex"))
    private val gridCheck = JBCheckBox(VisionDebugBundle.message("viewer.check.grid"), true)
    private val autoRefreshCheck = JBCheckBox(VisionDebugBundle.message("viewer.check.autoRefresh"))
    private val histCheck = JBCheckBox(VisionDebugBundle.message("viewer.check.hist"), true)

    // Redesigned bottom info bar components
    private val sourceBadge = PillBadge(
        bg = JBColor(Color(0xE8F0FE), Color(0x283852)),
        fg = JBColor(Color(0x1D4ED8), Color(0x93C5FD))
    )
    private val dtypeBadge = PillBadge(
        bg = JBColor(Color(0xF0F2F5), Color(0x363940)),
        fg = JBColor(Color(0x374151), Color(0xD1D5DB))
    )
    private val viewBadge = PillBadge(
        bg = JBColor(Color(0xF0F2F5), Color(0x363940)),
        fg = JBColor(Color(0x374151), Color(0xD1D5DB))
    )
    private val nonFiniteBadge = PillBadge(
        bg = JBColor(Color(0xFEF3C7), Color(0x4A3714)),
        fg = JBColor(Color(0xB45309), Color(0xFBBF24))
    ).apply { isVisible = false }

    private val perfLabel = JBLabel("")

    private val pixelSwatch = PixelColorSwatch()
    private val cursorCoordLabel = JBLabel(VisionDebugBundle.message("info.cursor.empty"))
    private val cursorValueLabel = JBLabel(" ")

    private val statMinVal = JBLabel("-")
    private val statMaxVal = JBLabel("-")
    private val statMeanVal = JBLabel("-")
    private val statStdVal = JBLabel("-")

    private val statusBanner = JBLabel("").apply { isVisible = false }
    private val bottomInfoContainer = JPanel(BorderLayout(8, 6))

    init {
        border = JBUI.Borders.empty(4)
        buildTopToolbars()
        buildCenterAndBottom()
        wireEvents()
    }

    fun isAutoRefreshEnabled(): Boolean = autoRefreshCheck.isSelected

    fun refreshDisplaySettings() {
        val showPerf = VisionDebugSettings.getInstance().state.showPerformanceMetrics
        perfLabel.isVisible = showPerf && perfLabel.text.isNotBlank()
        bottomInfoContainer.revalidate()
        bottomInfoContainer.repaint()
    }

    fun setLoading(message: String) {
        statusBanner.foreground = JBColor.GRAY
        statusBanner.text = message
        statusBanner.isVisible = message.isNotBlank()
        bottomInfoContainer.revalidate()
    }

    fun showError(errorMessage: String) {
        statusBanner.foreground = JBColor(Color(0xDC2626), Color(0xF87171))
        statusBanner.text = errorMessage
        statusBanner.isVisible = errorMessage.isNotBlank()
        bottomInfoContainer.revalidate()
    }

    private fun clearStatusBanner() {
        statusBanner.text = ""
        statusBanner.isVisible = false
        bottomInfoContainer.revalidate()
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

        clearStatusBanner()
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

        // Row 1: Layout, Channel Order, Channel Selection, Colormap, Quick Action Buttons (responsive wrap)
        val row1 = JPanel(ResponsiveWrapLayout(FlowLayout.LEFT, 6, 3))
        layoutCombo.toolTipText = VisionDebugBundle.message("viewer.tooltip.layout")
        row1.add(labeledGroup(VisionDebugBundle.message("viewer.label.layout"), layoutCombo))

        channelOrderCombo.toolTipText = VisionDebugBundle.message("viewer.tooltip.order")
        row1.add(labeledGroup(VisionDebugBundle.message("viewer.label.order"), channelOrderCombo))

        channelSelectCombo.toolTipText = VisionDebugBundle.message("viewer.tooltip.channel")
        row1.add(labeledGroup(VisionDebugBundle.message("viewer.label.channel"), channelSelectCombo))

        colormapCombo.toolTipText = VisionDebugBundle.message("viewer.tooltip.colormap")
        row1.add(labeledGroup(VisionDebugBundle.message("viewer.label.colormap"), colormapCombo))

        fitToggleBtn.apply {
            toolTipText = VisionDebugBundle.message("viewer.tooltip.fit")
            margin = JBUI.insets(2, 6)
            addActionListener { canvas.setAutoFit(isSelected) }
        }
        val actualBtn = JButton(VisionDebugBundle.message("viewer.btn.actual")).apply {
            toolTipText = VisionDebugBundle.message("viewer.tooltip.actual")
            margin = JBUI.insets(2, 6)
            addActionListener { canvas.resetToActualSize() }
        }
        val refreshBtn = JButton(VisionDebugBundle.message("viewer.btn.refresh")).apply {
            toolTipText = VisionDebugBundle.message("viewer.tooltip.refresh")
            margin = JBUI.insets(2, 6)
            isVisible = onRefreshRequested != null
            addActionListener { onRefreshRequested?.invoke() }
        }
        val exportBtn = JButton(VisionDebugBundle.message("viewer.btn.export")).apply {
            toolTipText = VisionDebugBundle.message("viewer.tooltip.export")
            margin = JBUI.insets(2, 6)
            addActionListener { exportRenderedImage() }
        }
        val copyBtn = JButton(VisionDebugBundle.message("viewer.btn.copy")).apply {
            toolTipText = VisionDebugBundle.message("viewer.tooltip.copy")
            margin = JBUI.insets(2, 6)
            addActionListener { copyRenderedImageToClipboard() }
        }
        val popOutBtn = JButton(VisionDebugBundle.message("viewer.btn.popout")).apply {
            toolTipText = VisionDebugBundle.message("viewer.tooltip.popout")
            margin = JBUI.insets(2, 6)
            isVisible = onPopOutRequested != null
            addActionListener {
                val d = tensorData ?: return@addActionListener
                onPopOutRequested?.invoke(d, renderOptions)
            }
        }

        row1.add(fitToggleBtn)
        row1.add(actualBtn)
        row1.add(refreshBtn)
        row1.add(exportBtn)
        row1.add(copyBtn)
        row1.add(popOutBtn)

        // Row 2: Bit-Depth / Normalization, Bit-Shift / Custom Min-Max, Batch Slider, Toggles (responsive wrap)
        val row2 = JPanel(ResponsiveWrapLayout(FlowLayout.LEFT, 6, 3))
        normModeCombo.toolTipText = VisionDebugBundle.message("viewer.tooltip.norm")
        row2.add(labeledGroup(VisionDebugBundle.message("viewer.label.norm"), normModeCombo))

        // Dynamic Bit-Shift controls (presets for 10/12/14/16-bit + spinner)
        bitShiftPanel.isOpaque = false
        bitShiftPanel.add(JBLabel(VisionDebugBundle.message("viewer.label.shift")))
        (bitShiftSpinner.editor as? JSpinner.DefaultEditor)?.textField?.columns = 2
        bitShiftPanel.add(bitShiftSpinner)
        val presetShiftBtn = JButton(VisionDebugBundle.message("viewer.btn.shift12")).apply {
            margin = JBUI.insets(1, 4)
            toolTipText = VisionDebugBundle.message("viewer.tooltip.shift12")
            addActionListener { bitShiftSpinner.value = 4 }
        }
        val preset16Btn = JButton(VisionDebugBundle.message("viewer.btn.shift16")).apply {
            margin = JBUI.insets(1, 4)
            toolTipText = VisionDebugBundle.message("viewer.tooltip.shift16")
            addActionListener { bitShiftSpinner.value = 8 }
        }
        bitShiftPanel.add(presetShiftBtn)
        bitShiftPanel.add(preset16Btn)
        bitShiftPanel.isVisible = false
        row2.add(bitShiftPanel)

        // Dynamic Custom Window [min, max]
        customRangePanel.isOpaque = false
        customRangePanel.add(JBLabel(VisionDebugBundle.message("viewer.label.min")))
        (customMinSpinner.editor as? JSpinner.DefaultEditor)?.textField?.columns = 5
        customRangePanel.add(customMinSpinner)
        customRangePanel.add(JBLabel(VisionDebugBundle.message("viewer.label.max")))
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

        // Recompute wrapped toolbar height smoothly whenever the viewer panel is resized
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                row1.revalidate()
                row2.revalidate()
                topWrapper.revalidate()
            }
        })
    }

    private fun labeledGroup(labelText: String, control: JComponent): JPanel {
        return JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            isOpaque = false
            add(JBLabel(labelText))
            add(control)
        }
    }

    private fun buildCenterAndBottom() {
        add(canvas, BorderLayout.CENTER)

        // --- Row 1 of bottom bar: Tensor badges (left) + Performance telemetry (right) ---
        sourceBadge.text = VisionDebugBundle.message("info.waiting")
        dtypeBadge.isVisible = false
        viewBadge.isVisible = false

        val badgesFlow = JPanel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply {
            isOpaque = false
            add(sourceBadge)
            add(dtypeBadge)
            add(viewBadge)
            add(nonFiniteBadge)
        }

        perfLabel.font = JBUI.Fonts.smallFont()
        perfLabel.foreground = JBColor.GRAY
        perfLabel.isVisible = VisionDebugSettings.getInstance().state.showPerformanceMetrics

        val topMetaRow = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            add(badgesFlow, BorderLayout.WEST)
            add(perfLabel, BorderLayout.EAST)
        }

        // --- Row 2 of bottom bar: Fixed-width Pixel Inspector card (left) + Stats 2x2 card (right) ---
        val uiFont = JBUI.Fonts.label()
        val uiBold = JBUI.Fonts.label().asBold()
        val uiSmall = JBUI.Fonts.smallFont()

        // Pixel inspector card
        cursorCoordLabel.font = uiBold
        cursorCoordLabel.foreground = JBColor.GRAY
        cursorValueLabel.font = uiFont

        val pixelTextCol = JPanel(GridLayout(2, 1, 0, 2)).apply {
            isOpaque = false
            add(cursorCoordLabel)
            add(cursorValueLabel)
        }
        val pixelCard = InspectorCard().apply {
            layout = BorderLayout(8, 0)
            val titleLbl = JBLabel(VisionDebugBundle.message("info.cursor.title")).apply {
                font = uiSmall
                foreground = JBColor.GRAY
            }
            val swatchCol = JPanel(BorderLayout(0, 4)).apply {
                isOpaque = false
                add(titleLbl, BorderLayout.NORTH)
                add(pixelSwatch, BorderLayout.CENTER)
            }
            add(swatchCol, BorderLayout.WEST)
            add(pixelTextCol, BorderLayout.CENTER)
        }

        // Statistics 2x2 grid card
        statMinVal.font = uiBold
        statMaxVal.font = uiBold
        statMeanVal.font = uiBold
        statStdVal.font = uiBold

        val statsCard = InspectorCard().apply {
            layout = GridLayout(2, 2, 14, 2)
            add(buildStatCell(VisionDebugBundle.message("info.stats.min"), statMinVal))
            add(buildStatCell(VisionDebugBundle.message("info.stats.mean"), statMeanVal))
            add(buildStatCell(VisionDebugBundle.message("info.stats.max"), statMaxVal))
            add(buildStatCell(VisionDebugBundle.message("info.stats.std"), statStdVal))
        }

        // GridLayout(1, 2) with fixed preferred card sizes guarantees rock-solid 50/50 widths
        // that never jump or resize when pixel coordinates / values change on hover.
        val cardsRow = JPanel(GridLayout(1, 2, 6, 0)).apply {
            isOpaque = false
            add(pixelCard)
            add(statsCard)
        }

        val leftStack = JPanel(BorderLayout(0, 6)).apply {
            isOpaque = false
            add(topMetaRow, BorderLayout.NORTH)
            add(cardsRow, BorderLayout.CENTER)
        }

        statusBanner.font = uiFont
        statusBanner.border = JBUI.Borders.emptyTop(2)

        bottomInfoContainer.border = JBUI.Borders.compound(
            JBUI.Borders.customLineTop(JBColor.border()),
            JBUI.Borders.empty(6, 6, 4, 6)
        )
        bottomInfoContainer.add(leftStack, BorderLayout.CENTER)
        bottomInfoContainer.add(histogramPanel, BorderLayout.EAST)
        bottomInfoContainer.add(statusBanner, BorderLayout.SOUTH)

        add(bottomInfoContainer, BorderLayout.SOUTH)
    }

    private fun buildStatCell(keyText: String, valueLabel: JBLabel): JPanel {
        val keyLbl = JBLabel(keyText).apply {
            font = JBUI.Fonts.smallFont()
            foreground = JBColor.GRAY
        }
        return JPanel(BorderLayout(6, 0)).apply {
            isOpaque = false
            add(keyLbl, BorderLayout.WEST)
            add(valueLabel, BorderLayout.EAST)
        }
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
            batchLabel.text = VisionDebugBundle.message("viewer.batch.label", b, maxB)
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
            val rendered = lastRendered
            val geom = rendered?.geometry
            if (data != null && geom != null) {
                val valStr = data.formatPixelValue(
                    geom = geom,
                    batch = renderOptions.batchIndex,
                    y = y,
                    x = x,
                    hex = renderOptions.hexDisplay,
                    selectedChannel = renderOptions.selectedChannel
                )
                val orderTag = if (renderOptions.selectedChannel >= 0) {
                    VisionDebugBundle.message("viewer.channel.single", renderOptions.selectedChannel)
                } else if (geom.channels >= 3) {
                    renderOptions.channelOrder.name
                } else {
                    ""
                }
                cursorCoordLabel.foreground = JBColor.foreground()
                cursorCoordLabel.text = "x=$x, y=$y"
                cursorValueLabel.text = if (orderTag.isNotEmpty()) "$orderTag: $valStr" else valStr

                val img = rendered.image
                if (x in 0 until img.width && y in 0 until img.height) {
                    pixelSwatch.setColor(Color(img.getRGB(x, y), true))
                }
            }
        }

        canvas.onPixelExited = {
            cursorCoordLabel.foreground = JBColor.GRAY
            cursorCoordLabel.text = VisionDebugBundle.message("info.cursor.empty")
            cursorValueLabel.text = " "
            pixelSwatch.setColor(null)
        }

        canvas.onAutoFitChanged = { enabled ->
            if (fitToggleBtn.isSelected != enabled) {
                fitToggleBtn.isSelected = enabled
            }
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
                channelSelectCombo.addItem(VisionDebugBundle.message("viewer.channel.all", geom.channels))
                for (c in 0 until geom.channels.coerceAtMost(32)) {
                    channelSelectCombo.addItem(VisionDebugBundle.message("viewer.channel.single", c))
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
                    batchLabel.text = VisionDebugBundle.message("viewer.batch.label", batchSlider.value, geom.batchCount - 1)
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
        val precomputed = if (cachedStatsData === data &&
            cachedStatsLayout == opts.dimLayout &&
            cachedStatsBatch == opts.batchIndex &&
            cachedStatsChannel == opts.selectedChannel
        ) {
            cachedStats
        } else {
            null
        }

        ApplicationManager.getApplication().executeOnPooledThread {
            val rendered = ImageRenderer.render(data, opts, precomputedStats = precomputed)
            if (precomputed == null) {
                cachedStatsData = data
                cachedStatsLayout = opts.dimLayout
                cachedStatsBatch = opts.batchIndex
                cachedStatsChannel = opts.selectedChannel
                cachedStats = rendered.stats
            }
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
        val isIntDtype = !data.dtype.isFloat

        val devPart = if (!data.device.isNullOrBlank()) " \u00B7 ${data.device.uppercase()}" else ""
        sourceBadge.text = "${data.sourceKind.displayName}$devPart"

        dtypeBadge.text = data.dtype.displayName
        dtypeBadge.isVisible = true

        val layoutStr = if (g.isChannelFirst) "CHW" else "HWC"
        val origNote = if (!data.shape.contentEquals(data.originalShape)) {
            " " + VisionDebugBundle.message("info.sliced", data.originalShapeString())
        } else {
            ""
        }
        viewBadge.text = "${g.width}\u00D7${g.height}\u00D7${g.channels} ($layoutStr)$origNote"
        viewBadge.isVisible = true

        if (st.hasNonFinite) {
            nonFiniteBadge.text = VisionDebugBundle.message("info.stats.nonFinite", st.nanCount, st.infCount)
            nonFiniteBadge.isVisible = true
        } else {
            nonFiniteBadge.isVisible = false
        }

        statMinVal.text = formatStatNumber(st.min, isIntDtype)
        statMaxVal.text = formatStatNumber(st.max, isIntDtype)
        statMeanVal.text = String.format("%.4g", st.mean)
        statStdVal.text = String.format("%.4g", st.std)

        val sizeKb = data.rawBytes.size / 1024.0
        val sizeStr = if (sizeKb >= 1024.0) String.format("%.1f MB", sizeKb / 1024.0) else String.format("%.1f KB", sizeKb)
        val timeStr = if (data.extractionTimeMs >= 1000L) {
            String.format("%.2f s", data.extractionTimeMs / 1000.0)
        } else {
            "${data.extractionTimeMs} ms"
        }
        val extractPart = VisionDebugBundle.message("info.perf.extract", timeStr, data.transportMode, sizeStr)
        val renderPart = VisionDebugBundle.message("info.perf.render", rendered.renderTimeMs)
        perfLabel.text = "$extractPart \u00B7 $renderPart"
        perfLabel.isVisible = VisionDebugSettings.getInstance().state.showPerformanceMetrics

        val wMin = if (opts.normMode == NormMode.CUSTOM_RANGE) opts.customMin else null
        val wMax = if (opts.normMode == NormMode.CUSTOM_RANGE) opts.customMax else null
        histogramPanel.updateStats(st, wMin, wMax, isIntegerDtype = isIntDtype)
    }

    private fun formatStatNumber(v: Double, isIntDtype: Boolean): String {
        if (!v.isFinite()) return "-"
        return if (isIntDtype && abs(v - v.roundToLong()) < 1e-9) {
            v.roundToLong().toString()
        } else {
            String.format("%.4g", v)
        }
    }

    private fun exportRenderedImage() {
        val img = lastRendered?.image ?: return
        val descriptor = FileSaverDescriptor(
            VisionDebugBundle.message("export.dialog.title"),
            VisionDebugBundle.message("export.dialog.desc"),
            "png",
            "bmp"
        )
        val dialog = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
        val safeName = expression.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40).ifBlank { "pixelwatch" }
        val wrapper = dialog.save(null as com.intellij.openapi.vfs.VirtualFile?, "$safeName.png") ?: return
        val file: File = wrapper.file
        val format = if (file.extension.equals("bmp", ignoreCase = true)) "bmp" else "png"

        try {
            val toWrite = if (format == "bmp") {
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
            statusBanner.foreground = JBColor(Color(0x16A34A), Color(0x4ADE80))
            statusBanner.text = VisionDebugBundle.message("export.success", file.absolutePath)
            statusBanner.isVisible = true
            bottomInfoContainer.revalidate()
        } catch (e: Exception) {
            showError(VisionDebugBundle.message("export.failed", e.message ?: ""))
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
            statusBanner.foreground = JBColor(Color(0x16A34A), Color(0x4ADE80))
            statusBanner.text = VisionDebugBundle.message("copy.success")
            statusBanner.isVisible = true
            bottomInfoContainer.revalidate()
        } catch (e: Exception) {
            showError(VisionDebugBundle.message("copy.failed", e.message ?: ""))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Lightweight IDE-native visual primitives for the redesigned bottom info bar
    // ---------------------------------------------------------------------------------------------

    private class PillBadge(
        private val bg: Color,
        fg: Color
    ) : JBLabel() {
        init {
            foreground = fg
            font = JBUI.Fonts.smallFont().asBold()
            border = JBUI.Borders.empty(2, 7)
            isOpaque = false
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = bg
                g2.fillRoundRect(0, 0, width, height, 8, 8)
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
        }
    }

    private class InspectorCard : JPanel() {
        init {
            isOpaque = false
            border = JBUI.Borders.empty(6, 9)
        }

        // Return a fixed preferred/minimum size so content changes (e.g. cursor coordinates)
        // never cause GridLayout or parent containers to resize the cards dynamically.
        override fun getPreferredSize(): Dimension = JBUI.size(210, 50)
        override fun getMinimumSize(): Dimension = JBUI.size(160, 48)

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = JBColor(Color(0xF7F8FA), Color(0x2B2D30))
                g2.fillRoundRect(0, 0, width - 1, height - 1, 8, 8)
                g2.color = JBColor(Color(0xD8DCE3), Color(0x3E4147))
                g2.drawRoundRect(0, 0, width - 1, height - 1, 8, 8)
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
        }
    }

    private class PixelColorSwatch : JPanel() {
        private var color: Color? = null

        init {
            isOpaque = false
            preferredSize = Dimension(18, 18)
            minimumSize = Dimension(18, 18)
            maximumSize = Dimension(18, 18)
        }

        fun setColor(c: Color?) {
            if (color == c) return
            color = c
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val s = minOf(width, height) - 1
                val c = color
                if (c != null) {
                    g2.color = c
                    g2.fillRoundRect(0, 0, s, s, 4, 4)
                } else {
                    g2.color = JBColor(Color(0xE5E7EB), Color(0x393B40))
                    g2.fillRoundRect(0, 0, s, s, 4, 4)
                }
                g2.color = JBColor(Color(0x9CA3AF), Color(0x5A5D66))
                g2.drawRoundRect(0, 0, s, s, 4, 4)
            } finally {
                g2.dispose()
            }
        }
    }
}
