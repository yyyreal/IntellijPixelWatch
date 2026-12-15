package com.yyyreal.visiondebug.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.yyyreal.visiondebug.model.RenderOptions
import com.yyyreal.visiondebug.model.TensorData
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.*

/**
 * Main Vision Debug Tool Window panel supporting:
 *  - Custom expression evaluation bar
 *  - Multi-tabbed visualization with Pin/Unpin & close buttons
 *  - Side-by-side & |A - B| diff comparison between any two open tabs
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
        val typeHint: String?,
        val panel: TensorViewerPanel,
        var pinned: Boolean = false
    )

    private val tabbedPane = JBTabbedPane()
    private val tabEntries = LinkedHashMap<String, TabEntry>()
    private val exprField = JBTextField()
    private val compareBtn = JButton("Compare...")

    init {
        buildHeaderBar()
        add(tabbedPane, BorderLayout.CENTER)
        showEmptyPlaceholderIfNeeded()
    }

    private fun buildHeaderBar() {
        val bar = JPanel(BorderLayout(6, 0))
        bar.border = JBUI.Borders.compound(
            JBUI.Borders.customLineBottom(JBColor.border()),
            JBUI.Borders.empty(4, 6)
        )

        exprField.emptyText.text = "Expression to visualize (e.g. img, tensor[0], *mat_ptr) — Enter to inspect"
        exprField.addActionListener { triggerInspectFromInput() }

        val inspectBtn = JButton("Inspect").apply {
            margin = JBUI.insets(2, 8)
            addActionListener { triggerInspectFromInput() }
        }
        compareBtn.apply {
            margin = JBUI.insets(2, 8)
            toolTipText = "Compare two open tabs side-by-side with |A - B| difference heatmap"
            isEnabled = false
            addActionListener { openCompareTabDialog() }
        }

        val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(inspectBtn)
            add(compareBtn)
        }

        bar.add(JBLabel("Expr:"), BorderLayout.WEST)
        bar.add(exprField, BorderLayout.CENTER)
        bar.add(rightBtns, BorderLayout.EAST)
        add(bar, BorderLayout.NORTH)
    }

    private fun triggerInspectFromInput() {
        val expr = exprField.text.trim()
        if (expr.isNotEmpty()) {
            onInspectExpression(expr)
        }
    }

    fun getOrCreateTab(expression: String, typeHint: String?): TabEntry {
        removeEmptyPlaceholderIfPresent()

        // 1. Reuse existing tab for the exact same expression
        tabEntries.values.firstOrNull { it.expression == expression }?.let { existing ->
            val idx = tabbedPane.indexOfComponent(existing.panel)
            if (idx >= 0) tabbedPane.selectedIndex = idx
            return existing
        }

        // 2. Reuse the first unpinned tab (or create new tab if all are pinned)
        val unpinned = tabEntries.values.firstOrNull { !it.pinned }
        if (unpinned != null) {
            val idx = tabbedPane.indexOfComponent(unpinned.panel)
            tabEntries.remove(unpinned.id)
            if (idx >= 0) tabbedPane.removeTabAt(idx)
        }

        val id = "${expression}_${System.nanoTime()}"
        lateinit var entry: TabEntry
        val viewer = TensorViewerPanel(
            project = project,
            expression = expression,
            typeHint = typeHint,
            onRefreshRequested = { onRefreshTab(entry) },
            onPopOutRequested = { data, opts -> openPopOutDialog(expression, data, opts) }
        )
        entry = TabEntry(id = id, expression = expression, typeHint = typeHint, panel = viewer, pinned = false)
        tabEntries[id] = entry

        val title = expression.take(28) + if (expression.length > 28) "..." else ""
        tabbedPane.addTab(title, viewer)
        val tabIdx = tabbedPane.indexOfComponent(viewer)
        tabbedPane.setTabComponentAt(tabIdx, createTabHeaderComponent(entry, title))
        tabbedPane.selectedIndex = tabIdx
        updateCompareButtonState()
        return entry
    }

    fun allTabEntries(): List<TabEntry> = tabEntries.values.toList()

    private fun createTabHeaderComponent(entry: TabEntry, title: String): JComponent {
        val header = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            isOpaque = false
        }
        val titleLabel = JBLabel(title).apply {
            toolTipText = entry.expression
        }

        val pinBtn = JButton("Pin").apply {
            font = font.deriveFont(Font.PLAIN, 10f)
            margin = JBUI.insets(0, 3)
            isFocusable = false
            isBorderPainted = false
            isContentAreaFilled = false
            foreground = JBColor.GRAY
            toolTipText = "Pin tab so new inspections open in a separate tab"
            addActionListener {
                entry.pinned = !entry.pinned
                text = if (entry.pinned) "[Pinned]" else "Pin"
                foreground = if (entry.pinned) JBColor(0x2563EB, 0x60A5FA) else JBColor.GRAY
            }
        }

        val closeBtn = JButton("x").apply {
            font = font.deriveFont(Font.BOLD, 10f)
            margin = JBUI.insets(0, 3)
            isFocusable = false
            isBorderPainted = false
            isContentAreaFilled = false
            foreground = JBColor.GRAY
            toolTipText = "Close tab"
            addActionListener {
                val idx = tabbedPane.indexOfComponent(entry.panel)
                if (idx >= 0) tabbedPane.removeTabAt(idx)
                tabEntries.remove(entry.id)
                updateCompareButtonState()
                showEmptyPlaceholderIfNeeded()
            }
        }

        header.add(titleLabel)
        header.add(pinBtn)
        header.add(closeBtn)
        return header
    }

    private fun openCompareTabDialog() {
        val ready = tabEntries.values.filter { it.panel.tensorData != null }
        if (ready.size < 2) {
            Messages.showInfoMessage(
                project,
                "Pin at least 2 loaded tabs to compare them side-by-side.",
                "Vision Debug Compare"
            )
            return
        }

        val names = ready.map { it.expression }.toTypedArray()
        val comboA = JComboBox(names)
        val comboB = JComboBox(names).apply { selectedIndex = 1 }

        val form = JPanel(FlowLayout(FlowLayout.LEFT, 8, 6)).apply {
            add(JBLabel("Image A:"))
            add(comboA)
            add(JBLabel("Image B:"))
            add(comboB)
        }

        val dialog = object : DialogWrapper(project) {
            init {
                title = "Compare Two Tensors / Images"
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

        val tabTitle = "Diff: ${entryA.expression.take(12)} vs ${entryB.expression.take(12)}"
        tabbedPane.addTab(tabTitle, comparePanel)
        val idx = tabbedPane.indexOfComponent(comparePanel)
        val closeHeader = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            isOpaque = false
            add(JBLabel(tabTitle))
            add(JButton("x").apply {
                font = font.deriveFont(Font.BOLD, 10f)
                margin = JBUI.insets(0, 3)
                isFocusable = false
                isBorderPainted = false
                isContentAreaFilled = false
                addActionListener {
                    val i = tabbedPane.indexOfComponent(comparePanel)
                    if (i >= 0) tabbedPane.removeTabAt(i)
                    showEmptyPlaceholderIfNeeded()
                }
            })
        }
        tabbedPane.setTabComponentAt(idx, closeHeader)
        tabbedPane.selectedIndex = idx
    }

    private fun openPopOutDialog(titleExpr: String, data: TensorData, opts: RenderOptions) {
        val viewer = TensorViewerPanel(project = project, expression = titleExpr, typeHint = null)
        viewer.setTensorData(data, preserveExistingOptions = false)
        viewer.applyOptions(opts)
        viewer.preferredSize = Dimension(880, 660)

        val dialog = object : DialogWrapper(project, true) {
            init {
                title = "Vision Debug — $titleExpr"
                isModal = false
                init()
            }
            override fun createCenterPanel(): JComponent = viewer
            override fun createActions(): Array<Action> = arrayOf(okAction)
        }
        dialog.show()
    }

    private fun updateCompareButtonState() {
        compareBtn.isEnabled = tabEntries.size >= 2
    }

    private fun showEmptyPlaceholderIfNeeded() {
        if (tabbedPane.tabCount > 0) return
        val placeholder = JPanel(BorderLayout()).apply {
            name = PLACEHOLDER_NAME
            val label = JBLabel(
                "<html><center>" +
                    "<b>Vision Debug</b><br/><br/>" +
                    "Pause at a breakpoint in <b>PyCharm</b> or <b>CLion</b>,<br/>" +
                    "right-click any <code>numpy.ndarray</code>, <code>torch.Tensor</code>, or <code>cv::Mat</code><br/>" +
                    "and choose <b>View in Vision Debug</b> (<code>Alt+I</code>),<br/>" +
                    "or type an expression in the bar above." +
                    "</center></html>",
                SwingConstants.CENTER
            )
            label.foreground = JBColor.GRAY
            add(label, BorderLayout.CENTER)
        }
        tabbedPane.addTab("Welcome", placeholder)
    }

    private fun removeEmptyPlaceholderIfPresent() {
        for (i in tabbedPane.tabCount - 1 downTo 0) {
            if (tabbedPane.getComponentAt(i).name == PLACEHOLDER_NAME) {
                tabbedPane.removeTabAt(i)
            }
        }
    }

    companion object {
        private const val PLACEHOLDER_NAME = "VISION_DEBUG_EMPTY_PLACEHOLDER"
    }
}
