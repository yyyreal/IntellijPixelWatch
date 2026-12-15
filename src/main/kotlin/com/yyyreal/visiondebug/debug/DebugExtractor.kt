package com.yyyreal.visiondebug.debug

import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
import com.intellij.xdebugger.frame.*
import com.intellij.xdebugger.frame.presentation.XValuePresentation
import com.yyyreal.visiondebug.model.TensorData
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.Icon

enum class DebuggerKind {
    PYTHON,
    CPP,
    UNKNOWN
}

data class ExtractionRequest(
    val expression: String,
    val typeHint: String? = null,
    val preferFastLocal: Boolean = true,
    val maxTransferBytes: Long = 256L * 1024L * 1024L,
    val timeoutSeconds: Int = 15
)

sealed class ExtractionResult {
    data class Success(val data: TensorData) : ExtractionResult()
    data class Failure(val message: String, val cause: Throwable? = null) : ExtractionResult()
}

interface DebugExtractor {
    fun extract(session: XDebugSession, request: ExtractionRequest): ExtractionResult
}

object DebuggerDetector {
    fun detect(session: XDebugSession): DebuggerKind {
        val processClass = session.debugProcess.javaClass.name.lowercase()
        if (processClass.contains("python") || processClass.contains("pydev")) {
            return DebuggerKind.PYTHON
        }
        if (processClass.contains("cidr") ||
            processClass.contains("clion") ||
            processClass.contains("gdb") ||
            processClass.contains("lldb") ||
            processClass.contains("cpp")
        ) {
            return DebuggerKind.CPP
        }
        val ext = session.currentPosition?.file?.extension?.lowercase()
        return when (ext) {
            "py", "pyw", "ipynb", "pyx" -> DebuggerKind.PYTHON
            "c", "cc", "cpp", "cxx", "h", "hh", "hpp", "hxx", "cu", "cuh" -> DebuggerKind.CPP
            else -> DebuggerKind.UNKNOWN
        }
    }
}

/**
 * Reliable, non-blocking helper to evaluate an expression via IntelliJ's public XDebuggerEvaluator API
 * and retrieve the complete untruncated string representation (handling XFullValueEvaluator).
 */
object XDebuggerEvalHelper {

