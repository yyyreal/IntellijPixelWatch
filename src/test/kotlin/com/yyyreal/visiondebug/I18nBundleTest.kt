package com.yyyreal.visiondebug

import com.yyyreal.visiondebug.i18n.HostIde
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.ResourceBundle

class I18nBundleTest {

    @Test
    fun `English and Simplified Chinese resource bundles have identical keys and valid translations`() {
        val en = ResourceBundle.getBundle("messages.VisionDebugBundle", Locale.ROOT)
        val zh = ResourceBundle.getBundle("messages.VisionDebugBundle", Locale.SIMPLIFIED_CHINESE)

        val enKeys = en.keySet()
        val zhKeys = zh.keySet()

        assertTrue(enKeys.isNotEmpty(), "English bundle should not be empty")
        assertEquals(enKeys, zhKeys, "English and Chinese bundles must define the exact same keys")

        // Verify key Chinese strings decoded properly as UTF-8
        assertEquals("在 PixelWatch 中查看", zh.getString("action.com.yyyreal.visiondebug.ViewAsImageAction.text"))
        assertEquals("View in PixelWatch", en.getString("action.com.yyyreal.visiondebug.ViewAsImageAction.text"))
        assertEquals("通道序:", zh.getString("viewer.label.order"))
        assertEquals("Order:", en.getString("viewer.label.order"))

        // Verify IDE-specific welcome screens only mention the target IDE and its data types
        val zhPy = zh.getString("toolwindow.welcome.html.pycharm")
        assertTrue(zhPy.contains("PyCharm") && !zhPy.contains("CLion"))
        assertTrue(zhPy.contains("numpy.ndarray") && zhPy.contains("torch.Tensor") && !zhPy.contains("cv::Mat"))

        val zhCl = zh.getString("toolwindow.welcome.html.clion")
        assertTrue(zhCl.contains("CLion") && !zhCl.contains("PyCharm"))
        assertTrue(zhCl.contains("cv::Mat") && !zhCl.contains("numpy.ndarray") && !zhCl.contains("torch.Tensor"))
    }

    @Test
    fun `detects PyCharm and CLion host IDEs accurately`() {
        assertEquals(HostIde.PYCHARM, VisionDebugBundle.resolveHostIde("PY", "PyCharm"))
        assertEquals(HostIde.PYCHARM, VisionDebugBundle.resolveHostIde("PC", "PyCharm Community"))
        assertEquals(HostIde.CLION, VisionDebugBundle.resolveHostIde("CL", "CLion"))
        assertEquals(HostIde.PYCHARM, VisionDebugBundle.resolveHostIde(null, "PyCharm Professional"))
        assertEquals(HostIde.CLION, VisionDebugBundle.resolveHostIde(null, "CLion Nova"))
        assertEquals(HostIde.OTHER, VisionDebugBundle.resolveHostIde("IU", "IntelliJ IDEA"))
    }
}
