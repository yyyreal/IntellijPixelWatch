package com.yyyreal.visiondebug

import com.yyyreal.visiondebug.debug.ExtractionResult
import com.yyyreal.visiondebug.debug.OpenCvMatExtractor
import com.yyyreal.visiondebug.debug.PythonExtractor
import com.yyyreal.visiondebug.debug.SimpleJsonParser
import com.yyyreal.visiondebug.debug.XDebuggerEvalHelper
import com.yyyreal.visiondebug.model.DType
import com.yyyreal.visiondebug.model.SourceKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.Base64
import java.util.zip.Deflater

class ExtractorProtocolTest {

    @Test
    fun `parses local binary file Python extraction response`() {
        val temp = Files.createTempFile("vd_test_", ".bin")
        try {
            val payload = byteArrayOf(1, 2, 3, 4, 5, 6)
            Files.write(temp, payload)
            val json = """{"ok":true,"mode":"file","kind":"pytorch","device":"cuda:0","dtype":"uint8","shape":[1,2,3],"orig_shape":[1,2,3],"path":"${temp.toString().replace("\\", "\\\\")}","nbytes":6}"""
            val result = PythonExtractor.parseResponse("tensor", json, temp, elapsedMs = 3)
            assertTrue(result is ExtractionResult.Success)
            val data = (result as ExtractionResult.Success).data
            assertEquals(SourceKind.PYTORCH, data.sourceKind)
            assertEquals("cuda:0", data.device)
            assertEquals(DType.UINT8, data.dtype)
            assertArrayEquals(intArrayOf(1, 2, 3), data.shape)
            assertArrayEquals(payload, data.rawBytes)
            assertEquals("local-binary", data.transportMode)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    @Test
    fun `parses remote zlib+base64 Python extraction response`() {
        val payload = byteArrayOf(11, 22, 33, 44)
        val def = Deflater(1)
        def.setInput(payload)
        def.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64)
        while (!def.finished()) out.write(buf, 0, def.deflate(buf))
        def.end()
        val b64 = Base64.getEncoder().encodeToString(out.toByteArray())

        val json = """{"ok":true,"mode":"zlib_b64","kind":"numpy","device":"cpu","dtype":"uint8","shape":[2,2],"orig_shape":[2,2],"nbytes":4,"data":"$b64"}"""
        val result = PythonExtractor.parseResponse("arr", json, null, elapsedMs = 12)
        assertTrue(result is ExtractionResult.Success)
        val data = (result as ExtractionResult.Success).data
        assertEquals(SourceKind.NUMPY, data.sourceKind)
        assertEquals("remote-zlib", data.transportMode)
        assertArrayEquals(payload, data.rawBytes)
    }

    @Test
    fun `unquotes Python and C++ debugger strings and parses JSON`() {
        val pyQuoted = "'{\"ok\": true, \"mode\": \"file\", \"path\": \"C:\\\\temp\\\\a.bin\"}'"
        val clean = XDebuggerEvalHelper.unquoteDebuggerString(pyQuoted)
        val obj = SimpleJsonParser.parseObject(clean)
        assertEquals(true, obj["ok"])
        assertEquals("file", obj["mode"])
    }

    @Test
    fun `resolves C++ cv Mat value, const ref, pointer, and smart pointer access prefixes`() {
        assertEquals("img.", OpenCvMatExtractor.resolveAccessPrefix("img", "cv::Mat"))
        assertEquals("img.", OpenCvMatExtractor.resolveAccessPrefix("img", "const cv::Mat &"))
        assertEquals("img.", OpenCvMatExtractor.resolveAccessPrefix("img", "cv::Mat const &"))
        assertEquals("this->m_img.", OpenCvMatExtractor.resolveAccessPrefix("this->m_img", "const cv::Mat &"))
        assertEquals("(*ptr).", OpenCvMatExtractor.resolveAccessPrefix("*ptr", "const cv::Mat &"))
        assertEquals("pImg->", OpenCvMatExtractor.resolveAccessPrefix("pImg", "cv::Mat *"))
        assertEquals("pImg->", OpenCvMatExtractor.resolveAccessPrefix("pImg", "const cv::Mat *"))
        assertEquals("pImg->", OpenCvMatExtractor.resolveAccessPrefix("pImg", "const cv::Mat * const &"))
        assertEquals("spImg.get()->", OpenCvMatExtractor.resolveAccessPrefix("spImg", "std::shared_ptr<cv::Mat>"))
        assertEquals("spImg.get()->", OpenCvMatExtractor.resolveAccessPrefix("spImg", "const std::shared_ptr<const cv::Mat> &"))
        assertEquals("upImg.get()->", OpenCvMatExtractor.resolveAccessPrefix("upImg", "std::unique_ptr<cv::Mat>"))
    }

    @Test
    fun `parses GDB and LLDB integer and unsigned long array formats without prefix or truncation corruption`() {
        assertEquals(480L, OpenCvMatExtractor.parseCppInteger("480"))
        assertEquals(0x7FF01234L, OpenCvMatExtractor.parseCppInteger("(unsigned long long) 0x7ff01234"))
        assertEquals(
            0x0000014332dae90aL,
            OpenCvMatExtractor.parseCppInteger("0x0000014332dae90a \"\\x19##0xdeadbeef\"")
        )
        assertArrayEquals(
            longArrayOf(10L, 20L, 255L),
            OpenCvMatExtractor.parseCppUnsignedLongArray("{10, 20, 0xff}")
        )
        assertArrayEquals(
            longArrayOf(100L, 200L),
            OpenCvMatExtractor.parseCppUnsignedLongArray("([0] = 100, [1] = 200)")
        )
        // LLDB type prefix + result var must NOT be parsed as pixel words
        assertArrayEquals(
            longArrayOf(10L, 20L, 30L),
            OpenCvMatExtractor.parseCppUnsignedLongArray("(unsigned long long [3]) \$4 = ([0] = 10, [1] = 20, [2] = 30)")
        )
        // CLion leading @address before braces must NOT shift pixel bytes by 8 bytes
        assertArrayEquals(
            longArrayOf(111L, 222L, 333L),
            OpenCvMatExtractor.parseCppUnsignedLongArray("@0x0000014332dae90a {111, 222, 333}")
        )
        // GDB repeat syntax
        assertArrayEquals(
            longArrayOf(0L, 0L, 0L, 42L, 99L, 99L),
            OpenCvMatExtractor.parseCppUnsignedLongArray("{0 <repeats 3 times>, 42, 99 <repeats 2 times>}")
        )
        // Truncated presentation drops partial trailing value cleanly
        val trunc = OpenCvMatExtractor.parseCppUnsignedLongArrayDetailed("{111, 222, 333...}", maxCount = 512)
        assertTrue(trunc.truncated)
        assertArrayEquals(longArrayOf(111L, 222L), trunc.words)
    }

    @Test
    fun `generated Python expression is single-line with balanced delimiters`() {
        val expr = PythonExtractor.buildExtractionExpression(
            variableExpr = "img",
            markerPath = "C:\\Temp\\probe.mrk",
            outPath = "C:\\Temp\\out.bin",
            maxBytes = 1024L * 1024L
        )
        assertFalse(expr.contains('\n'))
        assertTrue(expr.startsWith("(lambda"))

        // Verify balanced (), [], {} outside single-quoted string literals
        var parens = 0
        var brackets = 0
        var braces = 0
        var inStr = false
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            if (inStr) {
                if (c == '\\') {
                    i += 2
                    continue
                } else if (c == '\'') {
                    inStr = false
                }
            } else {
                when (c) {
                    '\'' -> inStr = true
                    '(' -> parens++
                    ')' -> parens--
                    '[' -> brackets++
                    ']' -> brackets--
                    '{' -> braces++
                    '}' -> braces--
                }
                assertTrue(parens >= 0, "Unbalanced ')' at index $i")
                assertTrue(brackets >= 0, "Unbalanced ']' at index $i")
                assertTrue(braces >= 0, "Unbalanced '}' at index $i")
            }
            i++
        }
        assertFalse(inStr, "Unterminated string literal in Python expression")
        assertEquals(0, parens, "Unbalanced parentheses in Python expression")
        assertEquals(0, brackets, "Unbalanced brackets in Python expression")
        assertEquals(0, braces, "Unbalanced braces in Python expression")
    }
}
