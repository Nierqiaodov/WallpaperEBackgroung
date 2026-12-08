package top.nierqiaodov.wallpaper.render

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.impl.IdeBackgroundUtil
import org.bytedeco.javacv.FFmpegFrameGrabber
import top.nierqiaodov.wallpaper.model.Wallpaper
import top.nierqiaodov.wallpaper.model.WallpaperKind
import top.nierqiaodov.wallpaper.model.fileExtension
import top.nierqiaodov.wallpaper.render.source.FFmpegVideoSource
import top.nierqiaodov.wallpaper.render.source.FrameSource
import top.nierqiaodov.wallpaper.render.source.GifSource
import top.nierqiaodov.wallpaper.render.source.JCodecVideoSource
import top.nierqiaodov.wallpaper.render.source.StaticSource
import top.nierqiaodov.wallpaper.render.source.VideoSources
import top.nierqiaodov.wallpaper.settings.WallpaperSettings
import top.nierqiaodov.wallpaper.steam.SceneTextures
import top.nierqiaodov.wallpaper.steam.WallpaperRepository
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JRootPane
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Owns the live wallpaper: builds a [FrameSource] for the selected wallpaper, installs a
 * [WallpaperPainter] on every IDE frame and drives the repaint ticker.
 *
 * All public methods are safe to call from any thread; the actual Swing work happens on the EDT.
 */
@Service(Service.Level.APP)
class WallpaperAppService : Disposable {

    private val log = Logger.getInstance(WallpaperAppService::class.java)
    private val bindings = LinkedHashMap<JComponent, Binding>()
    private val imageCache = ConcurrentHashMap<Path, BufferedImage>()
    private val projectListener = object : ProjectManagerListener {
        override fun projectOpened(project: Project) {
            if (currentWallpaper != null) {
                SwingUtilities.invokeLater { bindFrames() }
            }
        }
    }
    private val connection = ApplicationManager.getApplication().messageBus.connect(this)

    private var source: FrameSource? = null
    private var ticker: Timer? = null
    private var fallbackTimer: Timer? = null

    @Volatile
    var currentWallpaper: Wallpaper? = null
        private set

    private val state: WallpaperSettings.State
        get() = WallpaperSettings.getInstance().state

    init {
        connection.subscribe(ProjectManager.TOPIC, projectListener)
    }

    // ---------------------------------------------------------------- public API

    fun apply(wallpaper: Wallpaper) {
        onEdt {
            stopInternal(keepEnabled = true)
            val settings = state
            currentWallpaper = wallpaper
            settings.selectedId = wallpaper.id
            settings.enabled = true

            val newSource = createSource(wallpaper, settings)
            source = newSource
            newSource.setFilter(filterFromState(settings))
            newSource.start()
            updatePainters(settings)
            bindFrames()
            startTicker(newSource, settings)
            when (newSource) {
                is FFmpegVideoSource -> scheduleFallback(wallpaper, settings) { newSource.hasFrames }
                is JCodecVideoSource -> scheduleFallback(wallpaper, settings) { newSource.hasFrames }
                else -> if (newSource.current() == null) {
                    notify(
                        "这张壁纸没有可显示的静帧",
                        "${wallpaper.displayTitle} 只包含 Wallpaper Engine 场景数据，请在 Wallpaper Engine 里查看。",
                        NotificationType.WARNING,
                    )
                }
            }
        }
    }

    fun stop() {
        onEdt { stopInternal(keepEnabled = false) }
    }

    fun toggle() {
        if (currentWallpaper != null) stop() else restore()
    }

    /** Re-applies the persisted wallpaper after IDE startup. */
    fun restore() {
        val settings = state
        if (!settings.enabled || settings.selectedId.isEmpty()) return
        val repository = WallpaperRepository.getInstance()
        val cached = repository.find(settings.selectedId)
        if (cached != null) {
            apply(cached)
            return
        }
        ApplicationManager.getApplication().executeOnPooledThread {
            val found = repository.refresh().firstOrNull { it.id == settings.selectedId }
            if (found != null) {
                onEdt { apply(found) }
            } else {
                settings.enabled = false
            }
        }
    }

    /** Called after the settings page is applied. */
    fun onSettingsChanged() {
        val current = currentWallpaper ?: return
        apply(current)
    }

    fun updateAlpha(alpha: Int) {
        state.alpha = alpha
        onEdt {
            bindings.values.forEach { it.painter.alpha = alpha / 100f }
            repaintFrames()
        }
    }

    fun updateDim(dim: Int) {
        state.dim = dim
        onEdt {
            bindings.values.forEach { it.painter.dim = dim / 100f }
            repaintFrames()
        }
    }

    fun updateFill(fill: FillMode) {
        state.fill = fill.name
        onEdt {
            bindings.values.forEach { it.painter.fill = fill }
            applyTargetSize()
            repaintFrames()
        }
    }

