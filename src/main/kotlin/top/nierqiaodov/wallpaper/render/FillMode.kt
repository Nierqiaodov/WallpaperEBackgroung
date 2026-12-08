package top.nierqiaodov.wallpaper.render

import java.awt.Rectangle

/** How the wallpaper is fitted into the IDE frame. */
enum class FillMode(val label: String) {
    COVER("铺满裁切"),
    CONTAIN("完整显示"),
    STRETCH("拉伸铺满"),
    ;

    /** Destination rectangle of a [srcW] x [srcH] image inside a [dstW] x [dstH] area. */
    fun rect(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Rectangle {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return Rectangle(0, 0, dstW, dstH)
        return when (this) {
            STRETCH -> Rectangle(0, 0, dstW, dstH)
            COVER -> {
                val scale = maxOf(dstW.toDouble() / srcW, dstH.toDouble() / srcH)
                val w = Math.ceil(srcW * scale).toInt()
                val h = Math.ceil(srcH * scale).toInt()
                Rectangle((dstW - w) / 2, (dstH - h) / 2, w, h)
            }
            CONTAIN -> {
                val scale = minOf(dstW.toDouble() / srcW, dstH.toDouble() / srcH)
                val w = (srcW * scale).toInt().coerceAtLeast(1)
                val h = (srcH * scale).toInt().coerceAtLeast(1)
                Rectangle((dstW - w) / 2, (dstH - h) / 2, w, h)
            }
        }
    }

    companion object {
        fun of(raw: String?): FillMode = entries.firstOrNull { it.name.equals(raw, true) } ?: COVER
    }
}
