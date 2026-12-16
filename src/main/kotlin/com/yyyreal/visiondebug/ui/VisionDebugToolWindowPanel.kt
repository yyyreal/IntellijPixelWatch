package com.yyyreal.visiondebug.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import com.yyyreal.visiondebug.model.RenderOptions
import com.yyyreal.visiondebug.model.TensorData
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.*

/**
 * Main Vision Debug Tool Window panel supporting:
 *  - Custom expression evaluation bar
 *  - Sequential adaptive-width variable cards (no Pin needed — every inspected variable gets its own card)
 *  - Side-by-side & |A - B| diff comparison between any two open cards
 *  - One-click Pop-out into floating DialogWrapper
 */
class VisionDebugToolWindowPanel(
    private val project: Project,
    private val onInspectExpression: (String) -> Unit,
    private val onRefreshTab: (TabEntry) -> Unit
) : JPanel(BorderLayout()) {

    data class TabEntry(
        val id: String,
        val expression: String,
        var typeHint: String?,
        val panel: TensorViewerPanel
    )

    private data class CardSlot(
        val id: String,
        val cardComponent: VariableCardChip,
        val contentComponent: JComponent,
        val tabEntry: TabEntry? = null
    )

    private val cardSlots = LinkedHashMap<String, CardSlot>()
    private var activeCardId: String? = null

    private val cardStripPanel = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
        isOpaque = false
    }
    private val cardStripScroll = JBScrollPane(
        cardStripPanel,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
    ).apply {
        border = JBUI.Borders.customLineBottom(JBColor.border())
        viewport.isOpaque = false
        isOpaque = false
        horizontalScrollBar.unitIncrement = 24
        preferredSize = Dimension(10, 38)
        minimumSize = Dimension(10, 38)
        // Allow mouse wheel over the card bar to scroll horizontally
        addMouseWheelListener { e ->
            val bar = horizontalScrollBar
            if (bar.isVisible) {
                bar.value += e.wheelRotation * 28
            }
        }
    }

    private val contentLayout = CardLayout()
    private val contentContainer = JPanel(contentLayout)

    private val exprField = JBTextField()
    private val compareBtn = JButton(VisionDebugBundle.message("toolwindow.btn.compare"))

    init {
        val northContainer = JPanel()
        northContainer.layout = BoxLayout(northContainer, BoxLayout.Y_AXIS)
        northContainer.add(buildHeaderBar())
        northContainer.add(cardStripScroll)
        add(northContainer, BorderLayout.NORTH)
        add(contentContainer, BorderLayout.CENTER)
        showEmptyPlaceholderIfNeeded()
    }

    private fun buildHeaderBar(): JPanel {
        val bar = JPanel(BorderLayout(6, 0))
        bar.border = JBUI.Borders.compound(
            JBUI.Borders.customLineBottom(JBColor.border()),
            JBUI.Borders.empty(4, 6)
        )

        exprField.emptyText.text = VisionDebugBundle.ideMessage("toolwindow.expr.placeholder")
        exprField.addActionListener { triggerInspectFromInput() }

        val inspectBtn = JButton(VisionDebugBundle.message("toolwindow.btn.inspect")).apply {
            margin = JBUI.insets(2, 8)
            addActionListener { triggerInspectFromInput() }
        }
        compareBtn.apply {
            margin = JBUI.insets(2, 8)
            toolTipText = VisionDebugBundle.message("toolwindow.btn.compare.tooltip")
            isEnabled = false
            addActionListener { openCompareTabDialog() }
        }

        val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(inspectBtn)
            add(compareBtn)
        }

        bar.add(JBLabel(VisionDebugBundle.message("toolwindow.expr.label")), BorderLayout.WEST)
        bar.add(exprField, BorderLayout.CENTER)
        bar.add(rightBtns, BorderLayout.EAST)
        return bar
    }

    private fun triggerInspectFromInput() {
        val expr = exprField.text.trim()
        if (expr.isNotEmpty()) {
            onInspectExpression(expr)
        }
    }

    /**
     * Focuses the existing card for [expression] if already open, or appends a new adaptive-width
     * variable card to the strip without overwriting previously opened variables.
     */
    fun getOrCreateTab(expression: String, typeHint: String?): TabEntry {
        removeEmptyPlaceholderIfPresent()

        // Reuse existing card if the exact same expression is already displayed
        cardSlots.values.firstOrNull { it.tabEntry?.expression == expression }?.let { existingSlot ->
            val existing = existingSlot.tabEntry!!
            if (!typeHint.isNullOrBlank()) {
                existing.typeHint = typeHint
            }
            selectCard(existingSlot.id)
            return existing
        }

        val id = "var_${System.nanoTime()}"
        lateinit var entry: TabEntry
        val viewer = TensorViewerPanel(
            project = project,
            expression = expression,
            typeHint = typeHint,
            onRefreshRequested = { onRefreshTab(entry) },
            onPopOutRequested = { data, opts -> openPopOutDialog(expression, data, opts) }
        )
        entry = TabEntry(id = id, expression = expression, typeHint = typeHint, panel = viewer)

        val tooltip = if (!typeHint.isNullOrBlank()) "$expression  ($typeHint)" else expression
        val chip = VariableCardChip(
            title = expression,
            tooltip = tooltip,
            onSelect = { selectCard(id) },
            onClose = { closeCard(id) }
        )

        val slot = CardSlot(id = id, cardComponent = chip, contentComponent = viewer, tabEntry = entry)
        cardSlots[id] = slot
        cardStripPanel.add(chip)
        contentContainer.add(viewer, id)
        cardStripScroll.isVisible = true
        selectCard(id)
        updateCompareButtonState()
        return entry
    }

    fun allTabEntries(): List<TabEntry> = cardSlots.values.mapNotNull { it.tabEntry }

    private fun selectCard(id: String) {
        if (!cardSlots.containsKey(id)) return
        activeCardId = id
        for ((slotId, slot) in cardSlots) {
            slot.cardComponent.setSelected(slotId == id)
        }
        contentLayout.show(contentContainer, id)
        cardStripPanel.revalidate()
        cardStripPanel.repaint()
        // Scroll the selected card into view
        SwingUtilities.invokeLater {
            val comp = cardSlots[id]?.cardComponent ?: return@invokeLater
            cardStripPanel.scrollRectToVisible(comp.bounds)
        }
    }

    private fun closeCard(id: String) {
        val removed = cardSlots.remove(id) ?: return
        val wasActive = activeCardId == id
        cardStripPanel.remove(removed.cardComponent)
        contentContainer.remove(removed.contentComponent)

        if (cardSlots.isEmpty()) {
            activeCardId = null
            showEmptyPlaceholderIfNeeded()
        } else if (wasActive) {
            val nextId = cardSlots.keys.last()
            selectCard(nextId)
        }
        cardStripPanel.revalidate()
        cardStripPanel.repaint()
        contentContainer.revalidate()
        contentContainer.repaint()
        updateCompareButtonState()
    }

    private fun openCompareTabDialog() {
        val ready = allTabEntries().filter { it.panel.tensorData != null }
        if (ready.size < 2) {
            Messages.showInfoMessage(
                project,
                VisionDebugBundle.message("compare.needTwo"),
                VisionDebugBundle.message("compare.dialog.title")
            )
            return
        }

        val names = ready.map { it.expression }.toTypedArray()
        val comboA = JComboBox(names)
        val comboB = JComboBox(names).apply { selectedIndex = 1 }

        val form = JPanel(FlowLayout(FlowLayout.LEFT, 8, 6)).apply {
            add(JBLabel(VisionDebugBundle.message("compare.label.imageA")))
            add(comboA)
            add(JBLabel(VisionDebugBundle.message("compare.label.imageB")))
            add(comboB)
        }

        val dialog = object : DialogWrapper(project) {
            init {
                title = VisionDebugBundle.message("compare.dialog.title")
                init()
            }
            override fun createCenterPanel(): JComponent = form
        }
        if (!dialog.showAndGet()) return

        val entryA = ready[comboA.selectedIndex]
        val entryB = ready[comboB.selectedIndex]
        val dataA = entryA.panel.tensorData ?: return
        val dataB = entryB.panel.tensorData ?: return

        val comparePanel = CompareViewPanel(
            labelA = entryA.expression,
            dataA = dataA,
            optA = entryA.panel.renderOptions,
            labelB = entryB.expression,
            dataB = dataB,
            optB = entryB.panel.renderOptions
        )

        val tabTitle = VisionDebugBundle.message(
            "compare.tab.title",
            entryA.expression.take(14),
            entryB.expression.take(14)
        )
        val id = "diff_${System.nanoTime()}"
        val chip = VariableCardChip(
            title = tabTitle,
            tooltip = "${entryA.expression} vs ${entryB.expression}",
            onSelect = { selectCard(id) },
            onClose = { closeCard(id) }
        )

        removeEmptyPlaceholderIfPresent()
        val slot = CardSlot(id = id, cardComponent = chip, contentComponent = comparePanel, tabEntry = null)
        cardSlots[id] = slot
        cardStripPanel.add(chip)
        contentContainer.add(comparePanel, id)
        cardStripScroll.isVisible = true
        selectCard(id)
    }

    private fun openPopOutDialog(titleExpr: String, data: TensorData, opts: RenderOptions) {
        val viewer = TensorViewerPanel(project = project, expression = titleExpr, typeHint = null)
        viewer.setTensorData(data, preserveExistingOptions = false)
        viewer.applyOptions(opts)
        viewer.preferredSize = Dimension(920, 680)

        val dialog = object : DialogWrapper(project, true) {
            init {
                title = VisionDebugBundle.message("popout.title", titleExpr)
                isModal = false
                init()
            }
            override fun createCenterPanel(): JComponent = viewer
            override fun createActions(): Array<Action> = arrayOf(okAction)
        }
        dialog.show()
    }

    private fun updateCompareButtonState() {
        compareBtn.isEnabled = allTabEntries().size >= 2
    }

    private fun showEmptyPlaceholderIfNeeded() {
        if (cardSlots.isNotEmpty()) return
        cardStripScroll.isVisible = false
        val hasPlaceholder = contentContainer.components.any { it.name == PLACEHOLDER_NAME }
        if (!hasPlaceholder) {
            val placeholder = JPanel(BorderLayout()).apply {
                name = PLACEHOLDER_NAME
                val label = JBLabel(
                    VisionDebugBundle.ideMessage("toolwindow.welcome.html"),
                    SwingConstants.CENTER
                )
                label.foreground = JBColor.GRAY
                add(label, BorderLayout.CENTER)
            }
            contentContainer.add(placeholder, PLACEHOLDER_NAME)
        }
        contentLayout.show(contentContainer, PLACEHOLDER_NAME)
        revalidate()
        repaint()
    }

    private fun removeEmptyPlaceholderIfPresent() {
        for (comp in contentContainer.components.toList()) {
            if (comp.name == PLACEHOLDER_NAME) {
                contentContainer.remove(comp)
            }
        }
    }

    /**
     * Compact, rounded variable card chip whose width adapts tightly to the variable name length.
     * Supports click to select, close icon with hover highlight, and middle-click to close.
     */
    private class VariableCardChip(
        title: String,
        tooltip: String,
        private val onSelect: () -> Unit,
        private val onClose: () -> Unit
    ) : JPanel() {

        private var selectedState = false
        private var hovered = false

        private val titleLabel = JBLabel(formatLabel(title)).apply {
            toolTipText = tooltip
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        }

        private val closeLabel = JBLabel(AllIcons.Actions.Close).apply {
            toolTipText = VisionDebugBundle.message("toolwindow.tab.close.tooltip", title)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            border = JBUI.Borders.empty(0, 2, 0, 0)
            preferredSize = Dimension(16, 16)
            minimumSize = Dimension(16, 16)
            maximumSize = Dimension(16, 16)
        }

        init {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            isOpaque = false
            border = JBUI.Borders.empty(4, 10, 4, 6)
            toolTipText = tooltip
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

            add(titleLabel)
            add(Box.createHorizontalStrut(6))
            add(closeLabel)

            val selectMouse = object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    if (SwingUtilities.isMiddleMouseButton(e)) {
                        onClose()
                    } else if (SwingUtilities.isLeftMouseButton(e)) {
                        onSelect()
                    }
                }

                override fun mouseEntered(e: MouseEvent) {
                    hovered = true
                    repaint()
                }

                override fun mouseExited(e: MouseEvent) {
                    hovered = false
                    repaint()
                }
            }
            addMouseListener(selectMouse)
            titleLabel.addMouseListener(selectMouse)

            closeLabel.addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e) || SwingUtilities.isMiddleMouseButton(e)) {
                        onClose()
                    }
                }

                override fun mouseEntered(e: MouseEvent) {
                    hovered = true
                    closeLabel.icon = AllIcons.Actions.CloseHovered
                    repaint()
                }

                override fun mouseExited(e: MouseEvent) {
                    hovered = false
                    closeLabel.icon = AllIcons.Actions.Close
                    repaint()
                }
            })
        }

        fun setSelected(selected: Boolean) {
            if (selectedState == selected) return
            selectedState = selected
            titleLabel.font = titleLabel.font.deriveFont(if (selected) Font.BOLD else Font.PLAIN)
            revalidate()
            repaint()
        }

        override fun getPreferredSize(): Dimension {
            val fm = titleLabel.getFontMetrics(titleLabel.font.deriveFont(Font.BOLD))
            val textW = fm.stringWidth(titleLabel.text).coerceIn(18, MAX_TEXT_WIDTH)
            val insets = insets
            val w = insets.left + textW + 6 + 16 + insets.right
            val h = maxOf(26, fm.height + insets.top + insets.bottom)
            return Dimension(w, h)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val arc = 10
                val bg = when {
                    selectedState -> JBColor(Color(0xE8F0FE), Color(0x2E436E))
                    hovered -> JBColor(Color(0xECEEF2), Color(0x35383E))
                    else -> JBColor(Color(0xF5F6F8), Color(0x2B2D30))
                }
                val borderCol = when {
                    selectedState -> JBColor(Color(0x3574F0), Color(0x548AF7))
                    hovered -> JBColor(Color(0xB8C0CC), Color(0x525660))
                    else -> JBColor(Color(0xD5D8DF), Color(0x3F424A))
                }
                g2.color = bg
                g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
                g2.color = borderCol
                g2.stroke = BasicStroke(if (selectedState) 1.3f else 1.0f)
                g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
        }

        companion object {
            private const val MAX_TEXT_WIDTH = 200
            private const val MAX_CHARS = 30

            private fun formatLabel(raw: String): String {
                val s = raw.trim()
                return if (s.length > MAX_CHARS) s.take(MAX_CHARS - 1) + "\u2026" else s
            }
        }
    }

    companion object {
        private const val PLACEHOLDER_NAME = "VISION_DEBUG_EMPTY_PLACEHOLDER"
    }
}
