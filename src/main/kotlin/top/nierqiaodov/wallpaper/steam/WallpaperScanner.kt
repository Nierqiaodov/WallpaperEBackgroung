package top.nierqiaodov.wallpaper.steam

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.Logger
import top.nierqiaodov.wallpaper.model.Wallpaper
import top.nierqiaodov.wallpaper.model.WallpaperKind
import top.nierqiaodov.wallpaper.model.fileExtension
import top.nierqiaodov.wallpaper.model.isImage
import top.nierqiaodov.wallpaper.model.isVideo
import top.nierqiaodov.wallpaper.settings.WallpaperSettings
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Scans Steam workshop folders (`431960`), the Wallpaper Engine project folders and
 * any extra folders from the settings for `project.json` files.
 */
class WallpaperScanner {
    private val LOG = Logger.getInstance(WallpaperScanner::class.java)

    fun scan(state: WallpaperSettings.State): List<Wallpaper> {
        val steamRoots = SteamLocator.locate(state.steamPath)
        val candidates = LinkedHashMap<Path, Candidate>()

        SteamLocator.workshopRoots(steamRoots).forEach { workshop ->
            listChildren(workshop).forEach { dir ->
                candidates.putIfAbsent(dir, Candidate(dir, dir.fileName?.toString(), "Steam 创意工坊"))
            }
        }
        SteamLocator.projectRoots(steamRoots).forEach { projects ->
            listChildren(projects).forEach { dir ->
                candidates.putIfAbsent(dir, Candidate(dir, null, "我的项目"))
            }
        }
        state.extraFolders.forEach { raw ->
            if (raw.isBlank()) return@forEach
            val folder = runCatching { Path.of(raw.trim()) }.getOrNull() ?: return@forEach
            if (!folder.isDirectory()) return@forEach
            if (folder.resolve("project.json").isRegularFile()) {
                candidates.putIfAbsent(folder, Candidate(folder, null, "自定义目录"))
            } else {
                listChildren(folder).forEach { dir ->
                    candidates.putIfAbsent(dir, Candidate(dir, null, "自定义目录"))
                }
            }
        }

        val wallpapers = candidates.values.mapNotNull { readProject(it) }
        LOG.info("Steam Wallpaper: scanned ${candidates.size} folders, ${wallpapers.size} wallpapers")
        return wallpapers.sortedWith(
            compareBy<Wallpaper> { it.kind.ordinal }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayTitle }
        )
    }

    fun load(dir: Path): Wallpaper? = readProject(Candidate(dir, null, ""))

    private data class Candidate(val dir: Path, val workshopId: String?, val source: String)

    private fun listChildren(dir: Path): List<Path> = runCatching {
        Files.list(dir).use { stream ->
            stream.filter { it.isDirectory() && it.resolve("project.json").isRegularFile() }.toList()
        }
    }.getOrElse {
        LOG.warn("Steam Wallpaper: cannot list $dir", it)
        emptyList()
    }

    private fun readProject(candidate: Candidate): Wallpaper? {
        val dir = candidate.dir
        val projectFile = dir.resolve("project.json")
        if (!projectFile.isRegularFile()) return null
        val json = runCatching {
            JsonParser.parseString(readText(projectFile)).asJsonObject
        }.getOrElse {
            LOG.info("Steam Wallpaper: skipping malformed project.json in $dir: ${it.message}")
            return null
        }

        val type = json.string("type")
        val media = resolveChild(dir, json.string("file"))
        val preview = resolveChild(dir, json.string("preview"))
        // Picture wallpapers keep the real artwork in a `files` folder (their `preview` is a tiny
        // animated thumbnail); also treat a full-res jpg/png preview as real content.
        val images = findImages(dir, preview)
        var kind = WallpaperKind.of(type, media ?: preview)
        if (kind == WallpaperKind.APPLICATION) return null
        if (kind == WallpaperKind.UNKNOWN && images.isNotEmpty()) kind = WallpaperKind.IMAGE

        // Nothing playable and nothing to look at: not a wallpaper we can show.
        if (preview == null && media == null && images.isEmpty()) return null

        val workshopId = candidate.workshopId?.takeIf { it.all(Char::isDigit) }
            ?: json.string("workshopid")?.takeIf { it.isNotBlank() }

        return Wallpaper(
            id = if (workshopId != null) "workshop:$workshopId" else "local:" + dir.toAbsolutePath().normalize(),
            title = json.string("title").orEmpty().ifBlank { dir.fileName?.toString().orEmpty() },
            kind = kind,
            dir = dir,
            media = media,
            preview = preview,
            tags = json.stringArray("tags"),
            workshopId = workshopId,
            description = json.string("description").orEmpty(),
            source = candidate.source,
            images = images,
        )
    }

    /**
     * Real picture files of a picture wallpaper: everything image-like inside `files/`,
     * plus a full-size jpg/png preview. Sorted by file size so the biggest (best) one comes first.
     */
    private fun findImages(dir: Path, preview: Path?): List<Path> {
        val filesDir = dir.resolve("files")
        val result = ArrayList<Path>()
        if (filesDir.isDirectory()) {
            runCatching {
                Files.list(filesDir).use { stream ->
                    stream.filter { it.isRegularFile() && it.isImage() }.forEach { result.add(it) }
                }
            }.onFailure { LOG.warn("Steam Wallpaper: cannot list $filesDir", it) }
        }
        if (preview != null && preview.fileExtension in setOf("jpg", "jpeg", "png")) {
            result.add(preview)
        }
        return result.sortedByDescending { runCatching { Files.size(it) }.getOrDefault(0) }
    }

    private fun resolveChild(dir: Path, raw: String?): Path? {
        if (raw.isNullOrBlank()) return null
        val path = runCatching { dir.resolve(raw).normalize() }.getOrNull() ?: return null
        // project.json is untrusted input: never leave the project folder.
        if (!path.startsWith(dir.toAbsolutePath().normalize())) return null
        return path.takeIf { it.isRegularFile() }
    }

    private fun readText(file: Path): String {
        val bytes = Files.readAllBytes(file)
        // Wallpaper Engine writes UTF-8 (sometimes with a BOM); older workshop items are GBK.
        val utf8 = String(bytes, StandardCharsets.UTF_8)
        return if (utf8.contains('\uFFFD')) String(bytes, charset("GBK")) else utf8.removePrefix("\uFEFF")
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.stringArray(name: String): List<String> {
        val array = get(name)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        }
    }
}