    fun evaluateToString(
        session: XDebugSession,
        expression: String,
        timeoutSeconds: Int = 15
    ): String {
        val frame = session.currentStackFrame
            ?: throw IllegalStateException("No active stack frame. Pause at a breakpoint first.")
        val evaluator = frame.evaluator
            ?: throw IllegalStateException("Debugger does not provide an expression evaluator in this context.")

        val evalFuture = CompletableFuture<XValue>()
        evaluator.evaluate(
            expression,
            object : XDebuggerEvaluator.XEvaluationCallback {
                override fun evaluated(result: XValue) {
                    evalFuture.complete(result)
                }

                override fun errorOccurred(errorMessage: String) {
                    evalFuture.completeExceptionally(RuntimeException("Evaluation failed: $errorMessage"))
                }
            },
            session.currentPosition
        )

        val xValue = evalFuture.get(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        return readFullString(xValue, timeoutSeconds)
    }

    fun readFullString(xValue: XValue, timeoutSeconds: Int = 15): String {
        return readFullStringSafe(xValue, timeoutSeconds)
    }

    private fun readFullStringSafe(xValue: XValue, timeoutSeconds: Int): String {
        val presentationFuture = CompletableFuture<Pair<String, XFullValueEvaluator?>>()
        var capturedFullEval: XFullValueEvaluator? = null

        val node = object : XValueNode {
            override fun setPresentation(icon: Icon?, type: String?, value: String, hasChildren: Boolean) {
                if (!presentationFuture.isDone) {
                    presentationFuture.complete(value to capturedFullEval)
                }
            }

            override fun setPresentation(icon: Icon?, presentation: XValuePresentation, hasChildren: Boolean) {
                val sb = StringBuilder()
                presentation.renderValue(object : XValuePresentation.XValueTextRenderer {
                    override fun renderValue(value: String) { sb.append(value) }
                    override fun renderStringValue(value: String) { sb.append(value) }
                    override fun renderNumericValue(value: String) { sb.append(value) }
                    override fun renderKeywordValue(value: String) { sb.append(value) }
                    override fun renderValue(value: String, key: com.intellij.openapi.editor.colors.TextAttributesKey) { sb.append(value) }
                    override fun renderStringValue(value: String, additionalSpecialCharsToHighlight: String?, maxLength: Int) { sb.append(value) }
                    override fun renderComment(comment: String) {}
                    override fun renderSpecialSymbol(symbol: String) { sb.append(symbol) }
                    override fun renderError(error: String) { sb.append(error) }
                })
                if (!presentationFuture.isDone) {
                    presentationFuture.complete(sb.toString() to capturedFullEval)
                }
            }

            override fun setFullValueEvaluator(fullValueEvaluator: XFullValueEvaluator) {
                capturedFullEval = fullValueEvaluator
            }

            override fun isObsolete(): Boolean = false
        }

        xValue.computePresentation(node, XValuePlace.TREE)
        val (shortVal, evalBefore) = presentationFuture.get(timeoutSeconds.toLong(), TimeUnit.SECONDS)

        val fullEval = capturedFullEval ?: evalBefore
        if (fullEval != null && (shortVal.endsWith("...") || shortVal.length > 200)) {
            val fullFuture = CompletableFuture<String>()
            fullEval.startEvaluation(object : XFullValueEvaluator.XFullValueEvaluationCallback {
                override fun evaluated(fullValue: String) {
                    fullFuture.complete(fullValue)
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun evaluated(fullValue: String, font: java.awt.Font?) {
                    fullFuture.complete(fullValue)
                }

                override fun errorOccurred(errorMessage: String) {
                    fullFuture.complete(shortVal)
                }

                override fun isObsolete(): Boolean = false
            })
            return fullFuture.get(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        }
        return shortVal
    }

    /**
     * Strips surrounding single/double quotes and unescapes Python/C++ string literal escapes
     * so JSON returned from debugger evaluation can be parsed cleanly.
     */
    fun unquoteDebuggerString(raw: String): String {
        val s = raw.trim()
        // If it already looks like a raw JSON object, return as-is
        if (s.startsWith("{") && s.endsWith("}")) return s

        // Strip Python/C++ string wrapper quotes: '...', "...", b'...', u'...'
        val body = when {
            s.length >= 2 && s.startsWith("'") && s.endsWith("'") -> s.substring(1, s.length - 1)
            s.length >= 2 && s.startsWith("\"") && s.endsWith("\"") -> s.substring(1, s.length - 1)
            s.length >= 3 && (s.startsWith("u'") || s.startsWith("b'")) && s.endsWith("'") -> s.substring(2, s.length - 1)
            s.length >= 3 && (s.startsWith("u\"") || s.startsWith("b\"")) && s.endsWith("\"") -> s.substring(2, s.length - 1)
            else -> {
                // Find first '{' and last '}' if there's prefix noise like "(const char *) 0x... \"{\""
                val firstBrace = s.indexOf('{')
                val lastBrace = s.lastIndexOf('}')
                if (firstBrace >= 0 && lastBrace > firstBrace) {
                    return unescapeIfNeeded(s.substring(firstBrace, lastBrace + 1))
                }
                return s
            }
        }
        return unescapeIfNeeded(body)
    }

    private fun unescapeIfNeeded(s: String): String {
        if (!s.contains('\\')) return s
        // Check if quotes themselves are escaped (e.g. {\"ok\":true})
        if (s.startsWith("{\\\"") || s.contains("\\\"ok\\\"")) {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    val next = s[i + 1]
                    when (next) {
                        '\\' -> { sb.append('\\'); i += 2 }
                        '"' -> { sb.append('"'); i += 2 }
                        '\'' -> { sb.append('\''); i += 2 }
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        else -> { sb.append(c); i++ }
                    }
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
        // Python repr of single-quoted string containing JSON: backslashes are doubled (`\\`)
        if (s.contains("\\\\") && !s.startsWith("{\\\"")) {
            return s.replace("\\'", "'").replace("\\\\", "\\")
        }
        return s.replace("\\'", "'")
    }
}

/**
 * Lightweight, zero-dependency JSON parser tailored to flat/nested extractor response objects.
 */
object SimpleJsonParser {

    fun parseObject(json: String): Map<String, Any?> {
        val parser = Parser(json)
        val result = parser.parseValue()
        @Suppress("UNCHECKED_CAST")
        return result as? Map<String, Any?>
            ?: throw IllegalArgumentException("Expected JSON object, got: ${json.take(200)}")
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val c = s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '$c' at $pos in JSON: ${s.take(120)}")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (pos < s.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                if (pos >= s.length || s[pos] != ':') throw IllegalArgumentException("Expected ':' at $pos")
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                } else if (pos < s.length && s[pos] == '}') {
                    pos++
                    return map
                } else {
                    throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON object")
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (pos < s.length) {
                list.add(parseValue())
                skipWhitespace()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                } else if (pos < s.length && s[pos] == ']') {
                    pos++
                    return list
                } else {
                    throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON array")
        }

        private fun parseString(): String {
            if (s[pos] != '"') throw IllegalArgumentException("Expected '\"' at $pos")
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (pos >= s.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = s[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val hex = s.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val numStr = s.substring(start, pos)
            return if (isFloat) numStr.toDouble() else numStr.toLong()
        }

        private fun expect(token: String) {
            if (!s.startsWith(token, pos)) {
                throw IllegalArgumentException("Expected '$token' at $pos")
            }
            pos += token.length
        }

        private fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}
