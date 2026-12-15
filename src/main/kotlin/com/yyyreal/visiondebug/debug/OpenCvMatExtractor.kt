package com.yyyreal.visiondebug.debug

import com.intellij.openapi.diagnostic.Logger
import com.intellij.xdebugger.XDebugSession
import com.yyyreal.visiondebug.model.SourceKind
import com.yyyreal.visiondebug.model.TensorData
import com.yyyreal.visiondebug.render.OpenCvMatHeader
import com.yyyreal.visiondebug.render.TensorDecoder
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * High-speed extractor for C++ OpenCV `cv::Mat` (including `cv::Mat&`, `cv::Mat*`,
 * `std::shared_ptr<cv::Mat>`, and `std::unique_ptr<cv::Mat>`) in CLion (GDB & LLDB).
 *
 * Extraction tiers (fastest first):
 *  1. Native CLion Cidr `DebuggerDriver.readMemory(address, size)` (reflection-safe, works local & remote).
 *  2. Local GDB `dump binary memory` / LLDB `memory read --binary --outfile` direct binary dump.
 *  3. Universal chunked `XDebuggerEvaluator` memory read fallback (no Cidr dependency required).
 */
class OpenCvMatExtractor : DebugExtractor {

    private val log = Logger.getInstance(OpenCvMatExtractor::class.java)

    override fun extract(session: XDebugSession, request: ExtractionRequest): ExtractionResult {
        val startMs = System.currentTimeMillis()
        return try {
            val access = resolveAccessPrefix(request.expression, request.typeHint)
            val header = readHeader(session, access, request.timeoutSeconds)

            if (header.rows <= 0 || header.cols <= 0) {
                return ExtractionResult.Failure("cv::Mat '${request.expression}' is empty (${header.rows}x${header.cols}).")
            }
            if (header.dataAddress == 0L) {
                return ExtractionResult.Failure("cv::Mat '${request.expression}' has null data pointer.")
            }
            val totalBytes = header.totalReadBytes
            if (totalBytes <= 0 || totalBytes > request.maxTransferBytes) {
                return ExtractionResult.Failure(
                    "cv::Mat '${request.expression}' size ($totalBytes bytes) exceeds limit (${request.maxTransferBytes} bytes)."
                )
            }

            val (rawWithStep, transportMode) = readRawMemory(
                session = session,
                dataAddress = header.dataAddress,
                totalBytes = totalBytes.toInt(),
                preferFastLocal = request.preferFastLocal,
                timeoutSeconds = request.timeoutSeconds
            )

            val packed = TensorDecoder.stripRowPadding(
                rawWithStep = rawWithStep,
                rows = header.rows,
                cols = header.cols,
                channels = header.channels,
                dtype = header.dtype,
                stepBytes = header.effectiveStepBytes
            )

            val shape = if (header.channels == 1) {
                intArrayOf(header.rows, header.cols)
            } else {
                intArrayOf(header.rows, header.cols, header.channels)
            }

            val elapsedMs = System.currentTimeMillis() - startMs
            ExtractionResult.Success(
                TensorData(
                    expression = request.expression,
                    sourceKind = SourceKind.OPENCV_MAT,
                    dtype = header.dtype,
                    shape = shape,
                    originalShape = shape,
                    rawBytes = packed,
                    device = "cpu",
                    extractionTimeMs = elapsedMs,
                    transportMode = transportMode
                )
            )
        } catch (e: Exception) {
            ExtractionResult.Failure("OpenCV cv::Mat extraction failed for '${request.expression}': ${e.message}", e)
        }
    }

