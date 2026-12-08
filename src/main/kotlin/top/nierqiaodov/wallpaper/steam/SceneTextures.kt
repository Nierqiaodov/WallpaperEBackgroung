package top.nierqiaodov.wallpaper.steam

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import java.awt.image.BufferedImage
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Extracts the real scene artwork from Wallpaper Engine's packed scene files.
 *
 * A `scene.pkg` is a PKGV container. The visible wallpaper is a layer stack described by
 * `scene.json`: every object points at a model json in `models`, the model at a material json
 * in `materials`, and the material's passes at texture files (the .tex files in `materials`).
 * Resolving that chain gives the actual background layer instead of guessing by size (which
 * happily picks masks, normal maps or character sprites).
 *
 * Textures are TEXV0005 with a largest mipmap that is raw ARGB8888 / RGB888 / RGB565 / DXT and
 * may be LZ4 compressed. Extracted images are cached as JPEG under the IDE system directory.
 */
object SceneTextures {
    private val log = Logger.getInstance(SceneTextures::class.java)

    private fun cacheDir(): Path = Path.of(PathManager.getSystemPath(), "steam-wallpaper", "textures")

    /** Fast path: the cached JPEG for [projectDir], when it is still newer than the package. */
    fun cachedFile(projectDir: Path): Path? {
        val pkg = pkgFile(projectDir) ?: return null
        val target = cachePath(pkg)
        if (!target.isRegularFile()) return null
        val cachedMtime = runCatching { Files.getLastModifiedTime(target).toMillis() }.getOrDefault(0)
        val sourceMtime = runCatching { Files.getLastModifiedTime(pkg).toMillis() }.getOrDefault(0)
        return target.takeIf { cachedMtime >= sourceMtime }
    }

    /** Loads (and caches) the extracted artwork; blocking, call from a background thread. */
    fun load(projectDir: Path): BufferedImage? {
        cachedFile(projectDir)?.let { cached ->
            return runCatching { ImageIO.read(cached.toFile()) }.getOrNull()
        }
        val image = extract(projectDir) ?: return null
        runCatching {
            Files.createDirectories(cacheDir())
            val pkg = pkgFile(projectDir) ?: return@runCatching
            ImageIO.write(toRgb(image), "jpg", cachePath(pkg).toFile())
        }.onFailure { log.warn("Steam Wallpaper: cannot cache scene texture", it) }
        return image
    }

    // ------------------------------------------------------------------ embedded video

    /** Fast path: cached MP4 extracted from a scene package. */
    fun cachedVideo(projectDir: Path): Path? {
        val pkg = pkgFile(projectDir) ?: return null
        val target = videoCachePath(pkg)
        if (!target.isRegularFile()) return null
        val cachedMtime = runCatching { Files.getLastModifiedTime(target).toMillis() }.getOrDefault(0)
        val sourceMtime = runCatching { Files.getLastModifiedTime(pkg).toMillis() }.getOrDefault(0)
        return target.takeIf { cachedMtime >= sourceMtime }
    }

    /** Cheap probe: does this scene package embed an MP4 in any texture? */
    fun hasEmbeddedVideo(projectDir: Path): Boolean {
        val pkg = pkgFile(projectDir) ?: return false
        return runCatching {
            RandomAccessFile(pkg.toFile(), "r").use { file ->
                val packageFile = openPackage(file) ?: return@use false
                packageFile.entries.values.any { entry ->
                    if (!entry.path.endsWith(".tex", ignoreCase = true) || entry.size > MAX_ENTRY_BYTES) {
                        return@any false
                    }
                    file.seek(entry.offset)
                    val head = ByteArray(minOf(204, entry.size))
                    file.readFully(head)
                    findFtypOffset(head) >= 0
                }
            }
        }.getOrDefault(false)
    }

    /**
     * Extracts (and caches) the MP4 video embedded inside a scene package, which is the real
     * dynamic content of many "complex" scene wallpapers. Blocking; call from a background thread.
     */
    fun loadVideo(projectDir: Path): Path? {
        cachedVideo(projectDir)?.let { return it }
        val bytes = extractVideo(projectDir) ?: return null
        return runCatching {
            Files.createDirectories(cacheDir())
            val pkg = pkgFile(projectDir) ?: return null
            val target = videoCachePath(pkg)
            Files.write(target, bytes)
            target
        }.onFailure { log.warn("Steam Wallpaper: cannot cache scene video", it) }.getOrNull()
    }