    /** Applies blur / brightness / contrast / saturation to the current source. */
    fun updateFilters(blur: Int = state.blur, brightness: Int = state.brightness,
                      contrast: Int = state.contrast, saturation: Int = state.saturation) {
        state.blur = blur
        state.brightness = brightness
        state.contrast = contrast
        state.saturation = saturation
        val filter = filterFromState(state)
        onEdt {
            val current = source ?: return@onEdt
            current.setFilter(filter)
            if (!current.animated) {
                // Static/gif frames are pre-filtered lazily; push the new image once.
                current.current()?.let { paintOnce(it) }
            }
            // Animated sources apply the filter on their next decoded frame; the ticker repaints it.
        }
    }

    /** Updates the presentation frame-rate cap and re-paces the ticker. */
    fun updateFps(fps: Int) {
        state.fps = fps.coerceIn(1, 240)
        onEdt { adaptPacing() }
    }

    override fun dispose() {
        ticker?.stop()
        fallbackTimer?.stop()
        source?.dispose()
        bindings.values.forEach { Disposer.dispose(it.disposable) }
        bindings.clear()
    }

    // ---------------------------------------------------------------- internals

    private fun createSource(wallpaper: Wallpaper, settings: WallpaperSettings.State): FrameSource {
        if (wallpaper.kind == WallpaperKind.SCENE) {
            // Scene wallpapers resolve asynchronously: prefer an embedded video (when it is high
            // enough resolution), otherwise the packed artwork, otherwise the preview image.
            ApplicationManager.getApplication().executeOnPooledThread {
                val resolved = resolveScene(wallpaper, settings)
                if (resolved != null) {
                    onEdt {
                        if (currentWallpaper?.id == wallpaper.id) {
                            replaceSource(resolved, settings)
                        }
                    }
                } else {
                    // Nothing to extract: fall back to the animated preview when there is one.
                    val gif = wallpaper.preview?.takeIf { it.fileExtension == "gif" }
                    if (gif != null) {
                        onEdt {
                            if (currentWallpaper?.id == wallpaper.id) {
                                replaceSource(GifSource(gif, loadImage(wallpaper.stillImage)), settings)
                            }
                        }
                    }
                }
            }
            // Interim: a single still frame, so no animated "flash" before the scene resolves.
            return StaticSource(loadImage(wallpaper.stillImage))
        }
        // Video wallpapers must use the real video file first; the (often animated) preview GIF is
        // only a fallback for videos that are not downloaded or when live playback is disabled.
        if (wallpaper.kind == WallpaperKind.VIDEO) {
            if (settings.liveVideo && wallpaper.media != null) {
                return VideoSources.create(wallpaper.media, settings.fps)
            }
            if (!settings.liveVideo) {
                // Explicit "静态封面" mode: show one frame of the cover image.
                return StaticSource(loadImage(wallpaper.stillImage))
            }
            val gif = wallpaper.preview?.takeIf { it.fileExtension == "gif" }
            if (gif != null) return GifSource(gif, loadImage(wallpaper.stillImage))
            return StaticSource(loadImage(wallpaper.stillImage))
        }

        // Picture wallpapers: use the real artwork from the project folder instead of the tiny
        // animated thumbnail that Steam uses as the preview.
        if (wallpaper.images.isNotEmpty() &&
            (wallpaper.kind == WallpaperKind.IMAGE || wallpaper.kind == WallpaperKind.UNKNOWN)
        ) {
            return StaticSource(loadImage(wallpaper.images.first()))
        }

        val gifCandidate = listOfNotNull(wallpaper.preview, wallpaper.media)
            .firstOrNull { it.fileExtension == "gif" }
        if (gifCandidate != null && wallpaper.kind != WallpaperKind.APPLICATION) {
            return GifSource(gifCandidate, loadImage(wallpaper.stillImage))
        }
        return StaticSource(loadImage(wallpaper.stillImage))
    }

    private fun filterFromState(settings: WallpaperSettings.State): FilterSettings =
        FilterSettings(settings.blur, settings.brightness, settings.contrast, settings.saturation)

    /** Replaces the current frame source and restarts presentation; must run on the EDT. */
    private fun replaceSource(newSource: FrameSource, settings: WallpaperSettings.State) {
        ticker?.stop()
        ticker = null
        source?.dispose()
        source = newSource
        newSource.setFilter(filterFromState(settings))
        newSource.start()
        updatePainters(settings)
        bindFrames()
        startTicker(newSource, settings)
        if (!newSource.animated) {
            newSource.current()?.let { paintOnce(it) }
        }
    }

