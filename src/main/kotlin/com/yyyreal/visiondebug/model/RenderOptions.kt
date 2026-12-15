package com.yyyreal.visiondebug.model

enum class DimLayout(val displayName: String) {
    AUTO("Auto"),
    HWC("HWC / NHWC"),
    CHW("CHW / NCHW")
}

enum class ChannelOrder(val displayName: String) {
    RGB("RGB / RGBA"),
    BGR("BGR / BGRA"),
    REVERSE("Reverse Channels")
}

enum class NormMode(val displayName: String) {
    RAW_8BIT("Raw 8-bit (Clamp 0..255)"),
    AUTO_MINMAX("Auto Min-Max Stretch"),
    FLOAT_01("Float [0.0, 1.0] -> [0, 255]"),
    BIT_SHIFT("Bit-Shift (10/12/14/16-bit)"),
    CUSTOM_RANGE("Custom Window [Min, Max]")
}

enum class ColormapType(val displayName: String) {
    GRAY("Grayscale"),
    JET("Jet"),
    VIRIDIS("Viridis"),
    TURBO("Turbo"),
    INFERNO("Inferno"),
    PLASMA("Plasma"),
    HOT("Hot"),
    BONE("Bone")
}

data class RenderOptions(
    val dimLayout: DimLayout = DimLayout.AUTO,
    val channelOrder: ChannelOrder = ChannelOrder.RGB,
    /** -1 means all channels (RGB/BGR/RGBA/Grayscale); >= 0 selects a single channel index */
    val selectedChannel: Int = -1,
    val normMode: NormMode = NormMode.AUTO_MINMAX,
    /** Used when normMode == BIT_SHIFT: shift right by N bits (e.g., 4 for 12-bit, 8 for 16-bit) */
    val bitShift: Int = 8,
    /** Used when normMode == CUSTOM_RANGE */
    val customMin: Double = 0.0,
    val customMax: Double = 255.0,
    val colormap: ColormapType = ColormapType.GRAY,
    val batchIndex: Int = 0,
    val applyAlpha: Boolean = true,
    val hexDisplay: Boolean = false,
    val showPixelGrid: Boolean = true,
    val showPixelValues: Boolean = true,
    val autoRefresh: Boolean = false
) {
    companion object {
        fun defaultsFor(data: TensorData, defaultNumpyBgr: Boolean = true): RenderOptions {
            val channelOrder = when (data.sourceKind) {
                SourceKind.OPENCV_MAT -> ChannelOrder.BGR
                SourceKind.NUMPY -> if (defaultNumpyBgr) ChannelOrder.BGR else ChannelOrder.RGB
                SourceKind.PYTORCH -> ChannelOrder.RGB
            }
            val dimLayout = when (data.sourceKind) {
                SourceKind.PYTORCH -> DimLayout.AUTO
                SourceKind.OPENCV_MAT -> DimLayout.HWC
                SourceKind.NUMPY -> DimLayout.AUTO
            }
            val normMode = when (data.dtype) {
                DType.UINT8 -> NormMode.RAW_8BIT
                DType.BOOL -> NormMode.AUTO_MINMAX
                DType.UINT16, DType.INT16 -> NormMode.AUTO_MINMAX
                DType.FLOAT16, DType.FLOAT32, DType.FLOAT64 -> NormMode.AUTO_MINMAX
                else -> NormMode.AUTO_MINMAX
            }
            val bitShift = when (data.dtype) {
                DType.UINT16, DType.INT16 -> 8
                else -> 0
            }
            return RenderOptions(
                dimLayout = dimLayout,
                channelOrder = channelOrder,
                normMode = normMode,
                bitShift = bitShift
            )
        }
    }
}
