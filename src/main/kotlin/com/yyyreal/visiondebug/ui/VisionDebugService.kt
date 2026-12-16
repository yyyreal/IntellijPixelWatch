package com.yyyreal.visiondebug.ui

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import com.yyyreal.visiondebug.debug.DebugSessionWatcher
import com.yyyreal.visiondebug.debug.ExtractionManager
import com.yyyreal.visiondebug.debug.ExtractionResult
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import javax.swing.SwingUtilities

/**
 * Project-level coordinator for the Vision Debug Tool Window, extraction lifecycle,
 * and automatic refresh when the debugger pauses on a step or breakpoint.
 */
class VisionDebugService(private val project: Project) : Disposable {

    private var toolWindowPanel: VisionDebugToolWindowPanel? = null
    private val watcher = DebugSessionWatcher(project) { session ->
        handleSessionPaused(session)
    }

    init {
        Disposer.register(this, watcher)
    }

    fun getOrCreateToolWindowPanel(): VisionDebugToolWindowPanel {
        val existing = toolWindowPanel
        if (existing != null) return existing
        val created = VisionDebugToolWindowPanel(
            project = project,
            onInspectExpression = { expr -> inspectExpression(expr, null, null) },
            onRefreshTab = { entry -> refreshEntry(entry, null) }
        )
        toolWindowPanel = created
        return created
    }

    fun inspectExpression(
        expression: String,
        typeHint: String? = null,
        explicitSession: XDebugSession? = null
    ) {
        val session = explicitSession ?: XDebuggerManager.getInstance(project).currentSession
        if (session == null) {
            notify(VisionDebugBundle.ideMessage("notify.noSession"), NotificationType.WARNING)
            return
        }
        watcher.attachToSession(session)

        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
        toolWindow?.show {
            val panel = getOrCreateToolWindowPanel()
            val entry = panel.getOrCreateTab(expression.trim(), typeHint)
            extractIntoTab(session, entry, preserveOptions = false)
        } ?: run {
            val panel = getOrCreateToolWindowPanel()
            val entry = panel.getOrCreateTab(expression.trim(), typeHint)
            extractIntoTab(session, entry, preserveOptions = false)
        }
    }

    private fun refreshEntry(entry: VisionDebugToolWindowPanel.TabEntry, explicitSession: XDebugSession?) {
        val session = explicitSession ?: XDebuggerManager.getInstance(project).currentSession
        if (session == null) {
            SwingUtilities.invokeLater {
                entry.panel.showError(VisionDebugBundle.message("error.noSession"))
            }
            return
        }
        extractIntoTab(session, entry, preserveOptions = true)
    }

    fun applyDisplaySettings() {
        val panel = toolWindowPanel ?: return
        SwingUtilities.invokeLater {
            for (entry in panel.allTabEntries()) {
                entry.panel.refreshDisplaySettings()
            }
        }
    }

    private fun handleSessionPaused(session: XDebugSession) {
        val panel = toolWindowPanel ?: return
        SwingUtilities.invokeLater {
            val entries = panel.allTabEntries().filter { it.panel.isAutoRefreshEnabled() }
            for (entry in entries) {
                extractIntoTab(session, entry, preserveOptions = true)
            }
        }
    }

    private fun extractIntoTab(
        session: XDebugSession,
        entry: VisionDebugToolWindowPanel.TabEntry,
        preserveOptions: Boolean
    ) {
        SwingUtilities.invokeLater {
            entry.panel.setLoading(VisionDebugBundle.message("status.extracting", entry.expression))
        }
        ExtractionManager.extractAsync(
            session = session,
            expression = entry.expression,
            typeHint = entry.typeHint
        ) { result ->
            SwingUtilities.invokeLater {
                when (result) {
                    is ExtractionResult.Success -> {
                        entry.panel.setTensorData(result.data, preserveExistingOptions = preserveOptions)
                    }
                    is ExtractionResult.Failure -> {
                        entry.panel.showError(result.message)
                    }
                }
            }
        }
    }

    private fun notify(message: String, type: NotificationType) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(TOOL_WINDOW_ID)
            .createNotification(TOOL_WINDOW_ID, message, type)
            .notify(project)
    }

    override fun dispose() {
        toolWindowPanel = null
    }

    companion object {
        const val TOOL_WINDOW_ID = "PixelWatch"

        fun getInstance(project: Project): VisionDebugService =
            project.getService(VisionDebugService::class.java)
    }
}
