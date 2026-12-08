package ru.voicereader.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.voicereader.app.model.ChapterMarker
import ru.voicereader.app.model.ParsedBook
import java.io.File

class BookRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun saveAndRecoverFromBackupWhenIndexCorrupted() {
        val dir = tempFolder.newFolder("books")
        val repo = BookRepository(dir)

        val first = repo.saveNewBook(
            ParsedBook(
                title = "Книга 1",
                author = "Автор 1",
                format = "EPUB",
                paragraphs = listOf("Абзац 1", "Абзац 2"),
                chapters = listOf(ChapterMarker("Глава 1", 0))
            )
        )
        // Вторая запись создаёт резервную копию library_index.json.bak
        repo.updateProgress(first.id, paragraphIndex = 1, chunkIndex = 2, isFinished = false)

        // Симулируем обрыв записи основного файла library_index.json
        File(dir, "library_index.json").writeText("{broken json", Charsets.UTF_8)

        val recovered = repo.getBooks()
        assertEquals("Библиотека должна восстановиться из .bak", 1, recovered.size)
        assertEquals("Книга 1", recovered[0].title)
    }

    @Test
    fun singleParagraphProgress_zeroUntilFinished() {
        val dir = tempFolder.newFolder("single")
        val repo = BookRepository(dir)

        val book = repo.saveNewBook(
            ParsedBook(
                title = "Короткая заметка",
                author = "",
                format = "TXT",
                paragraphs = listOf("Единственный абзац.")
            )
        )
        assertEquals(0, book.progressPercent)

        repo.updateProgress(book.id, paragraphIndex = 0, chunkIndex = 0, isFinished = true)
        val updated = repo.getBooks().first()
        assertEquals(100, updated.progressPercent)
        assertTrue(updated.isFinished)
    }

    @Test
    fun bookmarksToggleAndPersist() {
        val dir = tempFolder.newFolder("bookmarks")
        val repo = BookRepository(dir)

        val book = repo.saveNewBook(
            ParsedBook("Книга", "", "TXT", listOf("Один", "Два", "Три"))
        )
        val afterAdd = repo.toggleBookmark(book.id, 1, "Два")
        assertEquals(1, afterAdd.size)
        assertEquals(1, afterAdd[0].paragraphIndex)

        val afterRemove = repo.toggleBookmark(book.id, 1, "Два")
        assertTrue(afterRemove.isEmpty())
    }
}
