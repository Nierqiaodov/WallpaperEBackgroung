package top.nierqiaodov.wallpaper.render.source

import com.intellij.openapi.diagnostic.Logger
import top.nierqiaodov.wallpaper.render.FilterSettings
import top.nierqiaodov.wallpaper.render.WallpaperFilters
import java.awt.AlphaComposite
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.imageio.metadata.IIOMetadata
import javax.imageio.metadata.IIOMetadataNode

/**
 * Plays an animated GIF (Wallpaper Engine previews are often GIFs) frame by frame.
 *
 * GIF frames are frequently partial rectangles with an offset and a disposal method, so reading
 * them with `ImageIO.read` yields differently sized, partly transparent images. Painting those
 * directly makes the wallpaper shift around and show transparent holes, so frames are composited
 * onto a fixed canvas here exactly like a browser would.
 */
class GifSource(
    private val file: Path,
    private val fallback: BufferedImage?,
) : FrameSource {

    private val log = Logger.getInstance(GifSource::class.java)
    private val rawFrames = ArrayList<BufferedImage>()
    private val frames = ArrayList<BufferedImage>()
    private val delays = ArrayList<Int>()
    private var startedAt = 0L
    private var currentIndex = 0
    private var lastSwitch = 0L

    @Volatile
    private var filter = FilterSettings.IDENTITY

    override val animated: Boolean
        get() = frames.size > 1

    override fun start() {
        load()
        startedAt = System.currentTimeMillis()
        lastSwitch = startedAt
    }

    override fun current(): BufferedImage? {
        if (frames.isEmpty()) return fallback
        if (frames.size == 1) return frames[0]
        val now = System.currentTimeMillis()
        if (now - lastSwitch >= delays[currentIndex]) {
            currentIndex = (currentIndex + 1) % frames.size
            lastSwitch = now
        }
        return frames[currentIndex]
    }

    override fun setFilter(filter: FilterSettings) {
        if (this.filter == filter) return
        this.filter = filter
        rebuildFiltered()
    }

    private fun rebuildFiltered() {
        frames.clear()
        for (raw in rawFrames) frames.add(WallpaperFilters.apply(raw, filter))
    }

    private fun load() {
        if (rawFrames.isNotEmpty()) return
        runCatching { decode() }
            .onFailure { log.warn("Steam Wallpaper: cannot decode GIF $file", it) }
        if (rawFrames.isEmpty()) log.info("Steam Wallpaper: GIF has no frames: $file")
        rebuildFiltered()
    }

    private fun decode() {
        val readers = ImageIO.getImageReadersBySuffix("gif")
        if (!readers.hasNext()) return
        val reader = readers.next()
        try {
            ImageIO.createImageInputStream(Files.newInputStream(file))?.use { input ->
                reader.setInput(input, false, false)
                val count = runCatching { reader.getNumImages(true) }.getOrDefault(1)
                val limit = minOf(count, MAX_FRAMES)

                val canvasWidth = screenSize(reader, "logicalScreenWidth") ?: reader.getWidth(0)
                val canvasHeight = screenSize(reader, "logicalScreenHeight") ?: reader.getHeight(0)
                val canvas = BufferedImage(canvasWidth, canvasHeight, BufferedImage.TYPE_INT_ARGB)
                canvas.createGraphics().apply {
                    // A wallpaper must be opaque; GIFs that do not cover the canvas would otherwise leave holes.
                    color = java.awt.Color.BLACK
                    fillRect(0, 0, canvasWidth, canvasHeight)
                    dispose()
                }

                // Long GIFs are sampled down to keep memory bounded; delays are merged so the timing stays right.
                val step = ((limit + TARGET_FRAMES - 1) / TARGET_FRAMES).coerceAtLeast(1)
                var pendingDelay = 0

                for (index in 0 until limit) {
                    val snapshot = copyOf(canvas)
                    val frame = runCatching { reader.read(index) }.getOrNull() ?: continue
                    val meta = runCatching { reader.getImageMetadata(index) }.getOrNull()
                    val info = frameInfo(meta)

                    canvas.createGraphics().apply {
                        composite = AlphaComposite.SrcOver
                        drawImage(frame, info.x, info.y, null)
                        dispose()
                    }
                    pendingDelay += info.delay

                    if (index % step == 0 || index == limit - 1) {
                        rawFrames += downscale(copyOf(canvas))
                        delays += pendingDelay
                        pendingDelay = 0
                    }

                    when (info.disposal) {
                        "restoreToBackgroundColor" -> {
                            canvas.createGraphics().apply {
                                composite = AlphaComposite.Clear
                                fillRect(info.x, info.y, frame.width, frame.height)
                                dispose()
                            }
                        }
                        "restoreToPrevious" -> {
                            canvas.createGraphics().apply {
                                composite = AlphaComposite.Src
                                drawImage(snapshot, 0, 0, null)
                                dispose()
                            }
                        }
                    }
                }
            }
        } finally {
            reader.dispose()
        }
    }

    private fun screenSize(reader: javax.imageio.ImageReader, attribute: String): Int? {
        val stream = runCatching { reader.streamMetadata }.getOrNull() ?: return null
        val root = runCatching { stream.getAsTree("javax_imageio_gif_stream_1.0") }.getOrNull() as? IIOMetadataNode
            ?: return null
        val node = root.getElementsByTagName("LogicalScreenDescriptor").item(0) as? IIOMetadataNode ?: return null
        return node.getAttribute(attribute)?.toIntOrNull()?.takeIf { it > 0 }
    }

    private data class FrameInfo(
        val x: Int,
        val y: Int,
        val delay: Int,
        val disposal: String,
    )

    private fun frameInfo(metadata: IIOMetadata?): FrameInfo {
        if (metadata == null) return FrameInfo(0, 0, DEFAULT_DELAY, "none")
        val root = runCatching { metadata.getAsTree("javax_imageio_gif_image_1.0") }.getOrNull() as? IIOMetadataNode
            ?: return FrameInfo(0, 0, DEFAULT_DELAY, "none")

        val descriptor = root.getElementsByTagName("ImageDescriptor").item(0) as? IIOMetadataNode
        val x = descriptor?.getAttribute("imageLeftPosition")?.toIntOrNull() ?: 0
        val y = descriptor?.getAttribute("imageTopPosition")?.toIntOrNull() ?: 0

        var delay = DEFAULT_DELAY
        var disposal = "none"
        val controls = root.getElementsByTagName("GraphicControlExtension")
        for (index in 0 until controls.length) {
            val node = controls.item(index) as? IIOMetadataNode ?: continue
            node.getAttribute("delayTime")?.toIntOrNull()?.let { delay = (it * 10).coerceIn(20, 1000) }
            node.getAttribute("disposalMethod")?.takeIf { it.isNotBlank() }?.let { disposal = it }
        }
        return FrameInfo(x, y, delay, disposal)
    }

    private fun downscale(source: BufferedImage): BufferedImage {
        if (source.width <= MAX_WIDTH) return source
        val scale = MAX_WIDTH.toDouble() / source.width
        val width = MAX_WIDTH
        val height = (source.height * scale).toInt().coerceAtLeast(1)
        val output = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        output.createGraphics().apply {
            setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            drawImage(source, 0, 0, width, height, null)
            dispose()
        }
        return output
    }

    private fun copyOf(source: BufferedImage): BufferedImage {
        val copy = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        copy.createGraphics().apply {
            composite = AlphaComposite.Src
            drawImage(source, 0, 0, null)
            dispose()
        }
        return copy
    }

    private companion object {
        const val TARGET_FRAMES = 60
        const val MAX_FRAMES = 400
        const val MAX_WIDTH = 960
        const val DEFAULT_DELAY = 100
    }
}
