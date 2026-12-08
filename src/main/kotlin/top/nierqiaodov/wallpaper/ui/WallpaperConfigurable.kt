package top.nierqiaodov.wallpaper.ui

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBIntSpinner
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import top.nierqiaodov.wallpaper.render.FillMode
import top.nierqiaodov.wallpaper.render.WallpaperAppService
import top.nierqiaodov.wallpaper.settings.WallpaperSettings
import top.nierqiaodov.wallpaper.steam.WallpaperRepository
import java.awt.BorderLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.SwingUtilities

/** Settings page: Steam location, extra wallpaper folders and background behaviour. */
class WallpaperConfigurable : Configurable {

    private val settings = WallpaperSettings.getInstance()

    private val steamField = JBTextField()
    private val extraArea = JBTextArea(4, 40)
    private val alphaSlider = JSlider(0, 100)
    private val dimSlider = JSlider(0, 60)
    private val blurSlider = JSlider(0, 50)
    private val brightnessSlider = JSlider(-100, 100)
    private val contrastSlider = JSlider(-100, 100)
    private val saturationSlider = JSlider(-100, 100)
    private val fillCombo = ComboBox(FillMode.entries.toTypedArray())
    private val fpsSpinner = JBIntSpinner(240, 1, 240)
    private val liveVideoCheck = JBCheckBox("视频壁纸实时解码（关闭后只显示静态封面）")
    private val pauseCheck = JBCheckBox("IDE 失去焦点时暂停刷新")
    private val restoreCheck = JBCheckBox("启动 IDE 时自动恢复上次的壁纸")

    private var panel: JComponent? = null

    override fun getDisplayName(): String = "Steam 壁纸"

    override fun createComponent(): JComponent {
        panel?.let { return it }
        steamField.emptyText.text = "留空自动检测（C:\\steam、注册表等）"
        extraArea.lineWrap = true
        extraArea.wrapStyleWord = true

        val rescanButton = JButton("重新扫描").apply {
            toolTipText = "按当前填写的路径立即重新扫描壁纸库"
            addActionListener {
                applyToState()
                isEnabled = false
                AppExecutorUtil.getAppExecutorService().execute {
                    val count = WallpaperRepository.getInstance().refresh().size
                    SwingUtilities.invokeLater {
                        isEnabled = true
                        Messages.showInfoMessage(panel, "已扫描到 $count 张壁纸", "Steam 壁纸")
                    }
                }
            }
        }

        val steamRow = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            add(steamField, BorderLayout.CENTER)
            add(rescanButton, BorderLayout.EAST)
        }

        val form = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("Steam 安装目录"), steamRow)
            .addSeparator()
            .addLabeledComponent(JBLabel("额外壁纸目录"), JBScrollPane(extraArea))
            .addComponentToRightColumn(
                JBLabel("每行一个 Wallpaper Engine 项目目录或包含项目的父目录").apply {
                    foreground = UIUtil.getInactiveTextColor()
                }
            )
            .addSeparator()
            .addLabeledComponent(JBLabel("背景透明度"), alphaSlider)
            .addLabeledComponent(JBLabel("调暗遮罩"), dimSlider)
            .addLabeledComponent(JBLabel("填充方式"), fillCombo)
            .addLabeledComponent(JBLabel("动态帧率 (fps)"), fpsSpinner)
            .addComponentToRightColumn(
                JBLabel("内置 FFmpeg 解码 + GPU 合成，默认 240fps（≈不限）；调低可省电").apply {
                    foreground = UIUtil.getInactiveTextColor()
                }
            )
            .addSeparator()
            .addComponent(
                JBLabel("实验性选项（图像滤镜）：可能造成卡顿或锯齿，效果尚不稳定").apply {
                    foreground = UIUtil.getInactiveTextColor()
                }
            )
            .addLabeledComponent(JBLabel("背景模糊"), blurSlider)
            .addLabeledComponent(JBLabel("亮度"), brightnessSlider)
            .addLabeledComponent(JBLabel("对比度"), contrastSlider)
            .addLabeledComponent(JBLabel("饱和度"), saturationSlider)
            .addComponentToRightColumn(
                JBLabel("模糊 0=关闭；亮度/对比度/饱和度 0=不变").apply {
                    foreground = UIUtil.getInactiveTextColor()
                }
            )
            .addComponent(liveVideoCheck)
            .addComponent(pauseCheck)
            .addComponent(restoreCheck)
            .addComponentFillVertically(JPanel(), 0)
            .panel
            .apply { border = JBUI.Borders.empty(8) }

        panel = form
        reset()
        return form
    }

    override fun isModified(): Boolean {
        val state = settings.state
        return steamField.text.trim() != state.steamPath.trim() ||
                extraFoldersFromUi() != state.extraFolders ||
                alphaSlider.value != state.alpha ||
                dimSlider.value != state.dim ||
                blurSlider.value != state.blur ||
                brightnessSlider.value != state.brightness ||
                contrastSlider.value != state.contrast ||
                saturationSlider.value != state.saturation ||
                (fillCombo.selectedItem as? FillMode)?.name != state.fill ||
                fpsSpinner.number != state.fps ||
                liveVideoCheck.isSelected != state.liveVideo ||
                pauseCheck.isSelected != state.pauseWhenUnfocused ||
                restoreCheck.isSelected != state.enabled
    }

    override fun apply() {
        applyToState()
        WallpaperAppService.getInstance().onSettingsChanged()
    }

    override fun reset() {
        val state = settings.state
        steamField.text = state.steamPath
        extraArea.text = state.extraFolders.joinToString("\n")
        alphaSlider.value = state.alpha
        dimSlider.value = state.dim
        blurSlider.value = state.blur
        brightnessSlider.value = state.brightness
        contrastSlider.value = state.contrast
        saturationSlider.value = state.saturation
        fillCombo.selectedItem = FillMode.of(state.fill)
        fpsSpinner.number = state.fps.coerceIn(1, 240)
        liveVideoCheck.isSelected = state.liveVideo
        pauseCheck.isSelected = state.pauseWhenUnfocused
        restoreCheck.isSelected = state.enabled
    }

    private fun applyToState() {
        val state = settings.state
        state.steamPath = steamField.text.trim()
        state.extraFolders = ArrayList(extraFoldersFromUi())
        state.alpha = alphaSlider.value
        state.dim = dimSlider.value
        state.blur = blurSlider.value
        state.brightness = brightnessSlider.value
        state.contrast = contrastSlider.value
        state.saturation = saturationSlider.value
        state.fill = (fillCombo.selectedItem as? FillMode ?: FillMode.COVER).name
        state.fps = fpsSpinner.number.coerceIn(1, 240)
        state.liveVideo = liveVideoCheck.isSelected
        state.pauseWhenUnfocused = pauseCheck.isSelected
        state.enabled = restoreCheck.isSelected
    }

    private fun extraFoldersFromUi(): List<String> =
        extraArea.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
}
