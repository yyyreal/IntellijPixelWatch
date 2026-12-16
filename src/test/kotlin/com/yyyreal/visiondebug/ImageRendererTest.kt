package com.yyyreal.visiondebug

import com.yyyreal.visiondebug.model.*
import com.yyyreal.visiondebug.render.Colormaps
import com.yyyreal.visiondebug.render.ImageRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ImageRendererTest {

    @Test
    fun `swaps BGR and RGB channels accurately`() {
        // 1x1 pixel with bytes [10, 20, 30]
        val data = TensorData(
            expression = "img",
            sourceKind = SourceKind.OPENCV_MAT,
            dtype = DType.UINT8,
            shape = intArrayOf(1, 1, 3),
            rawBytes = byteArrayOf(10, 20, 30)
        )

        val rgbImg = ImageRenderer.render(
            data,
            RenderOptions(dimLayout = DimLayout.HWC, channelOrder = ChannelOrder.RGB, normMode = NormMode.RAW_8BIT)
        ).image
        assertEquals(0xFF0A141E.toInt(), rgbImg.getRGB(0, 0))

        val bgrImg = ImageRenderer.render(
            data,
            RenderOptions(dimLayout = DimLayout.HWC, channelOrder = ChannelOrder.BGR, normMode = NormMode.RAW_8BIT)
        ).image
        assertEquals(0xFF1E140A.toInt(), bgrImg.getRGB(0, 0))

        // Verify OpenCV cv::Mat defaults render BGR -> R=30, G=20, B=10
        val cvDefaults = RenderOptions.defaultsFor(data)
        assertEquals(ChannelOrder.BGR, cvDefaults.channelOrder)
        val defaultImg = ImageRenderer.render(data, cvDefaults).image
        assertEquals(0xFF1E140A.toInt(), defaultImg.getRGB(0, 0))
    }

    @Test
    fun `renders single channel with colormap and CHW transposition`() {
        // CHW (3, 1, 2): Ch0=[0, 255], Ch1=[50, 100], Ch2=[10, 20]
        val raw = byteArrayOf(
            0, 255.toByte(),
            50, 100,
            10, 20
        )
        val data = TensorData("t", SourceKind.PYTORCH, DType.UINT8, intArrayOf(3, 1, 2), rawBytes = raw)
        val rendered = ImageRenderer.render(
            data,
            RenderOptions(
                dimLayout = DimLayout.CHW,
                selectedChannel = 0,
                normMode = NormMode.RAW_8BIT,
                colormap = ColormapType.JET
            )
        )
        val lut = Colormaps.lut(ColormapType.JET)
        assertEquals(2, rendered.image.width)
        assertEquals(1, rendered.image.height)
        assertEquals(lut[0], rendered.image.getRGB(0, 0))
        assertEquals(lut[255], rendered.image.getRGB(1, 0))
    }

    @Test
    fun `supports 12-bit and 16-bit right bit-shift conversion`() {
        val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort((0x0F00).toShort()) // 3840 >> 4 = 240
        bb.putShort((0x8000).toShort()) // 32768 >> 8 = 128
        val data = TensorData("raw16", SourceKind.NUMPY, DType.UINT16, intArrayOf(1, 2), rawBytes = bb.array())

        val shift4 = ImageRenderer.render(
            data,
            RenderOptions(normMode = NormMode.BIT_SHIFT, bitShift = 4, colormap = ColormapType.GRAY)
        ).image
        assertEquals(240, shift4.getRGB(0, 0) and 0xFF)
        assertEquals(255, shift4.getRGB(1, 0) and 0xFF) // 32768 >> 4 = 2048 -> clamped 255

        val shift8 = ImageRenderer.render(
            data,
            RenderOptions(normMode = NormMode.BIT_SHIFT, bitShift = 8, colormap = ColormapType.GRAY)
        ).image
        assertEquals(15, shift8.getRGB(0, 0) and 0xFF) // 3840 >> 8 = 15
        assertEquals(128, shift8.getRGB(1, 0) and 0xFF) // 32768 >> 8 = 128
    }

    @Test
    fun `supports float auto min-max, float 0-1, custom range, and diff heatmap`() {
        val bbA = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(-1.0f).putFloat(1.0f)
        val bbB = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(-1.0f).putFloat(0.0f)
        val dataA = TensorData("a", SourceKind.PYTORCH, DType.FLOAT32, intArrayOf(1, 2), rawBytes = bbA.array())
        val dataB = TensorData("b", SourceKind.PYTORCH, DType.FLOAT32, intArrayOf(1, 2), rawBytes = bbB.array())

        val autoImg = ImageRenderer.render(dataA, RenderOptions(normMode = NormMode.AUTO_MINMAX)).image
        assertEquals(0, autoImg.getRGB(0, 0) and 0xFF)
        assertEquals(255, autoImg.getRGB(1, 0) and 0xFF)

        val customImg = ImageRenderer.render(
            dataA,
            RenderOptions(normMode = NormMode.CUSTOM_RANGE, customMin = 0.0, customMax = 2.0)
        ).image
        assertEquals(0, customImg.getRGB(0, 0) and 0xFF) // -1.0 clamped to 0
        assertEquals(128, customImg.getRGB(1, 0) and 0xFF) // 1.0 is midpoint -> 128

        val diff = ImageRenderer.renderDifference(dataA, RenderOptions(), dataB, RenderOptions(), ColormapType.VIRIDIS)
        assertEquals(1.0, diff.maxAbsDiff, 1e-6)
        assertEquals(0.5, diff.meanAbsDiff, 1e-6)
        assertEquals(kotlin.math.sqrt(0.5), diff.rmse, 1e-6)
    }

    @Test
    fun `all 8 colormaps generate valid 256-entry opaque LUTs`() {
        for (cm in ColormapType.entries) {
            val lut = Colormaps.lut(cm)
            assertEquals(256, lut.size)
            for (v in lut) {
                assertEquals(0xFF, (v ushr 24) and 0xFF, "Expected opaque alpha in colormap $cm")
            }
        }
    }
}
