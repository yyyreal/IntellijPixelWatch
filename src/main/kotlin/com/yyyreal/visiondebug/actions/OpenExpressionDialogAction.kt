package com.yyyreal.visiondebug.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ui.Messages
import com.intellij.xdebugger.XDebuggerManager
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import com.yyyreal.visiondebug.ui.VisionDebugService

/**
 * Prompts for any custom Python or C++ expression (e.g. `batch[0]`, `img[:, :, ::-1]`, `*mat_ptr`)
 * and visualizes it in Vision Debug.
 */
class OpenExpressionDialogAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val session = project?.let { XDebuggerManager.getInstance(it).currentSession }
        e.presentation.isEnabled = session != null && session.isSuspended
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val session = XDebuggerManager.getInstance(project).currentSession ?: return

        val expr = Messages.showInputDialog(
            project,
            VisionDebugBundle.ideMessage("dialog.inspect.prompt"),
            VisionDebugBundle.message("dialog.inspect.title"),
            Messages.getQuestionIcon()
        )?.trim()

        if (!expr.isNullOrEmpty()) {
            VisionDebugService.getInstance(project).inspectExpression(expr, null, session)
        }
    }
}
