package com.yyyreal.visiondebug.debug

import com.intellij.openapi.diagnostic.Logger
import com.intellij.xdebugger.XDebugSession
import com.yyyreal.visiondebug.model.SourceKind
import com.yyyreal.visiondebug.model.TensorData
import com.yyyreal.visiondebug.render.OpenCvMatHeader
import com.yyyreal.visiondebug.render.TensorDecoder
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * High-speed extractor for C++ OpenCV `cv::Mat` (including `const cv::Mat &`, `cv::Mat &`,
 * `cv::Mat *`, `const cv::Mat *`, `cv::Mat_<T>`, `std::shared_ptr<cv::Mat>`, and
 * `std::unique_ptr<cv::Mat>`) in CLion (GDB & LLDB).
 *
 * Extraction tiers (fastest first):
 *  1. Native CLion Cidr `DebuggerDriver.dumpMemory(AddressRange)` inside a single `postCommand`
 *     (zero-copy `ByteList.getByteArray()`, identical transport to CLion's built-in image viewer;
 *     works for both local and remote gdbserver/SSH/WSL/Docker).
 *  2. Local GDB `dump binary memory` / LLDB `memory read --binary --outfile` direct binary dump.
 *  3. Universal chunked `XDebuggerEvaluator` memory read fallback (no Cidr dependency required).
 */
class OpenCvMatExtractor : DebugExtractor {

    private val log = Logger.getInstance(OpenCvMatExtractor::class.java)

    override fun extract(session: XDebugSession, request: ExtractionRequest): ExtractionResult {
        val startMs = System.currentTimeMillis()
        return try {
            // Fast path: full native Cidr extraction inside a single DebuggerCommand (header + dumpMemory)
            if (isCidrProcess(session)) {
                val cidrResult = tryCidrFullExtract(session, request, startMs)
                if (cidrResult != null) {
                    return cidrResult
                }
            }

            // Fallback path: standard XDebuggerEvaluator header + tiered memory read
            val header = readHeaderViaEvaluator(session, request.expression, request.typeHint, request.timeoutSeconds)
            validateHeader(request, header)?.let { return it }

            val totalBytes = header.totalReadBytes.toInt()
            val (rawWithStep, transportMode) = readRawMemoryFallback(
                session = session,
                dataAddress = header.dataAddress,
                totalBytes = totalBytes,
                preferFastLocal = request.preferFastLocal,
                timeoutSeconds = request.timeoutSeconds
            )

            buildSuccessResult(request, header, rawWithStep, transportMode, startMs)
        } catch (e: Exception) {
            val unwrapped = unwrapReflection(e)
            ExtractionResult.Failure(
                "OpenCV cv::Mat extraction failed for '${request.expression}': ${unwrapped.message}",
                unwrapped
            )
        }
    }

    private fun validateHeader(request: ExtractionRequest, header: OpenCvMatHeader): ExtractionResult.Failure? {
        if (header.rows <= 0 || header.cols <= 0) {
            return ExtractionResult.Failure("cv::Mat '${request.expression}' is empty (${header.rows}x${header.cols}).")
        }
        if (header.dataAddress == 0L) {
            return ExtractionResult.Failure("cv::Mat '${request.expression}' has null data pointer.")
        }
        val totalBytes = header.totalReadBytes
        if (totalBytes <= 0 || totalBytes > request.maxTransferBytes || totalBytes > Int.MAX_VALUE) {
            return ExtractionResult.Failure(
                "cv::Mat '${request.expression}' size ($totalBytes bytes) exceeds limit (${request.maxTransferBytes} bytes)."
            )
        }
        return null
    }

