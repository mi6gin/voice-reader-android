package ru.voicereader.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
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
import ru.voicereader.app.data.BookScanner
import ru.voicereader.app.model.DiscoveredBook
import ru.voicereader.app.service.PlaybackController
import ru.voicereader.app.ui.DeviceBooksScreen
import ru.voicereader.app.ui.LibraryScreen
import ru.voicereader.app.ui.ReaderScreen
import ru.voicereader.app.ui.SettingsBottomSheet
import ru.voicereader.app.ui.theme.VoiceReaderTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private val pendingIncomingUri = mutableStateOf<Uri?>(null)
    private val hasStoragePermissionState = mutableStateOf(false)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Разрешение опционально для показа плеера в шторке */ }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        hasStoragePermissionState.value = checkStoragePermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlaybackController.init(this)
        hasStoragePermissionState.value = checkStoragePermission()
        requestNotificationPermissionIfNeeded()
        handleIncomingIntent(intent)

        val repo = BookRepository(this)

        setContent {
            val settings by PlaybackController.settings.collectAsState()
            val playbackState by PlaybackController.uiState.collectAsState()
            val library by PlaybackController.library.collectAsState()
            val hasStoragePermission by hasStoragePermissionState

            var showSettings by remember { mutableStateOf(false) }
            var showDeviceScanner by remember { mutableStateOf(false) }
            var isScanning by remember { mutableStateOf(false) }
            var discoveredBooks by remember { mutableStateOf<List<DiscoveredBook>>(emptyList()) }
            var isImporting by remember { mutableStateOf(false) }
            var importError by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()

            fun startDeviceScan() {
                if (!checkStoragePermission() || isScanning) return
                scope.launch {
                    isScanning = true
                    try {
                        val found = withContext(Dispatchers.IO) {
                            BookScanner.scanDeviceBooks(this@MainActivity) { _, partial ->
                                runOnUiThread { discoveredBooks = partial }
                            }
                        }
                        discoveredBooks = found
                    } finally {
                        isScanning = false
                    }
                }
            }

            // Автоматически запускаем сканирование при открытии экрана поиска или сразу после выдачи разрешения
            LaunchedEffect(showDeviceScanner, hasStoragePermission) {
                if (showDeviceScanner && hasStoragePermission && discoveredBooks.isEmpty() && !isScanning) {
                    startDeviceScan()
                }
            }

            fun importUri(uri: Uri) {
                scope.launch {
                    isImporting = true
                    importError = null
                    try {
                        val book = withContext(Dispatchers.IO) {
                            val parsed = BookParser.parseFromUri(this@MainActivity, uri)
                            repo.saveNewBook(parsed)
                        }
                        showDeviceScanner = false
                        PlaybackController.refreshLibrary()
                        PlaybackController.openBook(this@MainActivity, book)
                    } catch (e: Exception) {
                        importError = "Не удалось открыть файл: ${e.localizedMessage ?: "неподдерживаемый формат"}"
                    } finally {
                        isImporting = false
                    }
                }
            }

            fun importDiscoveredBook(discovered: DiscoveredBook) {
                // Если эта книга уже в библиотеке — открываем существующую (сохраняем прогресс чтения!)
                val existing = library.firstOrNull { it.sourceFilePath == discovered.filePath }
                if (existing != null) {
                    showDeviceScanner = false
                    PlaybackController.openBook(this@MainActivity, existing)
                    return
                }
                scope.launch {
                    isImporting = true
                    importError = null
                    try {
                        val book = withContext(Dispatchers.IO) {
                            val parsed = BookParser.parseFromFile(this@MainActivity, File(discovered.filePath))
                            repo.saveNewBook(parsed)
                        }
                        showDeviceScanner = false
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
                when {
                    playbackState.currentBook != null -> {
                        BackHandler {
                            PlaybackController.closeBook(this@MainActivity)
                        }
                        ReaderScreen(
                            state = playbackState,
                            settings = settings,
                            onBack = { PlaybackController.closeBook(this@MainActivity) },
                            onTogglePlayPause = { PlaybackController.togglePlayPause(this@MainActivity) },
                            onPlayFromParagraph = { idx ->
                                PlaybackController.playFromParagraph(this@MainActivity, idx)
                            },
                            onPlayFromLastListened = {
                                PlaybackController.playFromLastListened(this@MainActivity)
                            },
                            onPrevParagraph = { PlaybackController.previousParagraph(this@MainActivity) },
                            onNextParagraph = { PlaybackController.nextParagraph(this@MainActivity) },
                            onParagraphClick = { idx ->
                                PlaybackController.jumpToParagraph(this@MainActivity, idx, autoPlay = true)
                            },
                            onReadingPositionChanged = { idx ->
                                PlaybackController.updateReadingPositionFromScroll(idx)
                            },
                            onToggleBookmark = { PlaybackController.toggleBookmark(this@MainActivity) },
                            onOpenSettings = { showSettings = true },
                            onClearError = { PlaybackController.clearError() }
                        )
                    }
                    showDeviceScanner -> {
                        BackHandler { showDeviceScanner = false }
                        val importedPaths = remember(library) {
                            library.mapNotNull { it.sourceFilePath }.toSet()
                        }
                        DeviceBooksScreen(
                            settings = settings,
                            hasPermission = hasStoragePermission,
                            isScanning = isScanning,
                            isImporting = isImporting,
                            discoveredBooks = discoveredBooks,
                            importedPaths = importedPaths,
                            onBack = { showDeviceScanner = false },
                            onRequestPermission = { requestAllFilesPermission() },
                            onRescan = { startDeviceScan() },
                            onPickManually = { filePickerLauncher.launch(arrayOf("*/*")) },
                            onSelectBook = { importDiscoveredBook(it) }
                        )
                    }
                    else -> {
                        LibraryScreen(
                            books = library,
                            settings = settings,
                            isImporting = isImporting,
                            importError = importError,
                            onClearImportError = { importError = null },
                            onScanDevice = { showDeviceScanner = true },
                            onPickBook = { filePickerLauncher.launch(arrayOf("*/*")) },
                            onOpenBook = { book -> PlaybackController.openBook(this@MainActivity, book) },
                            onContinueListening = { book ->
                                PlaybackController.openBook(this@MainActivity, book, autoPlay = true)
                            },
                            onDeleteBook = { book -> PlaybackController.deleteBook(this@MainActivity, book.id) },
                            onOpenSettings = { showSettings = true }
                        )
                    }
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

    override fun onResume() {
        super.onResume()
        hasStoragePermissionState.value = checkStoragePermission()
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

    private fun checkStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                startActivity(intent)
            }
        } else {
            legacyStoragePermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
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
