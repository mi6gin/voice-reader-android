package ru.voicereader.app.model

enum class VoiceOption(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val sileroKey: String
) {
    XENIA(
        id = "xenia",
        displayName = "Ксения",
        subtitle = "Мягкий женский",
        sileroKey = "xenia"
    ),
    BAYA(
        id = "baya",
        displayName = "Бая",
        subtitle = "Тёплый женский",
        sileroKey = "baya"
    ),
    KSENIYA(
        id = "kseniya",
        displayName = "Ксения-2",
        subtitle = "Дикторский жен.",
        sileroKey = "kseniya"
    ),
    EUGENE(
        id = "eugene",
        displayName = "Евгений",
        subtitle = "Глубокий мужской",
        sileroKey = "eugene"
    ),
    AIDAR(
        id = "aidar",
        displayName = "Айдар",
        subtitle = "Чёткий мужской",
        sileroKey = "aidar"
    );

    companion object {
        fun fromId(id: String?): VoiceOption =
            entries.firstOrNull { it.id == id } ?: XENIA
    }
}

enum class ReadingTheme(val id: String, val displayName: String) {
    LIGHT("light", "Светлый"),
    SEPIA("sepia", "Кремовый"),
    DARK("dark", "Тёмный");

    companion object {
        fun fromId(id: String?): ReadingTheme =
            entries.firstOrNull { it.id == id } ?: SEPIA
    }
}

enum class SleepTimerOption(val id: String, val displayName: String, val minutes: Int?) {
    OFF("off", "Выкл", null),
    MIN_15("15m", "15 мин", 15),
    MIN_30("30m", "30 мин", 30),
    END_OF_CHAPTER("chapter", "До конца главы", -1)
}

data class ReaderSettings(
    val voice: VoiceOption = VoiceOption.XENIA,
    val speed: Float = 1.0f,
    val fontSizeSp: Int = 22,
    val theme: ReadingTheme = ReadingTheme.SEPIA
)

data class ChapterMarker(
    val title: String,
    val paragraphIndex: Int
)

data class Bookmark(
    val id: String,
    val paragraphIndex: Int,
    val preview: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class BookMetadata(
    val id: String,
    val title: String,
    val author: String,
    val format: String,
    val totalParagraphs: Int,
    val currentParagraph: Int = 0,
    val currentChunk: Int = 0,
    val lastListenedParagraph: Int = -1,
    val lastListenedChunk: Int = 0,
    val isFinished: Boolean = false,
    val lastOpenedAt: Long = System.currentTimeMillis(),
    val coverPath: String? = null,
    val sourceFilePath: String? = null
) {
    val progressPercent: Int
        get() = when {
            isFinished -> 100
            totalParagraphs <= 1 -> 0
            else -> ((currentParagraph * 100) / (totalParagraphs - 1)).coerceIn(0, 100)
        }
}

data class ParsedBook(
    val title: String,
    val author: String,
    val format: String,
    val paragraphs: List<String>,
    val chapters: List<ChapterMarker> = emptyList(),
    val coverBytes: ByteArray? = null,
    val sourceFilePath: String? = null
)

data class DiscoveredBook(
    val filePath: String,
    val fileName: String,
    val title: String,
    val author: String,
    val format: String,
    val fileSizeBytes: Long,
    val lastModified: Long,
    val coverPath: String? = null
)

data class PlaybackUiState(
    val currentBook: BookMetadata? = null,
    val paragraphs: List<String> = emptyList(),
    val chapters: List<ChapterMarker> = emptyList(),
    val bookmarks: List<Bookmark> = emptyList(),
    val currentParagraphIndex: Int = 0,
    val currentChunkIndex: Int = 0,
    val lastListenedParagraph: Int = -1,
    val programmaticScrollToken: Long = 0L,
    val isPlaying: Boolean = false,
    val isSynthesizing: Boolean = false,
    val isModelLoading: Boolean = false,
    val isTestingVoice: Boolean = false,
    val sleepTimer: SleepTimerOption = SleepTimerOption.OFF,
    val sleepTimerRemainingSec: Int? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)