    private fun extractVideo(projectDir: Path): ByteArray? {
        pkgFile(projectDir)?.let { pkg ->
            runCatching { return extractVideoFromPkg(pkg) }
                .onFailure { log.info("Steam Wallpaper: no embedded video in $pkg: ${it.message}") }
        }
        runCatching { return extractVideoFromLoose(projectDir) }.getOrNull()
        return null
    }

    private fun extractVideoFromPkg(pkg: Path): ByteArray? {
        RandomAccessFile(pkg.toFile(), "r").use { file ->
            val packageFile = openPackage(file) ?: return null
            var best: ByteArray? = null
            var bestScore = Int.MIN_VALUE
            var bestPath: String? = null
            for (entry in packageFile.entries.values) {
                if (!entry.path.endsWith(".tex", ignoreCase = true)) continue
                if (entry.size > MAX_ENTRY_BYTES) continue
                val data = packageFile.bytes(entry.path) ?: continue
                val ftyp = findFtypOffset(data)
                if (ftyp < 0) continue
                val score = videoPathScore(entry.path)
                if (score > bestScore) {
                    bestScore = score
                    best = data.copyOfRange(ftyp, data.size)
                    bestPath = entry.path
                }
            }
            if (best != null) {
                log.info("Steam Wallpaper: scene video '$bestPath' (${best.size} bytes)")
            }
            return best
        }
    }

