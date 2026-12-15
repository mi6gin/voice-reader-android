package ru.voicereader.app.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import ru.voicereader.app.model.BookMetadata
import ru.voicereader.app.model.Bookmark
import ru.voicereader.app.model.ChapterMarker
import ru.voicereader.app.model.ParsedBook
import ru.voicereader.app.model.ReaderSettings
import ru.voicereader.app.model.ReadingTheme
import ru.voicereader.app.model.VoiceOption
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

class BookRepository(
    private val booksDir: File,
    private val prefs: SharedPreferences? = null
) {

    constructor(context: Context) : this(
        booksDir = File(context.applicationContext.filesDir, "books").apply { mkdirs() },
        prefs = context.applicationContext.getSharedPreferences("voice_reader_prefs", Context.MODE_PRIVATE)
    )

    init {
        booksDir.mkdirs()
    }

    private val indexFile = File(booksDir, "library_index.json")
    private val indexBackupFile = File(booksDir, "library_index.json.bak")

    fun loadSettings(): ReaderSettings {
        val p = prefs ?: return ReaderSettings()
        return ReaderSettings(
            voice = VoiceOption.fromId(p.getString("voice", VoiceOption.XENIA.id)),
            speed = p.getFloat("speed", 1.0f).coerceIn(0.6f, 1.8f),
            fontSizeSp = p.getInt("font_size", 22).coerceIn(16, 36),
            theme = ReadingTheme.fromId(p.getString("theme", ReadingTheme.SEPIA.id))
        )
    }

    fun saveSettings(settings: ReaderSettings) {
        prefs?.edit()
            ?.putString("voice", settings.voice.id)
            ?.putFloat("speed", settings.speed)
            ?.putInt("font_size", settings.fontSizeSp)
            ?.putString("theme", settings.theme.id)
            ?.apply()
    }

    @Synchronized
    fun getBooks(): List<BookMetadata> {
        parseIndexFile(indexFile)?.let { return it }
        // Если основной файл индекса был повреждён при сбое питания — восстанавливаем из резервной копии
        parseIndexFile(indexBackupFile)?.let { recovered ->
            runCatching { writeIndex(recovered) }
            return recovered
        }
        return emptyList()
    }

    private fun parseIndexFile(file: File): List<BookMetadata>? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val list = mutableListOf<BookMetadata>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    BookMetadata(
                        id = obj.getString("id"),
                        title = obj.getString("title"),
                        author = obj.optString("author", ""),
                        format = obj.optString("format", "TXT"),
                        totalParagraphs = obj.optInt("totalParagraphs", 0),
                        currentParagraph = obj.optInt("currentParagraph", 0),
                        currentChunk = obj.optInt("currentChunk", 0),
                        lastListenedParagraph = obj.optInt("lastListenedParagraph", -1),
                        lastListenedChunk = obj.optInt("lastListenedChunk", 0),
                        isFinished = obj.optBoolean("isFinished", false),
                        lastOpenedAt = obj.optLong("lastOpenedAt", 0L),
                        coverPath = obj.optString("coverPath", "").ifBlank { null },
                        sourceFilePath = obj.optString("sourceFilePath", "").ifBlank { null }
                    )
                )
            }
            list.sortedByDescending { it.lastOpenedAt }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun saveNewBook(parsed: ParsedBook): BookMetadata {
        val id = UUID.randomUUID().toString()
        val contentFile = File(booksDir, "$id.json")
        val jsonArr = JSONArray()
        parsed.paragraphs.forEach { jsonArr.put(it) }
        writeFileAtomic(contentFile, jsonArr.toString())

        if (parsed.chapters.isNotEmpty()) {
            val chaptersArr = JSONArray()
            parsed.chapters.forEach { ch ->
                chaptersArr.put(
                    JSONObject().apply {
                        put("title", ch.title)
                        put("paragraphIndex", ch.paragraphIndex)
                    }
                )
            }
            writeFileAtomic(File(booksDir, "$id.chapters.json"), chaptersArr.toString())
        }

        var savedCoverPath: String? = null
        val rawCover = parsed.coverBytes
        if (rawCover != null && rawCover.isNotEmpty()) {
            val coverFile = File(booksDir, "$id.cover.jpg")
            if (BookScanner.saveScaledCover(rawCover, coverFile)) {
                savedCoverPath = coverFile.absolutePath
            }
        }

        val meta = BookMetadata(
            id = id,
            title = parsed.title,
            author = parsed.author,
            format = parsed.format,
            totalParagraphs = parsed.paragraphs.size,
            currentParagraph = 0,
            currentChunk = 0,
            isFinished = false,
            lastOpenedAt = System.currentTimeMillis(),
            coverPath = savedCoverPath,
            sourceFilePath = parsed.sourceFilePath
        )
        val updated = listOf(meta) + getBooks().filterNot { it.id == id }
        writeIndex(updated)
        return meta
    }

    fun loadParagraphs(bookId: String): List<String> {
        val file = File(booksDir, "$bookId.json")
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            List(arr.length()) { arr.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun loadChapters(bookId: String, paragraphs: List<String> = emptyList()): List<ChapterMarker> {
        val file = File(booksDir, "$bookId.chapters.json")
        if (file.exists()) {
            val loaded = try {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                List(arr.length()) { i ->
                    val obj = arr.getJSONObject(i)
                    ChapterMarker(
                        title = obj.getString("title"),
                        paragraphIndex = obj.getInt("paragraphIndex")
                    )
                }
            } catch (_: Exception) {
                emptyList()
            }
            if (loaded.isNotEmpty()) return loaded
        }
        // Для книг, импортированных до добавления оглавления, автоматически строим главы из абзацев
        if (paragraphs.isNotEmpty()) {
            val detected = BookParser.detectChaptersFromParagraphs(paragraphs)
            if (detected.isNotEmpty()) {
                saveChapters(bookId, detected)
            }
            return detected
        }
        return emptyList()
    }

    private fun saveChapters(bookId: String, chapters: List<ChapterMarker>) {
        val chaptersArr = JSONArray()
        chapters.forEach { ch ->
            chaptersArr.put(
                JSONObject().apply {
                    put("title", ch.title)
                    put("paragraphIndex", ch.paragraphIndex)
                }
            )
        }
        writeFileAtomic(File(booksDir, "$bookId.chapters.json"), chaptersArr.toString())
    }

    @Synchronized
    fun loadBookmarks(bookId: String): List<Bookmark> {
        val file = File(booksDir, "$bookId.bookmarks.json")
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                Bookmark(
                    id = obj.getString("id"),
                    paragraphIndex = obj.getInt("paragraphIndex"),
                    preview = obj.optString("preview", ""),
                    createdAt = obj.optLong("createdAt", 0L)
                )
            }.sortedBy { it.paragraphIndex }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun toggleBookmark(bookId: String, paragraphIndex: Int, preview: String): List<Bookmark> {
        val existing = loadBookmarks(bookId).toMutableList()
        val found = existing.indexOfFirst { it.paragraphIndex == paragraphIndex }
        if (found >= 0) {
            existing.removeAt(found)
        } else {
            existing.add(
                Bookmark(
                    id = UUID.randomUUID().toString(),
                    paragraphIndex = paragraphIndex,
                    preview = preview.take(90)
                )
            )
        }
        val sorted = existing.sortedBy { it.paragraphIndex }
        val arr = JSONArray()
        sorted.forEach { b ->
            arr.put(
                JSONObject().apply {
                    put("id", b.id)
                    put("paragraphIndex", b.paragraphIndex)
                    put("preview", b.preview)
                    put("createdAt", b.createdAt)
                }
            )
        }
        writeFileAtomic(File(booksDir, "$bookId.bookmarks.json"), arr.toString())
        return sorted
    }

    @Synchronized
    fun updateProgress(
        bookId: String,
        paragraphIndex: Int,
        chunkIndex: Int = 0,
        isFinished: Boolean = false,
        lastListenedParagraph: Int? = null,
        lastListenedChunk: Int? = null
    ) {
        val books = getBooks().map { book ->
            if (book.id == bookId) {
                val maxIdx = (book.totalParagraphs - 1).coerceAtLeast(0)
                val safeParagraph = paragraphIndex.coerceIn(0, maxIdx)
                val safeListened = lastListenedParagraph?.coerceIn(0, maxIdx) ?: book.lastListenedParagraph
                val safeListenedChunk = lastListenedChunk?.coerceAtLeast(0) ?: book.lastListenedChunk
                book.copy(
                    currentParagraph = safeParagraph,
                    currentChunk = chunkIndex.coerceAtLeast(0),
                    lastListenedParagraph = safeListened,
                    lastListenedChunk = safeListenedChunk,
                    isFinished = isFinished,
                    lastOpenedAt = System.currentTimeMillis()
                )
            } else {
                book
            }
        }
        writeIndex(books)
    }

    @Synchronized
    fun deleteBook(bookId: String) {
        File(booksDir, "$bookId.json").delete()
        File(booksDir, "$bookId.chapters.json").delete()
        File(booksDir, "$bookId.bookmarks.json").delete()
        File(booksDir, "$bookId.cover.jpg").delete()
        val remaining = getBooks().filterNot { it.id == bookId }
        writeIndex(remaining)
    }

    private fun writeIndex(books: List<BookMetadata>) {
        val arr = JSONArray()
        for (b in books) {
            val obj = JSONObject().apply {
                put("id", b.id)
                put("title", b.title)
                put("author", b.author)
                put("format", b.format)
                put("totalParagraphs", b.totalParagraphs)
                put("currentParagraph", b.currentParagraph)
                put("currentChunk", b.currentChunk)
                put("lastListenedParagraph", b.lastListenedParagraph)
                put("lastListenedChunk", b.lastListenedChunk)
                put("isFinished", b.isFinished)
                put("lastOpenedAt", b.lastOpenedAt)
                if (b.coverPath != null) put("coverPath", b.coverPath)
                if (b.sourceFilePath != null) put("sourceFilePath", b.sourceFilePath)
            }
            arr.put(obj)
        }
        writeFileAtomic(indexFile, arr.toString(), backup = indexBackupFile)
    }

    private fun writeFileAtomic(target: File, content: String, backup: File? = null) {
        val parent = target.parentFile ?: booksDir
        parent.mkdirs()
        if (backup != null && target.exists() && target.length() > 0L) {
            runCatching { target.copyTo(backup, overwrite = true) }
        }
        val tmp = File(parent, "${target.name}.tmp")
        val bytes = content.toByteArray(Charsets.UTF_8)
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }
}