    private fun buildSuccessResult(
        request: ExtractionRequest,
        header: OpenCvMatHeader,
        rawWithStep: ByteArray,
        transportMode: String,
        startMs: Long
    ): ExtractionResult.Success {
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
        return ExtractionResult.Success(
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
    }

    // ---------------------------------------------------------------------------------------------
    // Tier 1 & 2: Native CLion Cidr DebuggerDriver bridge (reflection-safe, zero Cidr compile dep)
    // ---------------------------------------------------------------------------------------------

    private fun isCidrProcess(session: XDebugSession): Boolean {
        return session.debugProcess.javaClass.name.contains("Cidr", ignoreCase = true)
    }

    private data class FrameCoords(val threadId: Long, val frameIndex: Int)

    private fun extractFrameCoords(session: XDebugSession): FrameCoords? {
        val frame = session.currentStackFrame ?: return null
        return try {
            val threadId = (frame.javaClass.methods.firstOrNull { it.name == "getThreadId" && it.parameterCount == 0 }
                ?.invoke(frame) as? Number)?.toLong() ?: return null
            val frameIndex = (frame.javaClass.methods.firstOrNull { it.name == "getFrameIndex" && it.parameterCount == 0 }
                ?.invoke(frame) as? Number)?.toInt() ?: 0
            FrameCoords(threadId, frameIndex)
        } catch (t: Throwable) {
            log.debug("Unable to read CidrStackFrame thread/frame coordinates: ${t.message}")
            null
        }
    }

    /**
     * Executes [block] on the Cidr debugger driver thread via `CidrDebugProcess.postCommand(DebuggerCommand)`.
     * Properly implements `canExecuteWhileRunning() -> false` and `call(DebuggerDriver)` / `run(DebuggerDriver)`
     * so Java Proxy never throws NPE unboxing null booleans.
     */
    private fun <T> runCidrCommand(
        session: XDebugSession,
        timeoutSeconds: Int,
        block: (driver: Any) -> T
    ): T? {
        val process = session.debugProcess
        val postMethods = process.javaClass.methods.filter {
            it.name == "postCommand" && it.parameterCount == 1
        }
        if (postMethods.isEmpty()) return null

        // Prefer DebuggerCommand (has call(DebuggerDriver): Object) over VoidDebuggerCommand
        val postMethod = postMethods.firstOrNull {
            it.parameterTypes[0].name.endsWith("\$DebuggerCommand")
        } ?: postMethods.first()

        val cmdInterface = postMethod.parameterTypes[0]
        val future = CompletableFuture<T?>()

        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            cmdInterface.classLoader,
            arrayOf(cmdInterface)
        ) { proxyObj, method, args ->
            when (method.name) {
                "canExecuteWhileRunning" -> false
                "toString" -> "VisionDebugCidrCommand"
                "hashCode" -> System.identityHashCode(proxyObj)
                "equals" -> proxyObj === args?.getOrNull(0)
                "call", "run" -> {
                    val driver = args?.getOrNull(0)
                    if (driver == null) {
                        future.complete(null)
                    } else {
                        try {
                            val res = block(driver)
                            future.complete(res)
                        } catch (t: Throwable) {
                            future.completeExceptionally(unwrapReflection(t))
                        }
                    }
                    null
                }
                else -> defaultReturnValue(method.returnType)
            }
        }

        return try {
            postMethod.invoke(process, proxy)
            future.get(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        } catch (t: Throwable) {
            val unwrapped = unwrapReflection(t)
            log.debug("Cidr postCommand failed: ${unwrapped.message}", unwrapped)
            null
        }
    }

    private fun tryCidrFullExtract(
        session: XDebugSession,
        request: ExtractionRequest,
        startMs: Long
    ): ExtractionResult? {
        val coords = extractFrameCoords(session) ?: return null
        return runCidrCommand(session, request.timeoutSeconds) { driver ->
            val header = readHeaderViaCidrDriver(
                driver = driver,
                threadId = coords.threadId,
                frameIndex = coords.frameIndex,
                expression = request.expression,
                typeHint = request.typeHint
            ) ?: return@runCidrCommand null

            validateHeader(request, header)?.let { return@runCidrCommand it }

            val totalBytes = header.totalReadBytes.toInt()

            // Tier 1: Direct binary DebuggerDriver.dumpMemory(AddressRange) — same native path as CLion's viewer
            val dumped = tryDriverDumpMemory(driver, header.dataAddress, totalBytes)
            if (dumped != null) {
                return@runCidrCommand buildSuccessResult(request, header, dumped, "cidr-dump-memory", startMs)
            }

            // Tier 2: Local GDB / LLDB binary file dump via executeInterpreterCommand
            if (request.preferFastLocal) {
                val fileDumped = tryDriverLocalBinaryDump(
                    driver = driver,
                    threadId = coords.threadId,
                    frameIndex = coords.frameIndex,
                    address = header.dataAddress,
                    totalBytes = totalBytes
                )
                if (fileDumped != null) {
                    return@runCidrCommand buildSuccessResult(
                        request, header, fileDumped.first, fileDumped.second, startMs
                    )
                }
            }

            null
        }
    }

    private fun readHeaderViaCidrDriver(
        driver: Any,
        threadId: Long,
        frameIndex: Int,
        expression: String,
        typeHint: String?
    ): OpenCvMatHeader? {
        val evalMethod = driver.javaClass.methods.firstOrNull {
            it.name == "evaluate" && it.parameterCount == 3 &&
                it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                it.parameterTypes[2] == String::class.java
        } ?: return null

        val getDataMethod = driver.javaClass.methods.firstOrNull {
            it.name == "getData" && it.parameterCount == 1
        } ?: return null

        val expr = expression.trim()

        // First evaluate root expression to obtain exact C++ type (critical for const cv::Mat&, cv::Mat*, smart ptrs)
        val rootVal = runCatching { evalMethod.invoke(driver, threadId, frameIndex, expr) }.getOrNull()
        val detectedType = rootVal?.let { invokeNoArgString(it, "getType") }?.takeIf { it.isNotBlank() }
        val effectiveType = detectedType ?: typeHint

        // Primary: Try direct member expressions (e.g. `img.rows`, `pImg->rows`, `spImg.get()->rows`)
        // Using clean unparenthesized prefixes for simple expressions allows LLDB's fast path on `const cv::Mat &`.
        val prefixesToTry = buildCandidatePrefixes(expr, effectiveType)
        for (prefix in prefixesToTry) {
            val header = tryReadHeaderExpressionsViaDriver(
                driver = driver,
                evalMethod = evalMethod,
                getDataMethod = getDataMethod,
                threadId = threadId,
                frameIndex = frameIndex,
                prefix = prefix
            )
            if (header != null) return header
        }

        // Secondary: Walk LLValue children directly via DWARF/PDB (zero Clang JIT compilation — rescues MSVC PDB const cv::Mat &)
        if (rootVal != null) {
            val targetVal = if (isSmartPointerType(effectiveType)) {
                runCatching { evalMethod.invoke(driver, threadId, frameIndex, "${wrapIfNeeded(expr)}.get()") }
                    .getOrNull() ?: rootVal
            } else {
                rootVal
            }
            val childHeader = tryReadHeaderFromLLValueChildren(driver, getDataMethod, targetVal)
            if (childHeader != null) return childHeader
        }

        return null
    }

    private fun tryReadHeaderExpressionsViaDriver(
        driver: Any,
        evalMethod: Method,
        getDataMethod: Method,
        threadId: Long,
        frameIndex: Int,
        prefix: String
    ): OpenCvMatHeader? {
        return try {
            fun evalData(e: String): Any {
                val llVal = evalMethod.invoke(driver, threadId, frameIndex, e)
                    ?: throw IllegalStateException("Null LLValue for '$e'")
                return getDataMethod.invoke(driver, llVal)
                    ?: throw IllegalStateException("Null LLValueData for '$e'")
            }

            fun evalInt(e: String): Long = extractLongFromLLValueData(evalData(e))

            val rows = evalInt("${prefix}rows").toInt()
            val cols = evalInt("${prefix}cols").toInt()
            val flags = evalInt("${prefix}flags").toInt()
            val step = runCatching { evalInt("${prefix}step.p[0]") }
                .recoverCatching { evalInt("${prefix}step.buf[0]") }
                .getOrDefault(0L)

            val dataAddr = runCatching { extractPointerFromLLValueData(evalData("(void*)(${prefix}data)")) }
                .recoverCatching { extractPointerFromLLValueData(evalData("${prefix}data")) }
                .recoverCatching { evalInt("(unsigned long long)(${prefix}data)") }
                .getOrThrow()

            val (dtype, channels) = TensorDecoder.parseOpenCvFlags(flags)
            OpenCvMatHeader(
                rows = rows,
                cols = cols,
                dtype = dtype,
                channels = channels,
                stepBytes = step,
                dataAddress = dataAddr,
                flags = flags
            )
        } catch (t: Throwable) {
            log.debug("Driver expression header read failed for prefix '$prefix': ${unwrapReflection(t).message}")
            null
        }
    }

    /**
     * Reads `cv::Mat` fields directly from `DebuggerDriver.getVariableChildren(llValue, 0, 64)`.
     * Works even when LLDB/MSVC PDB Clang expression JIT fails on `const cv::Mat &` references.
     */
    private fun tryReadHeaderFromLLValueChildren(
        driver: Any,
        getDataMethod: Method,
        rootVal: Any,
        depth: Int = 0
    ): OpenCvMatHeader? {
        if (depth > 2) return null
        val childrenMethod = driver.javaClass.methods.firstOrNull {
            it.name == "getVariableChildren" && it.parameterCount == 3
        } ?: return null

        val children = getChildrenList(driver, childrenMethod, rootVal)
        if (children.isEmpty()) return null

        val byName = HashMap<String, Any>(children.size)
        for (child in children) {
            val name = invokeNoArgString(child, "getName") ?: continue
            byName[name] = child
        }

        val rowsVal = byName["rows"]
        val colsVal = byName["cols"]
        val flagsVal = byName["flags"]
        val dataVal = byName["data"]

        if (rowsVal == null || colsVal == null || flagsVal == null || dataVal == null) {
            // Handle cv::Mat_<T> subclass (base `cv::Mat`) or smart pointer inner pointer (`_M_ptr`, `__ptr_`, `_Ptr`, `pointer`)
            val nestedChild = children.firstOrNull { ch ->
                val n = invokeNoArgString(ch, "getName")?.lowercase() ?: ""
                val t = invokeNoArgString(ch, "getType")?.lowercase() ?: ""
                n == "cv::mat" || n == "mat" || t == "cv::mat" || t == "class cv::mat" ||
                    n == "_m_ptr" || n == "__ptr_" || n == "_ptr" || n == "pointer" || n == "_mypair"
            }
            if (nestedChild != null) {
                return tryReadHeaderFromLLValueChildren(driver, getDataMethod, nestedChild, depth + 1)
            }
            return null
        }

        return try {
            val rows = extractLongFromLLValueData(getDataMethod.invoke(driver, rowsVal)).toInt()
            val cols = extractLongFromLLValueData(getDataMethod.invoke(driver, colsVal)).toInt()
            val flags = extractLongFromLLValueData(getDataMethod.invoke(driver, flagsVal)).toInt()
            val dataAddr = extractPointerFromLLValueData(getDataMethod.invoke(driver, dataVal))

            var step = 0L
            val stepVal = byName["step"]
            if (stepVal != null) {
                step = readStepFromChild(driver, childrenMethod, getDataMethod, stepVal)
            }

            val (dtype, channels) = TensorDecoder.parseOpenCvFlags(flags)
            OpenCvMatHeader(
                rows = rows,
                cols = cols,
                dtype = dtype,
                channels = channels,
                stepBytes = step,
                dataAddress = dataAddr,
                flags = flags
            )
        } catch (t: Throwable) {
            log.debug("Direct LLValue child header read failed: ${unwrapReflection(t).message}")
            null
        }
    }

    private fun readStepFromChild(
        driver: Any,
        childrenMethod: Method,
        getDataMethod: Method,
        stepVal: Any
    ): Long {
        val stepChildren = getChildrenList(driver, childrenMethod, stepVal)
        val bufChild = stepChildren.firstOrNull { invokeNoArgString(it, "getName") == "buf" }
        if (bufChild != null) {
            val bufElems = getChildrenList(driver, childrenMethod, bufChild)
            val first = bufElems.firstOrNull()
            if (first != null) {
                runCatching { return extractLongFromLLValueData(getDataMethod.invoke(driver, first)) }
            }
        }
        val pChild = stepChildren.firstOrNull { invokeNoArgString(it, "getName") == "p" }
        if (pChild != null) {
            val pElems = getChildrenList(driver, childrenMethod, pChild)
            val first = pElems.firstOrNull()
            if (first != null) {
                runCatching { return extractLongFromLLValueData(getDataMethod.invoke(driver, first)) }
            }
        }
        return 0L
    }

    private fun getChildrenList(driver: Any, childrenMethod: Method, llVal: Any): List<Any> {
        return try {
            val resList = childrenMethod.invoke(driver, llVal, 0, 64) ?: return emptyList()
            val listObj = runCatching { resList.javaClass.getField("list").get(resList) }.getOrNull()
                ?: resList.javaClass.methods.firstOrNull { it.name == "getList" && it.parameterCount == 0 }
                    ?.invoke(resList)
            (listObj as? List<*>)?.filterNotNull() ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun extractLongFromLLValueData(llData: Any): Long {
        // Try LLValueData.intValue() first (fast, exact)
        val intValMethod = llData.javaClass.methods.firstOrNull {
            it.name == "intValue" && it.parameterCount == 0
        }
        if (intValMethod != null) {
            runCatching {
                val n = intValMethod.invoke(llData) as? Number
                if (n != null) return n.toLong()
            }
        }
        val valueStr = invokeNoArgString(llData, "getValue")
            ?: invokeNoArgString(llData, "getPresentableValue")
            ?: llData.toString()
        return parseCppInteger(valueStr)
    }

    private fun extractPointerFromLLValueData(llData: Any): Long {
        // Try LLValueData.getPointerAddress(): Address (exact method used by CLion's CidrOpenCVMatImageViewer)
        val ptrAddrMethod = llData.javaClass.methods.firstOrNull {
            it.name == "getPointerAddress" && it.parameterCount == 0
        }
        if (ptrAddrMethod != null) {
            runCatching {
                val addrObj = ptrAddrMethod.invoke(llData)
                if (addrObj != null) {
                    return extractAddressLong(addrObj)
                }
            }
        }
        val ptrStr = invokeNoArgString(llData, "getPointerOrNull")
            ?: invokeNoArgString(llData, "getValue")
            ?: invokeNoArgString(llData, "getPresentableValue")
            ?: llData.toString()
        return parseCppInteger(ptrStr)
    }

    private fun extractAddressLong(addrObj: Any): Long {
        val m = addrObj.javaClass.methods.firstOrNull {
            (it.name == "getUnsignedLongValue" || it.name == "unsignedLongValue") && it.parameterCount == 0
        } ?: throw IllegalStateException("Address has no unsignedLongValue method")
        return (m.invoke(addrObj) as Number).toLong()
    }

    /**
     * Reads [totalBytes] from [address] using CLion's native `DebuggerDriver.dumpMemory(AddressRange)`.
     * Uses `com.jetbrains.cidr.util.ByteList.getByteArray()` for zero-copy extraction when available.
     */
    private fun tryDriverDumpMemory(driver: Any, address: Long, totalBytes: Int): ByteArray? {
        return try {
            val dumpMethod = driver.javaClass.methods.firstOrNull {
                it.name == "dumpMemory" && it.parameterCount == 1
            } ?: return null

            val rangeClass = dumpMethod.parameterTypes[0]
            val rangeCtor = rangeClass.constructors.firstOrNull { it.parameterCount == 2 } ?: return null
            val addrClass = rangeCtor.parameterTypes[0]

            val fromUnsignedLong = addrClass.methods.firstOrNull {
                it.name == "fromUnsignedLong" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Long::class.javaPrimitiveType
            }
            val addrCtor = addrClass.constructors.firstOrNull {
                it.parameterCount == 1 && it.parameterTypes[0] == Long::class.javaPrimitiveType
            }

            fun makeAddr(v: Long): Any {
                return if (fromUnsignedLong != null) {
                    fromUnsignedLong.invoke(null, v)
                } else if (addrCtor != null) {
                    addrCtor.newInstance(v)
                } else {
                    throw IllegalStateException("Cannot instantiate Cidr Address")
                }
            }

            val out = ByteArray(totalBytes)
            // Single call up to 64 MB (matches CLion's CidrOpenCVMatImageViewer), chunked above 64 MB
            val maxChunk = 64 * 1024 * 1024
            var copiedTotal = 0
            var offset = 0

            while (offset < totalBytes) {
                val len = minOf(maxChunk, totalBytes - offset)
                val chunkStart = address + offset.toLong()
                val chunkEndInclusive = chunkStart + len.toLong() - 1L
                val range = rangeCtor.newInstance(makeAddr(chunkStart), makeAddr(chunkEndInclusive))

                val hunks = dumpMethod.invoke(driver, range) as? List<*> ?: return null
                if (hunks.isEmpty()) return null

                var chunkCopied = 0
                for (hunk in hunks) {
                    if (hunk == null) continue
                    val hunkRange = hunk.javaClass.methods.firstOrNull {
                        it.name == "getRange" && it.parameterCount == 0
                    }?.invoke(hunk) ?: continue
                    val hunkStartObj = hunkRange.javaClass.methods.firstOrNull {
                        it.name == "getStart" && it.parameterCount == 0
                    }?.invoke(hunkRange) ?: continue
                    val hunkStart = extractAddressLong(hunkStartObj)

                    val bytesObj = hunk.javaClass.methods.firstOrNull {
                        it.name == "getBytes" && it.parameterCount == 0
                    }?.invoke(hunk) ?: continue

                    val hunkStartRel = hunkStart - address
                    val srcSkip = if (hunkStartRel < 0L) (-hunkStartRel).toInt() else 0
                    val dstOffsetLong = if (hunkStartRel < 0L) 0L else hunkStartRel
                    if (dstOffsetLong >= totalBytes.toLong()) continue
                    val dstOffset = dstOffsetLong.toInt()

                    val copied = copyHunkBytes(bytesObj, srcSkip, out, dstOffset, totalBytes - dstOffset)
                    chunkCopied += copied
                }

                if (chunkCopied < len) {
                    log.debug("dumpMemory returned partial chunk ($chunkCopied / $len bytes) at offset $offset")
                    return null
                }
                copiedTotal += chunkCopied
                offset += len
            }

            if (copiedTotal < totalBytes) null else out
        } catch (t: Throwable) {
            log.debug("DebuggerDriver.dumpMemory unavailable: ${unwrapReflection(t).message}")
            null
        }
    }

    private fun copyHunkBytes(bytesObj: Any, srcSkip: Int, dst: ByteArray, dstOffset: Int, maxLen: Int): Int {
        if (bytesObj is ByteArray) {
            if (srcSkip >= bytesObj.size) return 0
            val n = minOf(bytesObj.size - srcSkip, maxLen)
            System.arraycopy(bytesObj, srcSkip, dst, dstOffset, n)
            return n
        }
        // Fast zero-copy path for com.jetbrains.cidr.util.ByteList.getByteArray()
        val listSize = (bytesObj as? List<*>)?.size ?: return 0
        if (srcSkip >= listSize) return 0
        val getByteArrayMethod = bytesObj.javaClass.methods.firstOrNull {
            it.name == "getByteArray" && it.parameterCount == 0 && it.returnType == ByteArray::class.java
        }
        if (getByteArrayMethod != null) {
            val rawArr = runCatching { getByteArrayMethod.invoke(bytesObj) as? ByteArray }.getOrNull()
            if (rawArr != null && rawArr.size == listSize) {
                val n = minOf(rawArr.size - srcSkip, maxLen)
                System.arraycopy(rawArr, srcSkip, dst, dstOffset, n)
                return n
            }
        }
        // Fallback: generic List<Byte> copy
        val list = bytesObj as List<*>
        val n = minOf(list.size - srcSkip, maxLen)
        for (i in 0 until n) {
            val b = list[srcSkip + i] as? Number ?: return i
            dst[dstOffset + i] = b.toByte()
        }
        return n
    }

    /**
     * Tier 2: Local GDB `dump binary memory` / LLDB `memory read --binary --force --outfile`.
     */
    private fun tryDriverLocalBinaryDump(
        driver: Any,
        threadId: Long,
        frameIndex: Int,
        address: Long,
        totalBytes: Int
    ): Pair<ByteArray, String>? {
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val dumpPath = Path.of(System.getProperty("java.io.tmpdir"), "visiondebug_mat_$id.bin")
        return try {
            val driverName = driver.javaClass.name.lowercase()
            val isLldb = driverName.contains("lldb")
            val startHex = "0x" + java.lang.Long.toUnsignedString(address, 16)
            val endHex = "0x" + java.lang.Long.toUnsignedString(address + totalBytes.toLong(), 16)
            val normalizedPath = dumpPath.toAbsolutePath().toString().replace("\\", "/")
            val cmd = if (isLldb) {
                "memory read --binary --force --outfile \"$normalizedPath\" $startHex $endHex"
            } else {
                "dump binary memory \"$normalizedPath\" $startHex $endHex"
            }

            val exec3 = driver.javaClass.methods.firstOrNull {
                it.name == "executeInterpreterCommand" && it.parameterCount == 3 &&
                    it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[2] == String::class.java
            }
            val exec1 = driver.javaClass.methods.firstOrNull {
                (it.name == "executeInterpreterCommand" || it.name == "executeConsoleCommand") &&
                    it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
            }

            when {
                exec3 != null -> exec3.invoke(driver, threadId, frameIndex, cmd)
                exec1 != null -> exec1.invoke(driver, cmd)
                else -> return null
            }

            if (!Files.exists(dumpPath)) return null
            val bytes = Files.readAllBytes(dumpPath)
            if (bytes.size < totalBytes) return null
            val exact = if (bytes.size == totalBytes) bytes else bytes.copyOf(totalBytes)
            exact to (if (isLldb) "lldb-dump" else "gdb-dump")
        } catch (t: Throwable) {
            log.debug("Local binary dump unavailable: ${unwrapReflection(t).message}")
            null
        } finally {
            runCatching { Files.deleteIfExists(dumpPath) }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Fallback path: Standard IntelliJ XDebuggerEvaluator (works without Cidr internals)
    // ---------------------------------------------------------------------------------------------

    private fun readHeaderViaEvaluator(
        session: XDebugSession,
        expression: String,
        typeHint: String?,
        timeoutSeconds: Int
    ): OpenCvMatHeader {
        val prefixes = buildCandidatePrefixes(expression.trim(), typeHint)
        var lastError: Exception? = null
        for (prefix in prefixes) {
            try {
                val rows = evalLong(session, "${prefix}rows", timeoutSeconds).toInt()
                val cols = evalLong(session, "${prefix}cols", timeoutSeconds).toInt()
                val flags = evalLong(session, "${prefix}flags", timeoutSeconds).toInt()
                val step = runCatching { evalLong(session, "${prefix}step.p[0]", timeoutSeconds) }
                    .recoverCatching { evalLong(session, "${prefix}step.buf[0]", timeoutSeconds) }
                    .getOrDefault(0L)
                val dataAddr = runCatching { evalLong(session, "(void*)(${prefix}data)", timeoutSeconds) }
                    .recoverCatching { evalLong(session, "${prefix}data", timeoutSeconds) }
                    .recoverCatching { evalLong(session, "(unsigned long long)(${prefix}data)", timeoutSeconds) }
                    .getOrThrow()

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
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Unable to evaluate cv::Mat header for '$expression'")
    }

    private fun evalLong(session: XDebugSession, expr: String, timeoutSeconds: Int): Long {
        val raw = XDebuggerEvalHelper.evaluateToString(session, expr, timeoutSeconds)
        return parseCppInteger(raw)
    }

    private fun readRawMemoryFallback(
        session: XDebugSession,
        dataAddress: Long,
        totalBytes: Int,
        preferFastLocal: Boolean,
        timeoutSeconds: Int
    ): Pair<ByteArray, String> {
        if (isCidrProcess(session)) {
            val coords = extractFrameCoords(session)
            val cidrBytes = runCidrCommand(session, timeoutSeconds) { driver ->
                tryDriverDumpMemory(driver, dataAddress, totalBytes)?.let { return@runCidrCommand it to "cidr-dump-memory" }
                if (preferFastLocal && coords != null) {
                    tryDriverLocalBinaryDump(driver, coords.threadId, coords.frameIndex, dataAddress, totalBytes)
                        ?.let { return@runCidrCommand it }
                }
                null
            }
            if (cidrBytes != null) return cidrBytes
        }

        val bytes = readMemoryViaEvaluatorFallback(session, dataAddress, totalBytes, timeoutSeconds)
        return bytes to "eval-chunk"
    }

    /**
     * Universal fallback using standard `XDebuggerEvaluator` by reading 64-bit unsigned word arrays in chunks.
     * Dynamically adapts chunk size if the debugger truncates array output (`...`) and strictly strips
     * type prefixes / addresses so pixel bytes are never shifted or corrupted.
     */
    private fun readMemoryViaEvaluatorFallback(
        session: XDebugSession,
        address: Long,
        totalBytes: Int,
        timeoutSeconds: Int
    ): ByteArray {
        val out = ByteArray(totalBytes)
        val wordsTotal = (totalBytes + 7) / 8
        var wordsPerChunk = 512
        var wordOffset = 0

        while (wordOffset < wordsTotal) {
            val count = minOf(wordsPerChunk, wordsTotal - wordOffset)
            val addr = address + wordOffset.toLong() * 8L
            val addrHex = "0x" + java.lang.Long.toUnsignedString(addr, 16)
            val expr = "*(unsigned long long(*)[$count])($addrHex)"
            val raw = XDebuggerEvalHelper.evaluateToString(session, expr, timeoutSeconds)
            val parsed = parseCppUnsignedLongArrayDetailed(raw, count)
            val words = parsed.words
            if (words.isEmpty()) {
                throw IllegalStateException("Fallback memory read returned no data at $addrHex (raw=${raw.take(120)})")
            }
            // If the debugger truncated the presentation, shrink future chunk requests to match its limit
            if (parsed.truncated && words.size < wordsPerChunk) {
                wordsPerChunk = words.size.coerceAtLeast(1)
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

    private fun invokeNoArgString(target: Any, methodName: String): String? {
        return runCatching {
            val m = target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 }
            m?.invoke(target) as? String
        }.getOrNull()
    }

    private fun unwrapReflection(t: Throwable): Throwable {
        var cur = t
        while (cur is InvocationTargetException && cur.targetException != null) {
            cur = cur.targetException
        }
        return cur
    }

    private fun defaultReturnValue(returnType: Class<*>): Any? = when (returnType) {
        Boolean::class.javaPrimitiveType -> false
        Byte::class.javaPrimitiveType -> 0.toByte()
        Short::class.javaPrimitiveType -> 0.toShort()
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        Char::class.javaPrimitiveType -> '\u0000'
        else -> null
    }

    data class ParsedWordArray(
        val words: LongArray,
        val truncated: Boolean
    )

    companion object {

        private val SIMPLE_POSTFIX_EXPR_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_:.\\[\\]]*(?:->[A-Za-z_][A-Za-z0-9_:.\\[\\]]*)*$")

        private fun wrapIfNeeded(expr: String): String {
            val trimmed = expr.trim()
            return if (SIMPLE_POSTFIX_EXPR_REGEX.matches(trimmed)) {
                trimmed
            } else {
                "($trimmed)"
            }
        }

        private fun isSmartPointerType(typeHint: String?): Boolean {
            val hint = typeHint?.trim()?.lowercase() ?: return false
            return hint.contains("shared_ptr") || hint.contains("unique_ptr") || hint.contains("weak_ptr")
        }

        /**
         * Strips outer `const` / `volatile` / `&` / `&&` qualifiers to determine whether a C++ type
         * is a raw pointer (e.g. `const cv::Mat *`, `const cv::Mat * const &`) vs value/reference
         * (`cv::Mat`, `const cv::Mat &`, `cv::Mat const &`).
         */
        private fun isRawPointerType(typeHint: String?): Boolean {
            val raw = typeHint?.trim()?.lowercase() ?: return false
            if (isSmartPointerType(raw)) return false
            var s = raw
            while (true) {
                val prev = s
                s = s.trim()
                    .removeSuffix("&&")
                    .removeSuffix("&")
                    .trim()
                    .removeSuffix("const")
                    .removeSuffix("volatile")
                    .trim()
                if (s == prev) break
            }
            return s.endsWith("*")
        }

        fun resolveAccessPrefix(expression: String, typeHint: String?): String {
            val base = wrapIfNeeded(expression)
            return when {
                isSmartPointerType(typeHint) -> "$base.get()->"
                isRawPointerType(typeHint) -> "$base->"
                else -> "$base."
            }
        }

        private fun buildCandidatePrefixes(expression: String, typeHint: String?): List<String> {
            val primary = resolveAccessPrefix(expression, typeHint)
            val result = ArrayList<String>(3)
            result.add(primary)
            val base = wrapIfNeeded(expression)
            if (typeHint.isNullOrBlank()) {
                // Auto-probe `.` then `->` when invoked from Editor / Expression bar without type info
                val alt = if (primary.endsWith("->")) "$base." else "$base->"
                if (alt !in result) result.add(alt)
            } else {
                // Also try opposite operator as last resort in case debugger type representation differs
                val alt = if (primary.endsWith("->")) "$base." else "$base->"
                if (alt !in result) result.add(alt)
            }
            return result
        }

        fun parseCppInteger(raw: String): Long {
            // Cut off any string preview after `"` (e.g. `0x0000014332dae90a "\x19##..."`)
            // so bytes inside a char* string preview are never mistaken for hex/decimal tokens.
            val beforeQuote = raw.indexOf('"').let { idx -> if (idx >= 0) raw.substring(0, idx) else raw }.trim()
            val s = beforeQuote.ifEmpty { raw.trim() }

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

        fun parseCppUnsignedLongArray(raw: String, maxCount: Int = Int.MAX_VALUE): LongArray {
            return parseCppUnsignedLongArrayDetailed(raw, maxCount).words
        }

        /**
         * Parses GDB `{123, 456, 789}`, GDB `{0 <repeats 16 times>, 5}`, or
         * LLDB `(unsigned long long [4]) $0 = ([0] = 123, [1] = 456, ...)` into exact 64-bit words.
         *
         * Crucially strips any leading type cast (`(unsigned long long [512])`), LLDB `$0 =`,
         * and leading memory addresses (`@0x...` / `0x...`) BEFORE the array body, so extra tokens
         * are never prepended as bogus pixels.
         */
        fun parseCppUnsignedLongArrayDetailed(raw: String, maxCount: Int = Int.MAX_VALUE): ParsedWordArray {
            val body = extractArrayBody(raw)
            val truncated = body.contains("...")

            // If truncated with `...`, drop everything from the last comma before `...` onward
            // so a partially-printed trailing number is never misparsed.
            val safeBody = if (truncated) {
                val dotsIdx = body.indexOf("...")
                val prefix = body.substring(0, dotsIdx).trimEnd()
                val lastComma = prefix.lastIndexOf(',')
                if (lastComma >= 0) prefix.substring(0, lastComma) else prefix
            } else {
                body
            }

            // Remove LLDB element index labels like `[0] =`
            val noIndices = safeBody.replace(Regex("\\[\\d+\\]\\s*="), " ")

            // Split by comma to accurately expand GDB `<repeats N times>` syntax
            val out = ArrayList<Long>()
            val numRegex = Regex("0[xX][0-9a-fA-F]+|\\b\\d+\\b")
            val repeatRegex = Regex("<\\s*repeats\\s+(\\d+)\\s+times\\s*>", RegexOption.IGNORE_CASE)

            for (part in noIndices.split(',')) {
                if (out.size >= maxCount) break
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue

                val repeatMatch = repeatRegex.find(trimmed)
                val valueStr = if (repeatMatch != null) {
                    trimmed.substring(0, repeatMatch.range.first).trim()
                } else {
                    trimmed
                }

                val numMatch = numRegex.find(valueStr) ?: continue
                val tok = numMatch.value
                val parsedVal = if (tok.startsWith("0x", ignoreCase = true)) {
                    java.lang.Long.parseUnsignedLong(tok.substring(2), 16)
                } else {
                    java.lang.Long.parseUnsignedLong(tok)
                }

                val repeatCount = repeatMatch?.groupValues?.get(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val toAdd = minOf(repeatCount, maxCount - out.size)
                for (r in 0 until toAdd) {
                    out.add(parsedVal)
                }
            }

            return ParsedWordArray(out.toLongArray(), truncated)
        }

        private fun extractArrayBody(raw: String): String {
            val s = raw.trim()
            // 1. Prefer `{ ... }` (GDB and CLion Cidr array presentations)
            val braceStart = s.indexOf('{')
            if (braceStart >= 0) {
                val braceEnd = s.lastIndexOf('}')
                return if (braceEnd > braceStart) s.substring(braceStart + 1, braceEnd) else s.substring(braceStart + 1)
            }
            // 2. Handle LLDB `([0] = ..., [1] = ...)` — skip any leading `(type [N]) $0 =` before the value `(`
            val eqIdx = s.indexOf('=')
            val searchFrom = if (eqIdx >= 0 && !s.substring(0, eqIdx).contains("[0]")) eqIdx + 1 else 0
            val parenStart = s.indexOf('(', searchFrom)
            if (parenStart >= 0) {
                val parenEnd = s.lastIndexOf(')')
                return if (parenEnd > parenStart) s.substring(parenStart + 1, parenEnd) else s.substring(parenStart + 1)
            }
            return s
        }
    }
}
