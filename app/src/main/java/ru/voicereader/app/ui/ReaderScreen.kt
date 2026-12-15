package ru.voicereader.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.voicereader.app.model.Bookmark
import ru.voicereader.app.model.ChapterMarker
import ru.voicereader.app.model.PlaybackUiState
import ru.voicereader.app.model.ReaderSettings
import ru.voicereader.app.model.ReadingTheme
import ru.voicereader.app.model.SleepTimerOption
import ru.voicereader.app.model.VoiceOption
import ru.voicereader.app.ui.theme.paletteFor
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    state: PlaybackUiState,
    settings: ReaderSettings,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPlayFromParagraph: (Int) -> Unit,
    onPlayFromLastListened: () -> Unit,
    onPrevParagraph: () -> Unit,
    onNextParagraph: () -> Unit,
    onParagraphClick: (Int) -> Unit,
    onReadingPositionChanged: (Int) -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenSettings: () -> Unit,
    onClearError: () -> Unit
) {
    val palette = paletteFor(settings.theme)
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = state.currentParagraphIndex.coerceAtLeast(0)
    )
    var showTocSheet by remember { mutableStateOf(false) }
    var showResumeChoiceDialog by remember { mutableStateOf(false) }

    val isBookmarked = state.bookmarks.any { it.paragraphIndex == state.currentParagraphIndex }
    val chapterIndexSet = remember(state.chapters) {
        state.chapters.map { it.paragraphIndex }.toSet()
    }
    val currentChapterIndex = remember(state.chapters, state.currentParagraphIndex) {
        state.chapters.indexOfLast { it.paragraphIndex <= state.currentParagraphIndex }
    }
    val currentChapter = state.chapters.getOrNull(currentChapterIndex)

    // Текущий верхний читаемый абзац на экране
    val visibleParagraphIndex by remember(state.paragraphs.size) {
        derivedStateOf {
            val items = listState.layoutInfo.visibleItemsInfo
                .filter { it.index in state.paragraphs.indices }
            val first = items.firstOrNull() ?: return@derivedStateOf state.currentParagraphIndex
            val scrolledPastHalf = first.size > 0 && (-first.offset > first.size * 0.55f)
            if (scrolledPastHalf && first.index + 1 <= state.paragraphs.lastIndex) {
                first.index + 1
            } else {
                first.index
            }
        }
    }

    // Автоматически отслеживаем прогресс чтения глазами (когда озвучка на паузе)
    LaunchedEffect(listState, state.isPlaying, state.paragraphs.size) {
        if (state.isPlaying || state.paragraphs.isEmpty()) return@LaunchedEffect
        var userTouchedScroll = false
        snapshotFlow { listState.isScrollInProgress to visibleParagraphIndex }
            .distinctUntilChanged()
            .collect { (scrolling, visibleIdx) ->
                if (scrolling) {
                    userTouchedScroll = true
                }
                if (userTouchedScroll) {
                    if (scrolling) {
                        delay(180L)
                    }
                    onReadingPositionChanged(visibleIdx)
                }
            }
    }

    // Программная прокрутка только при озвучке, кнопках Назад/Вперёд или выборе главы/закладки
    LaunchedEffect(state.programmaticScrollToken) {
        if (state.programmaticScrollToken > 0L &&
            !listState.isScrollInProgress &&
            state.paragraphs.isNotEmpty() &&
            state.currentParagraphIndex in state.paragraphs.indices
        ) {
            listState.animateScrollToItem(
                index = state.currentParagraphIndex,
                scrollOffset = -120
            )
        }
    }

    val showReadFromHere = state.isPlaying &&
        state.paragraphs.isNotEmpty() &&
        abs(visibleParagraphIndex - state.currentParagraphIndex) >= 2

    Scaffold(
        containerColor = palette.background,
        topBar = {
            Column(modifier = Modifier.background(palette.surface)) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "К списку книг",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    },
                    title = {
                        Text(
                            text = state.currentBook?.title ?: "Чтение",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = onToggleBookmark,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = if (isBookmarked) "Убрать закладку" else "Поставить закладку",
                                tint = if (isBookmarked) palette.primary else palette.textPrimary,
                                modifier = Modifier.size(27.dp)
                            )
                        }
                        IconButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Настройки",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(27.dp)
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.surface)
                )
                // Явная удобная панель текущей главы — одно нажатие открывает список глав и закладок
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.surfaceVariant.copy(alpha = 0.7f))
                        .clickable { showTocSheet = true }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = currentChapter?.title ?: "Оглавление и закладки",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (state.chapters.isNotEmpty()) "Главы (${state.chapters.size}) ▾" else "Главы ▾",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.primary
                    )
                }
            }
        },
        bottomBar = {
            Surface(
                color = palette.surface,
                shadowElevation = 10.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val progressFraction = when {
                        state.currentBook?.isFinished == true -> 1f
                        state.paragraphs.size <= 1 -> 0f
                        else -> (state.currentParagraphIndex.toFloat() / (state.paragraphs.size - 1)).coerceIn(0f, 1f)
                    }
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = palette.primary,
                        trackColor = palette.surfaceVariant
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        if (showReadFromHere) {
                            FilledTonalButton(
                                onClick = { onParagraphClick(visibleParagraphIndex) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Читать отсюда (абзац ${visibleParagraphIndex + 1})",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        val timerSuffix = when {
                            state.sleepTimer == SleepTimerOption.END_OF_CHAPTER -> "  •  Таймер: до конца главы"
                            state.sleepTimerRemainingSec != null && state.sleepTimerRemainingSec > 0 -> {
                                val mins = (state.sleepTimerRemainingSec + 59) / 60
                                "  •  Таймер: $mins мин"
                            }
                            else -> ""
                        }
                        val progressPct = (progressFraction * 100f).toInt()
                        val statusText = when {
                            state.errorMessage != null -> state.errorMessage
                            state.statusMessage != null -> state.statusMessage
                            state.paragraphs.isNotEmpty() ->
                                "Абзац ${state.currentParagraphIndex + 1} из ${state.paragraphs.size}  •  $progressPct%$timerSuffix"
                            else -> ""
                        }
                        if (statusText.isNotBlank()) {
                            Text(
                                text = statusText,
                                fontSize = 15.sp,
                                color = if (state.errorMessage != null) palette.primary else palette.textSecondary,
                                maxLines = if (state.errorMessage != null) 6 else 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp)
                                    .clickable(enabled = state.errorMessage != null, onClick = onClearError)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilledTonalButton(
                                onClick = onPrevParagraph,
                                enabled = state.currentParagraphIndex > 0,
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier
                                    .height(68.dp)
                                    .width(76.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipPrevious,
                                    contentDescription = "Предыдущий абзац",
                                    modifier = Modifier.size(36.dp)
                                )
                            }

                            Button(
                                onClick = {
                                    if (state.isPlaying) {
                                        onTogglePlayPause()
                                    } else {
                                        val lastListened = state.lastListenedParagraph
                                        if (lastListened in state.paragraphs.indices &&
                                            lastListened != visibleParagraphIndex
                                        ) {
                                            showResumeChoiceDialog = true
                                        } else {
                                            onPlayFromParagraph(visibleParagraphIndex)
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(18.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.primary,
                                    contentColor = palette.onPrimary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(68.dp)
                            ) {
                                if (state.isModelLoading || (state.isPlaying && state.isSynthesizing)) {
                                    CircularProgressIndicator(
                                        color = palette.onPrimary,
                                        modifier = Modifier.size(26.dp),
                                        strokeWidth = 3.dp
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = if (state.isModelLoading) "Загрузка..." else "Пауза",
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                } else if (state.isPlaying) {
                                    Icon(
                                        imageVector = Icons.Default.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Пауза", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Читать", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            FilledTonalButton(
                                onClick = onNextParagraph,
                                enabled = state.currentParagraphIndex < state.paragraphs.lastIndex,
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier
                                    .height(68.dp)
                                    .width(76.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = "Следующий абзац",
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            itemsIndexed(state.paragraphs) { index, paragraph ->
                val isChapterHeading = index in chapterIndexSet
                // Чистый книжный текст без рамки и выделения активного абзаца
                Text(
                    text = paragraph,
                    fontSize = if (isChapterHeading) (settings.fontSizeSp + 3).sp else settings.fontSizeSp.sp,
                    fontWeight = if (isChapterHeading) FontWeight.Bold else FontWeight.Normal,
                    lineHeight = if (isChapterHeading) ((settings.fontSizeSp + 3) * 1.35f).sp else (settings.fontSizeSp * 1.45f).sp,
                    color = if (isChapterHeading) palette.primary else palette.textPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onParagraphClick(index) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
            item {
                Spacer(Modifier.height(48.dp))
            }
        }
    }

    if (showResumeChoiceDialog) {
        val lastIdx = state.lastListenedParagraph.coerceIn(0, (state.paragraphs.size - 1).coerceAtLeast(0))
        val curIdx = visibleParagraphIndex.coerceIn(0, (state.paragraphs.size - 1).coerceAtLeast(0))
        val lastPreview = state.paragraphs.getOrNull(lastIdx).orEmpty().take(70)
        val curPreview = state.paragraphs.getOrNull(curIdx).orEmpty().take(70)

        AlertDialog(
            onDismissRequest = { showResumeChoiceDialog = false },
            title = {
                Text(
                    text = "Откуда начать чтение?",
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Текущее место (абзац ${curIdx + 1}):",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.primary
                        )
                        Text(
                            text = "«$curPreview…»",
                            fontSize = 15.sp,
                            color = palette.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Где остановились в прошлый раз (абзац ${lastIdx + 1}):",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "«$lastPreview…»",
                            fontSize = 15.sp,
                            color = palette.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = {
                            showResumeChoiceDialog = false
                            onPlayFromParagraph(curIdx)
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primary,
                            contentColor = palette.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                    ) {
                        Text("С текущего места", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                    FilledTonalButton(
                        onClick = {
                            showResumeChoiceDialog = false
                            onPlayFromLastListened()
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                    ) {
                        Text("Где остановились в прошлый раз", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showResumeChoiceDialog = false }) {
                    Text("Отмена", fontSize = 16.sp)
                }
            }
        )
    }

    if (showTocSheet) {
        TocAndBookmarksSheet(
            chapters = state.chapters,
            bookmarks = state.bookmarks,
            currentChapterIndex = currentChapterIndex,
            theme = settings.theme,
            onDismiss = { showTocSheet = false },
            onSelectParagraph = { idx ->
                showTocSheet = false
                onParagraphClick(idx)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TocAndBookmarksSheet(
    chapters: List<ChapterMarker>,
    bookmarks: List<Bookmark>,
    currentChapterIndex: Int,
    theme: ReadingTheme,
    onDismiss: () -> Unit,
    onSelectParagraph: (Int) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val palette = paletteFor(theme)
    var selectedTab by remember { mutableIntStateOf(if (chapters.isNotEmpty()) 0 else 1) }
    val chaptersListState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentChapterIndex.coerceAtLeast(0)
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 20.dp)
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = palette.surface,
                contentColor = palette.primary
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Оглавление (${chapters.size})", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Закладки (${bookmarks.size})", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
                )
            }

            if (selectedTab == 0) {
                if (chapters.isEmpty()) {
                    Text(
                        text = "В этой книге не найдено заголовков глав. Вы можете ставить закладки значком флажка вверху экрана.",
                        fontSize = 17.sp,
                        color = palette.textSecondary,
                        lineHeight = 24.sp,
                        modifier = Modifier.padding(20.dp)
                    )
                } else {
                    LazyColumn(
                        state = chaptersListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp)
                    ) {
                        itemsIndexed(chapters) { idx, chapter ->
                            val isActiveChapter = idx == currentChapterIndex
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (isActiveChapter) palette.activeParagraphBg else Color.Transparent)
                                    .clickable { onSelectParagraph(chapter.paragraphIndex) }
                                    .padding(horizontal = 20.dp, vertical = 14.dp)
                            ) {
                                Text(
                                    text = if (isActiveChapter) "▶ ${chapter.title}" else chapter.title,
                                    fontSize = 18.sp,
                                    fontWeight = if (isActiveChapter) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isActiveChapter) palette.primary else palette.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Абзац ${chapter.paragraphIndex + 1}",
                                    fontSize = 14.sp,
                                    color = palette.textSecondary
                                )
                            }
                            HorizontalDivider(color = palette.surfaceVariant)
                        }
                    }
                }
            } else {
                if (bookmarks.isEmpty()) {
                    Text(
                        text = "Закладок пока нет. Нажмите на значок флажка вверху экрана, чтобы сохранить текущее место.",
                        fontSize = 17.sp,
                        color = palette.textSecondary,
                        lineHeight = 24.sp,
                        modifier = Modifier.padding(20.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(360.dp)
                    ) {
                        itemsIndexed(bookmarks) { _, bm ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectParagraph(bm.paragraphIndex) }
                                    .padding(horizontal = 20.dp, vertical = 14.dp)
                            ) {
                                Text(
                                    text = "Абзац ${bm.paragraphIndex + 1}",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.primary
                                )
                                if (bm.preview.isNotBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = bm.preview,
                                        fontSize = 17.sp,
                                        color = palette.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            HorizontalDivider(color = palette.surfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    settings: ReaderSettings,
    sleepTimer: SleepTimerOption,
    isTestingVoice: Boolean,
    onDismiss: () -> Unit,
    onSelectVoice: (VoiceOption) -> Unit,
    onPreviewVoice: () -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onChangeSpeed: (Float) -> Unit,
    onChangeFontSize: (Int) -> Unit,
    onSelectTheme: (ReadingTheme) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val palette = paletteFor(settings.theme)
    val scrollState = rememberScrollState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Настройки чтения",
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )

            // Выбор голоса (компактная сетка + TalkBack + Послушать пример)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Голос (Silero HD)",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textSecondary
                    )
                    FilledTonalButton(
                        onClick = onPreviewVoice,
                        enabled = !isTestingVoice,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        if (isTestingVoice) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Звучит...", fontSize = 14.sp)
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Послушать пример", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                val rows = listOf(
                    listOf(VoiceOption.XENIA, VoiceOption.BAYA, VoiceOption.KSENIYA),
                    listOf(VoiceOption.EUGENE, VoiceOption.AIDAR)
                )
                rows.forEach { rowVoices ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowVoices.forEach { voice ->
                            val isSelected = settings.voice == voice
                            val semModifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .semantics {
                                    selected = isSelected
                                    role = Role.RadioButton
                                }
                            if (isSelected) {
                                Button(
                                    onClick = { onSelectVoice(voice) },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.primary,
                                        contentColor = palette.onPrimary
                                    ),
                                    modifier = semModifier
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = "✓ ${voice.displayName}",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(voice.subtitle, fontSize = 11.sp, maxLines = 1)
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSelectVoice(voice) },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                    modifier = semModifier
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = voice.displayName,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(voice.subtitle, fontSize = 11.sp, color = palette.textSecondary, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Скорость речи
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Скорость речи: ${formatSpeed(settings.speed)}",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = { onChangeSpeed((settings.speed - 0.1f).coerceAtLeast(0.7f)) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                    ) {
                        Text("Медленнее", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    FilledTonalButton(
                        onClick = { onChangeSpeed(1.0f) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(50.dp)
                    ) {
                        Text("1.0×", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                    FilledTonalButton(
                        onClick = { onChangeSpeed((settings.speed + 0.1f).coerceAtMost(1.6f)) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                    ) {
                        Text("Быстрее", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Таймер сна
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Таймер сна", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SleepTimerOption.entries.forEach { option ->
                        val isSelected = sleepTimer == option
                        val mod = Modifier
                            .weight(if (option == SleepTimerOption.END_OF_CHAPTER) 1.5f else 1f)
                            .height(48.dp)
                            .semantics {
                                selected = isSelected
                                role = Role.RadioButton
                            }
                        if (isSelected) {
                            Button(
                                onClick = { onSelectSleepTimer(option) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.primary,
                                    contentColor = palette.onPrimary
                                ),
                                modifier = mod
                            ) {
                                Text(option.displayName, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { onSelectSleepTimer(option) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                modifier = mod
                            ) {
                                Text(option.displayName, fontSize = 13.sp, color = palette.textPrimary, maxLines = 1)
                            }
                        }
                    }
                }
            }

            // Размер шрифта
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Размер шрифта: ${settings.fontSizeSp}",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = { onChangeFontSize((settings.fontSizeSp - 2).coerceAtLeast(16)) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                    ) {
                        Text("А −  Меньше", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                    FilledTonalButton(
                        onClick = { onChangeFontSize((settings.fontSizeSp + 2).coerceAtMost(36)) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                    ) {
                        Text("А +  Больше", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Фон экрана
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Фон экрана", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ReadingTheme.entries.forEach { theme ->
                        val isSelected = settings.theme == theme
                        val btnPalette = paletteFor(theme)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .semantics {
                                    selected = isSelected
                                    role = Role.RadioButton
                                }
                                .background(btnPalette.background, RoundedCornerShape(12.dp))
                                .clickable { onSelectTheme(theme) }
                                .padding(4.dp)
                        ) {
                            Text(
                                text = if (isSelected) "✓ ${theme.displayName}" else theme.displayName,
                                fontSize = 15.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = btnPalette.textPrimary
                            )
                        }
                    }
                }
            }

            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.primary,
                    contentColor = palette.onPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
            ) {
                Text("Готово", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun formatSpeed(speed: Float): String {
    return String.format(Locale.US, "%.1f×", speed)
}
