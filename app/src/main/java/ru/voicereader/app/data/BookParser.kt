package ru.voicereader.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import ru.voicereader.app.model.ChapterMarker
import ru.voicereader.app.model.ParsedBook
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

object BookParser {

    @Volatile
    private var pdfBoxInitialized = false

    private val BLOCK_SELECTOR = "h1, h2, h3, h4, p, blockquote, li"
    private val TXT_CHAPTER_REGEX = Regex("^(глава|часть|раздел|пролог|эпилог|chapter|part)\\b.*", RegexOption.IGNORE_CASE)

    fun parseFromUri(context: Context, uri: Uri): ParsedBook {
        val fileName = getDisplayName(context, uri) ?: "Книга"
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Не удалось прочитать выбранный файл")
        return parseBytes(rawBytes, fileName, context)
    }

    fun parseBytes(rawBytes: ByteArray, fileName: String, context: Context? = null): ParsedBook {
        val lower = fileName.lowercase()
        val baseName = fileName
            .removeSuffix(".fb2.zip")
            .substringBeforeLast('.')
            .ifBlank { "Без названия" }

        return when {
            lower.endsWith(".fb2.zip") -> parseFb2Zip(rawBytes, baseName)
            lower.endsWith(".fb2") -> parseFb2(rawBytes, baseName)
            lower.endsWith(".epub") -> parseEpub(rawBytes, baseName)
            lower.endsWith(".docx") -> parseDocx(rawBytes, baseName)
            lower.endsWith(".pdf") -> parsePdf(context, rawBytes, baseName)
            lower.endsWith(".txt") -> parseTxt(rawBytes, baseName)
            else -> detectAndParse(context, rawBytes, baseName)
        }
    }

    private fun detectAndParse(context: Context?, bytes: ByteArray, fallbackTitle: String): ParsedBook {
        if (bytes.size >= 4 && bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte()
        ) {
            return parsePdf(context, bytes, fallbackTitle)
        }
        if (bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            val entries = readZipEntryNames(bytes)
            return when {
                entries.any { it.equals("META-INF/container.xml", ignoreCase = true) } ->
                    parseEpub(bytes, fallbackTitle)
                entries.any { it.equals("word/document.xml", ignoreCase = true) } ->
                    parseDocx(bytes, fallbackTitle)
                entries.any { it.lowercase().endsWith(".fb2") } ->
                    parseFb2Zip(bytes, fallbackTitle)
                else -> parseTxt(bytes, fallbackTitle)
            }
        }
        val header = String(bytes.copyOf(minOf(bytes.size, 512)), Charsets.ISO_8859_1)
        if (header.contains("<FictionBook", ignoreCase = true)) {
            return parseFb2(bytes, fallbackTitle)
        }
        return parseTxt(bytes, fallbackTitle)
    }