    private fun readHeader(session: XDebugSession, prefix: String, timeoutSeconds: Int): OpenCvMatHeader {
        val rows = evalLong(session, "${prefix}rows", timeoutSeconds).toInt()
        val cols = evalLong(session, "${prefix}cols", timeoutSeconds).toInt()
        val flags = evalLong(session, "${prefix}flags", timeoutSeconds).toInt()
        val step = runCatching { evalLong(session, "${prefix}step.buf[0]", timeoutSeconds) }
            .recoverCatching { evalLong(session, "${prefix}step.p[0]", timeoutSeconds) }
            .getOrDefault(0L)
        val dataAddr = evalLong(session, "(unsigned long long)(${prefix}data)", timeoutSeconds)

        val (dtype, channels) = TensorDecoder.parseOpenCvFlags(flags)
        return OpenCvMatHeader(
            rows = rows,
            cols = cols,
            dtype = dtype,
            channels = channels,
            stepBytes = step,
            dataAddress = dataAddr,
            flags = flags
        )
    }

    private fun evalLong(session: XDebugSession, expr: String, timeoutSeconds: Int): Long {
        val raw = XDebuggerEvalHelper.evaluateToString(session, expr, timeoutSeconds)
        return parseCppInteger(raw)
    }

    private fun readRawMemory(
        session: XDebugSession,
        dataAddress: Long,
        totalBytes: Int,
        preferFastLocal: Boolean,
        timeoutSeconds: Int
    ): Pair<ByteArray, String> {
        // Tier 1: Try CLion Cidr native binary memory read API (fast for both local & remote gdbserver)
        tryCidrReadMemory(session, dataAddress, totalBytes, timeoutSeconds)?.let { bytes ->
            return bytes to "cidr-memory"
        }

        // Tier 2: Try local binary dump command via GDB / LLDB console
        if (preferFastLocal) {
            tryLocalBinaryDump(session, dataAddress, totalBytes, timeoutSeconds)?.let { (bytes, label) ->
                return bytes to label
            }
        }

        // Tier 3: Universal evaluator fallback (chunked 64-bit hex reads via XDebuggerEvaluator)
        val bytes = readMemoryViaEvaluatorFallback(session, dataAddress, totalBytes, timeoutSeconds)
        return bytes to "eval-chunk"
    }

