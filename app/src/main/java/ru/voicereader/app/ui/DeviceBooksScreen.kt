package ru.voicereader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.voicereader.app.model.DiscoveredBook
import ru.voicereader.app.model.ReaderSettings
import ru.voicereader.app.ui.theme.paletteFor
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceBooksScreen(
    settings: ReaderSettings,
    hasPermission: Boolean,
    isScanning: Boolean,
    isImporting: Boolean,
    discoveredBooks: List<DiscoveredBook>,
    importedPaths: Set<String>,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onRescan: () -> Unit,
    onPickManually: () -> Unit,
    onSelectBook: (DiscoveredBook) -> Unit
) {
    val palette = paletteFor(settings.theme)
    var searchQuery by remember { mutableStateOf("") }
    var selectedFormat by remember { mutableStateOf("Все") }
    val formats = listOf("Все", "FB2", "EPUB", "PDF", "TXT", "DOCX")

    val filteredBooks = remember(discoveredBooks, searchQuery, selectedFormat) {
        val q = searchQuery.trim().lowercase()
        discoveredBooks.filter { book ->
            val formatMatch = selectedFormat == "Все" || book.format.equals(selectedFormat, ignoreCase = true)
            val queryMatch = q.isEmpty() ||
                book.title.lowercase().contains(q) ||
                book.author.lowercase().contains(q) ||
                book.fileName.lowercase().contains(q)
            formatMatch && queryMatch
        }
    }

    Scaffold(
        containerColor = palette.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(52.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                },
                title = {
                    Text(
                        text = "Книги на телефоне",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                actions = {
                    if (hasPermission) {
                        IconButton(onClick = onRescan, enabled = !isScanning, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Обновить список",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                    IconButton(onClick = onPickManually, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = "Выбрать файл вручную",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.surface)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
        ) {
            if (!hasPermission) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = palette.primary,
                                modifier = Modifier.size(56.dp)
                            )
                            Text(
                                text = "Поиск книг с обложками",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "Разрешите доступ к файлам, чтобы читалка сама нашла все ваши книги (FB2, EPUB, PDF, TXT, DOCX) и показала их названия и обложки вместо списка файлов.",
                                fontSize = 17.sp,
                                lineHeight = 24.sp,
                                color = palette.textSecondary
                            )
                            Button(
                                onClick = onRequestPermission,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.primary,
                                    contentColor = palette.onPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(60.dp)
                            ) {
                                Text("Разрешить поиск книг", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = onPickManually,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                            ) {
                                Text("Выбрать файл вручную", fontSize = 17.sp, color = palette.textPrimary)
                            }
                        }
                    }
                }
                return@Column
            }

            if (isScanning || isImporting) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.primary,
                    trackColor = palette.surfaceVariant
                )
            }

            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Поиск по названию или автору...", fontSize = 16.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Очистить")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    formats.forEach { fmt ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = { selectedFormat = fmt },
                            label = { Text(fmt, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (isScanning) {
                        "Ищем книги на телефоне... Найдено: ${discoveredBooks.size}"
                    } else {
                        "Найдено книг: ${filteredBooks.size}"
                    },
                    fontSize = 15.sp,
                    color = palette.textSecondary
                )
            }

            if (filteredBooks.isEmpty() && !isScanning) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = if (discoveredBooks.isEmpty()) {
                                "На телефоне не найдено файлов книг"
                            } else {
                                "По вашему запросу ничего не найдено"
                            },
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary
                        )
                        OutlinedButton(onClick = onPickManually, shape = RoundedCornerShape(14.dp)) {
                            Text("Выбрать файл вручную", fontSize = 17.sp)
                        }
                    }
                }
            } else if (filteredBooks.isEmpty() && isScanning) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = palette.primary)
                        Spacer(Modifier.height(14.dp))
                        Text("Сканируем папки телефона...", fontSize = 18.sp, color = palette.textSecondary)
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(filteredBooks, key = { it.filePath }) { book ->
                        val alreadyInLibrary = book.filePath in importedPaths
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isImporting) { onSelectBook(book) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BookCoverView(
                                    title = book.title,
                                    format = book.format,
                                    coverPath = book.coverPath,
                                    width = 62.dp,
                                    height = 90.dp
                                )
                                Spacer(Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = book.title,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (book.author.isNotBlank()) {
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = book.author,
                                            fontSize = 16.sp,
                                            color = palette.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .background(palette.surfaceVariant, RoundedCornerShape(6.dp))
                                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "${book.format} • ${formatSize(book.fileSizeBytes)}",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.textSecondary
                                            )
                                        }
                                        if (alreadyInLibrary) {
                                            Text(
                                                text = "✓ В библиотеке",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = palette.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(20.dp)) }
                }
            }
        }
    }
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f МБ", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "${bytes / 1024} КБ"
        else -> "$bytes Б"
    }
}
