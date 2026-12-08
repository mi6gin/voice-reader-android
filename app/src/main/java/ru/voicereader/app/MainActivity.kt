package ru.voicereader.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.voicereader.app.data.BookParser
import ru.voicereader.app.data.BookRepository
import ru.voicereader.app.service.PlaybackController
import ru.voicereader.app.ui.LibraryScreen
import ru.voicereader.app.ui.ReaderScreen
import ru.voicereader.app.ui.SettingsBottomSheet
import ru.voicereader.app.ui.theme.VoiceReaderTheme

class MainActivity : ComponentActivity() {

    private val pendingIncomingUri = mutableStateOf<Uri?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Разрешение опционально для показа плеера в шторке */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlaybackController.init(this)
        requestNotificationPermissionIfNeeded()
        handleIncomingIntent(intent)

        val repo = BookRepository(this)

        setContent {
            val settings by PlaybackController.settings.collectAsState()
            val playbackState by PlaybackController.uiState.collectAsState()
            val library by PlaybackController.library.collectAsState()

            var showSettings by remember { mutableStateOf(false) }
            var isImporting by remember { mutableStateOf(false) }
            var importError by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()

            fun importUri(uri: Uri) {
                scope.launch {
                    isImporting = true
                    importError = null
                    try {
                        val book = withContext(Dispatchers.IO) {
                            val parsed = BookParser.parseFromUri(this@MainActivity, uri)
                            repo.saveNewBook(parsed)
                        }
                        PlaybackController.refreshLibrary()
                        PlaybackController.openBook(this@MainActivity, book)
                    } catch (e: Exception) {
                        importError = "Не удалось открыть файл: ${e.localizedMessage ?: "неподдерживаемый формат"}"
                    } finally {
                        isImporting = false
                    }
                }
            }

            val incoming = pendingIncomingUri.value
            if (incoming != null) {
                pendingIncomingUri.value = null
                importUri(incoming)
            }

            val filePickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri: Uri? ->
                if (uri != null) {
                    importUri(uri)
                }
            }

            VoiceReaderTheme(readingTheme = settings.theme) {
                if (playbackState.currentBook == null) {
                    LibraryScreen(
                        books = library,
                        settings = settings,
                        isImporting = isImporting,
                        importError = importError,
                        onClearImportError = { importError = null },
                        onPickBook = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onOpenBook = { book -> PlaybackController.openBook(this@MainActivity, book) },
                        onContinueListening = { book ->
                            PlaybackController.openBook(this@MainActivity, book, autoPlay = true)
                        },
                        onDeleteBook = { book -> PlaybackController.deleteBook(this@MainActivity, book.id) },
                        onOpenSettings = { showSettings = true }
                    )
                } else {
                    BackHandler {
                        PlaybackController.closeBook(this@MainActivity)
                    }
                    ReaderScreen(
                        state = playbackState,
                        settings = settings,
                        onBack = { PlaybackController.closeBook(this@MainActivity) },
                        onTogglePlayPause = { PlaybackController.togglePlayPause(this@MainActivity) },
                        onPrevParagraph = { PlaybackController.previousParagraph(this@MainActivity) },
                        onNextParagraph = { PlaybackController.nextParagraph(this@MainActivity) },
                        onParagraphClick = { idx ->
                            PlaybackController.jumpToParagraph(this@MainActivity, idx, autoPlay = true)
                        },
                        onToggleBookmark = { PlaybackController.toggleBookmark(this@MainActivity) },
                        onOpenSettings = { showSettings = true },
                        onClearError = { PlaybackController.clearError() }
                    )
                }

                if (showSettings) {
                    SettingsBottomSheet(
                        settings = settings,
                        sleepTimer = playbackState.sleepTimer,
                        isTestingVoice = playbackState.isTestingVoice,
                        onDismiss = { showSettings = false },
                        onSelectVoice = { voice ->
                            PlaybackController.updateSettings(this@MainActivity) { it.copy(voice = voice) }
                        },
                        onPreviewVoice = { PlaybackController.previewVoice(this@MainActivity) },
                        onSelectSleepTimer = { option ->
                            PlaybackController.setSleepTimer(this@MainActivity, option)
                        },
                        onChangeSpeed = { speed ->
                            PlaybackController.updateSettings(this@MainActivity) { it.copy(speed = speed) }
                        },
                        onChangeFontSize = { fontSize ->
                            PlaybackController.updateSettings(this@MainActivity) { it.copy(fontSizeSp = fontSize) }
                        },
                        onSelectTheme = { theme ->
                            PlaybackController.updateSettings(this@MainActivity) { it.copy(theme = theme) }
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            pendingIncomingUri.value = intent.data
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
