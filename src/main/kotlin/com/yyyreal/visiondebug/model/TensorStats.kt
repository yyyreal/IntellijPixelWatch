package com.yyyreal.visiondebug.model

data class TensorStats(
    val min: Double,
    val max: Double,
    val mean: Double,
    val std: Double,
    val validCount: Long,
    val nanCount: Long,
    val infCount: Long,
    /** 256-bin histogram over [min, max] */
    val histogram: IntArray
) {
    val hasNonFinite: Boolean get() = nanCount > 0 || infCount > 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TensorStats) return false
        return min == other.min &&
            max == other.max &&
            mean == other.mean &&
            std == other.std &&
            validCount == other.validCount &&
            nanCount == other.nanCount &&
            infCount == other.infCount &&
            histogram.contentEquals(other.histogram)
    }

    override fun hashCode(): Int {
        var result = min.hashCode()
        result = 31 * result + max.hashCode()
        result = 31 * result + mean.hashCode()
        result = 31 * result + std.hashCode()
        result = 31 * result + validCount.hashCode()
        result = 31 * result + nanCount.hashCode()
        result = 31 * result + infCount.hashCode()
        result = 31 * result + histogram.contentHashCode()
        return result
    }

    companion object {
        val EMPTY = TensorStats(0.0, 0.0, 0.0, 0.0, 0L, 0L, 0L, IntArray(256))
    }
}
