package top.nierqiaodov.wallpaper.model

import java.nio.file.Files
import java.nio.file.Path

/** Wallpaper Engine project types, mapped to what this plugin can actually show. */
enum class WallpaperKind(val label: String) {
    VIDEO("视频"),
    SCENE("场景"),
    WEB("网页"),
    IMAGE("图片"),
    APPLICATION("应用"),
    UNKNOWN("未知"),
    ;

    val isDynamic: Boolean
        get() = this == VIDEO || this == SCENE || this == WEB

    companion object {
        fun of(rawType: String?, file: Path?): WallpaperKind {
            val type = rawType?.trim()?.lowercase().orEmpty()
            when (type) {
                "video" -> return VIDEO
                "scene" -> return SCENE
                "web" -> return WEB
                "picture", "image" -> return IMAGE
                "application" -> return APPLICATION
            }
            if (type.isNotEmpty()) return UNKNOWN
            if (file == null) return UNKNOWN
            return when {
                file.isVideo() -> VIDEO
                file.isImage() -> IMAGE
                file.fileExtension == "html" || file.fileExtension == "htm" -> WEB
                else -> UNKNOWN
            }
        }
    }
}

/**
 * One Wallpaper Engine project found on disk.
 *
 * [media] is the project's `file` entry when it exists (video / html / image),
 * [preview] is the `preview` entry (jpg / png / gif) used for thumbnails and as a
 * static fallback when the real renderer (Wallpaper Engine) is not available.
 */
data class Wallpaper(
    val id: String,
    val title: String,
    val kind: WallpaperKind,
    val dir: Path,
    val media: Path? = null,
    val preview: Path? = null,
    val tags: List<String> = emptyList(),
    val workshopId: String? = null,
    val description: String = "",
    val source: String = "",
    /** Real picture files (picture wallpapers keep them in a `files` folder), biggest first. */
    val images: List<Path> = emptyList(),
) {
    val displayTitle: String
        get() = title.ifBlank { dir.fileName?.toString() ?: id }

    /** Best still image that can be painted without Wallpaper Engine's own renderer. */
    val stillImage: Path?
        get() = listOfNotNull(
            images.firstOrNull(),
            media?.takeIf { it.isImage() },
            preview,
        ).firstOrNull { Files.isRegularFile(it) }

    /** Whether the plugin has real media to play (video file / web index). */
    val hasLiveMedia: Boolean
        get() = when (kind) {
            WallpaperKind.VIDEO -> media != null
            WallpaperKind.WEB -> media != null
            else -> false
        }

    /** True when this is a video wallpaper whose actual video file has been downloaded. */
    val isVideoDownloaded: Boolean
        get() = kind == WallpaperKind.VIDEO && media != null && media.isVideo()

    val subtitle: String
        get() = buildString {
            append(kind.label)
            if (tags.isNotEmpty()) {
                append(" · ")
                append(tags.take(3).joinToString(" "))
            }
            workshopId?.let {
                append(" · #")
                append(it)
            }
        }
}

/** Lower-case file extension without the dot. `kotlin.io.path.extension` is still experimental. */
val Path.fileExtension: String
    get() = fileName?.toString()?.substringAfterLast('.', "")?.lowercase().orEmpty()

fun Path.isImage(): Boolean = fileExtension in IMAGE_EXTENSIONS

fun Path.isVideo(): Boolean = fileExtension in VIDEO_EXTENSIONS

val IMAGE_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp")

val VIDEO_EXTENSIONS: Set<String> = setOf("mp4", "webm", "mkv", "mov", "avi", "m4v")
