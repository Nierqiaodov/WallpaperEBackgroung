package top.nierqiaodov.wallpaper.ui

import com.intellij.util.concurrency.AppExecutorUtil
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import javax.swing.SwingUtilities

/**
 * Lazily decodes and crops wallpaper previews for the library list.
 * Never blocks the EDT: a missing thumbnail is loaded in the background and the list repaints.
 */
object ThumbnailCache {
    const val WIDTH = 112
    const val HEIGHT = 63

    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<Path, ImageIcon>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Path, ImageIcon>): Boolean = size > 220
        }
    )
    private val pending = ConcurrentHashMap.newKeySet<Path>()

    fun get(path: Path?, onLoaded: () -> Unit): ImageIcon? {
        if (path == null) return null
        cache[path]?.let { return it }
        if (pending.add(path)) {
            AppExecutorUtil.getAppExecutorService().execute {
                val icon = render(path)
                pending.remove(path)
                if (icon != null) {
                    cache[path] = icon
                }
                SwingUtilities.invokeLater(onLoaded)
            }
        }
        return null
    }

    private fun render(path: Path): ImageIcon? = runCatching {
        val source = ImageIO.read(path.toFile()) ?: return null
        if (source.width <= 0 || source.height <= 0) return null
        val output = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB)
        val g = output.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            val scale = maxOf(WIDTH.toDouble() / source.width, HEIGHT.toDouble() / source.height)
            val w = (source.width * scale).toInt().coerceAtLeast(1)
            val h = (source.height * scale).toInt().coerceAtLeast(1)
            g.drawImage(source, (WIDTH - w) / 2, (HEIGHT - h) / 2, w, h, null)
        } finally {
            g.dispose()
        }
        ImageIcon(output)
    }.getOrNull()
}
