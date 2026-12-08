package top.nierqiaodov.wallpaper.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

/**
 * Persisted plugin settings. Defaults are tuned so a freshly applied wallpaper stays readable:
 * 35% opacity, no dim, cover fill, 240 fps (effectively uncapped; the EDT coalesces to its ceiling).
 */
@Service(Service.Level.APP)
@State(name = "SteamWallpaperEngine", storages = [Storage("steam-wallpaper.xml")])
class WallpaperSettings : PersistentStateComponent<WallpaperSettings.State> {

    class State {
        var steamPath: String = ""
        var extraFolders: MutableList<String> = ArrayList()
        var selectedId: String = ""
        var enabled: Boolean = false
        var alpha: Int = 35
        var dim: Int = 0
        var fill: String = "COVER"
        var fps: Int = 240
        var liveVideo: Boolean = true
        var pauseWhenUnfocused: Boolean = false
        var fitToolWindow: Boolean = true
        var blur: Int = 0
        var brightness: Int = 0
        var contrast: Int = 0
        var saturation: Int = 0
    }

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    fun copy(): State = State().also { copy ->
        val source = myState
        copy.steamPath = source.steamPath
        copy.extraFolders = ArrayList(source.extraFolders)
        copy.selectedId = source.selectedId
        copy.enabled = source.enabled
        copy.alpha = source.alpha
        copy.dim = source.dim
        copy.fill = source.fill
        copy.fps = source.fps
        copy.liveVideo = source.liveVideo
        copy.pauseWhenUnfocused = source.pauseWhenUnfocused
        copy.fitToolWindow = source.fitToolWindow
        copy.blur = source.blur
        copy.brightness = source.brightness
        copy.contrast = source.contrast
        copy.saturation = source.saturation
    }

    companion object {
        fun getInstance(): WallpaperSettings = service()
    }
}
