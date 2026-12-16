package com.yyyreal.visiondebug.ui

import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout

/**
 * FlowLayout subclass that accurately computes wrapped multi-row preferred height
 * based on the container's current width, preventing toolbar buttons from being clipped
 * when the IntelliJ Tool Window is narrowed.
 */
class ResponsiveWrapLayout(
    align: Int = LEFT,
    hgap: Int = 6,
    vgap: Int = 4
) : FlowLayout(align, hgap, vgap) {

    override fun preferredLayoutSize(target: Container): Dimension = layoutSize(target, preferred = true)

    override fun minimumLayoutSize(target: Container): Dimension {
        val min = layoutSize(target, preferred = false)
        min.width = 0
        return min
    }

    private fun layoutSize(target: Container, preferred: Boolean): Dimension {
        synchronized(target.treeLock) {
            var targetWidth = target.parent?.let { p ->
                val pi = p.insets
                (p.width - pi.left - pi.right).takeIf { it > 0 }
            } ?: target.width
            var parent: Container? = target.parent
            while (targetWidth <= 0 && parent != null) {
                targetWidth = parent.width
                parent = parent.parent
            }
            if (targetWidth <= 0) {
                targetWidth = Int.MAX_VALUE
            }

            val hgap = hgap
            val vgap = vgap
            val insets = target.insets
            val maxWidth = (targetWidth - (insets.left + insets.right + hgap * 2)).coerceAtLeast(1)

            val dim = Dimension(0, 0)
            var rowWidth = 0
            var rowHeight = 0

            for (i in 0 until target.componentCount) {
                val m = target.getComponent(i)
                if (!m.isVisible) continue
                val d = if (preferred) m.preferredSize else m.minimumSize

                if (rowWidth > 0 && rowWidth + hgap + d.width > maxWidth) {
                    addRow(dim, rowWidth, rowHeight)
                    rowWidth = 0
                    rowHeight = 0
                }
                if (rowWidth > 0) {
                    rowWidth += hgap
                }
                rowWidth += d.width
                rowHeight = maxOf(rowHeight, d.height)
            }
            addRow(dim, rowWidth, rowHeight)

            dim.width += insets.left + insets.right + hgap * 2
            dim.height += insets.top + insets.bottom + vgap * 2
            return dim
        }
    }

    private fun addRow(dim: Dimension, rowWidth: Int, rowHeight: Int) {
        dim.width = maxOf(dim.width, rowWidth)
        if (dim.height > 0) {
            dim.height += vgap
        }
        dim.height += rowHeight
    }
}
