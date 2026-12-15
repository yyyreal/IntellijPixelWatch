package com.yyyreal.visiondebug.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.impl.ui.tree.actions.XDebuggerTreeActionBase
import com.intellij.xdebugger.impl.ui.tree.nodes.XValueNodeImpl
import com.yyyreal.visiondebug.ui.VisionDebugService

/**
 * Context-menu & Alt+I shortcut action on variables in the Debug Variables / Watches tree.
 * Works seamlessly in both PyCharm (NumPy / PyTorch) and CLion (OpenCV cv::Mat).
 */
class ViewAsImageAction : XDebuggerTreeActionBase() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun isEnabled(node: XValueNodeImpl, e: AnActionEvent): Boolean {
        val project = e.project ?: return false
        val session = XDebuggerManager.getInstance(project).currentSession ?: return false
        if (!session.isSuspended) return false
        val name = node.name
        return !name.isNullOrBlank()
    }

    override fun perform(node: XValueNodeImpl, nodeName: String, e: AnActionEvent) {
        val project = e.project ?: return
        val session = XDebuggerManager.getInstance(project).currentSession ?: return

        val typeHint = node.valuePresentation?.type
        val service = VisionDebugService.getInstance(project)

        val promise = node.valueContainer.calculateEvaluationExpression()
        promise.onSuccess { xExpr ->
            val expr = xExpr?.expression?.takeIf { it.isNotBlank() } ?: nodeName
            service.inspectExpression(expr, typeHint, session)
        }.onError {
            service.inspectExpression(nodeName, typeHint, session)
        }
    }
}
