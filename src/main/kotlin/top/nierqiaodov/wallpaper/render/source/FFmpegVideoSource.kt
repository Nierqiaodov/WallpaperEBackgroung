package top.nierqiaodov.wallpaper.render.source

import com.intellij.openapi.diagnostic.Logger
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Java2DFrameConverter
import top.nierqiaodov.wallpaper.render.FilterSettings
import top.nierqiaodov.wallpaper.render.WallpaperFilters
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Path

/**
 * Decodes a wallpaper video with FFmpeg (JavaCV native bindings) and exposes the latest frame.
 *
 * Playback stays in real time: the decoder paces itself to the video's native frame rate, while
 * the presenter always takes the newest decoded frame. Swing can only repaint the whole IDE a
 * handful of times per second, so the presentation drops intermediate frames instead of playing
 * the video in slow motion.
 */
class FFmpegVideoSource(
    private val video: Path,
    private val fps: Int,
    private val maxWidth: Int = 1600,
) : FrameSource {

    private val log = Logger.getInstance(FFmpegVideoSource::class.java)

    @Volatile
    private var latest: BufferedImage? = null

    @Volatile
    private var running = false

    @Volatile
    private var failure: Throwable? = null

    @Volatile
    private var videoFps: Double = 30.0

    @Volatile
    private var paused = false

    @Volatile
    private var targetWidth = 0

    @Volatile
    private var targetHeight = 0

    @Volatile
    private var filter = FilterSettings.IDENTITY

    private var worker: Thread? = null

    override val animated: Boolean = true

    val hasFrames: Boolean
        get() = latest != null

    val failed: Boolean
        get() = failure != null

    override fun start() {
        if (worker != null) return
        running = true
        worker = Thread(::decodeLoop, "steam-wallpaper-ffmpeg").apply {
            isDaemon = true
            start()
        }
    }

    override fun setPaused(paused: Boolean) {
        this.paused = paused
    }

    override fun setTargetSize(width: Int, height: Int) {
        targetWidth = width
        targetHeight = height
    }

    override fun setFilter(filter: FilterSettings) {
        this.filter = filter
    }

    override fun advance() {
        // The presenter reads the newest frame directly; nothing to advance here.
    }

    override fun current(): BufferedImage? = latest

    private fun decodeLoop() {
        var grabber: FFmpegFrameGrabber? = null
        val converter = Java2DFrameConverter()
        try {
            grabber = FFmpegFrameGrabber(video.toFile())
            grabber.start()
            videoFps = grabber.frameRate.takeIf { it in 1.0..240.0 } ?: 30.0
            // Downscale on the FFmpeg side (swscale, SIMD) instead of converting the full frame and
            // resizing it in Java, which is the real bottleneck for 4K videos.
            val sourceWidth = grabber.imageWidth
            val sourceHeight = grabber.imageHeight
            if (sourceWidth > maxWidth) {
                grabber.imageWidth = maxWidth
                grabber.imageHeight = (sourceHeight.toLong() * maxWidth / sourceWidth).toInt().coerceAtLeast(1)
            }
            log.info("Steam Wallpaper: ffmpeg opened $video (${sourceWidth}x${sourceHeight} -> ${grabber.imageWidth}x${grabber.imageHeight}, $videoFps fps)")
            val frameMillis = (1000.0 / videoFps).toLong().coerceAtLeast(1)
            var produced = 0
            while (running) {
                if (paused) {
                    Thread.sleep(200)
                    continue
                }
                val started = System.nanoTime()
                var frame = grabber.grabImage()
                if (frame == null) {
                    // EOF: reopen the demuxer to loop the clip. `setTimestamp` alone does not
                    // reliably seek back after the stream reached its end.
                    runCatching { grabber.restart() }
                    if (!running) break
                    // Re-apply the target resolution after the reopen.
                    val sourceWidth = grabber.imageWidth
                    val sourceHeight = grabber.imageHeight
                    if (sourceWidth > maxWidth) {
                        grabber.imageWidth = maxWidth
                        grabber.imageHeight = (sourceHeight.toLong() * maxWidth / sourceWidth).toInt().coerceAtLeast(1)
                    }
                    continue
                }
                val image = converter.convert(frame) ?: continue
                // Java2DFrameConverter reuses one BufferedImage, so copy it: the presenter detects
                // new frames by object identity. Filters run here, off the EDT.
                latest = WallpaperFilters.apply(prepareFrame(copyFrame(image)), filter)
                if (produced == 0) {
                    log.info("Steam Wallpaper: ffmpeg first frame from $video (${latest?.width}x${latest?.height})")
                }
                produced++
                // Pace the decoder to the video's native rate; dropping frames is the presenter's job.
                val costMillis = (System.nanoTime() - started) / 1_000_000
                val sleepMillis = frameMillis - costMillis
                if (sleepMillis > 0) {
                    Thread.sleep(sleepMillis)
                }
            }
            log.info("Steam Wallpaper: ffmpeg decode loop ended for $video")
        } catch (e: InterruptedException) {
            return
        } catch (e: Throwable) {
            failure = e
            log.warn("Steam Wallpaper: ffmpeg cannot decode $video", e)
        } finally {
            runCatching { converter.close() }
            runCatching { grabber?.stop() }
            runCatching { grabber?.release() }
        }
    }

    private fun copyFrame(source: BufferedImage): BufferedImage {
        val copy = createImage(source.width, source.height)
        copy.createGraphics().apply {
            drawImage(source, 0, 0, null)
            dispose()
        }
        return copy
    }

    /** Allocates a GPU-compatible image so the EDT can blit it without software conversion. */
    private fun createImage(width: Int, height: Int): BufferedImage = runCatching {
        java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
            .defaultScreenDevice.defaultConfiguration.createCompatibleImage(width, height)
    }.getOrElse {
        BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    }

    /** Scales the frame to cover the target size on the decode thread, so the EDT only blits 1:1. */
    private fun prepareFrame(source: BufferedImage): BufferedImage {
        val width = targetWidth
        val height = targetHeight
        if (width <= 0 || height <= 0 || (source.width == width && source.height == height)) {
            return source
        }
        val scale = maxOf(width.toDouble() / source.width, height.toDouble() / source.height)
        val dstW = Math.ceil(source.width * scale).toInt()
        val dstH = Math.ceil(source.height * scale).toInt()
        val output = createImage(width, height)
        val g = output.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(source, (width - dstW) / 2, (height - dstH) / 2, dstW, dstH, null)
        } finally {
            g.dispose()
        }
        return output
    }

    override fun dispose() {
        running = false
        worker?.interrupt()
        worker = null
    }
}
