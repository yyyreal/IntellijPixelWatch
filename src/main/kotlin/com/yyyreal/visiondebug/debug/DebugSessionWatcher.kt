package com.yyyreal.visiondebug.debug

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebugSessionListener
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerManagerListener
import java.util.Collections
import java.util.WeakHashMap

/**
 * Watches active debug sessions in a project and notifies registered listeners
 * whenever execution pauses (step over/into/breakpoint hit), powering Auto-Refresh.
 */
class DebugSessionWatcher(
    private val project: Project,
    private val onSessionPaused: (XDebugSession) -> Unit
) : Disposable {

    private val attachedSessions = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<XDebugSession, Boolean>())
    )

    init {
        val connection = project.messageBus.connect(this)
        connection.subscribe(XDebuggerManager.TOPIC, object : XDebuggerManagerListener {
            override fun processStarted(debugProcess: XDebugProcess) {
                attachToSession(debugProcess.session)
            }
        })

        // Attach to any sessions already running
        XDebuggerManager.getInstance(project).debugSessions.forEach { attachToSession(it) }
    }

    fun attachToSession(session: XDebugSession) {
        if (!attachedSessions.add(session)) return
        session.addSessionListener(object : XDebugSessionListener {
            override fun sessionPaused() {
                onSessionPaused(session)
            }
        }, this)
    }

    override fun dispose() {
        attachedSessions.clear()
    }
}
