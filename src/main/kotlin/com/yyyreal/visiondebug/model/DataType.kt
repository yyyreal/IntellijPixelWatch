package com.yyyreal.visiondebug.model

enum class SourceKind(val displayName: String) {
    NUMPY("NumPy"),
    PYTORCH("PyTorch"),
    OPENCV_MAT("OpenCV cv::Mat");

    companion object {
        fun fromWireName(name: String?): SourceKind = when (name?.lowercase()) {
            "pytorch", "torch" -> PYTORCH
            "opencv", "cv::mat", "opencv_mat" -> OPENCV_MAT
            else -> NUMPY
        }
    }
}

enum class DType(
    val displayName: String,
    val byteSize: Int,
    val bitDepth: Int,
    val isFloat: Boolean,
    val isSigned: Boolean,
    val maxNominalValue: Double
) {
    BOOL("bool", 1, 1, false, false, 1.0),
    UINT8("uint8", 1, 8, false, false, 255.0),
    INT8("int8", 1, 8, false, true, 127.0),
    UINT16("uint16", 2, 16, false, false, 65535.0),
    INT16("int16", 2, 16, false, true, 32767.0),
    INT32("int32", 4, 32, false, true, 2147483647.0),
    INT64("int64", 8, 64, false, true, 9223372036854775807.0),
    FLOAT16("float16", 2, 16, true, true, 1.0),
    FLOAT32("float32", 4, 32, true, true, 1.0),
    FLOAT64("float64", 8, 64, true, true, 1.0);

    companion object {
        fun fromNumpyOrTorch(name: String): DType {
            val normalized = name.trim().lowercase()
                .removePrefix("torch.")
                .removePrefix("numpy.")
                .removePrefix("np.")
                .removePrefix("<")
                .removePrefix(">")
                .removePrefix("|")
            return when (normalized) {
                "bool", "bool_", "b1" -> BOOL
                "uint8", "u1", "ubyte" -> UINT8
                "int8", "i1", "byte" -> INT8
                "uint16", "u2", "ushort" -> UINT16
                "int16", "i2", "short" -> INT16
                "int32", "i4", "intc", "int" -> INT32
                "int64", "i8", "long", "intp", "longlong" -> INT64
                "float16", "f2", "half" -> FLOAT16
                "float32", "f4", "float", "bfloat16" -> FLOAT32
                "float64", "f8", "double" -> FLOAT64
                else -> throw IllegalArgumentException("Unsupported dtype: $name")
            }
        }

        /**
         * OpenCV depth constants from core/hal/interface.h:
         * CV_8U=0, CV_8S=1, CV_16U=2, CV_16S=3, CV_32S=4, CV_32F=5, CV_64F=6, CV_16F=7
         */
        fun fromOpenCvDepth(cvDepth: Int): DType = when (cvDepth and 7) {
            0 -> UINT8
            1 -> INT8
            2 -> UINT16
            3 -> INT16
            4 -> INT32
            5 -> FLOAT32
            6 -> FLOAT64
            7 -> FLOAT16
            else -> throw IllegalArgumentException("Unsupported OpenCV depth: $cvDepth")
        }
    }
}
