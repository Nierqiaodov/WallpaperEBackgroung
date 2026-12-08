package top.nierqiaodov.wallpaper.render.source

import com.intellij.openapi.Disposable
import top.nierqiaodov.wallpaper.render.FilterSettings
import top.nierqiaodov.wallpaper.render.WallpaperFilters
import java.awt.image.BufferedImage

/**
 * A source of wallpaper frames. [current] is polled by the background ticker on the EDT;
 * implementations may produce a new image at any rate (video capture is asynchronous).
 */
interface FrameSource : Disposable {
    /** True when the content changes over time and the ticker must keep running. */
    val animated: Boolean

    fun start()

    fun current(): BufferedImage?

    /**
     * Called once per presentation tick. Buffered sources (video) advance their frame here so
     * exactly one frame is shown per tick instead of skipping to the newest decoded frame.
     */
    fun advance() {}

    /** Lets the source pause heavy work when the IDE is not focused. */
    fun setPaused(paused: Boolean) {}

    /** Informs the source of the target size so it can pre-scale frames off the EDT. */
    fun setTargetSize(width: Int, height: Int) {}

    /** Updates the image adjustments (blur / brightness / contrast / saturation). */
    fun setFilter(filter: FilterSettings) {}

    override fun dispose() {}
}

/** A still image (jpg / png / webp ...). */
class StaticSource(private val image: BufferedImage?) : FrameSource {
    override val animated: Boolean = false

    @Volatile
    private var filter = FilterSettings.IDENTITY

    @Volatile
    private var filtered: BufferedImage? = null

    override fun start() {}

    override fun current(): BufferedImage? {
        val raw = image ?: return null
        val current = filter
        if (current.isIdentity) return raw
        filtered?.let { return it }
        val result = WallpaperFilters.apply(raw, current)
        filtered = result
        return result
    }

    override fun setFilter(filter: FilterSettings) {
        if (this.filter == filter) return
        this.filter = filter
        filtered = null
    }
}
