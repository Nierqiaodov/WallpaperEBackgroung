package top.nierqiaodov.wallpaper.steam

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import top.nierqiaodov.wallpaper.model.Wallpaper
import top.nierqiaodov.wallpaper.settings.WallpaperSettings

/**
 * Caches the scanned wallpaper list so the tool window, the settings page and the
 * startup restore all see the same data without rescanning the disk every time.
 */
@Service(Service.Level.APP)
class WallpaperRepository {
    private val LOG = Logger.getInstance(WallpaperRepository::class.java)
    private val scanner = WallpaperScanner()
    private val lock = Any()

    @Volatile
    private var cached: List<Wallpaper> = emptyList()

    fun all(): List<Wallpaper> = cached

    fun find(id: String): Wallpaper? = cached.firstOrNull { it.id == id }

    /**
     * Blocking rescan; call from a background thread. Serialized so two concurrent callers
     * (tool window + startup restore) cannot observe a half-finished scan.
     */
    fun refresh(): List<Wallpaper> = synchronized(lock) {
        try {
            val result = scanner.scan(WallpaperSettings.getInstance().state)
            cached = result
            result
        } catch (e: Exception) {
            LOG.warn("Steam Wallpaper: scan failed", e)
            cached
        }
    }

    companion object {
        fun getInstance(): WallpaperRepository = service()
    }
}
