package ru.voicereader.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.voicereader.app.MainActivity
import ru.voicereader.app.data.BookRepository
import ru.voicereader.app.model.BookMetadata
import ru.voicereader.app.model.PlaybackUiState
import ru.voicereader.app.model.ReaderSettings
import ru.voicereader.app.model.SleepTimerOption
import ru.voicereader.app.tts.SileroTtsEngine
import java.util.concurrent.atomic.AtomicLong

object PlaybackController {
    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    private val _settings = MutableStateFlow(ReaderSettings())
    val settings: StateFlow<ReaderSettings> = _settings.asStateFlow()

    private val _library = MutableStateFlow<List<BookMetadata>>(emptyList())
    val library: StateFlow<List<BookMetadata>> = _library.asStateFlow()

    private var repo: BookRepository? = null

    fun init(context: Context) {
        if (repo == null) {
            repo = BookRepository(context.applicationContext)
            _settings.value = repo!!.loadSettings()
            _library.value = repo!!.getBooks()
        }
    }

    fun refreshLibrary() {
        repo?.let { _library.value = it.getBooks() }
    }

    fun openBook(context: Context, book: BookMetadata, autoPlay: Boolean = false) {
        init(context)
        val current = _uiState.value.currentBook
        if (current?.id != book.id) {
            if (_uiState.value.isPlaying) {
                sendAction(context, ReaderPlaybackService.ACTION_PAUSE)
            }
            val paragraphs = repo!!.loadParagraphs(book.id)
            val chapters = repo!!.loadChapters(book.id, paragraphs)
            val bookmarks = repo!!.loadBookmarks(book.id)
            val safeIndex = book.currentParagraph.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
            val safeChunk = if (book.isFinished) 0 else book.currentChunk.coerceAtLeast(0)
            val safeListened = if (book.lastListenedParagraph in paragraphs.indices) book.lastListenedParagraph else -1
            _uiState.value = PlaybackUiState(
                currentBook = book,
                paragraphs = paragraphs,
                chapters = chapters,
                bookmarks = bookmarks,
                currentParagraphIndex = safeIndex,
                currentChunkIndex = safeChunk,
                lastListenedParagraph = safeListened,
                isPlaying = false
            )
            repo!!.updateProgress(book.id, safeIndex, safeChunk, book.isFinished)
            refreshLibrary()
        }
        if (autoPlay && !_uiState.value.isPlaying) {
            sendAction(context, ReaderPlaybackService.ACTION_PLAY)
        }
    }

    fun closeBook(context: Context) {
        if (_uiState.value.isPlaying) {
            sendAction(context, ReaderPlaybackService.ACTION_STOP)
        }
        _uiState.value = PlaybackUiState()
        refreshLibrary()
    }

    fun deleteBook(context: Context, bookId: String) {
        init(context)
        if (_uiState.value.currentBook?.id == bookId) {
            closeBook(context)
        }
        repo!!.deleteBook(bookId)
        refreshLibrary()
    }

    fun toggleBookmark(context: Context) {
        init(context)
        val state = _uiState.value
        val book = state.currentBook ?: return
        val idx = state.currentParagraphIndex
        val preview = state.paragraphs.getOrNull(idx).orEmpty()
        val updated = repo!!.toggleBookmark(book.id, idx, preview)
        _uiState.update { it.copy(bookmarks = updated) }
    }

    fun togglePlayPause(context: Context) {
        if (_uiState.value.isPlaying) {
            sendAction(context, ReaderPlaybackService.ACTION_PAUSE)
        } else {
            sendAction(context, ReaderPlaybackService.ACTION_PLAY)
        }
    }

    fun nextParagraph(context: Context) {
        val state = _uiState.value
        if (state.paragraphs.isEmpty()) return
        val nextIdx = (state.currentParagraphIndex + 1).coerceIn(0, state.paragraphs.lastIndex)
        updatePosition(nextIdx, chunkIndex = 0, isFinished = false, requestScroll = true)
        if (state.isPlaying) {
            sendAction(context, ReaderPlaybackService.ACTION_RESTART)
        }
    }

    fun previousParagraph(context: Context) {
        val state = _uiState.value
        if (state.paragraphs.isEmpty()) return
        val prevIdx = (state.currentParagraphIndex - 1).coerceIn(0, state.paragraphs.lastIndex)
        updatePosition(prevIdx, chunkIndex = 0, isFinished = false, requestScroll = true)
        if (state.isPlaying) {
            sendAction(context, ReaderPlaybackService.ACTION_RESTART)
        }
    }

