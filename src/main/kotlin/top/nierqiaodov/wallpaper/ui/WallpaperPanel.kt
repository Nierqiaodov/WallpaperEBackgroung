package top.nierqiaodov.wallpaper.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.CollectionListModel
import com.intellij.ui.JBIntSpinner
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import top.nierqiaodov.wallpaper.model.Wallpaper
import top.nierqiaodov.wallpaper.model.WallpaperKind
import top.nierqiaodov.wallpaper.render.FillMode
import top.nierqiaodov.wallpaper.render.WallpaperAppService
import top.nierqiaodov.wallpaper.settings.WallpaperSettings
import top.nierqiaodov.wallpaper.steam.WallpaperRepository
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * The "Steam 壁纸" tool window.
 *
 * Two pages instead of a left/right split: "壁纸库" for browsing and applying, and
 * "当前壁纸" for the selected wallpaper's details and background controls.
 */
class WallpaperPanel(private val project: Project) : JPanel(BorderLayout()), Disposable {

    private val repository = WallpaperRepository.getInstance()
    private val service = WallpaperAppService.getInstance()
    private val settings = WallpaperSettings.getInstance()

    private val searchField = JBTextField()
    private val kindFilter = JComboBox(KindFilter.entries.toTypedArray())
    private val refreshButton = JButton(AllIcons.Actions.Refresh)
    private val settingsButton = JButton(AllIcons.General.Settings)
    private val statusLabel = JBLabel("正在扫描壁纸…")

    private val listModel = CollectionListModel<Wallpaper>()
    private val list = JBList<Wallpaper>(listModel)

    private val tabs = JBTabbedPane()

    private val titleLabel = JBLabel("还没有选中的壁纸")
    private val metaLabel = JBLabel(" ")
    private val pathLabel = JBLabel(" ")
    private val appliedLabel = JBLabel(" ")
    private val idField = JBTextField()
    private val libraryIdField = JBTextField()

    private val alphaSlider = JSlider(0, 100)
    private val dimSlider = JSlider(0, 60)
    private val blurSlider = JSlider(0, 50)
    private val brightnessSlider = JSlider(-100, 100)
    private val contrastSlider = JSlider(-100, 100)
    private val saturationSlider = JSlider(-100, 100)
    private val fpsSpinner = JBIntSpinner(240, 1, 240)
    private val fillCombo = JComboBox(FillMode.entries.toTypedArray())
    private val alphaLabel = JBLabel()
    private val dimLabel = JBLabel()
    private val blurLabel = JBLabel()
    private val brightnessLabel = JBLabel()
    private val contrastLabel = JBLabel()
    private val saturationLabel = JBLabel()

    private var allItems: List<Wallpaper> = emptyList()
    private var selected: Wallpaper? = null

    init {
        preferredSize = Dimension(520, 640)
        add(tabs, BorderLayout.CENTER)
        add(statusLabel.apply { border = JBUI.Borders.empty(4, 10, 6, 10) }, BorderLayout.SOUTH)
        tabs.addTab("壁纸库", createLibraryPage())
        tabs.addTab("当前壁纸", createCurrentPage())
        bindListeners()
        applyFilter()
        refresh()
    }

    // ------------------------------------------------------------------ pages

    private fun createLibraryPage(): JComponent {
        searchField.emptyText.text = "搜索标题、标签或创意工坊 ID"
        kindFilter.renderer = ListCellRenderer<KindFilter> { _, value, _, _, _ ->
            JLabel(value?.label ?: "")
        }
        kindFilter.selectedItem = KindFilter.ALL
        refreshButton.toolTipText = "重新扫描壁纸"
        settingsButton.toolTipText = "打开设置"

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(8, 8, 6, 8)
            add(searchField.apply { preferredSize = Dimension(190, preferredSize.height) })
            add(kindFilter)
            add(refreshButton)
            add(settingsButton)
        }

