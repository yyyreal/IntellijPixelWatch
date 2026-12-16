package com.yyyreal.visiondebug.ui

import com.intellij.ide.ui.UISettings
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.yyyreal.visiondebug.i18n.VisionDebugBundle
import com.yyyreal.visiondebug.model.RenderOptions
import com.yyyreal.visiondebug.model.ResolvedGeometry
import com.yyyreal.visiondebug.model.TensorData
import java.awt.*
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import javax.swing.JPanel
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-DPI interactive image canvas with cursor-centered zoom, drag pan,
 * pixel grid + exact numeric/hex value overlay at high magnification,
 * and synchronized pan/zoom support for side-by-side comparison.
 */
class ImageCanvas : JPanel() {

    private var image: BufferedImage? = null
    private var tensorData: TensorData? = null
    private var geometry: ResolvedGeometry? = null
    private var renderOptions: RenderOptions = RenderOptions()

    var zoom: Double = 1.0
        private set
    var offsetX: Double = 0.0
        private set
    var offsetY: Double = 0.0
        private set

    private var hasFittedOnce = false
    private var lastFitWidth = -1
    private var lastFitHeight = -1
    var autoFitEnabled: Boolean = true
        private set
    private var lastDragPoint: Point? = null
    private var hoveredPixel: Point? = null

    var onPixelHovered: ((x: Int, y: Int) -> Unit)? = null
    var onPixelExited: (() -> Unit)? = null
    var onViewChanged: ((zoom: Double, offsetX: Double, offsetY: Double) -> Unit)? = null
    var onAutoFitChanged: ((enabled: Boolean) -> Unit)? = null

    private var suppressSyncNotification = false

    init {
        isOpaque = true
        background = JBColor(Color(0xECEEF2), Color(0x1E1F22))
        cursor = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)

