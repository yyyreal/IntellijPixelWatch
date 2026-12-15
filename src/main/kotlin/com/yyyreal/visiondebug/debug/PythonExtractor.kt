package com.yyyreal.visiondebug.debug

import com.intellij.xdebugger.XDebugSession
import com.yyyreal.visiondebug.model.DType
import com.yyyreal.visiondebug.model.SourceKind
import com.yyyreal.visiondebug.model.TensorData
import com.yyyreal.visiondebug.render.TensorDecoder
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * High-speed extractor for Python `numpy.ndarray` and `torch.Tensor` (CPU/CUDA/grad).
 *
 * Dual-path zero-config transport:
 *  1. Local fast path: Host creates a tiny probe marker file in system temp dir.
 *     The debuggee checks `os.path.exists(marker)`. If present (same machine), it writes
 *     C-contiguous little-endian raw bytes directly via `arr.tobytes()` to `outPath`
 *     and returns a tiny ~150-byte JSON header. Plugin reads raw bytes via NIO and deletes temp files.
 *  2. Remote fallback (SSH / Docker / WSL): If `marker` is absent on the debuggee filesystem,
 *     the debuggee automatically compresses with `zlib.compress(raw, 1)` + base64 and returns it inline.
 */
class PythonExtractor : DebugExtractor {

    override fun extract(session: XDebugSession, request: ExtractionRequest): ExtractionResult {
        val startMs = System.currentTimeMillis()
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val tempDir = Path.of(System.getProperty("java.io.tmpdir"))
        val markerPath = tempDir.resolve("visiondebug_probe_$id.mrk")
        val outPath = tempDir.resolve("visiondebug_data_$id.bin")

        return try {
            if (request.preferFastLocal) {
                Files.writeString(markerPath, "1")
            }
            val pyExpr = buildExtractionExpression(
                variableExpr = request.expression,
                markerPath = if (request.preferFastLocal) markerPath.toAbsolutePath().toString() else "",
                outPath = outPath.toAbsolutePath().toString(),
                maxBytes = request.maxTransferBytes
            )
            val rawResponse = XDebuggerEvalHelper.evaluateToString(session, pyExpr, request.timeoutSeconds)
            val jsonStr = XDebuggerEvalHelper.unquoteDebuggerString(rawResponse)
            val elapsedMs = System.currentTimeMillis() - startMs
            parseResponse(
                expression = request.expression,
                jsonStr = jsonStr,
                expectedFile = outPath,
                elapsedMs = elapsedMs
            )
        } catch (e: Exception) {
            ExtractionResult.Failure("Python extraction failed for '${request.expression}': ${e.message}", e)
        } finally {
            runCatching { Files.deleteIfExists(markerPath) }
            runCatching { Files.deleteIfExists(outPath) }
        }
    }