        list.cellRenderer = WallpaperCellRenderer()
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.fixedCellHeight = WallpaperCellRenderer.ROW_HEIGHT
        list.emptyText.text = "没有找到壁纸，请检查设置里的 Steam 目录"
        val scroll = JBScrollPane(list).apply { border = JBUI.Borders.empty() }

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 6)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 8, 4, 8)
            libraryIdField.isEditable = false
            libraryIdField.isOpaque = false
            libraryIdField.border = JBUI.Borders.empty()
            libraryIdField.toolTipText = "当前选中壁纸的编号，可选中复制"
            libraryIdField.preferredSize = Dimension(90, libraryIdField.preferredSize.height)
            add(JBLabel("编号"))
            add(libraryIdField)
            add(JButton("复制").apply {
                addActionListener {
                    if (libraryIdField.text.isNotBlank()) {
                        java.awt.Toolkit.getDefaultToolkit().systemClipboard
                            .setContents(java.awt.datatransfer.StringSelection(libraryIdField.text), null)
                    }
                }
            })
            add(JButton("应用为背景").apply { addActionListener { applySelected() } })
            add(JButton("停止背景").apply { addActionListener { service.stop() } })
            add(JButton("查看详情").apply { addActionListener { tabs.selectedIndex = 1 } })
        }

        return JPanel(BorderLayout()).apply {
            isOpaque = false
            add(toolbar, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            add(actions, BorderLayout.SOUTH)
        }
    }

    private fun createCurrentPage(): JComponent {
        titleLabel.font = JBUI.Fonts.label().deriveFont(17f)
        metaLabel.foreground = UIUtil.getInactiveTextColor()
        pathLabel.foreground = UIUtil.getInactiveTextColor()
        appliedLabel.foreground = UIUtil.getInactiveTextColor()

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            border = JBUI.Borders.empty(16, 16, 10, 16)
            add(titleLabel)
            add(Box.createVerticalStrut(JBUI.scale(6)))
            add(metaLabel)
            add(Box.createVerticalStrut(JBUI.scale(3)))
            add(pathLabel)
            add(Box.createVerticalStrut(JBUI.scale(6)))
            add(createIdRow())
            add(Box.createVerticalStrut(JBUI.scale(10)))
            add(appliedLabel)
        }

        val controls = JPanel(GridBagLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 16, 4, 16)
            val gbc = GridBagConstraints().apply {
                insets = Insets(2, 0, 8, 8)
                anchor = GridBagConstraints.WEST
                fill = GridBagConstraints.HORIZONTAL
            }
            add(JBLabel("透明度"), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            add(alphaSlider, gbc)
            gbc.gridx = 2
            gbc.weightx = 0.0
            add(alphaLabel, gbc)

            gbc.gridy = 1
            gbc.gridx = 0
            add(JBLabel("调暗"), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            add(dimSlider, gbc)
            gbc.gridx = 2
            gbc.weightx = 0.0
            add(dimLabel, gbc)

            gbc.gridy = 2
            gbc.gridx = 0
            add(JBLabel("填充"), gbc)
            gbc.gridx = 1
            gbc.gridwidth = 2
            gbc.weightx = 1.0
            add(fillCombo, gbc)

            gbc.gridy = 3
            gbc.gridx = 0
            gbc.gridwidth = 3
            gbc.weightx = 1.0
            add(JBLabel("实验性滤镜（可能卡顿 / 锯齿）").apply { foreground = UIUtil.getInactiveTextColor() }, gbc)

            gbc.gridy = 4
            gbc.gridx = 0
            gbc.gridwidth = 1
            add(JBLabel("模糊"), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            add(blurSlider, gbc)
            gbc.gridx = 2
            gbc.weightx = 0.0
            add(blurLabel, gbc)

            gbc.gridy = 5
            gbc.gridx = 0
            add(JBLabel("亮度"), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            add(brightnessSlider, gbc)
            gbc.gridx = 2
            gbc.weightx = 0.0
            add(brightnessLabel, gbc)

            gbc.gridy = 6
            gbc.gridx = 0
            add(JBLabel("对比度"), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            add(contrastSlider, gbc)
            gbc.gridx = 2
            gbc.weightx = 0.0
            add(contrastLabel, gbc)

            gbc.gridy = 7
            gbc.gridx = 0
            add(JBLabel("饱和度"), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            add(saturationSlider, gbc)
            gbc.gridx = 2
            gbc.weightx = 0.0
            add(saturationLabel, gbc)

            gbc.gridy = 8
            gbc.gridx = 0
            add(JBLabel("帧率上限"), gbc)
            gbc.gridx = 1
            gbc.gridwidth = 2
            gbc.weightx = 1.0
            add(fpsSpinner, gbc)
        }

        alphaSlider.toolTipText = "背景透明度，数值越高代码越难看清"
        dimSlider.toolTipText = "在壁纸上叠加暗色遮罩，提高代码对比度"
        blurSlider.toolTipText = "背景模糊程度，0 = 不模糊"
        brightnessSlider.toolTipText = "亮度，0 = 不变"
        contrastSlider.toolTipText = "对比度，0 = 不变"
        saturationSlider.toolTipText = "饱和度，0 = 不变，负值趋近灰度"

        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 8, 6)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 16, 10, 16)
            add(JButton("应用为背景").apply { addActionListener { applySelected() } })
            add(JButton("停止背景").apply { addActionListener { service.stop() } })
            add(JButton("打开目录").apply {
                addActionListener {
                    selected?.dir?.let { dir -> runCatching { java.awt.Desktop.getDesktop().open(dir.toFile()) } }
                }
            })
        }

        return JPanel(BorderLayout()).apply {
            isOpaque = false
            add(header, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                isOpaque = false
                add(controls, BorderLayout.NORTH)
                add(buttons, BorderLayout.CENTER)
            }, BorderLayout.CENTER)
            add(JPanel().apply { isOpaque = false }, BorderLayout.SOUTH)
        }
    }

    // ---------------------------------------------------------------- behaviour

    private fun createIdRow(): JComponent {
        idField.isEditable = false
        idField.border = JBUI.Borders.empty()
        idField.isOpaque = false
        idField.toolTipText = "工坊编号，可选中复制"
        val copy = JButton("复制").apply {
            addActionListener {
                if (idField.text.isNotBlank()) {
                    java.awt.Toolkit.getDefaultToolkit().systemClipboard
                        .setContents(java.awt.datatransfer.StringSelection(idField.text), null)
                }
            }
        }
        return JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            add(JBLabel("编号"), BorderLayout.WEST)
            add(idField, BorderLayout.CENTER)
            add(copy, BorderLayout.EAST)
        }
    }

    private fun bindListeners() {
        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = applyFilter()
            override fun removeUpdate(e: DocumentEvent?) = applyFilter()
            override fun changedUpdate(e: DocumentEvent?) = applyFilter()
        })
        kindFilter.addActionListener { applyFilter() }
        refreshButton.addActionListener { refresh() }
        settingsButton.addActionListener {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, WallpaperConfigurable::class.java)
        }
        list.addListSelectionListener {
            if (!it.valueIsAdjusting) {
                (list.selectedValue as? Wallpaper)?.let { wallpaper -> showDetails(wallpaper) }
            }
        }
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) applySelected()
            }
        })
        alphaSlider.addChangeListener {
            alphaLabel.text = "${alphaSlider.value}%"
            service.updateAlpha(alphaSlider.value)
        }
        dimSlider.addChangeListener {
            dimLabel.text = "${dimSlider.value}%"
            service.updateDim(dimSlider.value)
        }
        blurSlider.addChangeListener {
            blurLabel.text = "${blurSlider.value}"
            service.updateFilters(blur = blurSlider.value)
        }
        brightnessSlider.addChangeListener {
            brightnessLabel.text = signed(brightnessSlider.value)
            service.updateFilters(brightness = brightnessSlider.value)
        }
        contrastSlider.addChangeListener {
            contrastLabel.text = signed(contrastSlider.value)
            service.updateFilters(contrast = contrastSlider.value)
        }
        saturationSlider.addChangeListener {
            saturationLabel.text = signed(saturationSlider.value)
            service.updateFilters(saturation = saturationSlider.value)
        }
        fpsSpinner.addChangeListener {
            service.updateFps(fpsSpinner.number)
        }
        fillCombo.addActionListener {
            (fillCombo.selectedItem as? FillMode)?.let { service.updateFill(it) }
        }
    }

    private fun signed(value: Int): String = if (value > 0) "+$value" else "$value"

    private fun refresh() {
        refreshButton.isEnabled = false
        statusLabel.text = "正在扫描壁纸…"
        AppExecutorUtil.getAppExecutorService().execute {
            val items = repository.refresh()
            SwingUtilities.invokeLater {
                allItems = items
                applyFilter()
                refreshButton.isEnabled = true
                val sources = items.map { it.source }.filter { it.isNotBlank() }.distinct().size
                statusLabel.text = if (items.isEmpty()) {
                    "没有找到壁纸，请在设置中确认 Steam 安装目录"
                } else {
                    "共 ${items.size} 张壁纸 · ${sources} 个来源 · 双击可直接应用"
                }
                if (selected == null && items.isNotEmpty()) {
                    list.selectedIndex = 0
                }
            }
        }
    }

    private fun applyFilter() {
        val query = searchField.text.trim().lowercase()
        val filter = kindFilter.selectedItem as? KindFilter ?: KindFilter.ALL
        val filtered = allItems.filter { item ->
            val matchesKind = filter.kind == null || item.kind == filter.kind
            val matchesQuery = query.isEmpty() ||
                    item.displayTitle.lowercase().contains(query) ||
                    item.tags.any { it.lowercase().contains(query) } ||
                    item.workshopId?.contains(query) == true ||
                    item.description.lowercase().contains(query)
            matchesKind && matchesQuery
        }
        val selectedId = (list.selectedValue as? Wallpaper)?.id
        listModel.replaceAll(filtered)
        if (selectedId != null) {
            val index = filtered.indexOfFirst { it.id == selectedId }
            if (index >= 0) list.selectedIndex = index
        }
    }

    private fun showDetails(wallpaper: Wallpaper) {
        selected = wallpaper
        titleLabel.text = wallpaper.displayTitle
        metaLabel.text = wallpaper.subtitle
        pathLabel.text = wallpaper.dir.toString()
        idField.text = wallpaper.workshopId ?: wallpaper.id
        libraryIdField.text = wallpaper.workshopId ?: wallpaper.id
        val hint = when {
            wallpaper.kind == WallpaperKind.VIDEO && !wallpaper.isVideoDownloaded -> "视频文件未下载，当前显示预览/封面"
            wallpaper.kind == WallpaperKind.SCENE -> "场景壁纸：优先动态播放，否则显示背景纹理"
            wallpaper.kind == WallpaperKind.WEB -> "网页壁纸：仅显示预览图"
            else -> ""
        }
        appliedLabel.text = when {
            service.currentWallpaper?.id == wallpaper.id -> "当前正在用作背景"
            hint.isNotBlank() -> hint
            else -> " "
        }
        alphaSlider.value = settings.state.alpha
        dimSlider.value = settings.state.dim
        blurSlider.value = settings.state.blur
        brightnessSlider.value = settings.state.brightness
        contrastSlider.value = settings.state.contrast
        saturationSlider.value = settings.state.saturation
        fillCombo.selectedItem = FillMode.of(settings.state.fill)
        fpsSpinner.number = settings.state.fps.coerceIn(1, 240)
        alphaLabel.text = "${alphaSlider.value}%"
        dimLabel.text = "${dimSlider.value}%"
        blurLabel.text = "${blurSlider.value}"
        brightnessLabel.text = signed(brightnessSlider.value)
        contrastLabel.text = signed(contrastSlider.value)
        saturationLabel.text = signed(saturationSlider.value)
    }

    private fun applySelected() {
        val wallpaper = list.selectedValue ?: selected ?: return
        service.apply(wallpaper)
        appliedLabel.text = "已应用到背景"
        statusLabel.text = "已应用：${wallpaper.displayTitle} · 在「当前壁纸」页可调透明度"
    }

    override fun dispose() = Unit

    private enum class KindFilter(val label: String, val kind: WallpaperKind?) {
        ALL("全部类型", null),
        VIDEO("视频", WallpaperKind.VIDEO),
        SCENE("场景", WallpaperKind.SCENE),
        WEB("网页", WallpaperKind.WEB),
        IMAGE("图片", WallpaperKind.IMAGE),
    }
}