        val mouseHandler = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON1 || e.button == MouseEvent.BUTTON2) {
                    lastDragPoint = e.point
                    cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
                }
            }

            override fun mouseReleased(e: MouseEvent) {
                lastDragPoint = null
                cursor = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
            }

            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) {
                    setAutoFit(true)
                }
            }

            override fun mouseDragged(e: MouseEvent) {
                val prev = lastDragPoint ?: return
                if (autoFitEnabled && (e.x != prev.x || e.y != prev.y)) {
                    setAutoFitInternal(false)
                }
                offsetX += (e.x - prev.x)
                offsetY += (e.y - prev.y)
                lastDragPoint = e.point
                notifyViewChanged()
                repaint()
            }

            override fun mouseMoved(e: MouseEvent) {
                updateHoveredPixel(e.x, e.y)
            }

            override fun mouseExited(e: MouseEvent) {
                hoveredPixel = null
                onPixelExited?.invoke()
                repaint()
            }

            override fun mouseWheelMoved(e: MouseWheelEvent) {
                if (autoFitEnabled) {
                    setAutoFitInternal(false)
                }
                val factor = if (e.preciseWheelRotation < 0) 1.25 else 1.0 / 1.25
                zoomAt(e.x.toDouble(), e.y.toDouble(), factor)
            }
        }
        addMouseListener(mouseHandler)
        addMouseMotionListener(mouseHandler)
        addMouseWheelListener(mouseHandler)

        // Continuously re-fit image in real time whenever the canvas resizes while auto-fit is enabled
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                if (autoFitEnabled && image != null && width > 10 && height > 10) {
                    applyFitGeometry()
                    repaint()
                }
            }
        })
    }

    fun setContent(
        image: BufferedImage,
        data: TensorData?,
        geometry: ResolvedGeometry?,
        options: RenderOptions,
        resetViewIfNewSize: Boolean = true
    ) {
        val prevW = this.image?.width
        val prevH = this.image?.height
        this.image = image
        this.tensorData = data
        this.geometry = geometry
        this.renderOptions = options

        if (autoFitEnabled || !hasFittedOnce || (resetViewIfNewSize && (prevW != image.width || prevH != image.height))) {
            hasFittedOnce = true
            fitToView()
        } else {
            repaint()
        }
    }

    fun setAutoFit(enabled: Boolean) {
        setAutoFitInternal(enabled)
        if (enabled) {
            fitToView()
        }
    }

    private fun setAutoFitInternal(enabled: Boolean) {
        if (autoFitEnabled != enabled) {
            autoFitEnabled = enabled
            onAutoFitChanged?.invoke(enabled)
        }
    }

    fun fitToView() {
        val img = image ?: return
        val cw = max(width, 1)
        val ch = max(height, 1)
        if (cw <= 1 || ch <= 1) {
            // Will fit on first paint/resize
            hasFittedOnce = false
            repaint()
            return
        }
        applyFitGeometry()
        notifyViewChanged()
        repaint()
    }

    private fun applyFitGeometry() {
        val img = image ?: return
        val cw = max(width, 1)
        val ch = max(height, 1)
        val margin = 16.0
        val zx = (cw - margin) / img.width.toDouble()
        val zy = (ch - margin) / img.height.toDouble()
        zoom = min(zx, zy).coerceIn(0.05, 80.0)
        offsetX = (cw - img.width * zoom) / 2.0
        offsetY = (ch - img.height * zoom) / 2.0
        lastFitWidth = cw
        lastFitHeight = ch
        hasFittedOnce = true
    }

    fun resetToActualSize() {
        setAutoFitInternal(false)
        val img = image ?: return
        val cw = max(width, 1)
        val ch = max(height, 1)
        zoom = 1.0
        offsetX = (cw - img.width) / 2.0
        offsetY = (ch - img.height) / 2.0
        notifyViewChanged()
        repaint()
    }

    fun zoomBy(factor: Double) {
        if (autoFitEnabled) setAutoFitInternal(false)
        zoomAt(width / 2.0, height / 2.0, factor)
    }

    fun syncViewFrom(newZoom: Double, newOffsetX: Double, newOffsetY: Double) {
        suppressSyncNotification = true
        autoFitEnabled = false
        zoom = newZoom.coerceIn(0.05, 80.0)
        offsetX = newOffsetX
        offsetY = newOffsetY
        hasFittedOnce = true
        suppressSyncNotification = false
        repaint()
    }

    private fun zoomAt(screenX: Double, screenY: Double, factor: Double) {
        val img = image ?: return
        if (img.width <= 0 || img.height <= 0) return
        val imgX = (screenX - offsetX) / zoom
        val imgY = (screenY - offsetY) / zoom
        val newZoom = (zoom * factor).coerceIn(0.05, 80.0)
        zoom = newZoom
        offsetX = screenX - imgX * newZoom
        offsetY = screenY - imgY * newZoom
        notifyViewChanged()
        repaint()
    }

    private fun notifyViewChanged() {
        if (!suppressSyncNotification) {
            onViewChanged?.invoke(zoom, offsetX, offsetY)
        }
    }

    private fun updateHoveredPixel(screenX: Int, screenY: Int) {
        val img = image ?: return
        val ix = floor((screenX - offsetX) / zoom).toInt()
        val iy = floor((screenY - offsetY) / zoom).toInt()
        if (ix in 0 until img.width && iy in 0 until img.height) {
            if (hoveredPixel?.x != ix || hoveredPixel?.y != iy) {
                hoveredPixel = Point(ix, iy)
                onPixelHovered?.invoke(ix, iy)
                if (zoom >= 6.0) repaint()
            }
        } else if (hoveredPixel != null) {
            hoveredPixel = null
            onPixelExited?.invoke()
            if (zoom >= 6.0) repaint()
        }
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g.create() as Graphics2D
        try {
            val img = image
            if (img == null) {
                g2.color = JBColor.GRAY
                val msg = VisionDebugBundle.ideMessage("canvas.empty")
                val fm = g2.fontMetrics
                g2.drawString(msg, (width - fm.stringWidth(msg)) / 2, height / 2)
                return
            }

            if (width > 10 && height > 10 && (!hasFittedOnce || (autoFitEnabled && (width != lastFitWidth || height != lastFitHeight)))) {
                applyFitGeometry()
            }

            val drawX = offsetX.roundToInt()
            val drawY = offsetY.roundToInt()
            val drawW = max(1, (img.width * zoom).roundToInt())
            val drawH = max(1, (img.height * zoom).roundToInt())

            // Draw subtle checkerboard behind image for transparent/alpha channels
            drawCheckerboard(g2, drawX, drawY, drawW, drawH)

            // Crisp nearest-neighbor when zooming in, smooth bilinear when shrinking
            val interp = if (zoom >= 1.5) {
                RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
            } else {
                RenderingHints.VALUE_INTERPOLATION_BILINEAR
            }
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interp)
            g2.drawImage(img, drawX, drawY, drawW, drawH, null)

            // Subtle border around image
            g2.color = JBColor(Color(0x999999), Color(0x555860))
            g2.drawRect(drawX, drawY, drawW, drawH)

            // Pixel grid & value overlay when zoomed in
            if (zoom >= 12.0 && renderOptions.showPixelGrid) {
                drawPixelGridAndValues(g2, img)
            }

            // Highlight currently hovered pixel cell
            val hp = hoveredPixel
            if (hp != null && zoom >= 6.0) {
                val px = (offsetX + hp.x * zoom).roundToInt()
                val py = (offsetY + hp.y * zoom).roundToInt()
                val pw = max(1, zoom.roundToInt())
                g2.color = Color(0x38, 0xBD, 0xF8, 220)
                g2.stroke = BasicStroke(2f)
                g2.drawRect(px, py, pw, pw)
            }
        } finally {
            g2.dispose()
        }
    }

    private fun drawCheckerboard(g2: Graphics2D, x: Int, y: Int, w: Int, h: Int) {
        val clip = g2.clipBounds ?: Rectangle(0, 0, width, height)
        val x0 = max(x, clip.x)
        val y0 = max(y, clip.y)
        val x1 = min(x + w, clip.x + clip.width)
        val y1 = min(y + h, clip.y + clip.height)
        if (x1 <= x0 || y1 <= y0) return

        val tile = 8
        val c1 = Color(0xCC, 0xCC, 0xCC)
        val c2 = Color(0x99, 0x99, 0x99)
        var py = y0
        while (py < y1) {
            val rowIdx = (py - y) / tile
            val th = min(tile - ((py - y) % tile), y1 - py)
            var px = x0
            while (px < x1) {
                val colIdx = (px - x) / tile
                val tw = min(tile - ((px - x) % tile), x1 - px)
                g2.color = if ((rowIdx + colIdx) % 2 == 0) c1 else c2
                g2.fillRect(px, py, tw, th)
                px += tw
            }
            py += th
        }
    }

    private fun drawPixelGridAndValues(g2: Graphics2D, img: BufferedImage) {
        val startCol = max(0, floor((0.0 - offsetX) / zoom).toInt())
        val endCol = min(img.width, floor((width - offsetX) / zoom).toInt() + 1)
        val startRow = max(0, floor((0.0 - offsetY) / zoom).toInt())
        val endRow = min(img.height, floor((height - offsetY) / zoom).toInt() + 1)

        // Grid lines
        g2.color = Color(128, 128, 128, 110)
        g2.stroke = BasicStroke(1f)
        for (c in startCol..endCol) {
            val sx = (offsetX + c * zoom).roundToInt()
            val sy0 = (offsetY + startRow * zoom).roundToInt()
            val sy1 = (offsetY + endRow * zoom).roundToInt()
            g2.drawLine(sx, sy0, sx, sy1)
        }
        for (r in startRow..endRow) {
            val sy = (offsetY + r * zoom).roundToInt()
            val sx0 = (offsetX + startCol * zoom).roundToInt()
            val sx1 = (offsetX + endCol * zoom).roundToInt()
            g2.drawLine(sx0, sy, sx1, sy)
        }

        // Pixel numeric values when each cell is large enough
        val data = tensorData ?: return
        val geom = geometry ?: return
        if (!renderOptions.showPixelValues || zoom < 28.0) return

        UISettings.setupAntialiasing(g2)
        val fontSize = (zoom * 0.22).roundToInt().coerceIn(8, 13)
        g2.font = JBUI.Fonts.label().deriveFont(fontSize.toFloat())
        val fm = g2.fontMetrics
        val lineH = fm.height
        val batch = renderOptions.batchIndex.coerceIn(0, (geom.batchCount - 1).coerceAtLeast(0))

        for (r in startRow until endRow) {
            for (c in startCol until endCol) {
                val argb = img.getRGB(c, r)
                val pr = (argb ushr 16) and 0xFF
                val pg = (argb ushr 8) and 0xFF
                val pb = argb and 0xFF
                val luma = 0.299 * pr + 0.587 * pg + 0.114 * pb
                g2.color = if (luma > 128.0) Color(0x15, 0x15, 0x15) else Color(0xF5, 0xF5, 0xF5)

                val lines = buildPixelCellLines(data, geom, batch, r, c)
                val cellX = offsetX + c * zoom
                val cellY = offsetY + r * zoom
                val totalH = lines.size * lineH
                var textY = (cellY + (zoom - totalH) / 2.0 + fm.ascent).roundToInt()
                for (line in lines) {
                    val textW = fm.stringWidth(line)
                    val textX = (cellX + (zoom - textW) / 2.0).roundToInt()
                    g2.drawString(line, textX, textY)
                    textY += lineH
                }
            }
        }
    }

    private fun buildPixelCellLines(
        data: TensorData,
        geom: ResolvedGeometry,
        batch: Int,
        y: Int,
        x: Int
    ): List<String> {
        val hex = renderOptions.hexDisplay
        if (renderOptions.selectedChannel in 0 until geom.channels) {
            val idx = geom.elementIndex(batch, y, x, renderOptions.selectedChannel)
            return listOf(data.formatSingleValue(idx, hex))
        }
        val showCh = min(geom.channels, if (zoom >= 48.0) 4 else 3)
        return (0 until showCh).map { ch ->
            data.formatSingleValue(geom.elementIndex(batch, y, x, ch), hex)
        }
    }
}