    /**
     * Reflection-safe bridge to CLion's `CidrDebugProcess` / `DebuggerDriver.readMemory(...)`.
     * Avoids hard compile-time coupling to proprietary CLion internal JARs while providing native speed.
     */
    private fun tryCidrReadMemory(
        session: XDebugSession,
        address: Long,
        totalBytes: Int,
        timeoutSeconds: Int
    ): ByteArray? {
        return try {
            val process = session.debugProcess
            if (!process.javaClass.name.contains("Cidr", ignoreCase = true)) return null

            val postCommandMethod = process.javaClass.methods.firstOrNull {
                it.name == "postCommand" && it.parameterCount == 1
            } ?: return null

            val cmdInterface = postCommandMethod.parameterTypes[0]
            val resultFuture = CompletableFuture<ByteArray?>()

            val proxy = java.lang.reflect.Proxy.newProxyInstance(
                cmdInterface.classLoader,
                arrayOf(cmdInterface)
            ) { _, method, args ->
                if (method.name == "run" && args != null && args.isNotEmpty()) {
                    try {
                        val driver = args[0]
                        val readMem = driver.javaClass.methods.firstOrNull {
                            it.name == "readMemory" && it.parameterCount == 2
                        }
                        if (readMem != null) {
                            val chunkSize = 1024 * 1024 // 1 MB chunks
                            val out = ByteArray(totalBytes)
                            var offset = 0
                            while (offset < totalBytes) {
                                val len = minOf(chunkSize, totalBytes - offset)
                                val chunk = readMem.invoke(driver, address + offset, len)
                                val chunkBytes = extractBytesFromMemoryResult(chunk)
                                if (chunkBytes == null || chunkBytes.isEmpty()) {
                                    resultFuture.complete(null)
                                    return@newProxyInstance null
                                }
                                System.arraycopy(chunkBytes, 0, out, offset, minOf(len, chunkBytes.size))
                                offset += chunkBytes.size
                            }
                            resultFuture.complete(out)
                        } else {
                            resultFuture.complete(null)
                        }
                    } catch (t: Throwable) {
                        log.debug("Cidr readMemory reflection fallback: ${t.message}")
                        resultFuture.complete(null)
                    }
                }
                null
            }

            postCommandMethod.invoke(process, proxy)
            resultFuture.get(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        } catch (t: Throwable) {
            log.debug("Cidr readMemory unavailable, trying next tier: ${t.message}")
            null
        }
    }

    private fun extractBytesFromMemoryResult(result: Any?): ByteArray? {
        if (result == null) return null
        if (result is ByteArray) return result
        if (result is List<*>) {
            // Cidr MemoryCell list (each cell has getValue(): Byte or similar)
            val out = ByteArray(result.size)
            for (i in result.indices) {
                val cell = result[i] ?: continue
                if (cell is Byte) {
                    out[i] = cell
                } else {
                    val vMethod = cell.javaClass.methods.firstOrNull {
                        (it.name == "getValue" || it.name == "getByte") && it.parameterCount == 0
                    } ?: return null
                    val v = vMethod.invoke(cell) as? Number ?: return null
                    out[i] = v.toByte()
                }
            }
            return out
        }
        return null
    }

    /**
     * Reflection-safe GDB `dump binary memory` / LLDB `memory read --binary --outfile` local binary dump.
     */
    private fun tryLocalBinaryDump(
        session: XDebugSession,
        address: Long,
        totalBytes: Int,
        timeoutSeconds: Int
    ): Pair<ByteArray, String>? {
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val dumpPath = Path.of(System.getProperty("java.io.tmpdir"), "visiondebug_mat_$id.bin")
        return try {
            val process = session.debugProcess
            if (!process.javaClass.name.contains("Cidr", ignoreCase = true)) return null

            val postCommandMethod = process.javaClass.methods.firstOrNull {
                it.name == "postCommand" && it.parameterCount == 1
            } ?: return null

            val cmdInterface = postCommandMethod.parameterTypes[0]
            val startHex = "0x" + java.lang.Long.toUnsignedString(address, 16)
            val endHex = "0x" + java.lang.Long.toUnsignedString(address + totalBytes.toLong(), 16)
            val normalizedPath = dumpPath.toAbsolutePath().toString().replace("\\", "/")

            val doneFuture = CompletableFuture<String?>()
            val proxy = java.lang.reflect.Proxy.newProxyInstance(
                cmdInterface.classLoader,
                arrayOf(cmdInterface)
            ) { _, method, args ->
                if (method.name == "run" && args != null && args.isNotEmpty()) {
                    try {
                        val driver = args[0]
                        val driverName = driver.javaClass.name.lowercase()
                        val isLldb = driverName.contains("lldb")
                        val cmd = if (isLldb) {
                            "memory read --binary --force --outfile \"$normalizedPath\" $startHex $endHex"
                        } else {
                            "dump binary memory \"$normalizedPath\" $startHex $endHex"
                        }
                        val execMethod = driver.javaClass.methods.firstOrNull {
                            (it.name == "executeConsoleCommand" || it.name == "executeInterpreterCommand") &&
                                it.parameterCount in 1..3 &&
                                it.parameterTypes.last() == String::class.java
                        }
                        if (execMethod != null) {
                            when (execMethod.parameterCount) {
                                1 -> execMethod.invoke(driver, cmd)
                                2 -> execMethod.invoke(driver, -1L, cmd)
                                3 -> execMethod.invoke(driver, -1L, 0, cmd)
                            }
                            doneFuture.complete(if (isLldb) "lldb-dump" else "gdb-dump")
                        } else {
                            doneFuture.complete(null)
                        }
                    } catch (t: Throwable) {
                        log.debug("Binary dump command failed: ${t.message}")
                        doneFuture.complete(null)
                    }
                }
                null
            }

            postCommandMethod.invoke(process, proxy)
            val label = doneFuture.get(timeoutSeconds.toLong(), TimeUnit.SECONDS) ?: return null
            if (!Files.exists(dumpPath)) return null
            val bytes = Files.readAllBytes(dumpPath)
            if (bytes.size < totalBytes) return null
            bytes to label
        } catch (t: Throwable) {
            log.debug("Local binary dump unavailable: ${t.message}")
            null
        } finally {
            runCatching { Files.deleteIfExists(dumpPath) }
        }
    }

    /**
     * Universal fallback using standard `XDebuggerEvaluator` by reading 64-bit unsigned word arrays in chunks.
     * Slower than Tier 1/2 for 4K images, but guaranteed to work on any GDB/LLDB backend without Cidr internals.
     */
    private fun readMemoryViaEvaluatorFallback(
        session: XDebugSession,
        address: Long,
        totalBytes: Int,
        timeoutSeconds: Int
    ): ByteArray {
        val out = ByteArray(totalBytes)
        val wordsTotal = (totalBytes + 7) / 8
        val wordsPerChunk = 512 // 4 KB per evaluation
        var wordOffset = 0

        while (wordOffset < wordsTotal) {
            val count = minOf(wordsPerChunk, wordsTotal - wordOffset)
            val addr = address + wordOffset.toLong() * 8L
            val addrHex = "0x" + java.lang.Long.toUnsignedString(addr, 16)
            val expr = "*(unsigned long long(*)[$count])($addrHex)"
            val raw = XDebuggerEvalHelper.evaluateToString(session, expr, timeoutSeconds)
            val words = parseCppUnsignedLongArray(raw)
            if (words.isEmpty()) {
                throw IllegalStateException("Fallback memory read returned no data at $addrHex (raw=${raw.take(120)})")
            }
            for (i in words.indices) {
                val w = words[i]
                val byteBase = (wordOffset + i) * 8
                for (b in 0 until 8) {
                    val dst = byteBase + b
                    if (dst < totalBytes) {
                        out[dst] = ((w ushr (b * 8)) and 0xFFL).toByte()
                    }
                }
            }
            wordOffset += words.size
        }
        return out
    }

    companion object {

        fun resolveAccessPrefix(expression: String, typeHint: String?): String {
            val expr = expression.trim()
            val hint = typeHint?.trim()?.lowercase() ?: ""
            return when {
                hint.contains("shared_ptr") || hint.contains("unique_ptr") || hint.contains("weak_ptr") ->
                    "($expr).get()->"
                hint.endsWith("*") || hint.contains("* ") || hint.contains("*const") ->
                    "($expr)->"
                else ->
                    "($expr)."
            }
        }

        fun parseCppInteger(raw: String): Long {
            val s = raw.trim()
            // Handle formats like "480", "0x7f123456", "(unsigned long long) 14073...", "0x0 <nullptr>", "480 '\\0'"
            val hexMatch = Regex("0[xX][0-9a-fA-F]+").find(s)
            if (hexMatch != null) {
                return java.lang.Long.parseUnsignedLong(hexMatch.value.substring(2), 16)
            }
            val decMatch = Regex("-?\\d+").find(s)
            if (decMatch != null) {
                val token = decMatch.value
                return if (token.startsWith("-")) token.toLong() else java.lang.Long.parseUnsignedLong(token)
            }
            throw IllegalArgumentException("Cannot parse C++ integer from debugger output: '$raw'")
        }

        fun parseCppUnsignedLongArray(raw: String): LongArray {
            // Handles GDB "{123, 456, 789}" or LLDB "([0] = 123, [1] = 456)" or "{0x12, 0x34}"
            val tokens = Regex("(?:0[xX][0-9a-fA-F]+|\\b\\d+\\b)").findAll(raw).toList()
            // Filter out bracket indices like [0] if present
            val cleaned = raw.replace(Regex("\\[\\d+\\]\\s*="), " ")
            val matches = Regex("(?:0[xX][0-9a-fA-F]+|\\b\\d+\\b)").findAll(cleaned).toList()
            val result = LongArray(matches.size)
            for (i in matches.indices) {
                val tok = matches[i].value
                result[i] = if (tok.startsWith("0x", ignoreCase = true)) {
                    java.lang.Long.parseUnsignedLong(tok.substring(2), 16)
                } else {
                    java.lang.Long.parseUnsignedLong(tok)
                }
            }
            return result
        }
    }
}
