package com.yyyreal.visiondebug.debug

import com.intellij.openapi.application.ApplicationManager
import com.intellij.xdebugger.XDebugSession
import com.yyyreal.visiondebug.settings.VisionDebugSettings

/**
 * Coordinates asynchronous extraction on background threads so the IDE UI never freezes.
 */
object ExtractionManager {

    private val pythonExtractor = PythonExtractor()
    private val openCvExtractor = OpenCvMatExtractor()

    fun extractAsync(
        session: XDebugSession,
        expression: String,
        typeHint: String? = null,
        onComplete: (ExtractionResult) -> Unit
    ) {
        val settings = VisionDebugSettings.getInstance().state
        val request = ExtractionRequest(
            expression = expression.trim(),
            typeHint = typeHint,
            preferFastLocal = settings.preferFastLocalFileTransfer,
            maxTransferBytes = settings.maxTransferSizeMb.toLong().coerceAtLeast(1L) * 1024L * 1024L,
            timeoutSeconds = settings.evaluationTimeoutSeconds.coerceIn(3, 120)
        )

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = extractSync(session, request)
            onComplete(result)
        }
    }

    fun extractSync(session: XDebugSession, request: ExtractionRequest): ExtractionResult {
        if (request.expression.isBlank()) {
            return ExtractionResult.Failure("Expression is empty.")
        }
        val kind = DebuggerDetector.detect(session)
        return when (kind) {
            DebuggerKind.PYTHON -> pythonExtractor.extract(session, request)
            DebuggerKind.CPP -> openCvExtractor.extract(session, request)
            DebuggerKind.UNKNOWN -> {
                // Smart heuristic based on type hint if debugger class name wasn't recognized
                val hint = request.typeHint?.lowercase() ?: ""
                if (hint.contains("cv::mat") || hint.contains("mat")) {
                    openCvExtractor.extract(session, request)
                } else {
                    val pyRes = pythonExtractor.extract(session, request)
                    if (pyRes is ExtractionResult.Success) pyRes
                    else openCvExtractor.extract(session, request)
                }
            }
        }
    }
}
