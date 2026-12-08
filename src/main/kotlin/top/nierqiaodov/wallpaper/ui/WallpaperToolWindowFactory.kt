package top.nierqiaodov.wallpaper.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory

/** Registers the "Steam 壁纸" tool window content. */
class WallpaperToolWindowFactory : ToolWindowFactory {

    override fun init(toolWindow: ToolWindow) {
        toolWindow.setTitle("Steam 壁纸")
        toolWindow.stripeTitle = "壁纸"
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = WallpaperPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project): Boolean = true
}