    fun jumpToParagraph(context: Context, index: Int, autoPlay: Boolean = true) {
        val state = _uiState.value
        if (state.paragraphs.isEmpty()) return
        val safe = index.coerceIn(0, state.paragraphs.lastIndex)
        val wasPlaying = state.isPlaying
        updatePosition(safe, chunkIndex = 0, isFinished = false, requestScroll = true, markAsListened = autoPlay || wasPlaying)
        if (autoPlay || wasPlaying) {
            sendAction(context, ReaderPlaybackService.ACTION_PLAY)
        }
    }

    fun playFromParagraph(context: Context, index: Int) {
        val state = _uiState.value
        if (state.paragraphs.isEmpty()) return
        val safe = index.coerceIn(0, state.paragraphs.lastIndex)
        val keepChunk = if (safe == state.lastListenedParagraph) {
            state.currentBook?.lastListenedChunk ?: 0
        } else {
            0
        }
        updatePosition(safe, chunkIndex = keepChunk, isFinished = false, requestScroll = false, markAsListened = true)
        sendAction(context, ReaderPlaybackService.ACTION_PLAY)
    }

    fun playFromLastListened(context: Context) {
        val state = _uiState.value
        if (state.paragraphs.isEmpty()) return
        val target = if (state.lastListenedParagraph in state.paragraphs.indices) {
            state.lastListenedParagraph
        } else {
            state.currentParagraphIndex
        }
        val chunk = state.currentBook?.lastListenedChunk ?: 0
        updatePosition(target, chunkIndex = chunk, isFinished = false, requestScroll = true, markAsListened = true)
        sendAction(context, ReaderPlaybackService.ACTION_PLAY)
    }

    /**
     * Обновляет позицию чтения при прокрутке текста глазами (когда озвучка на паузе),
     * не вызывая обратную программную прокрутку экрана и не затирая место последнего прослушивания.
     */
    fun updateReadingPositionFromScroll(paragraphIndex: Int) {
        val state = _uiState.value
        if (state.isPlaying || state.paragraphs.isEmpty()) return
        val safe = paragraphIndex.coerceIn(0, state.paragraphs.lastIndex)
        if (safe == state.currentParagraphIndex) return
        updatePosition(safe, chunkIndex = 0, isFinished = false, requestScroll = false, markAsListened = false)
    }

    fun setSleepTimer(context: Context, option: SleepTimerOption) {
        _uiState.update {
            it.copy(
                sleepTimer = option,
                sleepTimerRemainingSec = option.minutes?.takeIf { m -> m > 0 }?.times(60)
            )
        }
        sendAction(context, ReaderPlaybackService.ACTION_UPDATE_TIMER)
    }

    fun previewVoice(context: Context) {
        sendAction(context, ReaderPlaybackService.ACTION_SAMPLE_VOICE)
    }

    fun updateSettings(context: Context, transform: (ReaderSettings) -> ReaderSettings) {
        init(context)
        val old = _settings.value
        val updated = transform(old)
        _settings.value = updated
        repo!!.saveSettings(updated)
        if (_uiState.value.isPlaying && (old.voice != updated.voice || old.speed != updated.speed)) {
            sendAction(context, ReaderPlaybackService.ACTION_RESTART)
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    internal fun updateState(transform: (PlaybackUiState) -> PlaybackUiState) {
        _uiState.update(transform)
    }

    internal fun updatePosition(
        paragraphIndex: Int,
        chunkIndex: Int,
        isFinished: Boolean = false,
        requestScroll: Boolean = false,
        markAsListened: Boolean = false
    ) {
        val book = _uiState.value.currentBook ?: return
        val newListenedParagraph = if (markAsListened) paragraphIndex else book.lastListenedParagraph
        val newListenedChunk = if (markAsListened) chunkIndex else book.lastListenedChunk
        _uiState.update {
            val changedParagraph = it.currentParagraphIndex != paragraphIndex
            it.copy(
                currentParagraphIndex = paragraphIndex,
                currentChunkIndex = chunkIndex,
                lastListenedParagraph = newListenedParagraph,
                programmaticScrollToken = if (requestScroll && (changedParagraph || it.programmaticScrollToken == 0L)) {
                    it.programmaticScrollToken + 1L
                } else {
                    it.programmaticScrollToken
                },
                currentBook = book.copy(
                    currentParagraph = paragraphIndex,
                    currentChunk = chunkIndex,
                    lastListenedParagraph = newListenedParagraph,
                    lastListenedChunk = newListenedChunk,
                    isFinished = isFinished
                )
            )
        }
        repo?.updateProgress(
            bookId = book.id,
            paragraphIndex = paragraphIndex,
            chunkIndex = chunkIndex,
            isFinished = isFinished,
            lastListenedParagraph = if (markAsListened) paragraphIndex else null,
            lastListenedChunk = if (markAsListened) chunkIndex else null
        )
        refreshLibrary()
    }

    private fun sendAction(context: Context, action: String) {
        try {
            val intent = Intent(context.applicationContext, ReaderPlaybackService::class.java).apply {
                this.action = action
            }
            if (action == ReaderPlaybackService.ACTION_PLAY || action == ReaderPlaybackService.ACTION_RESTART) {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } else {
                context.applicationContext.startService(intent)
            }
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    errorMessage = "Не удалось запустить озвучку: ${t.localizedMessage ?: t.javaClass.simpleName}"
                )
            }
        }
    }
}

