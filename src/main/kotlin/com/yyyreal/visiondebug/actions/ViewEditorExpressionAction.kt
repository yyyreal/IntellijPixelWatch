package com.yyyreal.visiondebug.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.xdebugger.XDebuggerManager
import com.yyyreal.visiondebug.ui.VisionDebugService

/**
 * Allows right-clicking a selected expression or identifier directly in the Editor
 * while paused at a breakpoint to visualize it in Vision Debug.
 */
class ViewEditorExpressionAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val session = project?.let { XDebuggerManager.getInstance(it).currentSession }
        val active = project != null && editor != null && session != null && session.isSuspended
        e.presentation.isEnabledAndVisible = active
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val session = XDebuggerManager.getInstance(project).currentSession ?: return

        val expr = extractExpressionFromEditor(editor) ?: return
        VisionDebugService.getInstance(project).inspectExpression(expr, null, session)
    }

    private fun extractExpressionFromEditor(editor: com.intellij.openapi.editor.Editor): String? {
        val selected = editor.selectionModel.selectedText?.trim()
        if (!selected.isNullOrEmpty()) return selected

        val doc = editor.document.charsSequence
        val offset = editor.caretModel.offset
        if (offset < 0 || offset > doc.length) return null

        var start = offset
        while (start > 0 && isExprChar(doc[start - 1])) start--
        var end = offset
        while (end < doc.length && isExprChar(doc[end])) end++

        return doc.subSequence(start, end).toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun isExprChar(c: Char): Boolean {
        return c.isLetterOrDigit() || c == '_' || c == '.' || c == '>' || c == '-'
    }
}
