package top.nierqiaodov.wallpaper

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.concurrency.AppExecutorUtil
import top.nierqiaodov.wallpaper.model.WallpaperKind
import top.nierqiaodov.wallpaper.render.WallpaperAppService
import top.nierqiaodov.wallpaper.settings.WallpaperSettings
import top.nierqiaodov.wallpaper.steam.SceneTextures
import top.nierqiaodov.wallpaper.steam.WallpaperRepository
import java.nio.file.Path
import javax.swing.SwingUtilities

/**
 * Restores the persisted wallpaper once a project (and thus an IDE frame) is available.
 *
 * Setting `STEAM_WALLPAPER_DEBUG=true` (or `-Dsteam.wallpaper.debug=true`) opens the tool window,
 * opens `src/Main.kt` and applies the first video wallpaper if nothing is configured yet; that keeps
 * scripted smoke tests deterministic without touching the normal startup path.
 */
class WallpaperStartupActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        ApplicationManager.getApplication().invokeLater {
            WallpaperAppService.getInstance().restore()
            applyDebugIdIfSet()
            if (isDebug()) {
                ToolWindowManager.getInstance(project).getToolWindow("SteamWallpaper")?.activate(null)
                openDemoFile(project)
                autoApplyIfEmpty()
                if (System.getenv("STEAM_WALLPAPER_DEBUG_TEXTURES") == "true") {
                    selfTestSceneTextures()
                }
                if (System.getenv("STEAM_WALLPAPER_DEBUG_SURVEY") == "true") {
                    selfTestSurvey()
                }
            }
        }
    }

    private fun isDebug(): Boolean =
        java.lang.Boolean.getBoolean("steam.wallpaper.debug") || System.getenv("STEAM_WALLPAPER_DEBUG") == "true"

    private fun applyDebugIdIfSet() {
        val wanted = System.getenv("STEAM_WALLPAPER_DEBUG_ID") ?: return
        if (wanted.isBlank()) return
        AppExecutorUtil.getAppExecutorService().execute {
            val repository = WallpaperRepository.getInstance()
            val pick = repository.refresh().firstOrNull { it.id == wanted }
                ?: if (wanted.startsWith("local:")) {
                    runCatching {
                        top.nierqiaodov.wallpaper.steam.WallpaperScanner().load(Path.of(wanted.removePrefix("local:")))
                    }.getOrNull()
                } else {
                    null
                }
            if (pick != null) SwingUtilities.invokeLater { WallpaperAppService.getInstance().apply(pick) }
        }
    }

    private fun openDemoFile(project: Project) {
        val base = project.basePath ?: return
        val file = Path.of(base, "src", "Main.kt")
        val virtualFile = LocalFileSystem.getInstance().findFileByNioFile(file) ?: return
        FileEditorManager.getInstance(project).openFile(virtualFile, true)
    }

    private fun selfTestSceneTextures() {
        val log = com.intellij.openapi.diagnostic.Logger.getInstance(WallpaperStartupActivity::class.java)
        AppExecutorUtil.getAppExecutorService().execute {
            val scenes = WallpaperRepository.getInstance().refresh()
                .filter { it.kind == WallpaperKind.SCENE }
                .take(12)
            scenes.forEach { wallpaper ->
                val started = System.currentTimeMillis()
                val image = SceneTextures.load(wallpaper.dir)
                log.info(
                    "texture test ${wallpaper.id} ${wallpaper.displayTitle}: " +
                            "${image?.width ?: 0}x${image?.height ?: 0} in ${System.currentTimeMillis() - started}ms"
                )
            }
        }
    }

    /** Logs the signal matrix for every wallpaper, showing how each one will be resolved. */
    private fun selfTestSurvey() {
        val log = com.intellij.openapi.diagnostic.Logger.getInstance(WallpaperStartupActivity::class.java)
        AppExecutorUtil.getAppExecutorService().execute {
            WallpaperRepository.getInstance().refresh().forEach { wallpaper ->
                val embed = if (wallpaper.kind == WallpaperKind.SCENE) {
                    SceneTextures.hasEmbeddedVideo(wallpaper.dir)
                } else {
                    null
                }
                val preview = wallpaper.preview?.fileName?.toString()?.substringAfterLast('.') ?: "-"
                log.info(
                    "survey ${wallpaper.id} kind=${wallpaper.kind} video=${wallpaper.isVideoDownloaded} " +
                            "embedVideo=$embed preview=$preview"
                )
            }
        }
    }

    private fun autoApplyIfEmpty() {
        if (WallpaperSettings.getInstance().state.enabled) return
        AppExecutorUtil.getAppExecutorService().execute {
            val items = WallpaperRepository.getInstance().refresh()
            val pick = items.firstOrNull { it.kind == WallpaperKind.VIDEO && it.media != null }
                ?: items.firstOrNull { it.stillImage != null }
                ?: return@execute
            SwingUtilities.invokeLater { WallpaperAppService.getInstance().apply(pick) }
        }
    }
}
