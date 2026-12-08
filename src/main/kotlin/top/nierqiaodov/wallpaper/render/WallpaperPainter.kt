package top.nierqiaodov.wallpaper.render

import com.intellij.openapi.ui.AbstractPainter
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Component
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage

/**
 * Paints the current wallpaper frame behind every component of an IDE frame.
 *
 * Installed through `IdeBackgroundUtil.createTemporaryBackgroundTransform(root, painter, disposable)`,
 * so the platform calls it for each component that fills an opaque background; the graphics origin is
 * already translated to the root component, which lets us draw one frame image for the whole window.
 */
class WallpaperPainter : AbstractPainter() {

    @Volatile
    var frame: BufferedImage? = null
        set(value) {
            field = value
            invalidateCache()
        }

    @Volatile
    var alpha: Float = 0.35f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    @Volatile
    var dim: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    @Volatile
    var fill: FillMode = FillMode.COVER
        set(value) {
            field = value
            invalidateCache()
        }

    private var cached: BufferedImage? = null
    private var cachedSource: BufferedImage? = null
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedFill: FillMode? = null

    private var cachedAlphaComposite: AlphaComposite? = null
    private var cachedAlphaValue = -1f

    companion object {
        val DEBUG = System.getenv("STEAM_WALLPAPER_DEBUG") == "true" ||
                System.getenv("STEAM_WALLPAPER_DEBUG_FPS") == "true"
        @Volatile var paintCalls = 0L
        @Volatile var paintNanos = 0L
        @Volatile var prepareCount = 0L
        @Volatile var prepareNanos = 0L

        fun resetStats() {
            paintCalls = 0
            paintNanos = 0
            prepareCount = 0
            prepareNanos = 0
        }
    }

    private fun invalidateCache() {
        cached = null
        cachedSource = null
    }

    override fun needsRepaint(): Boolean = frame != null

    override fun executePaint(component: Component, g: Graphics2D) {
        val source = frame ?: return
        val width = component.width
        val height = component.height
        if (width <= 0 || height <= 0) return
        val started = if (DEBUG) System.nanoTime() else 0L
        if (DEBUG) paintCalls++

        var image = cached
        // Fast path: the decoder already produced a cover-cropped frame at exactly the root size.
        val alreadySized = fill == FillMode.COVER && source.width == width && source.height == height
        if (!alreadySized && (image == null || cachedSource !== source || cachedWidth != width ||
                cachedHeight != height || cachedFill != fill)
        ) {
            val prepareStarted = if (DEBUG) System.nanoTime() else 0L
            image = prepare(source, width, height)
            if (DEBUG) {
                prepareNanos += System.nanoTime() - prepareStarted
                prepareCount++
            }
            cached = image
            cachedSource = source
            cachedWidth = width
            cachedHeight = height
            cachedFill = fill
        } else if (alreadySized) {
            image = source
        }

        val previousComposite = g.composite
        if (alpha < 1f) {
            if (cachedAlphaValue != alpha) {
                cachedAlphaValue = alpha
                cachedAlphaComposite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha)
            }
            g.composite = cachedAlphaComposite
        }
        g.drawImage(image, 0, 0, null)
        g.composite = previousComposite

        if (dim > 0f) {
            val previousColor = g.color
            g.color = Color(0, 0, 0, (dim * 255).toInt().coerceIn(0, 255))
            g.fillRect(0, 0, width, height)
            g.color = previousColor
        }
        if (DEBUG) paintNanos += System.nanoTime() - started
    }

    /** Scales the frame once per (frame, size, fill) combination, then reuses it for every component. */
    private fun prepare(source: BufferedImage, width: Int, height: Int): BufferedImage {
        val output = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = output.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.composite = AlphaComposite.Src
            val dst = fill.rect(source.width, source.height, width, height)
            g.drawImage(source, dst.x, dst.y, dst.width, dst.height, null)
        } finally {
            g.dispose()
        }
        return output
    }
}
