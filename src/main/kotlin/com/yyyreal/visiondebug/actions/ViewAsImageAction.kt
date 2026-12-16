package com.yyyreal.visiondebug.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.frame.XValue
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

        val typeHint = node.valuePresentation?.type?.takeIf { it.isNotBlank() }
            ?: resolveContainerTypeHint(node.valueContainer)
        val service = VisionDebugService.getInstance(project)

        fun dispatchInspect(expr: String) {
            val app = ApplicationManager.getApplication()
            if (app.isDispatchThread) {
                service.inspectExpression(expr, typeHint, session)
            } else {
                app.invokeLater {
                    if (!project.isDisposed) {
                        service.inspectExpression(expr, typeHint, session)
                    }
                }
            }
        }

        val promise = node.valueContainer.calculateEvaluationExpression()
        promise.onSuccess { xExpr ->
            val expr = xExpr?.expression?.takeIf { it.isNotBlank() } ?: nodeName
            dispatchInspect(expr)
        }.onError {
            dispatchInspect(nodeName)
        }
    }

    /**
     * Fallback for CLion `CidrPhysicalValue` when "Show Types" is disabled in the Variables view
     * (so `node.valuePresentation?.type` is null, while `CidrPhysicalValue.getType()` still knows it).
     */
    private fun resolveContainerTypeHint(container: XValue): String? {
        return runCatching {
            val m = container.javaClass.methods.firstOrNull {
                it.name == "getType" && it.parameterCount == 0 && it.returnType == String::class.java
            }
            (m?.invoke(container) as? String)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
