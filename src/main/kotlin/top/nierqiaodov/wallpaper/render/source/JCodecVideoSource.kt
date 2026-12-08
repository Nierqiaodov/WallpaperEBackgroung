package top.nierqiaodov.wallpaper.render.source

import com.intellij.openapi.diagnostic.Logger
import org.jcodec.api.FrameGrab
import org.jcodec.common.io.NIOUtils
import org.jcodec.scale.AWTUtil
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Path

/**
 * Decodes a Wallpaper Engine MP4 with JCodec (pure Java H.264) on a background thread.
 *
 * The IDE's embedded Chromium has no H.264 decoder, so video wallpapers cannot be played by
 * JCEF; JCodec is used instead. Decoding 1080p runs at roughly 10-17 fps on a desktop CPU,
 * which is why frames are buffered and released one per presentation tick: playback stays
 * smooth and at a constant rate instead of jumping forward whenever a decode finishes early.
 */
class JCodecVideoSource(
    private val video: Path,
    private val fps: Int,
    private val maxWidth: Int = 1600,
) : FrameSource {

    private val log = Logger.getInstance(JCodecVideoSource::class.java)

    private val lock = Object()
    private val queue = ArrayDeque<BufferedImage>()

    @Volatile
    private var shown: BufferedImage? = null

    @Volatile
    private var running = false

    @Volatile
    private var failure: Throwable? = null

    /** Smoothed cost of decoding one frame, used by the presenter to avoid running dry. */
    @Volatile
    var averageDecodeMillis: Double = 0.0
        private set

    private var worker: Thread? = null

    override val animated: Boolean = true

    val hasFrames: Boolean
        get() = shown != null

    val failed: Boolean
        get() = failure != null

    override fun start() {
        if (worker != null) return
        running = true
        worker = Thread(::decodeLoop, "steam-wallpaper-decode").apply {
            isDaemon = true
            start()
        }
    }

    override fun advance() {
        synchronized(lock) {
            if (queue.isNotEmpty()) {
                shown = queue.removeFirst()
                lock.notifyAll()
            }
        }
    }

    override fun current(): BufferedImage? = shown

    private fun decodeLoop() {
        while (running) {
            var produced = 0
            val channel = runCatching { NIOUtils.readableChannel(video.toFile()) }.getOrElse {
                failure = it
                log.warn("Steam Wallpaper: cannot open $video", it)
                return
            }
            try {
                val grab = FrameGrab.createFrameGrab(channel)
                while (running) {
                    val started = System.nanoTime()
                    val picture = grab.nativeFrame ?: break
                    val frame = downscale(AWTUtil.toBufferedImage(picture))
                    val cost = (System.nanoTime() - started) / 1_000_000.0
                    averageDecodeMillis = if (averageDecodeMillis <= 0.0) cost
                    else averageDecodeMillis * 0.9 + cost * 0.1
                    if (produced == 0) {
                        log.info("Steam Wallpaper: first frame decoded from $video (${frame.width}x${frame.height})")
                    }
                    produced++
                    // Backpressure: keep at most a couple of frames ahead of what is being shown.
                    synchronized(lock) {
                        while (running && queue.size >= MAX_BUFFERED) {
                            lock.wait(50)
                        }
                        if (!running) return
                        queue.addLast(frame)
                        lock.notifyAll()
                    }
                }
            } catch (e: InterruptedException) {
                return
            } catch (e: Throwable) {
                if (produced == 0 && shown == null) {
                    failure = e
                    log.warn("Steam Wallpaper: cannot decode $video with JCodec", e)
                    return
                }
                log.info("Steam Wallpaper: decode loop restarted for $video: ${e.message}")
            } finally {
                runCatching { channel.close() }
            }
            if (running) {
                if (shown == null && queue.isEmpty()) {
                    failure = IllegalStateException("no frames decoded")
                    return
                }
                // Loop the clip: a short pause avoids a hot spin between passes.
                runCatching { Thread.sleep(120) }
            }
        }
    }

    private fun downscale(image: BufferedImage): BufferedImage {
        if (image.width <= maxWidth) return image
        val scale = maxWidth.toDouble() / image.width
        val width = maxWidth
        val height = (image.height * scale).toInt().coerceAtLeast(1)
        val output = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = output.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(image, 0, 0, width, height, null)
        } finally {
            g.dispose()
        }
        return output
    }

    override fun dispose() {
        running = false
        synchronized(lock) {
            queue.clear()
            lock.notifyAll()
        }
        worker?.interrupt()
        worker = null
    }

    private companion object {
        const val MAX_BUFFERED = 3
    }
}