    companion object {

        /**
         * Builds a single valid Python expression (compatible with pydevd `eval()`, no statements).
         */
        fun buildExtractionExpression(
            variableExpr: String,
            markerPath: String,
            outPath: String,
            maxBytes: Long
        ): String {
            val escapedMarker = escapePythonString(markerPath)
            val escapedOut = escapePythonString(outPath)

            // Uses nested lambdas so everything runs inside a single Python expression without polluting locals().
            return buildString {
                append("(lambda _v, _m, _o, _lim: ")
                append("(lambda _os, _json: _json.dumps(")
                append("(lambda _arr, _kind, _dev: ")
                append("{'ok': False, 'error': _arr} if isinstance(_arr, str) else ")
                append("(lambda _np: ")
                append("(lambda _orig, _a: ")
                // Force little-endian C-contiguous array and enforce size cap before copying bytes
                append("(lambda _c: ")
                append("{'ok': False, 'error': 'Tensor too large: ' + str(_c.nbytes) + ' bytes (limit ' + str(_lim) + ')'} ")
                append("if _c.nbytes > _lim else ")
                // Fast local file path vs remote zlib+base64 fallback
                append("(lambda _raw: ")
                append("({'ok': True, 'mode': 'file', 'kind': _kind, 'device': _dev, 'dtype': str(_c.dtype), 'shape': list(_c.shape), 'orig_shape': _orig, 'path': _o, 'nbytes': len(_raw)} ")
                append("if (_m and _os.path.exists(_m) and (lambda _f: (_f.write(_raw), _f.close(), True)[2])(open(_o, 'wb'))) ")
                append("else {'ok': True, 'mode': 'zlib_b64', 'kind': _kind, 'device': _dev, 'dtype': str(_c.dtype), 'shape': list(_c.shape), 'orig_shape': _orig, 'nbytes': len(_raw), 'data': __import__('base64').b64encode(__import__('zlib').compress(_raw, 1)).decode('ascii')})")
                append(")(_c.tobytes())")
                append(")(_np.ascontiguousarray(_a.astype(_a.dtype.newbyteorder('<')) if _a.dtype.byteorder == '>' else _a))")
                // Normalize >4D tensors by taking index 0 along extra leading dims
                append(")(list(_arr.shape), _arr if _arr.ndim <= 4 else _arr[(0,) * (_arr.ndim - 4) + (slice(None),) * 4])")
                append(")(__import__('numpy'))")
                // Detect torch.Tensor or numpy.ndarray safely without importing torch if not loaded
                append(")(*(")
                append("(_v, 'numpy', 'cpu') if (type(_v).__module__.split('.')[0] == 'numpy' and hasattr(_v, 'shape') and hasattr(_v, 'dtype') and hasattr(_v, 'tobytes')) ")
                append("else (")
                append("((lambda _t: (_t.detach().cpu().float().numpy() if str(_t.dtype) == 'torch.bfloat16' else _t.detach().cpu().numpy(), 'pytorch', str(_t.device)))(_v)) ")
                append("if (hasattr(_v, 'detach') and hasattr(_v, 'cpu') and hasattr(_v, 'numpy') and hasattr(_v, 'device') and ('torch' in type(_v).__module__ or any('torch' in c.__module__ for c in type(_v).__mro__))) ")
                append("else ('Unsupported type: ' + type(_v).__module__ + '.' + type(_v).__qualname__ + '. Vision Debug supports numpy.ndarray and torch.Tensor.', 'unknown', '')")
                append(")")
                append("))")
                append("))(__import__('os'), __import__('json'))")
                append(")(")
                append(variableExpr)
                append(", '")
                append(escapedMarker)
                append("', '")
                append(escapedOut)
                append("', ")
                append(maxBytes)
                append(")")
            }
        }

        fun parseResponse(
            expression: String,
            jsonStr: String,
            expectedFile: Path?,
            elapsedMs: Long
        ): ExtractionResult {
            val map = SimpleJsonParser.parseObject(jsonStr)
            val ok = map["ok"] as? Boolean ?: false
            if (!ok) {
                val err = map["error"]?.toString() ?: "Unknown Python extraction error"
                return ExtractionResult.Failure(err)
            }

            val mode = map["mode"]?.toString() ?: "file"
            val kind = SourceKind.fromWireName(map["kind"]?.toString())
            val dtypeStr = map["dtype"]?.toString()
                ?: return ExtractionResult.Failure("Missing dtype in extraction response")
            val dtype = DType.fromNumpyOrTorch(dtypeStr)
            val device = map["device"]?.toString()?.takeIf { it.isNotBlank() }

            @Suppress("UNCHECKED_CAST")
            val shapeList = (map["shape"] as? List<Number>)?.map { it.toInt() }
                ?: return ExtractionResult.Failure("Missing shape in extraction response")
            @Suppress("UNCHECKED_CAST")
            val origShapeList = (map["orig_shape"] as? List<Number>)?.map { it.toInt() } ?: shapeList

            if (shapeList.isEmpty() || shapeList.any { it <= 0 }) {
                return ExtractionResult.Failure("Tensor is empty or scalar (shape=${shapeList.joinToString()})")
            }

            val rawBytes: ByteArray
            val transportLabel: String
            when (mode) {
                "file" -> {
                    val filePath = expectedFile ?: Path.of(map["path"].toString())
                    if (!Files.exists(filePath)) {
                        return ExtractionResult.Failure("Local binary dump file not found: $filePath")
                    }
                    rawBytes = Files.readAllBytes(filePath)
                    transportLabel = "local-binary"
                }
                "zlib_b64" -> {
                    val b64 = map["data"]?.toString()
                        ?: return ExtractionResult.Failure("Missing compressed payload in remote response")
                    rawBytes = TensorDecoder.decompressZlibBase64(b64)
                    transportLabel = "remote-zlib"
                }
                else -> return ExtractionResult.Failure("Unknown transfer mode: $mode")
            }

            val tensor = TensorData(
                expression = expression,
                sourceKind = kind,
                dtype = dtype,
                shape = shapeList.toIntArray(),
                originalShape = origShapeList.toIntArray(),
                rawBytes = rawBytes,
                device = device,
                extractionTimeMs = elapsedMs,
                transportMode = transportLabel
            )
            return ExtractionResult.Success(tensor)
        }

        private fun escapePythonString(s: String): String {
            return s.replace("\\", "\\\\").replace("'", "\\'")
        }
    }
}
