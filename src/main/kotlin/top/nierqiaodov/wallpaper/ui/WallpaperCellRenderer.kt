package top.nierqiaodov.wallpaper.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import top.nierqiaodov.wallpaper.model.Wallpaper
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer

/**
 * Renders one wallpaper as: rounded preview thumbnail + title + type/tags/source lines.
 * Painted manually so the thumbnail corner radius and selection state are identical in both themes.
 */
class WallpaperCellRenderer : JPanel(), ListCellRenderer<Wallpaper> {

    private var item: Wallpaper? = null
    private var selected: Boolean = false

    init {
        isOpaque = false
        border = JBUI.Borders.empty(6, 10)
    }

    override fun getListCellRendererComponent(
        list: JList<out Wallpaper>,
        value: Wallpaper,
        index: Int,
        isSelected: Boolean,
        cellHasFocus: Boolean,
    ): Component {
        item = value
        selected = isSelected
        preferredSize = Dimension(260, ROW_HEIGHT)
        return this
    }

    override fun paintComponent(g: Graphics) {
        val wallpaper = item ?: return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)

            if (selected) {
                g2.color = UIUtil.getListSelectionBackground(true)
                g2.fillRoundRect(JBUI.scale(2), 0, width - JBUI.scale(4), height, JBUI.scale(8), JBUI.scale(8))
            }

            val inset = JBUI.scale(8)
            val thumb = RoundRectangle2D.Float(
                inset.toFloat(),
                inset.toFloat(),
                ThumbnailCache.WIDTH.toFloat(),
                ThumbnailCache.HEIGHT.toFloat(),
                JBUI.scale(6).toFloat(),
                JBUI.scale(6).toFloat(),
            )

            g2.color = if (JBColor.isBright()) Color(0xE8EAED) else Color(0x2B2D30)
            g2.fill(thumb)
            val icon = ThumbnailCache.get(wallpaper.preview ?: wallpaper.stillImage) { repaint() }
            if (icon != null) {
                val previousClip = g2.clip
                g2.clip(thumb)
                g2.drawImage(icon.image, inset, inset, null)
                g2.clip = previousClip
            } else {
                drawPlaceholder(g2, wallpaper, inset)
            }

            val textLeft = inset + ThumbnailCache.WIDTH + JBUI.scale(12)
            val available = (width - textLeft - inset).coerceAtLeast(20)

            g2.font = JBUI.Fonts.label().deriveFont(Font.BOLD, 13f)
            g2.color = if (selected) UIUtil.getListSelectionForeground(true) else UIUtil.getListForeground()
            g2.drawString(clipText(g2, wallpaper.displayTitle, available), textLeft, inset + JBUI.scale(16))

            g2.font = JBUI.Fonts.label()
            g2.color = if (selected) UIUtil.getListSelectionForeground(true) else JBColor.GRAY
            g2.drawString(clipText(g2, wallpaper.subtitle, available), textLeft, inset + JBUI.scale(38))

            if (wallpaper.source.isNotBlank()) {
                g2.color = Color(0x8A8F98)
                g2.drawString(clipText(g2, wallpaper.source, available), textLeft, inset + JBUI.scale(60))
            }
        } finally {
            g2.dispose()
        }
    }

    private fun drawPlaceholder(g2: Graphics2D, wallpaper: Wallpaper, inset: Int) {
        g2.color = if (JBColor.isBright()) Color(0x9AA0AA) else Color(0x6F757E)
        g2.font = JBUI.Fonts.label().deriveFont(Font.BOLD, 14f)
        val text = wallpaper.kind.label
        val bounds = g2.fontMetrics.getStringBounds(text, g2)
        g2.drawString(
            text,
            inset + (ThumbnailCache.WIDTH - bounds.width.toInt()) / 2,
            inset + (ThumbnailCache.HEIGHT + bounds.height.toInt()) / 2 - JBUI.scale(4),
        )
    }

    private fun clipText(g2: Graphics2D, text: String, maxWidth: Int): String {
        if (text.isEmpty() || g2.fontMetrics.stringWidth(text) <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 0 && g2.fontMetrics.stringWidth(text.substring(0, end) + ellipsis) > maxWidth) {
            end--
        }
        return text.substring(0, end) + ellipsis
    }

    companion object {
        val ROW_HEIGHT: Int = ThumbnailCache.HEIGHT + JBUI.scale(26)
    }
}