    /**
     * Resolves the best source for a scene wallpaper on a background thread: an embedded video
     * (when it is at least 720p wide), otherwise the packed artwork.
     */
    private fun resolveScene(wallpaper: Wallpaper, settings: WallpaperSettings.State): FrameSource? {
        if (settings.liveVideo) {
            val video = runCatching { SceneTextures.loadVideo(wallpaper.dir) }.getOrNull()
            if (video != null && videoMeetsResolution(video)) {
                log.info("Steam Wallpaper: using embedded scene video for ${wallpaper.displayTitle}")
                return VideoSources.create(video, settings.fps)
            }
        }
        val image = runCatching { SceneTextures.load(wallpaper.dir) }
            .onFailure { log.info("Steam Wallpaper: scene extraction failed: ${it.message}") }
            .getOrNull()
        if (image != null) {
            log.info("Steam Wallpaper: using packed scene texture for ${wallpaper.displayTitle}")
            return StaticSource(image)
        }
        return null
    }

    private fun videoMeetsResolution(file: Path): Boolean {
        val width = runCatching {
            val grabber = FFmpegFrameGrabber(file.toFile())
            try {
                grabber.start()
                grabber.imageWidth
            } finally {
                runCatching { grabber.stop() }
                runCatching { grabber.release() }
            }
        }.getOrNull() ?: return false
        return width >= MIN_VIDEO_WIDTH
    }

    private fun loadImage(path: Path?): BufferedImage? {
        if (path == null) return null
        imageCache[path]?.let { return it }
        return runCatching { ImageIO.read(path.toFile()) }
            .onFailure { log.warn("Steam Wallpaper: cannot read image $path", it) }
            .getOrNull()
            ?.also { imageCache[path] = it }
    }

    private fun updatePainters(settings: WallpaperSettings.State) {
        bindings.values.forEach { binding ->
            binding.painter.alpha = settings.alpha / 100f
            binding.painter.dim = settings.dim / 100f
            binding.painter.fill = FillMode.of(settings.fill)
        }
    }

    private fun bindFrames() {
        val windows = Window.getWindows()
        for (window in windows) {
            val frame = window as? IdeFrame ?: continue
            val component = frame.component ?: continue
            if (bindings.containsKey(component)) continue
            if (!component.isShowing) continue
            val painter = WallpaperPainter().apply {
                alpha = state.alpha / 100f
                dim = state.dim / 100f
                fill = FillMode.of(state.fill)
                currentFrame()?.let { frameImage -> this.frame = frameImage }
            }
            val disposable = Disposer.newDisposable("steam-wallpaper-frame")
            IdeBackgroundUtil.createTemporaryBackgroundTransform(component, painter, disposable)
            bindings[component] = Binding(component, painter, disposable)
            log.info("Steam Wallpaper: background attached to ${component.javaClass.simpleName}")
        }
        applyTargetSize()
    }

    /** Tells the source the window size so it can pre-scale frames off the EDT (COVER only). */
    private fun applyTargetSize() {
        val source = source ?: return
        val component = bindings.keys.firstOrNull() ?: return
        if (FillMode.of(state.fill) == FillMode.COVER) {
            source.setTargetSize(component.width, component.height)
        } else {
            source.setTargetSize(0, 0)
        }
    }

    private fun currentFrame(): BufferedImage? = source?.current()

    private fun startTicker(source: FrameSource, settings: WallpaperSettings.State) {
        ticker?.stop()
        ticker = null
        if (!source.animated) {
            source.current()?.let { paintOnce(it) }
            return
        }
        // GIF playback is time based, so tick fast enough to hit its frame delays; video advances one
        // buffered frame per tick and follows the user's fps setting.
        val delay = if (source is GifSource) {
            33
        } else {
            (1000 / settings.fps.coerceIn(1, 240)).coerceAtLeast(4)
        }
        ticker = Timer(delay) { tick() }.also { it.start() }
    }

    /**
     * Keeps the presentation interval just above the measured decoding cost so the frame queue
     * does not run dry (which shows up as repeated frames and uneven motion).
     */
    private fun adaptPacing() {
        val currentTicker = ticker ?: return
        val source = source ?: return
        val settings = state
        val base = 1000 / settings.fps.coerceIn(1, 240)
        val delay = when (source) {
            is GifSource -> 33
            is JCodecVideoSource -> maxOf(base, Math.ceil(source.averageDecodeMillis * 1.15).toInt())
            else -> base
        }.coerceIn(4, 500)
        if (currentTicker.delay != delay) {
            currentTicker.delay = delay
            currentTicker.initialDelay = delay
        }
    }

