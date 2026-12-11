package ru.voicereader.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookParserTest {

    @Test
    fun resolveZipPath_handlesParentAndCurrentSegmentsAndFragments() {
        assertEquals("OPS/Text/two.xhtml", BookParser.resolveZipPath("OPS/package", "../Text/two.xhtml"))
        assertEquals("OPS/package/one.xhtml", BookParser.resolveZipPath("OPS/package", "./one.xhtml#ch1"))
        assertEquals("OPS/chapter 2.xhtml", BookParser.resolveZipPath("OPS", "chapter%202.xhtml"))
        assertEquals("Text/ch3.xhtml", BookParser.resolveZipPath("OPS/package", "/Text/ch3.xhtml"))
    }

    @Test
    fun parseEpub_relativeChapterPath_keepsAllChapters() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("epub-relative-chapter.epub")!!.readBytes()
        val parsed = BookParser.parseBytes(bytes, "epub-relative-chapter.epub")

        assertEquals("EPUB", parsed.format)
        // Обе главы (из OPS/package/one.xhtml и ../Text/two.xhtml) должны присутствовать
        assertEquals(listOf("First.", "Second."), parsed.paragraphs)
    }

    @Test
    fun parseEpub_quotationBlock_doesNotDuplicateParagraphs() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("epub-quotation.epub")!!.readBytes()
        val parsed = BookParser.parseBytes(bytes, "epub-quotation.epub")

        assertEquals("EPUB", parsed.format)
        val counts = parsed.paragraphs.groupingBy { it }.eachCount()
        val duplicates = counts.filterValues { it > 1 }
        assertTrue(
            "Абзац внутри цитаты (blockquote > p) не должен дублироваться, найдено: $duplicates (всего: ${parsed.paragraphs})",
            duplicates.isEmpty()
        )
    }

    @Test
    fun parseTxt_extractsChapters() {
        val sample = "Глава 1. Начало\n\nПервый абзац текста.\n\nГлава 2. Продолжение\n\nВторой абзац текста."
        val parsed = BookParser.parseBytes(sample.toByteArray(Charsets.UTF_8), "sample.txt")

        assertEquals(4, parsed.paragraphs.size)
        assertEquals(2, parsed.chapters.size)
        assertEquals("Глава 1. Начало", parsed.chapters[0].title)
        assertEquals(0, parsed.chapters[0].paragraphIndex)
        assertEquals("Глава 2. Продолжение", parsed.chapters[1].title)
        assertEquals(2, parsed.chapters[1].paragraphIndex)
    }

    @Test
    fun parseEpub_extractsTocFromNavXhtml() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("epub-relative-chapter.epub")!!.readBytes()
        val parsed = BookParser.parseBytes(bytes, "epub-relative-chapter.epub")

        assertTrue("Оглавление из nav.xhtml должно извлекаться: ${parsed.chapters}", parsed.chapters.size >= 2)
        assertEquals(0, parsed.chapters[0].paragraphIndex)
        assertEquals(1, parsed.chapters[1].paragraphIndex)
    }

    @Test
    fun detectChapters_handlesRomanNumeralsAndFallbackSections() {
        val romanBook = listOf("I", "Текст первой главы.", "II", "Текст второй главы.", "Эпилог", "Конец.")
        val romanChapters = BookParser.detectChaptersFromParagraphs(romanBook)
        assertEquals(listOf(0, 2, 4), romanChapters.map { it.paragraphIndex })

        val plainLongBook = List(120) { "Обычный абзац номер ${it + 1} без заголовка." }
        val fallbackSections = BookParser.detectChaptersFromParagraphs(plainLongBook)
        assertEquals(listOf(0, 50, 100), fallbackSections.map { it.paragraphIndex })
    }
}
