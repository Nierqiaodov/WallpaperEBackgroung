package top.nierqiaodov.wallpaper.render.source

import com.intellij.openapi.diagnostic.Logger
import top.nierqiaodov.wallpaper.model.fileExtension
import java.nio.file.Path

/** Chooses the best available decoder for a wallpaper video. */
object VideoSources {
    private val log = Logger.getInstance(VideoSources::class.java)

    /** True when the bundled JavaCV/FFmpeg natives can actually be loaded on this machine. */
    val ffmpegAvailable: Boolean by lazy {
        try {
            org.bytedeco.ffmpeg.global.avutil.av_version_info()
            true
        } catch (e: Throwable) {
            log.info("Steam Wallpaper: FFmpeg natives unavailable (${e.message}), using JCodec fallback")
            false
        }
    }

    fun create(video: Path, fps: Int): FrameSource {
        if (ffmpegAvailable) return FFmpegVideoSource(video, fps)
        return if (video.fileExtension in setOf("mp4", "m4v")) {
            JCodecVideoSource(video, fps)
        } else {
            // No native decoder and no pure-Java decoder for this container: the caller falls back
            // to the preview frame after the source reports that no frames arrive.
            FFmpegVideoSource(video, fps)
        }
    }
}