    private fun readZipEntryNames(bytes: ByteArray): List<String> {
        val result = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                result.add(entry.name)
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun parseTxt(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        val text = decodeTextSmart(bytes)
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val doubleBreakParts = normalized.split(Regex("\n\\s*\n"))
            .map { cleanParagraph(it.replace('\n', ' ')) }
            .filter { it.isNotBlank() }

        val paragraphs = if (doubleBreakParts.size >= 3 || normalized.length < 1500) {
            doubleBreakParts
        } else {
            normalized.split('\n')
                .map { cleanParagraph(it) }
                .filter { it.isNotBlank() }
        }

        val chapters = mutableListOf<ChapterMarker>()
        paragraphs.forEachIndexed { idx, p ->
            if (p.length <= 90 && TXT_CHAPTER_REGEX.matches(p)) {
                chapters.add(ChapterMarker(title = p, paragraphIndex = idx))
            }
        }

        return ParsedBook(
            title = fallbackTitle,
            author = "",
            format = "TXT",
            paragraphs = paragraphs.ifEmpty { listOf("Файл не содержит текста.") },
            chapters = chapters
        )
    }

    private fun parseFb2Zip(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.lowercase().endsWith(".fb2")) {
                    return parseFb2(readEntryBytes(zis), fallbackTitle)
                }
                entry = zis.nextEntry
            }
        }
        throw IllegalArgumentException("В архиве не найден файл FB2")
    }

    private fun parseFb2(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        val encoding = detectXmlEncoding(bytes)
        val xmlText = String(bytes, encoding)
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newPullParser()
        parser.setInput(xmlText.reader())

        var title = ""
        var firstName = ""
        var lastName = ""
        val paragraphs = mutableListOf<String>()
        val chapters = mutableListOf<ChapterMarker>()

        var inTitleInfo = false
        var inAuthor = false
        var inBody = false
        var inSectionTitle = false
        var insideTextTag = false
        val currentTagText = StringBuilder()
        val currentChapterTitle = StringBuilder()
        var currentChapterStartIdx = -1
        var currentMetaTag = ""

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.lowercase()
                    when (name) {
                        "title-info" -> inTitleInfo = true
                        "author" -> if (inTitleInfo) inAuthor = true
                        "body" -> {
                            val bodyName = parser.getAttributeValue(null, "name")
                            if (bodyName == null || !bodyName.equals("notes", ignoreCase = true)) {
                                inBody = true
                            }
                        }
                        "title" -> {
                            if (inBody) {
                                inSectionTitle = true
                                currentChapterTitle.setLength(0)
                                currentChapterStartIdx = paragraphs.size
                            }
                        }
                        "book-title", "first-name", "last-name" -> {
                            if (inTitleInfo) currentMetaTag = name
                        }
                        "p", "subtitle", "v", "text-author" -> {
                            if (inBody) {
                                insideTextTag = true
                                currentTagText.setLength(0)
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text ?: ""
                    if (inTitleInfo && currentMetaTag.isNotEmpty()) {
                        when (currentMetaTag) {
                            "book-title" -> if (title.isBlank()) title += t
                            "first-name" -> if (inAuthor) firstName += t
                            "last-name" -> if (inAuthor) lastName += t
                        }
                    } else if (inBody && insideTextTag) {
                        currentTagText.append(t)
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.lowercase()
                    when (name) {
                        "title-info" -> inTitleInfo = false
                        "author" -> inAuthor = false
                        "body" -> inBody = false
                        "title" -> {
                            if (inBody && inSectionTitle) {
                                val chTitle = cleanParagraph(currentChapterTitle.toString())
                                if (chTitle.isNotBlank() && currentChapterStartIdx >= 0) {
                                    chapters.add(ChapterMarker(chTitle.take(100), currentChapterStartIdx))
                                }
                                inSectionTitle = false
                                currentChapterTitle.setLength(0)
                            }
                        }
                        "book-title", "first-name", "last-name" -> currentMetaTag = ""
                        "p", "subtitle", "v", "text-author" -> {
                            if (inBody && insideTextTag) {
                                val cleaned = cleanParagraph(currentTagText.toString())
                                if (cleaned.isNotBlank()) {
                                    paragraphs.add(cleaned)
                                    if (inSectionTitle) {
                                        if (currentChapterTitle.isNotEmpty()) currentChapterTitle.append(' ')
                                        currentChapterTitle.append(cleaned)
                                    }
                                }
                                insideTextTag = false
                                currentTagText.setLength(0)
                            }
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        val author = listOf(firstName.trim(), lastName.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        return ParsedBook(
            title = title.trim().ifBlank { fallbackTitle },
            author = author,
            format = "FB2",
            paragraphs = paragraphs.ifEmpty { listOf("Не удалось извлечь текст из книги FB2.") },
            chapters = chapters
        )
    }

    internal fun resolveZipPath(baseDir: String, rawHref: String): String {
        val withoutFragment = rawHref.substringBefore('#').substringBefore('?').trim()
        val decoded = try {
            URLDecoder.decode(withoutFragment.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            withoutFragment
        }.replace('\\', '/')

        val combined = if (decoded.startsWith("/") || baseDir.isEmpty()) {
            decoded.trimStart('/')
        } else {
            "$baseDir/$decoded"
        }

        val stack = ArrayDeque<String>()
        for (segment in combined.split('/')) {
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return stack.joinToString("/")
    }

    private fun parseEpub(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val normalizedName = resolveZipPath("", entry.name)
                    entries[normalizedName] = readEntryBytes(zis)
                }
                entry = zis.nextEntry
            }
        }

        val containerBytes = entries["META-INF/container.xml"]
            ?: entries.entries.firstOrNull { it.key.equals("META-INF/container.xml", ignoreCase = true) }?.value
        val containerXml = containerBytes?.let { String(it, Charsets.UTF_8) }
        val rawOpfPath = containerXml?.let {
            Jsoup.parse(it, "", org.jsoup.parser.Parser.xmlParser())
                .selectFirst("rootfile")
                ?.attr("full-path")
        } ?: entries.keys.firstOrNull { it.lowercase().endsWith(".opf") }

        val opfPath = rawOpfPath?.let { resolveZipPath("", it) }
        val opfBytes = opfPath?.let { p ->
            entries[p] ?: entries.entries.firstOrNull { it.key.equals(p, ignoreCase = true) }?.value
        }

        var title = fallbackTitle
        var author = ""
        val orderedHtmlPaths = mutableListOf<String>()

        if (opfPath != null && opfBytes != null) {
            val opfDir = opfPath.substringBeforeLast('/', "")
            val opfDoc = Jsoup.parse(
                String(opfBytes, Charsets.UTF_8),
                "",
                org.jsoup.parser.Parser.xmlParser()
            )
            val parsedTitle = opfDoc.selectFirst("dc|title, title")?.text()?.trim()
            if (!parsedTitle.isNullOrBlank()) title = parsedTitle
            author = opfDoc.selectFirst("dc|creator, creator")?.text()?.trim().orEmpty()

            val manifest = mutableMapOf<String, String>()
            opfDoc.select("manifest > item").forEach { item ->
                val id = item.attr("id")
                val href = item.attr("href")
                if (id.isNotBlank() && href.isNotBlank()) {
                    manifest[id] = resolveZipPath(opfDir, href)
                }
            }
            opfDoc.select("spine > itemref").forEach { itemRef ->
                val idref = itemRef.attr("idref")
                manifest[idref]?.let { path -> orderedHtmlPaths.add(path) }
            }
        }

        if (orderedHtmlPaths.isEmpty()) {
            orderedHtmlPaths.addAll(
                entries.keys.filter {
                    val l = it.lowercase()
                    l.endsWith(".xhtml") || l.endsWith(".html") || l.endsWith(".htm")
                }.sorted()
            )
        }

        val paragraphs = mutableListOf<String>()
        val chapters = mutableListOf<ChapterMarker>()

        for (path in orderedHtmlPaths) {
            val contentBytes = entries[path]
                ?: entries.entries.firstOrNull { it.key.equals(path, ignoreCase = true) }?.value
                ?: continue
            val html = decodeTextSmart(contentBytes)
            val doc = Jsoup.parse(html)
            doc.select("script, style, nav").remove()
            val blocks = doc.select(BLOCK_SELECTOR)
            if (blocks.isNotEmpty()) {
                for (el in blocks) {
                    // Пропускаем контейнер (например, <blockquote> или <li>), если внутри есть дочерние блоки (<p>, <h1>...),
                    // чтобы избежать дублирования текста цитат и списков.
                    if (el.select(BLOCK_SELECTOR).size > 1) continue

                    val cleaned = cleanParagraph(el.text())
                    if (cleaned.isNotBlank()) {
                        val tag = el.tagName().lowercase()
                        if ((tag == "h1" || tag == "h2" || tag == "h3") && cleaned.length <= 120) {
                            chapters.add(ChapterMarker(title = cleaned, paragraphIndex = paragraphs.size))
                        }
                        paragraphs.add(cleaned)
                    }
                }
            } else {
                val bodyText = doc.body()?.text().orEmpty()
                val cleaned = cleanParagraph(bodyText)
                if (cleaned.isNotBlank()) paragraphs.add(cleaned)
            }
        }

        return ParsedBook(
            title = title,
            author = author,
            format = "EPUB",
            paragraphs = paragraphs.ifEmpty { listOf("Не удалось извлечь текст из книги EPUB.") },
            chapters = chapters
        )
    }

    private fun parseDocx(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        var docXml: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name.equals("word/document.xml", ignoreCase = true)) {
                    docXml = readEntryBytes(zis)
                    break
                }
                entry = zis.nextEntry
            }
        }
        val xmlBytes = docXml ?: throw IllegalArgumentException("Файл DOCX повреждён или пуст")
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        val paragraphs = mutableListOf<String>()
        val chapters = mutableListOf<ChapterMarker>()
        val current = StringBuilder()
        var inParagraph = false
        var inText = false
        var isHeading = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "w:p" -> {
                            inParagraph = true
                            isHeading = false
                            current.setLength(0)
                        }
                        "w:pStyle" -> {
                            if (inParagraph) {
                                val styleVal = parser.getAttributeValue(null, "w:val").orEmpty()
                                if (styleVal.startsWith("Heading", ignoreCase = true) ||
                                    styleVal.startsWith("Title", ignoreCase = true)
                                ) {
                                    isHeading = true
                                }
                            }
                        }
                        "w:t" -> if (inParagraph) inText = true
                        "w:tab" -> if (inParagraph) current.append(' ')
                        "w:br" -> if (inParagraph) current.append(' ')
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inParagraph && inText) {
                        current.append(parser.text ?: "")
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "w:t" -> inText = false
                        "w:p" -> {
                            if (inParagraph) {
                                val cleaned = cleanParagraph(current.toString())
                                if (cleaned.isNotBlank()) {
                                    if (isHeading && cleaned.length <= 120) {
                                        chapters.add(ChapterMarker(cleaned, paragraphs.size))
                                    }
                                    paragraphs.add(cleaned)
                                }
                                inParagraph = false
                                isHeading = false
                                current.setLength(0)
                            }
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        return ParsedBook(
            title = fallbackTitle,
            author = "",
            format = "DOCX",
            paragraphs = paragraphs.ifEmpty { listOf("Документ DOCX не содержит текста.") },
            chapters = chapters
        )
    }

    private fun parsePdf(context: Context?, bytes: ByteArray, fallbackTitle: String): ParsedBook {
        if (!pdfBoxInitialized && context != null) {
            PDFBoxResourceLoader.init(context.applicationContext)
            pdfBoxInitialized = true
        }
        val paragraphs = mutableListOf<String>()
        var title = fallbackTitle
        var author = ""

        PDDocument.load(ByteArrayInputStream(bytes)).use { document ->
            val infoTitle = document.documentInformation?.title?.trim()
            if (!infoTitle.isNullOrBlank()) title = infoTitle
            author = document.documentInformation?.author?.trim().orEmpty()

            val stripper = PDFTextStripper().apply {
                sortByPosition = true
            }
            val pageCount = document.numberOfPages
            for (page in 1..pageCount) {
                stripper.startPage = page
                stripper.endPage = page
                val pageText = stripper.getText(document)
                    .replace("\r\n", "\n")
                    .replace('\r', '\n')
                    .replace(Regex("([А-Яа-яЁёA-Za-z])-\\s*\\n\\s*([А-Яа-яЁёA-Za-z])"), "$1$2")

                val blocks = pageText.split(Regex("\n\\s*\n"))
                for (block in blocks) {
                    val cleaned = cleanParagraph(block.replace('\n', ' '))
                    if (cleaned.isNotBlank()) {
                        paragraphs.add(cleaned)
                    }
                }
            }
        }

        return ParsedBook(
            title = title,
            author = author,
            format = "PDF",
            paragraphs = paragraphs.ifEmpty {
                listOf("В этом PDF-файле не найден текстовый слой (возможно, это скан в виде картинок).")
            }
        )
    }

    private fun decodeTextSmart(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            String(bytes, Charset.forName("windows-1251"))
        }
    }

    private fun detectXmlEncoding(bytes: ByteArray): Charset {
        val head = String(bytes.copyOf(minOf(bytes.size, 256)), Charsets.ISO_8859_1)
        val match = Regex("""encoding=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(head)
        val name = match?.groupValues?.getOrNull(1)
        if (!name.isNullOrBlank()) {
            try {
                return Charset.forName(name)
            } catch (_: Exception) {
            }
        }
        return Charsets.UTF_8
    }

    private fun readEntryBytes(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun cleanParagraph(raw: String): String {
        return raw
            .replace("\u00AD", "")
            .replace("\u00A0", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun getDisplayName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return uri.lastPathSegment
    }
}
