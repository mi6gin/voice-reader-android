package ru.voicereader.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Environment
import android.os.ParcelFileDescriptor
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import ru.voicereader.app.model.DiscoveredBook
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

object BookScanner {

    private val SKIP_DIRS = setOf(
        "android", "dcim", "pictures", "movies", "music",
        "ringtones", "alarms", "notifications", "recordings",
        "podcasts", "miui", "thumbnails", "cache"
    )

    data class QuickMeta(
        val title: String,
        val author: String,
        val coverBytes: ByteArray?
    )

    fun scanDeviceBooks(
        context: Context,
        onProgress: (foundCount: Int, books: List<DiscoveredBook>) -> Unit = { _, _ -> }
    ): List<DiscoveredBook> {
        val root = Environment.getExternalStorageDirectory() ?: return emptyList()
        if (!root.exists() || !root.canRead()) return emptyList()

        val rawFiles = mutableListOf<File>()
        collectBookFiles(root, depth = 0, out = rawFiles)

        // Сначала показываем самые свежие скачанные книги
        rawFiles.sortByDescending { it.lastModified() }

        val coversDir = File(context.cacheDir, "scan_covers").apply { mkdirs() }
        val result = mutableListOf<DiscoveredBook>()

        for ((idx, file) in rawFiles.withIndex()) {
            val discovered = inspectBookFile(file, coversDir)
            result.add(discovered)
            if (idx < 8 || (idx + 1) % 6 == 0 || idx == rawFiles.lastIndex) {
                onProgress(result.size, result.toList())
            }
        }
        return result
    }