    private fun extractVideoFromLoose(dir: Path): ByteArray? {
        if (!dir.isDirectory()) return null
        val textures = Files.walk(dir, 4).use { stream ->
            stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".tex", true) }.toList()
        }
        var best: ByteArray? = null
        var bestScore = Int.MIN_VALUE
        for (texture in textures.take(64)) {
            val data = runCatching { Files.readAllBytes(texture) }.getOrNull() ?: continue
            val ftyp = findFtypOffset(data)
            if (ftyp < 0) continue
            val score = videoPathScore(texture.toString())
            if (score > bestScore) {
                bestScore = score
                best = data.copyOfRange(ftyp, data.size)
            }
        }
        return best
    }

    private fun findFtypOffset(bytes: ByteArray): Int {
        val length = bytes.size
        var index = 0
        while (index < 200 && index + 8 <= length) {
            if (bytes[index].toInt() == 0x66 && bytes[index + 1].toInt() == 0x74 &&
                bytes[index + 2].toInt() == 0x79 && bytes[index + 3].toInt() == 0x70
            ) {
                val offset = index - 4
                if (offset in 0 until length) return offset
            }
            index++
        }
        return -1
    }

    private fun videoPathScore(path: String): Int {
        if (isHelperLayer(path)) return -100
        val lower = path.lowercase()
        var score = 0
        if (listOf("day", "main", "background", "wallpaper", "白天").any { lower.contains(it) }) score += 50
        if (listOf("morning", "dusk", "清晨", "黄昏").any { lower.contains(it) }) score += 20
        if (listOf("transition", "mddn", "昼夜变化", "夜晚").any { lower.contains(it) }) score -= 30
        return score
    }

    private fun videoCachePath(pkg: Path): Path {
        val stamp = "$CACHE_VERSION|video|${pkg.toAbsolutePath()}|${Files.size(pkg)}|${Files.getLastModifiedTime(pkg).toMillis()}"
        val digest = MessageDigest.getInstance("SHA-1").digest(stamp.toByteArray())
        val name = digest.take(10).joinToString("") { "%02x".format(it) } + ".mp4"
        return cacheDir().resolve(name)
    }

    private fun extract(projectDir: Path): BufferedImage? {
        pkgFile(projectDir)?.let { pkg ->
            runCatching { return extractFromPkg(pkg) }
                .onFailure { log.info("Steam Wallpaper: cannot read $pkg: ${it.message}") }
        }
        runCatching { return extractFromLooseTextures(projectDir) }
            .onFailure { log.info("Steam Wallpaper: cannot read loose textures in $projectDir: ${it.message}") }
        return null
    }

    private fun pkgFile(projectDir: Path): Path? =
        listOf(projectDir.resolve("scene.pkg"), projectDir.resolve("Scene.pkg"))
            .firstOrNull { it.isRegularFile() }

    private fun cachePath(pkg: Path): Path {
        val stamp = "$CACHE_VERSION|${pkg.toAbsolutePath()}|${Files.size(pkg)}|${Files.getLastModifiedTime(pkg).toMillis()}"
        val digest = MessageDigest.getInstance("SHA-1").digest(stamp.toByteArray())
        val name = digest.take(10).joinToString("") { "%02x".format(it) } + ".jpg"
        return cacheDir().resolve(name)
    }

    private fun toRgb(image: BufferedImage): BufferedImage {
        if (image.type == BufferedImage.TYPE_INT_RGB) return image
        val rgb = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        rgb.createGraphics().apply {
            color = java.awt.Color.BLACK
            fillRect(0, 0, image.width, image.height)
            drawImage(image, 0, 0, null)
            dispose()
        }
        return rgb
    }

    // ------------------------------------------------------------------ PKG

    private data class Entry(
        val path: String,
        var offset: Long,
        val size: Int,
        var compressed: Boolean = false,
        var originalSize: Int = size,
    )

    private class Package(val file: RandomAccessFile, val entries: Map<String, Entry>) {
        fun bytes(path: String): ByteArray? {
            val entry = lookup(path) ?: return null
            if (entry.size > MAX_ENTRY_BYTES) return null
            if (entry.offset + entry.size > file.length()) return null
            file.seek(entry.offset)
            val raw = ByteArray(entry.size)
            file.readFully(raw)
            return if (entry.compressed) runCatching { decompressChain(raw, entry.originalSize) }.getOrNull() else raw
        }

        fun json(path: String): JsonObject? {
            val candidates = listOf(path, "$path.json")
            for (candidate in candidates) {
                val data = bytes(candidate) ?: continue
                return runCatching { JsonParser.parseString(String(data, Charsets.UTF_8)).asJsonObject }.getOrNull()
            }
            return null
        }

        fun lookup(path: String): Entry? {
            entries[path]?.let { return it }
            val lower = path.lowercase()
            return entries.entries.firstOrNull { it.key.lowercase() == lower }?.value
        }
    }

    private fun extractFromPkg(pkg: Path): BufferedImage? {
        RandomAccessFile(pkg.toFile(), "r").use { file ->
            val packageFile = openPackage(file) ?: return null

            // 1. Follow scene.json -> model -> material -> texture.
            val scene = packageFile.json("scene.json")
            if (scene != null) {
                var best: BufferedImage? = null
                var bestScore = -1.0
                var bestPath: String? = null
                val objects = scene.objects()
                for ((order, sceneObject) in objects.withIndex()) {
                    for (texturePath in resolveTextures(packageFile, sceneObject)) {
                        val data = packageFile.bytes(texturePath) ?: continue
                        val image = runCatching { decodeTexture(data) }.getOrNull() ?: continue
                        if (image.width < MIN_LAYER_WIDTH) continue
                        val score = layerScore(image, order)
                        if (score > bestScore) {
                            bestScore = score
                            best = image
                            bestPath = texturePath
                        }
                    }
                    if (bestScore >= GOOD_LAYER_SCORE) break
                }
                if (best != null && bestScore >= MIN_LAYER_SCORE) {
                    log.info("Steam Wallpaper: scene layer '$bestPath' (${best.width}x${best.height}, score ${"%.2f".format(bestScore)})")
                    return best
                }
                log.info("Steam Wallpaper: no background-like scene layer (best score ${"%.2f".format(bestScore)})")
            }

            // 2. Fall back to the biggest texture that is not a helper layer.
            var best: BufferedImage? = null
            var bestArea = 0
            var smallBest: BufferedImage? = null
            var smallArea = 0
            for (entry in packageFile.entries.values) {
                if (!entry.path.endsWith(".tex", ignoreCase = true)) continue
                if (isHelperLayer(entry.path)) continue
                if (entry.size > MAX_ENTRY_BYTES) continue
                val data = packageFile.bytes(entry.path) ?: continue
                val image = runCatching { decodeTexture(data) }.getOrNull() ?: continue
                val area = image.width * image.height
                if (area > smallArea) {
                    smallArea = area
                    smallBest = image
                }
                if (image.width < MIN_LAYER_WIDTH) continue
                if (area > bestArea) {
                    bestArea = area
                    best = image
                }
            }
            val chosen = best ?: smallBest
            if (chosen != null) log.info("Steam Wallpaper: scene fallback texture ${chosen.width}x${chosen.height}")
            return chosen
        }
    }

    private fun JsonObject.objects(): List<JsonObject> {
        val array = get("objects")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { it.takeIf { element -> element.isJsonObject }?.asJsonObject }
    }

    /**
     * Scores a layer by how much it looks like the full-screen background: 16:9-ish aspect,
     * high resolution, lots of opaque pixels, earlier objects preferred.
     * Returns -1 when the layer cannot be a background (portrait sprite, mask, small icon...).
     */
    private fun layerScore(image: BufferedImage, order: Int): Double {
        val aspect = image.width.toDouble() / image.height.coerceAtLeast(1)
        val aspectScore = Math.exp(-Math.abs(Math.log(aspect / 1.7778)))
        if (aspectScore < 0.85) return -1.0
        if (image.width < MIN_BACKGROUND_WIDTH) return -1.0
        val opaque = opaqueRatio(image)
        if (opaque < 0.85) return -1.0
        val resolution = (minOf(1.0, image.width / 1920.0) + minOf(1.0, image.height / 1080.0)) / 2
        return aspectScore * 2.0 + resolution * 1.5 + opaque * 1.5 - order * 0.05
    }

    private fun opaqueRatio(image: BufferedImage): Double {
        if (!image.colorModel.hasAlpha()) return 1.0
        var total = 0
        var opaque = 0
        val stepX = (image.width / 24).coerceAtLeast(1)
        val stepY = (image.height / 24).coerceAtLeast(1)
        var y = 0
        while (y < image.height) {
            var x = 0
            while (x < image.width) {
                val alpha = (image.getRGB(x, y) ushr 24) and 0xFF
                if (alpha >= 200) opaque++
                total++
                x += stepX
            }
            y += stepY
        }
        return if (total == 0) 0.0 else opaque.toDouble() / total
    }

    /** Resolves the texture paths referenced by one scene object, most likely background first. */
    private fun resolveTextures(pkg: Package, sceneObject: JsonObject): List<String> {
        val result = LinkedHashSet<String>()
        val helpers = LinkedHashSet<String>()

        fun add(reference: String) {
            val path = textureEntryPath(pkg, reference) ?: return
            if (isHelperLayer(path)) helpers.add(path) else result.add(path)
        }

        val image = sceneObject.string("image")
        if (image != null) {
            val model = pkg.json(image)
            val materialRef = model?.string("material")
            val material = if (materialRef != null) pkg.json(materialRef) else null
            material?.passes()?.forEach { pass ->
                pass.textures().forEach { reference -> add(reference) }
            }
            model?.passes()?.forEach { pass ->
                pass.textures().forEach { reference -> add(reference) }
            }
        }

        val name = sceneObject.string("name")
        if (name != null) add("materials/$name")
        return (result + helpers).toList()
    }

    private fun JsonObject.passes(): List<JsonObject> {
        val array = get("passes")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { it.takeIf { element -> element.isJsonObject }?.asJsonObject }
    }

    private fun JsonObject.textures(): List<String> {
        val array: JsonArray = get("textures")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        }
    }

    private fun textureEntryPath(pkg: Package, reference: String): String? {
        val clean = reference.removePrefix("/").replace('\\', '/')
        val candidates = listOf(clean, "$clean.tex")
        return candidates.firstOrNull { pkg.lookup(it) != null && it.endsWith(".tex", true) }
            ?: candidates.firstOrNull { pkg.lookup(it) != null }
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun isHelperLayer(path: String): Boolean {
        val lower = path.lowercase()
        return lower.contains("mask") || lower.contains("normal") || lower.contains("noise") ||
                lower.contains("flow") || lower.contains("lut") || lower.contains("distort") ||
                lower.contains("effect") || lower.contains("particle")
    }

    private fun openPackage(file: RandomAccessFile): Package? {
        val length = file.length()
        var headSize = minOf(length, 64L * 1024).toInt()
        while (true) {
            val head = ByteArray(headSize)
            file.seek(0)
            file.readFully(head)
            val parsed = runCatching { parseIndex(head, file, length) }.getOrNull()
            if (parsed != null) return parsed
            if (headSize >= length) return null
            headSize = minOf(length, headSize * 16L).toInt()
        }
    }

    private fun parseIndex(head: ByteArray, file: RandomAccessFile, fileLength: Long): Package {
        val buffer = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val magic = readSizedString(buffer, 32)
        require(magic.startsWith("PKGV")) { "bad magic $magic" }
        val count = buffer.int
        require(count in 0..MAX_ENTRIES) { "bad entry count $count" }
        val entries = HashMap<String, Entry>(count * 2)
        repeat(count) {
            val path = readSizedString(buffer, 4096)
            val offset = buffer.int.toLong() and 0xFFFFFFFFL
            val size = buffer.int
            require(size >= 0) { "bad entry size" }
            entries[path] = Entry(path, offset, size)
        }
        val dataStart = buffer.position().toLong()
        entries.values.forEach { entry ->
            entry.offset = dataStart + entry.offset
            val chain = detectChain(file, entry)
            entry.compressed = chain.compressed
            entry.originalSize = chain.original
        }
        return Package(file, entries)
    }

    private data class ChainInfo(val original: Int, val compressed: Boolean)

    private fun detectChain(file: RandomAccessFile, entry: Entry): ChainInfo {
        if (entry.size < 8) return ChainInfo(entry.size, false)
        file.seek(entry.offset)
        val head = ByteArray(minOf(8, entry.size))
        file.readFully(head)
        val buffer = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val low = buffer.int.toLong() and 0xFFFFFFFFL
        val high = buffer.int.toLong() and 0xFFFFFFFFL
        val originalSize = high * 0x100000000L + low
        if (originalSize <= entry.size || originalSize > MAX_ENTRY_BYTES) return ChainInfo(entry.size, false)
        var pos = 8L
        var total = 0L
        while (total < originalSize) {
            if (pos + 8 > entry.size) return ChainInfo(entry.size, false)
            file.seek(entry.offset + pos)
            val header = ByteArray(8)
            file.readFully(header)
            val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val uncompressed = hb.int
            val compressed = hb.int
            if (uncompressed <= 0 || compressed <= 0 || pos + 8 + compressed > entry.size) {
                return ChainInfo(entry.size, false)
            }
            total += uncompressed
            pos += 8 + compressed
        }
        return if (total == originalSize && pos == entry.size.toLong()) {
            ChainInfo(originalSize.toInt(), true)
        } else {
            ChainInfo(entry.size, false)
        }
    }

    private fun decompressChain(compressed: ByteArray, originalSize: Int): ByteArray {
        val buffer = ByteBuffer.wrap(compressed).order(ByteOrder.LITTLE_ENDIAN)
        require(buffer.long == originalSize.toLong()) { "size mismatch" }
        val output = ByteArray(originalSize)
        var written = 0
        while (written < originalSize) {
            val uncompressed = buffer.int
            val compressedLength = buffer.int
            require(uncompressed > 0 && compressedLength > 0 && written + uncompressed <= originalSize) { "corrupt chain" }
            val block = ByteArray(compressedLength)
            buffer.get(block)
            lz4Decompress(block, uncompressed, output, written)
            written += uncompressed
        }
        return output
    }

    private fun lz4Decompress(src: ByteArray, dstSize: Int, dst: ByteArray, dstOffset: Int) {
        var ip = 0
        var op = 0
        while (ip < src.size) {
            val token = src[ip++].toInt() and 0xFF
            var literalLength = token ushr 4
            if (literalLength == 15) {
                var s: Int
                do {
                    s = src[ip++].toInt() and 0xFF
                    literalLength += s
                } while (s == 255)
            }
            require(ip + literalLength <= src.size && op + literalLength <= dstSize) { "lz4 literal out of bounds" }
            System.arraycopy(src, ip, dst, dstOffset + op, literalLength)
            ip += literalLength
            op += literalLength
            if (ip >= src.size) break
            require(ip + 2 <= src.size) { "lz4 truncated offset" }
            val offset = (src[ip].toInt() and 0xFF) or ((src[ip + 1].toInt() and 0xFF) shl 8)
            ip += 2
            require(offset in 1..op) { "lz4 bad offset" }
            var matchLength = token and 0x0F
            if (matchLength == 15) {
                var s: Int
                do {
                    s = src[ip++].toInt() and 0xFF
                    matchLength += s
                } while (s == 255)
            }
            matchLength += 4
            require(op + matchLength <= dstSize) { "lz4 match out of bounds" }
            for (index in 0 until matchLength) {
                dst[dstOffset + op] = dst[dstOffset + op - offset]
                op++
            }
        }
        require(op == dstSize) { "lz4 size mismatch" }
    }

    // ------------------------------------------------------------------ TEX

    private fun decodeTexture(bytes: ByteArray): BufferedImage? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (readNulString(buffer, 9) != "TEXV0005") return null
        if (readNulString(buffer, 9) != "TEXI0001") return null

        val format = buffer.int
        buffer.int // flags
        buffer.int // textureWidth (padded)
        buffer.int // textureHeight (padded)
        val width = buffer.int
        val height = buffer.int
        buffer.int // unknown
        if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION) return null

        val containerMagic = readNulString(buffer, 9)
        var version = containerMagic.removePrefix("TEXB").toIntOrNull() ?: return null
        val imageCount = buffer.int
        if (imageCount <= 0) return null
        var freeImageFormat = -1
        if (version >= 3) {
            freeImageFormat = buffer.int
        }
        if (version >= 4) {
            buffer.int // isVideoMp4 flag, only meaningful together with freeImageFormat
            // TEXB0004 only keeps the extra mipmap header for embedded MP4s; everything else
            // uses the TEXB0003 layout.
            if (freeImageFormat == FIF_MP4) {
                return null // embedded video, not a still texture
            }
            version = 3
        }

        var best: BufferedImage? = null
        var bestArea = 0
        repeat(imageCount) {
            val mipmapCount = buffer.int
            if (mipmapCount <= 0) return@repeat
            repeat(mipmapCount) {
                if (version >= 4) {
                    buffer.int
                    buffer.int
                    readNulString(buffer, 1 shl 20)
                    buffer.int
                }
                val mipWidth = buffer.int
                val mipHeight = buffer.int
                var compression = 0
                var uncompressedSize = 0
                if (version >= 2) {
                    compression = buffer.int
                    uncompressedSize = buffer.int
                }
                val compressedSize = buffer.int
                if (compression == 0) uncompressedSize = compressedSize
                if (compressedSize < 0 || uncompressedSize < 0 ||
                    compressedSize > buffer.remaining() || uncompressedSize > MAX_TEXTURE_BYTES
                ) {
                    throw IllegalStateException("bad mipmap sizes")
                }
                val data = ByteArray(compressedSize)
                buffer.get(data)
                val raw = if (compression == 1) {
                    val out = ByteArray(uncompressedSize)
                    lz4Decompress(data, uncompressedSize, out, 0)
                    out
                } else {
                    data
                }
                if (mipWidth <= 0 || mipHeight <= 0) return@repeat
                // Some materials store a ready-made JPEG/PNG in the mipmap instead of raw pixels.
                val image = if (freeImageFormat == FIF_JPEG || freeImageFormat == FIF_PNG) {
                    runCatching { ImageIO.read(java.io.ByteArrayInputStream(raw)) }.getOrNull()
                        ?: decodePixels(raw, format, mipWidth, mipHeight)
                } else {
                    decodePixels(raw, format, mipWidth, mipHeight)
                } ?: return@repeat
                val area = image.width * image.height
                if (area > bestArea) {
                    bestArea = area
                    best = image
                }
            }
        }
        val image = best ?: return null
        val cropWidth = minOf(width, image.width)
        val cropHeight = minOf(height, image.height)
        return if (cropWidth == image.width && cropHeight == image.height) image
        else image.getSubimage(0, 0, cropWidth, cropHeight)
    }

    private fun decodePixels(data: ByteArray, format: Int, width: Int, height: Int): BufferedImage? = when (format) {
        FORMAT_ARGB8888 -> decodeArgb(data, width, height)
        FORMAT_RGB888 -> decodeRgb(data, width, height)
        FORMAT_RGB565 -> decodeRgb565(data, width, height)
        FORMAT_DXT1 -> decodeDxt(data, width, height, DxtMode.DXT1)
        FORMAT_DXT3 -> decodeDxt(data, width, height, DxtMode.DXT3)
        FORMAT_DXT5 -> decodeDxt(data, width, height, DxtMode.DXT5)
        else -> null
    }

    private fun decodeArgb(data: ByteArray, width: Int, height: Int): BufferedImage? {
        if (data.size < width * height * 4) return null
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val pixels = IntArray(width * height)
        var index = 0
        for (pixel in 0 until width * height) {
            val b = data[index].toInt() and 0xFF
            val g = data[index + 1].toInt() and 0xFF
            val r = data[index + 2].toInt() and 0xFF
            val a = data[index + 3].toInt() and 0xFF
            pixels[pixel] = (a shl 24) or (r shl 16) or (g shl 8) or b
            index += 4
        }
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image
    }

    private fun decodeRgb(data: ByteArray, width: Int, height: Int): BufferedImage? {
        if (data.size < width * height * 3) return null
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val pixels = IntArray(width * height)
        var index = 0
        for (pixel in 0 until width * height) {
            val b = data[index].toInt() and 0xFF
            val g = data[index + 1].toInt() and 0xFF
            val r = data[index + 2].toInt() and 0xFF
            pixels[pixel] = (r shl 16) or (g shl 8) or b
            index += 3
        }
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image
    }

    private fun decodeRgb565(data: ByteArray, width: Int, height: Int): BufferedImage? {
        if (data.size < width * height * 2) return null
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val pixels = IntArray(width * height)
        var index = 0
        for (pixel in 0 until width * height) {
            val value = (data[index].toInt() and 0xFF) or ((data[index + 1].toInt() and 0xFF) shl 8)
            val r = ((value shr 11) and 0x1F) shl 3
            val g = ((value shr 5) and 0x3F) shl 2
            val b = (value and 0x1F) shl 3
            pixels[pixel] = (r shl 16) or (g shl 8) or b
            index += 2
        }
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image
    }

    private enum class DxtMode { DXT1, DXT3, DXT5 }

    private fun decodeDxt(data: ByteArray, width: Int, height: Int, mode: DxtMode): BufferedImage? {
        val blockBytes = if (mode == DxtMode.DXT1) 8 else 16
        val blocksX = (width + 3) / 4
        val blocksY = (height + 3) / 4
        if (data.size < blocksX * blocksY * blockBytes) return null
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val pixels = IntArray(width * height)
        var offset = 0
        val colors = IntArray(4)
        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                val colorOffset = if (mode == DxtMode.DXT1) offset else offset + 8
                val c0 = (data[colorOffset].toInt() and 0xFF) or ((data[colorOffset + 1].toInt() and 0xFF) shl 8)
                val c1 = (data[colorOffset + 2].toInt() and 0xFF) or ((data[colorOffset + 3].toInt() and 0xFF) shl 8)
                val bits = (data[colorOffset + 4].toInt() and 0xFF) or
                        ((data[colorOffset + 5].toInt() and 0xFF) shl 8) or
                        ((data[colorOffset + 6].toInt() and 0xFF) shl 16) or
                        ((data[colorOffset + 7].toInt() and 0xFF) shl 24)
                val r0 = ((c0 shr 11) and 0x1F) shl 3
                val g0 = ((c0 shr 5) and 0x3F) shl 2
                val b0 = (c0 and 0x1F) shl 3
                val r1 = ((c1 shr 11) and 0x1F) shl 3
                val g1 = ((c1 shr 5) and 0x3F) shl 2
                val b1 = (c1 and 0x1F) shl 3
                colors[0] = (0xFF shl 24) or (r0 shl 16) or (g0 shl 8) or b0
                colors[1] = (0xFF shl 24) or (r1 shl 16) or (g1 shl 8) or b1
                if (c0 > c1 || mode != DxtMode.DXT1) {
                    colors[2] = (0xFF shl 24) or (((r0 + r1) / 2) shl 16) or (((g0 + g1) / 2) shl 8) or ((b0 + b1) / 2)
                    colors[3] = (0xFF shl 24) or (((r0 + 2 * r1) / 3) shl 16) or
                            (((g0 + 2 * g1) / 3) shl 8) or ((b0 + 2 * b1) / 3)
                } else {
                    colors[2] = (0xFF shl 24) or (((r0 + r1) / 2) shl 16) or (((g0 + g1) / 2) shl 8) or ((b0 + b1) / 2)
                    colors[3] = 0
                }
                val alpha = IntArray(16) { 255 }
                when (mode) {
                    DxtMode.DXT3 -> for (pixel in 0 until 16) {
                        val nibble = (data[offset + pixel / 2].toInt() shr ((pixel % 2) * 4)) and 0x0F
                        alpha[pixel] = nibble * 17
                    }
                    DxtMode.DXT5 -> {
                        val a0 = data[offset].toInt() and 0xFF
                        val a1 = data[offset + 1].toInt() and 0xFF
                        val table = IntArray(8)
                        table[0] = a0
                        table[1] = a1
                        if (a0 > a1) {
                            for (index in 0 until 6) table[index + 2] = ((6 - index) * a0 + (index + 1) * a1) / 7
                        } else {
                            for (index in 0 until 4) table[index + 2] = ((4 - index) * a0 + (index + 1) * a1) / 5
                            table[6] = 0
                            table[7] = 255
                        }
                        var alphaBits = 0L
                        for (index in 0 until 6) alphaBits = alphaBits or ((data[offset + 2 + index].toLong() and 0xFF) shl (8 * index))
                        for (pixel in 0 until 16) {
                            alpha[pixel] = table[((alphaBits shr (3 * pixel)) and 0x7).toInt()]
                        }
                    }
                    else -> Unit
                }
                for (pixel in 0 until 16) {
                    val px = bx * 4 + (pixel % 4)
                    val py = by * 4 + (pixel / 4)
                    if (px >= width || py >= height) continue
                    val color = colors[(bits shr (2 * pixel)) and 0x3]
                    val a = alpha[pixel]
                    pixels[py * width + px] = (a shl 24) or (color and 0x00FFFFFF)
                }
                offset += blockBytes
            }
        }
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image
    }

    // ------------------------------------------------------------------ loose projects

    private fun extractFromLooseTextures(dir: Path): BufferedImage? {
        if (!dir.isDirectory()) return null
        val textures = Files.walk(dir, 4).use { stream ->
            stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".tex", true) }
                .filter { !isHelperLayer(it.toString()) }
                .toList()
        }
        var best: BufferedImage? = null
        var bestArea = 0
        for (texture in textures.take(64)) {
            val bytes = runCatching { Files.readAllBytes(texture) }.getOrNull() ?: continue
            val image = runCatching { decodeTexture(bytes) }.getOrNull() ?: continue
            val area = image.width * image.height
            if (area > bestArea) {
                bestArea = area
                best = image
            }
        }
        return best
    }

    // ------------------------------------------------------------------ helpers

    private fun readSizedString(buffer: ByteBuffer, max: Int): String {
        val length = buffer.int
        require(length in 0..max && length <= buffer.remaining()) { "bad string length $length" }
        val bytes = ByteArray(length)
        buffer.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun readNulString(buffer: ByteBuffer, max: Int): String {
        val start = buffer.position()
        val limit = minOf(buffer.limit(), start + max)
        var end = start
        while (end < limit && buffer.get(end).toInt() != 0) end++
        require(end < limit) { "unterminated string" }
        val bytes = ByteArray(end - start)
        buffer.get(bytes)
        buffer.get()
        return String(bytes, Charsets.UTF_8)
    }

    private const val MAX_ENTRY_BYTES = 512 * 1024 * 1024
    private const val MAX_TEXTURE_BYTES = 256 * 1024 * 1024
    private const val MAX_ENTRIES = 1 shl 20
    private const val MAX_DIMENSION = 8192
    private const val MIN_LAYER_WIDTH = 320
    private const val MIN_BACKGROUND_WIDTH = 1280
    private const val GOOD_LAYER_SCORE = 4.2
    private const val MIN_LAYER_SCORE = 2.2
    private const val CACHE_VERSION = 3

    private const val FORMAT_ARGB8888 = 0
    private const val FORMAT_RGB888 = 1
    private const val FORMAT_RGB565 = 2
    private const val FORMAT_DXT5 = 4
    private const val FORMAT_DXT3 = 6
    private const val FORMAT_DXT1 = 7

    private const val FIF_JPEG = 2
    private const val FIF_PNG = 13
    private const val FIF_MP4 = 35 // same value as FIF_WEBP in Wallpaper Engine's enum
}
