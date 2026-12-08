package top.nierqiaodov.wallpaper.steam

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.SystemInfo
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.isDirectory

/**
 * Finds Steam libraries and the Wallpaper Engine folders inside them.
 *
 * Lookup order: explicit override -> Windows registry -> well known install paths.
 * Every candidate must look like a Steam root (it has a `steamapps` directory) to be accepted.
 */
object SteamLocator {
    private val LOG = Logger.getInstance(SteamLocator::class.java)

    private const val WALLPAPER_ENGINE_APP_ID = "431960"

    fun locate(override: String?): List<Path> {
        val roots = LinkedHashSet<Path>()
        override?.takeUnless { it.isBlank() }?.let { addSteamRoot(roots, Paths.get(it.trim())) }
        registrySteamPath()?.let { addSteamRoot(roots, it) }
        defaultCandidates().forEach { addSteamRoot(roots, it) }
        if (roots.isEmpty()) {
            LOG.info("Steam Wallpaper: no Steam installation found")
        }
        return roots.toList()
    }

    /** Every `steamapps/workshop/content/431960` folder (Wallpaper Engine workshop). */
    fun workshopRoots(steamRoots: List<Path>): List<Path> =
        steamRoots.asSequence()
            .flatMap { libraryRoots(it).asSequence() }
            .map { it.resolve("steamapps/workshop/content/$WALLPAPER_ENGINE_APP_ID") }
            .filter { it.isDirectory() }
            .distinct()
            .toList()

    /** `.../wallpaper_engine/projects` plus the `myprojects` / `defaultprojects` sub folders. */
    fun projectRoots(steamRoots: List<Path>): List<Path> =
        steamRoots.asSequence()
            .map { it.resolve("steamapps/common/wallpaper_engine/projects") }
            .filter { it.isDirectory() }
            .flatMap { base ->
                sequenceOf(base, base.resolve("myprojects"), base.resolve("defaultprojects"))
            }
            .filter { it.isDirectory() }
            .distinct()
            .toList()

    /**
     * All libraries of a Steam root: the root itself plus every `path` from
     * `steamapps/libraryfolders.vdf` (which is where extra drives live).
     */
    fun libraryRoots(steamRoot: Path): List<Path> {
        val result = LinkedHashSet<Path>()
        result.add(steamRoot)
        val vdf = steamRoot.resolve("steamapps/libraryfolders.vdf")
        if (Files.isRegularFile(vdf)) {
            runCatching { Files.readString(vdf) }
                .onSuccess { text ->
                    // New format uses "path" "D:\\SteamLibrary"; the old one is "1" "D:\\SteamLibrary".
                    val pathRegex = Regex("\"path\"\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    val legacyRegex = Regex("\"\\d+\"\\s+\"([^\"]+)\"")
                    (pathRegex.findAll(text).map { it.groupValues[1] } +
                            legacyRegex.findAll(text).map { it.groupValues[1] })
                        .map { it.replace("\\\\", "\\") }
                        .mapNotNull { runCatching { Paths.get(it) }.getOrNull() }
                        .filter { it.isDirectory() }
                        .forEach { result.add(it) }
                }
                .onFailure { LOG.warn("Steam Wallpaper: cannot read $vdf", it) }
        }
        return result.toList()
    }

    private fun addSteamRoot(target: MutableSet<Path>, candidate: Path) {
        val normalized = candidate.toAbsolutePath().normalize()
        if (Files.isDirectory(normalized.resolve("steamapps"))) {
            target.add(normalized)
        }
    }

    private fun registrySteamPath(): Path? {
        if (!SystemInfo.isWindows) return null
        return runCatching {
            val value = Advapi32Util.registryGetStringValue(
                WinReg.HKEY_CURRENT_USER, "Software\\Valve\\Steam", "SteamPath"
            )
            if (value.isBlank()) null else Paths.get(value.replace('/', '\\'))
        }.getOrElse {
            LOG.info("Steam Wallpaper: registry lookup failed: ${it.message}")
            null
        }
    }

    private fun defaultCandidates(): List<Path> {
        val candidates = mutableListOf<Path>()
        System.getenv("ProgramFiles(x86)")?.let { candidates.add(Paths.get(it, "Steam")) }
        System.getenv("ProgramFiles")?.let { candidates.add(Paths.get(it, "Steam")) }
        candidates.add(Paths.get("C:\\Steam"))
        candidates.add(Paths.get("C:\\Program Files (x86)\\Steam"))
        candidates.add(Paths.get("D:\\Steam"))
        candidates.add(Paths.get("D:\\SteamLibrary"))
        candidates.add(Paths.get("E:\\SteamLibrary"))
        candidates.add(Paths.get("E:\\Steam"))
        return candidates
    }
}