    private fun collectBookFiles(dir: File, depth: Int, out: MutableList<File>) {
        if (depth > 8) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            val name = child.name
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                val lower = name.lowercase()
                if (depth == 0 && lower in SKIP_DIRS) continue
                if (lower == "android" || lower == "cache" || lower == "thumbnails") continue
                collectBookFiles(child, depth + 1, out)
            } else if (child.isFile && child.length() >= 100L) {
                if (isSupportedBookName(name)) {
                    out.add(child)
                }
            }
        }
    }

    fun isSupportedBookName(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.endsWith(".fb2") ||
            lower.endsWith(".fb2.zip") ||
            lower.endsWith(".epub") ||
            lower.endsWith(".pdf") ||
            lower.endsWith(".docx") ||
            lower.endsWith(".txt")
    }

    fun formatForName(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".fb2.zip") || lower.endsWith(".fb2") -> "FB2"
            lower.endsWith(".epub") -> "EPUB"
            lower.endsWith(".pdf") -> "PDF"
            lower.endsWith(".docx") -> "DOCX"
            else -> "TXT"
        }
    }

    private fun inspectBookFile(file: File, coversDir: File): DiscoveredBook {
        val fileName = file.name
        val format = formatForName(fileName)
        val fallbackTitle = fileName
            .removeSuffix(".fb2.zip")
            .substringBeforeLast('.')
            .ifBlank { fileName }

        val cacheKey = sha1("${file.absolutePath}|${file.length()}|${file.lastModified()}")
        val cachedCover = File(coversDir, "$cacheKey.jpg")
        val noCoverMarker = File(coversDir, "$cacheKey.none")

        val meta = runCatching {
            when (format) {
                "EPUB" -> extractEpubMeta(file, fallbackTitle, needCover = !cachedCover.exists() && !noCoverMarker.exists())
                "FB2" -> extractFb2Meta(file, fallbackTitle, needCover = !cachedCover.exists() && !noCoverMarker.exists())
                "PDF" -> extractPdfMeta(file, fallbackTitle, needCover = !cachedCover.exists() && !noCoverMarker.exists())
                "DOCX" -> extractDocxMeta(file, fallbackTitle, needCover = !cachedCover.exists() && !noCoverMarker.exists())
                else -> QuickMeta(fallbackTitle, "", null)
            }
        }.getOrElse { QuickMeta(fallbackTitle, "", null) }

        val coverPath = when {
            cachedCover.exists() && cachedCover.length() > 0L -> cachedCover.absolutePath
            meta.coverBytes != null && meta.coverBytes.isNotEmpty() -> {
                if (saveScaledCover(meta.coverBytes, cachedCover)) {
                    cachedCover.absolutePath
                } else {
                    runCatching { noCoverMarker.createNewFile() }
                    null
                }
            }
            else -> {
                if (format != "TXT" && !noCoverMarker.exists()) {
                    runCatching { noCoverMarker.createNewFile() }
                }
                null
            }
        }

        return DiscoveredBook(
            filePath = file.absolutePath,
            fileName = fileName,
            title = meta.title.ifBlank { fallbackTitle },
            author = meta.author,
            format = format,
            fileSizeBytes = file.length(),
            lastModified = file.lastModified(),
            coverPath = coverPath
        )
    }

    fun extractCoverBytesFromBytes(bytes: ByteArray, fileName: String): ByteArray? {
        val lower = fileName.lowercase()
        return runCatching {
            when {
                lower.endsWith(".epub") -> extractEpubCoverFromBytes(bytes)
                lower.endsWith(".fb2.zip") -> {
                    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory && entry.name.lowercase().endsWith(".fb2")) {
                                return@runCatching extractFb2MetaFromBytes(zis.readBytes(), "", needCover = true).coverBytes
                            }
                            entry = zis.nextEntry
                        }
                    }
                    null
                }
                lower.endsWith(".fb2") -> extractFb2MetaFromBytes(bytes, "", needCover = true).coverBytes
                lower.endsWith(".docx") -> extractDocxCoverFromBytes(bytes)
                else -> null
            }
        }.getOrNull()
    }

    fun extractPdfCoverFromFile(file: File): ByteArray? {
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return null
                    renderer.openPage(0).use { page ->
                        val targetW = 240
                        val targetH = ((page.height.toFloat() / page.width.coerceAtLeast(1)) * targetW)
                            .toInt().coerceIn(200, 400)
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bmp).drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                            baos.toByteArray()
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        }.getOrNull()
    }

    private fun extractEpubMeta(file: File, fallbackTitle: String, needCover: Boolean): QuickMeta {
        ZipFile(file).use { zip ->
            val containerEntry = zip.getEntry("META-INF/container.xml") ?: return QuickMeta(fallbackTitle, "", null)
            val containerXml = zip.getInputStream(containerEntry).use { String(it.readBytes(), Charsets.UTF_8) }
            val rawOpf = Jsoup.parse(containerXml, "", Parser.xmlParser())
                .selectFirst("rootfile")?.attr("full-path") ?: return QuickMeta(fallbackTitle, "", null)
            val opfPath = BookParser.resolveZipPath("", rawOpf)
            val opfEntry = zip.getEntry(opfPath) ?: return QuickMeta(fallbackTitle, "", null)
            val opfDir = opfPath.substringBeforeLast('/', "")
            val opfXml = zip.getInputStream(opfEntry).use { String(it.readBytes(), Charsets.UTF_8) }
            val opfDoc = Jsoup.parse(opfXml, "", Parser.xmlParser())

            val title = opfDoc.selectFirst("dc|title, title")?.text()?.trim().orEmpty().ifBlank { fallbackTitle }
            val author = opfDoc.selectFirst("dc|creator, creator")?.text()?.trim().orEmpty()

            var coverBytes: ByteArray? = null
            if (needCover) {
                val coverHref = findEpubCoverHref(opfDoc)
                if (coverHref != null) {
                    val coverPath = BookParser.resolveZipPath(opfDir, coverHref)
                    val coverEntry = zip.getEntry(coverPath)
                    if (coverEntry != null && coverEntry.size in 1..(12 * 1024 * 1024)) {
                        coverBytes = zip.getInputStream(coverEntry).use { it.readBytes() }
                    }
                }
            }
            return QuickMeta(title, author, coverBytes)
        }
    }

    private fun extractEpubCoverFromBytes(bytes: ByteArray): ByteArray? {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries[BookParser.resolveZipPath("", entry.name)] = zis.readBytes()
                }
                entry = zis.nextEntry
            }
        }
        val containerXml = entries["META-INF/container.xml"]?.let { String(it, Charsets.UTF_8) } ?: return null
        val rawOpf = Jsoup.parse(containerXml, "", Parser.xmlParser())
            .selectFirst("rootfile")?.attr("full-path") ?: return null
        val opfPath = BookParser.resolveZipPath("", rawOpf)
        val opfBytes = entries[opfPath] ?: return null
        val opfDir = opfPath.substringBeforeLast('/', "")
        val opfDoc = Jsoup.parse(String(opfBytes, Charsets.UTF_8), "", Parser.xmlParser())
        val coverHref = findEpubCoverHref(opfDoc) ?: return null
        val coverPath = BookParser.resolveZipPath(opfDir, coverHref)
        return entries[coverPath]
            ?: entries.entries.firstOrNull { it.key.equals(coverPath, ignoreCase = true) }?.value
    }

    private fun findEpubCoverHref(opfDoc: org.jsoup.nodes.Document): String? {
        val items = opfDoc.select("manifest > item")
        // 1. EPUB 3: properties="cover-image"
        items.firstOrNull { item ->
            item.attr("properties").split(' ').any { it.equals("cover-image", ignoreCase = true) }
        }?.attr("href")?.takeIf { it.isNotBlank() }?.let { return it }

        // 2. EPUB 2: <meta name="cover" content="cover-id"/>
        val metaCoverId = opfDoc.select("metadata > meta")
            .firstOrNull { it.attr("name").equals("cover", ignoreCase = true) }
            ?.attr("content")?.trim()
        if (!metaCoverId.isNullOrBlank()) {
            items.firstOrNull { it.attr("id") == metaCoverId }
                ?.takeIf { it.attr("media-type").startsWith("image/", ignoreCase = true) }
                ?.attr("href")?.takeIf { it.isNotBlank() }?.let { return it }
        }

        // 3. Fallback: любой image item с "cover" в id или href
        items.firstOrNull { item ->
            item.attr("media-type").startsWith("image/", ignoreCase = true) &&
                (item.attr("id").contains("cover", ignoreCase = true) ||
                    item.attr("href").contains("cover", ignoreCase = true))
        }?.attr("href")?.takeIf { it.isNotBlank() }?.let { return it }

        return null
    }

    private fun extractFb2Meta(file: File, fallbackTitle: String, needCover: Boolean): QuickMeta {
        val fb2Bytes = if (file.name.lowercase().endsWith(".fb2.zip")) {
            ZipFile(file).use { zip ->
                val entry = zip.entries().asSequence().firstOrNull {
                    !it.isDirectory && it.name.lowercase().endsWith(".fb2")
                } ?: return QuickMeta(fallbackTitle, "", null)
                zip.getInputStream(entry).use { it.readBytes() }
            }
        } else {
            file.readBytes()
        }
        return extractFb2MetaFromBytes(fb2Bytes, fallbackTitle, needCover)
    }

    internal fun extractFb2MetaFromBytes(bytes: ByteArray, fallbackTitle: String, needCover: Boolean): QuickMeta {
        val head = String(bytes.copyOf(minOf(bytes.size, 256)), Charsets.ISO_8859_1)
        val encMatch = Regex("""encoding=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(head)
        val charset = encMatch?.groupValues?.getOrNull(1)?.let {
            runCatching { Charset.forName(it) }.getOrNull()
        } ?: Charsets.UTF_8

        // Для быстроты парсим заголовок только из начала файла (<description>), а обложку ищем по id
        val headerSliceLen = minOf(bytes.size, 64 * 1024)
        val descSlice = String(bytes, 0, headerSliceLen, charset)
        val title = Regex("""<book-title[^>]*>(.*?)</book-title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(descSlice)?.groupValues?.getOrNull(1)?.let { stripTags(it) }.orEmpty().ifBlank { fallbackTitle }
        val firstName = Regex("""<first-name[^>]*>(.*?)</first-name>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(descSlice)?.groupValues?.getOrNull(1)?.let { stripTags(it) }.orEmpty()
        val lastName = Regex("""<last-name[^>]*>(.*?)</last-name>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(descSlice)?.groupValues?.getOrNull(1)?.let { stripTags(it) }.orEmpty()
        val author = listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" ")

        var coverBytes: ByteArray? = null
        if (needCover) {
            val coverBlock = Regex("""<coverpage[^>]*>(.*?)</coverpage>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(descSlice)?.groupValues?.getOrNull(1)
            val coverId = coverBlock?.let {
                Regex("""href=["']#([^"']+)["']""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.getOrNull(1)
            }
            if (!coverId.isNullOrBlank()) {
                // Ищем <binary id="coverId"...>base64</binary> по всему файлу (в ASCII/ISO-8859-1 — без копирования в UTF-8!)
                val ascii = String(bytes, Charsets.ISO_8859_1)
                val escapedId = Regex.escape(coverId)
                val binRegex = Regex(
                    """<binary[^>]*\bid=["']$escapedId["'][^>]*>(.*?)</binary>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                )
                val b64 = binRegex.find(ascii)?.groupValues?.getOrNull(1)
                if (!b64.isNullOrBlank()) {
                    coverBytes = runCatching { Base64.getMimeDecoder().decode(b64.trim()) }.getOrNull()
                }
            }
        }
        return QuickMeta(title, author, coverBytes)
    }

    private fun extractPdfMeta(file: File, fallbackTitle: String, needCover: Boolean): QuickMeta {
        val cover = if (needCover) extractPdfCoverFromFile(file) else null
        return QuickMeta(fallbackTitle, "", cover)
    }

    private fun extractDocxMeta(file: File, fallbackTitle: String, needCover: Boolean): QuickMeta {
        var coverBytes: ByteArray? = null
        if (needCover) {
            ZipFile(file).use { zip ->
                val img = zip.entries().asSequence().firstOrNull { e ->
                    !e.isDirectory && e.name.startsWith("word/media/", ignoreCase = true) &&
                        (e.name.endsWith(".jpg", true) || e.name.endsWith(".jpeg", true) || e.name.endsWith(".png", true))
                }
                if (img != null && img.size in 1..(8 * 1024 * 1024)) {
                    coverBytes = zip.getInputStream(img).use { it.readBytes() }
                }
            }
        }
        return QuickMeta(fallbackTitle, "", coverBytes)
    }

    private fun extractDocxCoverFromBytes(bytes: ByteArray): ByteArray? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.startsWith("word/media/", ignoreCase = true) &&
                    (entry.name.endsWith(".jpg", true) || entry.name.endsWith(".jpeg", true) || entry.name.endsWith(".png", true))
                ) {
                    return zis.readBytes()
                }
                entry = zis.nextEntry
            }
        }
        return null
    }

    fun saveScaledCover(rawImageBytes: ByteArray, destFile: File, maxWidth: Int = 260): Boolean {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawImageBytes, 0, rawImageBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= maxWidth) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bmp = BitmapFactory.decodeByteArray(rawImageBytes, 0, rawImageBytes.size, decodeOpts)
                ?: return false
            try {
                destFile.parentFile?.mkdirs()
                FileOutputStream(destFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, fos)
                }
                destFile.exists() && destFile.length() > 0L
            } finally {
                bmp.recycle()
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun stripTags(s: String): String =
        s.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    private fun sha1(input: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