class ReaderPlaybackService : Service() {

    private data class PreparedAudio(
        val paragraphIndex: Int,
        val chunkIndex: Int,
        val pcm16: ShortArray,
        val sampleRate: Int
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var ttsEngine: SileroTtsEngine
    private lateinit var audioManager: AudioManager
    private var mediaSession: MediaSessionCompat? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val playbackGeneration = AtomicLong(0)
    private var playbackJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var sampleJob: Job? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var noisyReceiverRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pausePlayback()
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> pausePlayback()
        }
    }

    override fun onCreate() {
        super.onCreate()
        PlaybackController.init(this)
        ttsEngine = SileroTtsEngine(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createNotificationChannel()
        setupMediaSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY, ACTION_RESTART -> {
                startForegroundCompat(isPlaying = true)
                startPlayback()
            }
            ACTION_PAUSE -> pausePlayback()
            ACTION_NEXT -> shiftParagraph(+1)
            ACTION_PREV -> shiftParagraph(-1)
            ACTION_UPDATE_TIMER -> configureSleepTimer()
            ACTION_SAMPLE_VOICE -> playVoiceSample()
            ACTION_STOP -> {
                pausePlayback()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        pausePlayback()
        sampleJob?.cancel()
        serviceScope.cancel()
        ttsEngine.release()
        mediaSession?.release()
        super.onDestroy()
    }

    private fun startForegroundCompat(isPlaying: Boolean) {
        try {
            val notification = buildNotification(isPlaying)
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (_: Throwable) {
        }
    }

    private fun shiftParagraph(delta: Int) {
        val state = PlaybackController.uiState.value
        if (state.paragraphs.isEmpty()) return
        val nextIdx = (state.currentParagraphIndex + delta).coerceIn(0, state.paragraphs.lastIndex)
        val wasPlaying = state.isPlaying
        PlaybackController.updatePosition(nextIdx, chunkIndex = 0, isFinished = false, requestScroll = true)
        if (wasPlaying) {
            startPlayback()
        } else {
            updateNotification(isPlaying = false)
        }
    }

    private fun configureSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        val state = PlaybackController.uiState.value
        val mins = state.sleepTimer.minutes
        if (mins == null || mins <= 0 || !state.isPlaying) return

        var remaining = state.sleepTimerRemainingSec ?: (mins * 60)
        sleepTimerJob = serviceScope.launch {
            while (remaining > 0 && isActive) {
                PlaybackController.updateState { it.copy(sleepTimerRemainingSec = remaining) }
                delay(1000L)
                remaining--
            }
            if (isActive) {
                PlaybackController.updateState {
                    it.copy(
                        sleepTimer = SleepTimerOption.OFF,
                        sleepTimerRemainingSec = null,
                        statusMessage = "Таймер сна остановил чтение"
                    )
                }
                pausePlayback(keepStatusMessage = true)
            }
        }
    }

    private fun playVoiceSample() {
        if (PlaybackController.uiState.value.isPlaying) {
            pausePlayback()
        }
        sampleJob?.cancel()
        val settings = PlaybackController.settings.value
        sampleJob = serviceScope.launch {
            PlaybackController.updateState { it.copy(isTestingVoice = true, errorMessage = null) }
            try {
                ttsEngine.ensureLoaded()
                val pcm = ttsEngine.synthesizePcm16(
                    rawText = "Здравствуйте! Так звучит голос ${settings.voice.displayName}.",
                    voice = settings.voice,
                    speed = settings.speed,
                    cancelled = { !isActive }
                )
                if (pcm != null && pcm.isNotEmpty() && isActive) {
                    playPcm16(pcm, SileroTtsEngine.SAMPLE_RATE) { isActive }
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                PlaybackController.updateState {
                    it.copy(errorMessage = "Ошибка примера: ${t.localizedMessage ?: t.javaClass.simpleName}")
                }
            } finally {
                PlaybackController.updateState { it.copy(isTestingVoice = false) }
            }
        }
    }

    private fun startPlayback() {
        val state = PlaybackController.uiState.value
        if (state.paragraphs.isEmpty() || state.currentBook == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            return
        }

        sampleJob?.cancel()
        // Увеличиваем поколение ДО отмены старой корутины — её finally не тронет ресурсы нового воспроизведения!
        val gen = playbackGeneration.incrementAndGet()
        playbackJob?.cancel()
        playbackJob = null
        releaseActiveTrack()

        if (!requestAudioFocus()) {
            PlaybackController.updateState {
                it.copy(isPlaying = false, errorMessage = "Не удалось получить доступ к звуку")
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            return
        }

        registerNoisyReceiver()
        acquireWakeLock()

        val startIndex = state.currentParagraphIndex.coerceIn(0, state.paragraphs.lastIndex)
        val startChunk = state.currentChunkIndex.coerceAtLeast(0)
        val paragraphs = state.paragraphs
        val chapters = state.chapters
        val settings = PlaybackController.settings.value

        // Определяем индекс начала следующей главы (для таймера «До конца главы»)
        val nextChapterStart = chapters.firstOrNull { it.paragraphIndex > startIndex }?.paragraphIndex

        PlaybackController.updateState {
            it.copy(
                isPlaying = true,
                isSynthesizing = true,
                errorMessage = null,
                statusMessage = "Подготовка голоса ${settings.voice.displayName}..."
            )
        }
        updateNotification(isPlaying = true)
        updateMediaSessionState(isPlaying = true)
        configureSleepTimer()

        playbackJob = serviceScope.launch {
            val channel = Channel<PreparedAudio>(capacity = 1)

            val producer = launch(Dispatchers.Default) {
                try {
                    if (playbackGeneration.get() != gen) return@launch
                    PlaybackController.updateState {
                        it.copy(isModelLoading = true, statusMessage = "Загрузка голоса ${settings.voice.displayName}...")
                    }
                    ttsEngine.ensureLoaded()
                    if (playbackGeneration.get() != gen) return@launch
                    PlaybackController.updateState {
                        it.copy(isModelLoading = false, statusMessage = null)
                    }

                    for (pIdx in startIndex until paragraphs.size) {
                        if (!isActive || playbackGeneration.get() != gen) break

                        // Проверка таймера «До конца главы»
                        val timerMode = PlaybackController.uiState.value.sleepTimer
                        if (timerMode == SleepTimerOption.END_OF_CHAPTER &&
                            nextChapterStart != null && pIdx >= nextChapterStart
                        ) {
                            break
                        }

                        val chunks = SileroTtsEngine.splitIntoChunks(paragraphs[pIdx])
                        if (chunks.isEmpty()) continue
                        val firstChunk = if (pIdx == startIndex) startChunk.coerceIn(0, chunks.lastIndex) else 0

                        for (cIdx in firstChunk until chunks.size) {
                            if (!isActive || playbackGeneration.get() != gen) break
                            val pcm = ttsEngine.synthesizePcm16(
                                rawText = chunks[cIdx],
                                voice = settings.voice,
                                speed = settings.speed,
                                cancelled = { !isActive || playbackGeneration.get() != gen }
                            )
                            if (pcm != null && pcm.isNotEmpty() && isActive && playbackGeneration.get() == gen) {
                                channel.send(
                                    PreparedAudio(
                                        paragraphIndex = pIdx,
                                        chunkIndex = cIdx,
                                        pcm16 = pcm,
                                        sampleRate = SileroTtsEngine.SAMPLE_RATE
                                    )
                                )
                            }
                        }
                    }
                } catch (_: CancellationException) {
                    // Нормальная остановка
                } catch (t: Throwable) {
                    if (playbackGeneration.get() == gen) {
                        PlaybackController.updateState {
                            it.copy(
                                isPlaying = false,
                                isSynthesizing = false,
                                isModelLoading = false,
                                statusMessage = null,
                                errorMessage = "Ошибка озвучки: ${t.localizedMessage ?: t.javaClass.simpleName}"
                            )
                        }
                    }
                } finally {
                    channel.close()
                }
            }

            try {
                var lastParagraph = -1
                var playedChunks = 0
                for (prepared in channel) {
                    if (!isActive || playbackGeneration.get() != gen) break
                    PlaybackController.updatePosition(
                        paragraphIndex = prepared.paragraphIndex,
                        chunkIndex = prepared.chunkIndex,
                        isFinished = false,
                        requestScroll = prepared.paragraphIndex != lastParagraph,
                        markAsListened = true
                    )
                    if (prepared.paragraphIndex != lastParagraph) {
                        lastParagraph = prepared.paragraphIndex
                        updateNotification(isPlaying = true)
                    }
                    PlaybackController.updateState { it.copy(isSynthesizing = false, statusMessage = null) }
                    playPcm16(prepared.pcm16, prepared.sampleRate) {
                        isActive && playbackGeneration.get() == gen
                    }
                    playedChunks++
                }

                if (isActive && playbackGeneration.get() == gen && PlaybackController.uiState.value.errorMessage == null) {
                    val stoppedByChapterTimer =
                        PlaybackController.uiState.value.sleepTimer == SleepTimerOption.END_OF_CHAPTER &&
                            nextChapterStart != null

                    if (stoppedByChapterTimer) {
                        PlaybackController.updatePosition(nextChapterStart!!, chunkIndex = 0, isFinished = false)
                        PlaybackController.updateState {
                            it.copy(
                                isPlaying = false,
                                isSynthesizing = false,
                                sleepTimer = SleepTimerOption.OFF,
                                sleepTimerRemainingSec = null,
                                statusMessage = "Глава прочитана (таймер сна)"
                            )
                        }
                    } else if (playedChunks == 0) {
                        PlaybackController.updateState {
                            it.copy(
                                isPlaying = false,
                                isSynthesizing = false,
                                errorMessage = "Не удалось озвучить текст (0 фрагментов)"
                            )
                        }
                    } else {
                        PlaybackController.updatePosition(
                            paragraphIndex = paragraphs.lastIndex,
                            chunkIndex = 0,
                            isFinished = true
                        )
                        PlaybackController.updateState {
                            it.copy(
                                isPlaying = false,
                                isSynthesizing = false,
                                statusMessage = "Книга прочитана до конца"
                            )
                        }
                    }
                    updateMediaSessionState(isPlaying = false)
                    updateNotification(isPlaying = false)
                    ServiceCompat.stopForeground(this@ReaderPlaybackService, ServiceCompat.STOP_FOREGROUND_DETACH)
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                if (playbackGeneration.get() == gen) {
                    PlaybackController.updateState {
                        it.copy(
                            isPlaying = false,
                            isSynthesizing = false,
                            isModelLoading = false,
                            statusMessage = null,
                            errorMessage = "Ошибка воспроизведения: ${t.localizedMessage ?: t.javaClass.simpleName}"
                        )
                    }
                }
            } finally {
                producer.cancel()
                // Освобождаем общие ресурсы ТОЛЬКО если не было запущено новое воспроизведение!
                if (playbackGeneration.get() == gen) {
                    sleepTimerJob?.cancel()
                    sleepTimerJob = null
                    releaseActiveTrack()
                    releaseWakeLock()
                    abandonAudioFocus()
                    unregisterNoisyReceiver()
                }
            }
        }
    }

    private fun playPcm16(samples: ShortArray, sampleRate: Int, isRunning: () -> Boolean) {
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBufBytes * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IllegalStateException("AudioTrack не инициализирован (state=${track.state})")
        }

        activeTrack = track
        try {
            track.setVolume(AudioTrack.getMaxVolume())
            track.play()
            var offset = 0
            val step = 4096
            while (offset < samples.size && isRunning()) {
                val count = minOf(step, samples.size - offset)
                val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    throw IllegalStateException("Ошибка записи AudioTrack: код $written")
                }
                if (written == 0) break
                offset += written
            }
            if (isRunning()) {
                val silence = ShortArray((sampleRate * 0.14f).toInt())
                track.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING)
            }
        } finally {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
            } catch (_: Exception) {
            }
            try {
                track.release()
            } catch (_: Exception) {
            }
            if (activeTrack === track) {
                activeTrack = null
            }
        }
    }

    private fun pausePlayback(keepStatusMessage: Boolean = false) {
        playbackGeneration.incrementAndGet()
        playbackJob?.cancel()
        playbackJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        releaseActiveTrack()
        releaseWakeLock()
        abandonAudioFocus()
        unregisterNoisyReceiver()

        PlaybackController.updateState {
            it.copy(
                isPlaying = false,
                isSynthesizing = false,
                isModelLoading = false,
                statusMessage = if (keepStatusMessage) it.statusMessage else null
            )
        }
        updateMediaSessionState(isPlaying = false)
        if (PlaybackController.uiState.value.currentBook != null) {
            updateNotification(isPlaying = false)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
    }

    private fun releaseActiveTrack() {
        val t = activeTrack
        activeTrack = null
        if (t != null) {
            try {
                t.pause()
                t.flush()
                t.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (_: Exception) {
            true
        }
    }

    private fun abandonAudioFocus() {
        try {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } catch (_: Exception) {
        }
        audioFocusRequest = null
    }

    private fun registerNoisyReceiver() {
        if (!noisyReceiverRegistered) {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(noisyReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(noisyReceiver, filter)
            }
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (noisyReceiverRegistered) {
            try {
                unregisterReceiver(noisyReceiver)
            } catch (_: Exception) {
            }
            noisyReceiverRegistered = false
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceReader::PlaybackWakeLock")
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(4 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            try {
                wakeLock?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun setupMediaSession() {
        mediaSession = MediaSessionCompat(this, "VoiceReaderSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = startPlayback()
                override fun onPause() = pausePlayback()
                override fun onSkipToNext() = shiftParagraph(+1)
                override fun onSkipToPrevious() = shiftParagraph(-1)
                override fun onStop() = pausePlayback()
            })
            isActive = true
        }
    }

    private fun updateMediaSessionState(isPlaying: Boolean) {
        val state = PlaybackController.uiState.value
        val book = state.currentBook
        mediaSession?.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, book?.title ?: "Голосовая Читалка")
                .putString(
                    MediaMetadataCompat.METADATA_KEY_ARTIST,
                    book?.author?.ifBlank { "Абзац ${state.currentParagraphIndex + 1} из ${state.paragraphs.size}" }
                        ?: ""
                )
                .build()
        )
        val pbState = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        mediaSession?.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_STOP
                )
                .setState(pbState, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
                .build()
        )
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Озвучивание книги",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Управление чтением книги вслух"
            setShowBadge(false)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(isPlaying: Boolean) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(isPlaying))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(isPlaying: Boolean): Notification {
        val state = PlaybackController.uiState.value
        val bookTitle = state.currentBook?.title ?: "Голосовая Читалка"
        val subText = if (state.paragraphs.isNotEmpty()) {
            "Абзац ${state.currentParagraphIndex + 1} из ${state.paragraphs.size}"
        } else {
            "Оффлайн-озвучка"
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevIntent = servicePendingIntent(ACTION_PREV, 1)
        val toggleIntent = servicePendingIntent(if (isPlaying) ACTION_PAUSE else ACTION_PLAY, 2)
        val nextIntent = servicePendingIntent(ACTION_NEXT, 3)

        val toggleIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val toggleLabel = if (isPlaying) "Пауза" else "Читать"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(bookTitle)
            .setContentText(subText)
            .setContentIntent(openIntent)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Назад", prevIntent)
            .addAction(toggleIcon, toggleLabel, toggleIntent)
            .addAction(android.R.drawable.ic_media_next, "Вперёд", nextIntent)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, ReaderPlaybackService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val ACTION_PLAY = "ru.voicereader.app.PLAY"
        const val ACTION_PAUSE = "ru.voicereader.app.PAUSE"
        const val ACTION_NEXT = "ru.voicereader.app.NEXT"
        const val ACTION_PREV = "ru.voicereader.app.PREV"
        const val ACTION_RESTART = "ru.voicereader.app.RESTART"
        const val ACTION_STOP = "ru.voicereader.app.STOP"
        const val ACTION_UPDATE_TIMER = "ru.voicereader.app.UPDATE_TIMER"
        const val ACTION_SAMPLE_VOICE = "ru.voicereader.app.SAMPLE_VOICE"

        private const val CHANNEL_ID = "voice_reader_playback"
        private const val NOTIFICATION_ID = 1001
    }
}
