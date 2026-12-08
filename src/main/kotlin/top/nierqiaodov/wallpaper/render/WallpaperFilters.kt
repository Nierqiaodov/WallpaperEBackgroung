package top.nierqiaodov.wallpaper.render

import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.awt.image.RescaleOp

/**
 * Snapshot of the image adjustments applied to wallpaper frames. All values are "0 = unchanged"
 * except [blur], which is a radius (0 = off).
 */
data class FilterSettings(
    val blur: Int = 0,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
) {
    val isIdentity: Boolean
        get() = blur == 0 && brightness == 0 && contrast == 0 && saturation == 0

    companion object {
        val IDENTITY = FilterSettings()
    }
}

/**
 * Applies blur / brightness / contrast / saturation to a frame. Runs off the EDT (on the decode
 * thread) so the per-pixel work never stalls the UI.
 *
 * - blur: bicubic downscale + small gaussian + bicubic upscale (frosted-glass look, GPU path)
 * - brightness/contrast: native [RescaleOp] (fast)
 * - saturation: a single per-pixel pass (only when non-zero)
 */
object WallpaperFilters {

    fun apply(source: BufferedImage, settings: FilterSettings): BufferedImage {
        if (settings.isIdentity) return source
        var image = source
        // RescaleOp / per-pixel ops cannot touch indexed (palette) images such as GIF frames.
        if (image.type == BufferedImage.TYPE_BYTE_INDEXED) image = toRgb(image)
        if (settings.blur > 0) image = blur(image, settings.blur)
        if (settings.brightness != 0 || settings.contrast != 0) {
            image = brightnessContrast(image, settings.brightness, settings.contrast)
        }
        if (settings.saturation != 0) {
            image = saturation(image, settings.saturation)
        }
        return toCompatible(image)
    }

    private fun toRgb(source: BufferedImage): BufferedImage {
        val output = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_RGB)
        output.createGraphics().apply {
            drawImage(source, 0, 0, null)
            dispose()
        }
        return output
    }

    /** Frosted-glass blur: downscale (bicubic), smooth with a gaussian, then upscale (bicubic). */
    private fun blur(source: BufferedImage, radius: Int): BufferedImage {
        val factor = (radius / 3) + 1
        if (factor <= 1) return source
        val smallW = (source.width / factor).coerceAtLeast(1)
        val smallH = (source.height / factor).coerceAtLeast(1)

        val small = BufferedImage(smallW, smallH, BufferedImage.TYPE_INT_RGB)
        small.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            drawImage(source, 0, 0, smallW, smallH, null)
            dispose()
        }

        val smoothed = gaussian(small)

        val output = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_RGB)
        output.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            drawImage(smoothed, 0, 0, source.width, source.height, null)
            dispose()
        }
        return output
    }

    private fun gaussian(source: BufferedImage): BufferedImage {
        val kernel = floatArrayOf(
            1 / 16f, 2 / 16f, 1 / 16f,
            2 / 16f, 4 / 16f, 2 / 16f,
            1 / 16f, 2 / 16f, 1 / 16f,
        )
        val op = ConvolveOp(Kernel(3, 3, kernel), ConvolveOp.EDGE_NO_OP, null)
        return op.filter(source, null)
    }

    private fun brightnessContrast(source: BufferedImage, brightness: Int, contrast: Int): BufferedImage {
        val scale = 1f + contrast / 100f
        val offset = 128f * (1f - scale) + brightness * 2.55f
        val op = RescaleOp(floatArrayOf(scale, scale, scale), floatArrayOf(offset, offset, offset), null)
        return op.filter(source, null)
    }

    private fun saturation(source: BufferedImage, saturation: Int): BufferedImage {
        val factor = 1f + saturation / 100f
        val width = source.width
        val height = source.height
        val rgb = IntArray(width * height)
        source.getRGB(0, 0, width, height, rgb, 0, width)

        for (i in rgb.indices) {
            val c = rgb[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val nr = (lum + (r - lum) * factor).coerceIn(0f, 255f).toInt()
            val ng = (lum + (g - lum) * factor).coerceIn(0f, 255f).toInt()
            val nb = (lum + (b - lum) * factor).coerceIn(0f, 255f).toInt()
            rgb[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }

        val output = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        output.setRGB(0, 0, width, height, rgb, 0, width)
        return output
    }

    /** Converts to an accelerated image so the EDT blit stays GPU-fast. */
    private fun toCompatible(source: BufferedImage): BufferedImage {
        val config = runCatching {
            GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        }.getOrNull() ?: return source
        val output = runCatching { config.createCompatibleImage(source.width, source.height) }
            .getOrElse { BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_RGB) }
        output.createGraphics().apply {
            drawImage(source, 0, 0, null)
            dispose()
        }
        return output
    }
}