    private fun tick() {
        val currentSource = source ?: return
        val settings = state
        val focused = isIdeWindowFocused()
        if (DEBUG_FPS && focused != lastFocused) {
            lastFocused = focused
            log.info("Steam Wallpaper: window focused=$focused")
        }
        if (settings.pauseWhenUnfocused) {
            currentSource.setPaused(!focused)
            if (!focused) return
        }
        currentSource.advance()
        val frame = currentSource.current() ?: return
        if (bindings.isEmpty()) bindFrames()
        updatePainters(settings)
        paintOnce(frame)
        val now = System.currentTimeMillis()
        if (now - lastAdaptAt >= 2000) {
            lastAdaptAt = now
            adaptPacing()
        }
        if (DEBUG_FPS) {
            presented++
            if (lastPresentLog == 0L) lastPresentLog = now
            if (now - lastPresentLog >= 5000) {
                val calls = WallpaperPainter.paintCalls
                val paintMs = if (calls == 0L) 0.0 else WallpaperPainter.paintNanos / 1e6 / calls
                val prepares = WallpaperPainter.prepareCount
                val prepareMs = if (prepares == 0L) 0.0 else WallpaperPainter.prepareNanos / 1e6 / prepares
                log.info(
                    "Steam Wallpaper: presented ${presented * 1000.0 / (now - lastPresentLog)} fps, " +
                            "paint calls=$calls avg=${"%.2f".format(paintMs)}ms, " +
                            "prepares=$prepares avg=${"%.2f".format(prepareMs)}ms"
                )
                presented = 0
                lastPresentLog = now
                WallpaperPainter.resetStats()
            }
        }
    }

    private var presented = 0
    private var lastPresentLog = 0L
    private var lastAdaptAt = 0L
    private var lastFocused = true

    private fun paintOnce(frame: BufferedImage) {
        bindings.values.forEach { binding ->
            val component = binding.component
            if (!component.isShowing) return@forEach
            if (binding.painter.frame !== frame) {
                binding.painter.frame = frame
                repaintTarget(component).repaint()
            }
        }
    }

    /** Repaint the content area, skipping the opaque menu/toolbar/status chrome. */
    private fun repaintTarget(component: JComponent): JComponent =
        ((component as? JRootPane)?.contentPane as? JComponent) ?: component

    private fun repaintFrames() {
        bindings.keys.forEach { repaintTarget(it).repaint() }
    }

    private fun isIdeWindowFocused(): Boolean {
        val active = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        return active is IdeFrame
    }

    private fun scheduleFallback(
        wallpaper: Wallpaper,
        settings: WallpaperSettings.State,
        hasFrames: () -> Boolean,
    ) {
        fallbackTimer?.stop()
        fallbackTimer = Timer(5000) {
            if (!hasFrames()) {
                log.warn("Steam Wallpaper: no video frames for $wallpaper, falling back")
                replaceWithPreview(wallpaper, settings)
                notify(
                    "无法解码这个视频壁纸，已切换为预览",
                    "${wallpaper.displayTitle} 的编码暂不支持（如 mp4v / HEVC / 10-bit H.264）。",
                    NotificationType.WARNING,
                )
            }
            fallbackTimer?.stop()
            fallbackTimer = null
        }.apply {
            isRepeats = false
            start()
        }
    }

    /** Use the animated preview GIF when there is one, otherwise the still preview. */
    private fun replaceWithPreview(wallpaper: Wallpaper, settings: WallpaperSettings.State) {
        val still = loadImage(wallpaper.stillImage)
        val gif = listOfNotNull(wallpaper.preview, wallpaper.media)
            .firstOrNull { it.fileExtension == "gif" }
        ticker?.stop()
        ticker = null
        source?.dispose()
        val replacement: FrameSource = if (gif != null) GifSource(gif, still) else StaticSource(still)
        source = replacement
        replacement.start()
        startTicker(replacement, settings)
        if (!replacement.animated) {
            paintOnce(still ?: return)
        }
    }

    private fun stopInternal(keepEnabled: Boolean) {
        ticker?.stop()
        ticker = null
        fallbackTimer?.stop()
        fallbackTimer = null
        source?.dispose()
        source = null
        bindings.values.forEach { Disposer.dispose(it.disposable) }
        bindings.clear()
        currentWallpaper = null
        if (!keepEnabled) state.enabled = false
        IdeBackgroundUtil.repaintAllWindows()
    }

    private fun notify(title: String, content: String, type: NotificationType) {
        runCatching {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("Steam Wallpaper")
                .createNotification(title, content, type)
                .notify(null)
        }
    }

    private fun onEdt(action: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeLater(action)
    }

    private class Binding(
        val component: JComponent,
        val painter: WallpaperPainter,
        val disposable: Disposable,
    )

    companion object {
        private const val CAPTURE_WIDTH = 960
        private const val MIN_VIDEO_WIDTH = 1280
        private val DEBUG_FPS = System.getenv("STEAM_WALLPAPER_DEBUG") == "true" ||
                System.getenv("STEAM_WALLPAPER_DEBUG_FPS") == "true"

        fun getInstance(): WallpaperAppService = service()
    }
}
