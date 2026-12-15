package com.yyyreal.visiondebug.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.FormBuilder
import com.yyyreal.visiondebug.model.ColormapType
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel

class VisionDebugConfigurable : Configurable {

    private var panel: JPanel? = null
    private lateinit var numpyBgrCheck: JBCheckBox
    private lateinit var autoRefreshCheck: JBCheckBox
    private lateinit var fastLocalCheck: JBCheckBox
    private lateinit var pixelOverlayCheck: JBCheckBox
    private lateinit var maxSizeSpinner: JSpinner
    private lateinit var timeoutSpinner: JSpinner
    private lateinit var colormapCombo: ComboBox<ColormapType>

    override fun getDisplayName(): String = "Vision Debug"

    override fun createComponent(): JComponent {
        numpyBgrCheck = JBCheckBox("Default NumPy 3/4-channel images to BGR (OpenCV convention)")
        autoRefreshCheck = JBCheckBox("Auto-refresh open tabs when debugger steps/pauses")
        fastLocalCheck = JBCheckBox("Use ultra-fast local binary file transfer (auto-falls back to zlib+base64 for remote SSH/Docker/WSL)")
        pixelOverlayCheck = JBCheckBox("Show pixel grid & numeric values when zoomed in (>= 28x)")
        maxSizeSpinner = JSpinner(SpinnerNumberModel(256, 4, 2048, 32))
        timeoutSpinner = JSpinner(SpinnerNumberModel(15, 3, 120, 1))
        colormapCombo = ComboBox(ColormapType.entries.toTypedArray())

        panel = FormBuilder.createFormBuilder()
            .addComponent(numpyBgrCheck)
            .addComponent(autoRefreshCheck)
            .addComponent(fastLocalCheck)
            .addComponent(pixelOverlayCheck)
            .addLabeledComponent(JBLabel("Default single-channel colormap:"), colormapCombo, 1, false)
            .addLabeledComponent(JBLabel("Max tensor transfer size (MB):"), maxSizeSpinner, 1, false)
            .addLabeledComponent(JBLabel("Debugger evaluation timeout (s):"), timeoutSpinner, 1, false)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        reset()
        return panel!!
    }

    override fun isModified(): Boolean {
        val s = VisionDebugSettings.getInstance().state
        return numpyBgrCheck.isSelected != s.defaultNumpyBgr ||
            autoRefreshCheck.isSelected != s.defaultAutoRefresh ||
            fastLocalCheck.isSelected != s.preferFastLocalFileTransfer ||
            pixelOverlayCheck.isSelected != s.showPixelValuesOnZoom ||
            (maxSizeSpinner.value as Int) != s.maxTransferSizeMb ||
            (timeoutSpinner.value as Int) != s.evaluationTimeoutSeconds ||
            (colormapCombo.selectedItem as? ColormapType)?.name != s.defaultColormap
    }

    override fun apply() {
        val s = VisionDebugSettings.getInstance().state
        s.defaultNumpyBgr = numpyBgrCheck.isSelected
        s.defaultAutoRefresh = autoRefreshCheck.isSelected
        s.preferFastLocalFileTransfer = fastLocalCheck.isSelected
        s.showPixelValuesOnZoom = pixelOverlayCheck.isSelected
        s.maxTransferSizeMb = maxSizeSpinner.value as Int
        s.evaluationTimeoutSeconds = timeoutSpinner.value as Int
        s.defaultColormap = (colormapCombo.selectedItem as? ColormapType)?.name ?: ColormapType.GRAY.name
    }

    override fun reset() {
        val s = VisionDebugSettings.getInstance().state
        numpyBgrCheck.isSelected = s.defaultNumpyBgr
        autoRefreshCheck.isSelected = s.defaultAutoRefresh
        fastLocalCheck.isSelected = s.preferFastLocalFileTransfer
        pixelOverlayCheck.isSelected = s.showPixelValuesOnZoom
        maxSizeSpinner.value = s.maxTransferSizeMb
        timeoutSpinner.value = s.evaluationTimeoutSeconds
        colormapCombo.selectedItem = runCatching { ColormapType.valueOf(s.defaultColormap) }.getOrDefault(ColormapType.GRAY)
    }

    override fun disposeUIResources() {
        panel = null
    }
}
