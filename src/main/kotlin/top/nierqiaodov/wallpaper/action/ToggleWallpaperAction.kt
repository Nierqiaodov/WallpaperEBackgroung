package top.nierqiaodov.wallpaper.action

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import top.nierqiaodov.wallpaper.render.WallpaperAppService

/** Tools > 切换 Steam 壁纸背景: applies the last selected wallpaper or stops the current one. */
class ToggleWallpaperAction : AnAction() {

    override fun actionPerformed(event: AnActionEvent) {
        WallpaperAppService.getInstance().toggle()
    }
}
