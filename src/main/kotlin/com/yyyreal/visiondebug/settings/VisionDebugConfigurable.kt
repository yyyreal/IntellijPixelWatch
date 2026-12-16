package com.yyyreal.visiondebug.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.UIUtil
import com.yyyreal.visiondebug.i18n.UiLanguage
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import com.yyyreal.visiondebug.model.ColormapType
import com.yyyreal.visiondebug.ui.VisionDebugService
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel

class VisionDebugConfigurable : Configurable {

    private var panel: JPanel? = null
    private lateinit var languageCombo: ComboBox<UiLanguage>
    private lateinit var numpyBgrCheck: JBCheckBox
    private lateinit var autoRefreshCheck: JBCheckBox
    private lateinit var fastLocalCheck: JBCheckBox
    private lateinit var pixelOverlayCheck: JBCheckBox
    private lateinit var showPerfCheck: JBCheckBox
    private lateinit var maxSizeSpinner: JSpinner
    private lateinit var timeoutSpinner: JSpinner
    private lateinit var colormapCombo: ComboBox<ColormapType>

    override fun getDisplayName(): String = VisionDebugBundle.message("settings.title")

    override fun createComponent(): JComponent {
        languageCombo = ComboBox(UiLanguage.entries.toTypedArray()).apply {
            renderer = SimpleListCellRenderer.create("") { lang ->
                if (lang != null) VisionDebugBundle.displayName(lang) else ""
            }
        }
        val langHint = JBLabel(VisionDebugBundle.message("settings.language.hint")).apply {
            foreground = UIUtil.getContextHelpForeground()
            font = UIUtil.getLabelFont(UIUtil.FontSize.SMALL)
        }

        numpyBgrCheck = JBCheckBox(VisionDebugBundle.message("settings.numpyBgr"))
        autoRefreshCheck = JBCheckBox(VisionDebugBundle.message("settings.autoRefresh"))
        fastLocalCheck = JBCheckBox(VisionDebugBundle.message("settings.fastLocal"))
        pixelOverlayCheck = JBCheckBox(VisionDebugBundle.message("settings.pixelOverlay"))
        showPerfCheck = JBCheckBox(VisionDebugBundle.message("settings.showPerformance"))
        maxSizeSpinner = JSpinner(SpinnerNumberModel(256, 4, 2048, 32))
        timeoutSpinner = JSpinner(SpinnerNumberModel(15, 3, 120, 1))
        colormapCombo = ComboBox(ColormapType.entries.toTypedArray()).apply {
            renderer = SimpleListCellRenderer.create("") { cm ->
                if (cm != null) VisionDebugBundle.displayName(cm) else ""
            }
        }

        panel = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel(VisionDebugBundle.message("settings.language")), languageCombo, 1, false)
            .addComponentToRightColumn(langHint)
            .addSeparator(8)
            .addComponent(numpyBgrCheck)
            .addComponent(autoRefreshCheck)
            .addComponent(fastLocalCheck)
            .addComponent(pixelOverlayCheck)
            .addComponent(showPerfCheck)
            .addLabeledComponent(JBLabel(VisionDebugBundle.message("settings.defaultColormap")), colormapCombo, 1, false)
            .addLabeledComponent(JBLabel(VisionDebugBundle.message("settings.maxTransferSize")), maxSizeSpinner, 1, false)
            .addLabeledComponent(JBLabel(VisionDebugBundle.message("settings.evalTimeout")), timeoutSpinner, 1, false)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        reset()
        return panel!!
    }

    override fun isModified(): Boolean {
        val s = VisionDebugSettings.getInstance().state
        return (languageCombo.selectedItem as? UiLanguage)?.code != s.uiLanguage ||
            numpyBgrCheck.isSelected != s.defaultNumpyBgr ||
            autoRefreshCheck.isSelected != s.defaultAutoRefresh ||
            fastLocalCheck.isSelected != s.preferFastLocalFileTransfer ||
            pixelOverlayCheck.isSelected != s.showPixelValuesOnZoom ||
            showPerfCheck.isSelected != s.showPerformanceMetrics ||
            (maxSizeSpinner.value as Int) != s.maxTransferSizeMb ||
            (timeoutSpinner.value as Int) != s.evaluationTimeoutSeconds ||
            (colormapCombo.selectedItem as? ColormapType)?.name != s.defaultColormap
    }

    override fun apply() {
        val s = VisionDebugSettings.getInstance().state
        s.uiLanguage = (languageCombo.selectedItem as? UiLanguage)?.code ?: UiLanguage.AUTO.code
        s.defaultNumpyBgr = numpyBgrCheck.isSelected
        s.defaultAutoRefresh = autoRefreshCheck.isSelected
        s.preferFastLocalFileTransfer = fastLocalCheck.isSelected
        s.showPixelValuesOnZoom = pixelOverlayCheck.isSelected
        s.showPerformanceMetrics = showPerfCheck.isSelected
        s.maxTransferSizeMb = maxSizeSpinner.value as Int
        s.evaluationTimeoutSeconds = timeoutSpinner.value as Int
        s.defaultColormap = (colormapCombo.selectedItem as? ColormapType)?.name ?: ColormapType.GRAY.name

        // Immediately reflect performance visibility toggle on all open tool windows
        for (project in ProjectManager.getInstance().openProjects) {
            if (!project.isDisposed) {
                runCatching { VisionDebugService.getInstance(project).applyDisplaySettings() }
            }
        }
    }

    override fun reset() {
        val s = VisionDebugSettings.getInstance().state
        languageCombo.selectedItem = UiLanguage.fromCode(s.uiLanguage)
        numpyBgrCheck.isSelected = s.defaultNumpyBgr
        autoRefreshCheck.isSelected = s.defaultAutoRefresh
        fastLocalCheck.isSelected = s.preferFastLocalFileTransfer
        pixelOverlayCheck.isSelected = s.showPixelValuesOnZoom
        showPerfCheck.isSelected = s.showPerformanceMetrics
        maxSizeSpinner.value = s.maxTransferSizeMb
        timeoutSpinner.value = s.evaluationTimeoutSeconds
        colormapCombo.selectedItem = runCatching { ColormapType.valueOf(s.defaultColormap) }.getOrDefault(ColormapType.GRAY)
    }

    override fun disposeUIResources() {
        panel = null
    }
}
