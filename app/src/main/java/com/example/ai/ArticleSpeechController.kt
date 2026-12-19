package com.example.ai

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

sealed interface SpeechState {
    data object Idle : SpeechState
    data object Initializing : SpeechState
    data class Playing(val progress: Float) : SpeechState
    data class Paused(val progress: Float) : SpeechState
    data object Unavailable : SpeechState
    data object Error : SpeechState
}

internal data class SpeechChunk(
    val text: String,
    val startOffset: Int,
)

/**
 * Splits article text into sentence-sized chunks with character offsets so pause/resume and
 * word-level progress stay smooth and deterministic.
 */
internal object SpeechChunkPlanner {
    private const val DEFAULT_MAX_CHUNK_CHARS = 280

    fun split(text: String, maxChunkLength: Int = DEFAULT_MAX_CHUNK_CHARS): List<SpeechChunk> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()

        val result = mutableListOf<SpeechChunk>()
        var cursor = 0
        val length = cleaned.length

        while (cursor < length) {
            // Skip leading whitespace while preserving true character offset.
            while (cursor < length && cleaned[cursor].isWhitespace()) cursor++
            if (cursor >= length) break

            val remaining = length - cursor
            val end = if (remaining <= maxChunkLength) {
                length
            } else {
                findSplitIndex(cleaned, cursor, (cursor + maxChunkLength).coerceAtMost(length))
            }

            val chunkText = cleaned.substring(cursor, end).trim()
            if (chunkText.isNotEmpty()) {
                result += SpeechChunk(text = chunkText, startOffset = cursor)
            }
            cursor = end
        }
        return result
    }

    fun progressForOffset(offset: Int, totalLength: Int): Float {
        if (totalLength <= 0) return 0f
        return (offset.toFloat() / totalLength.toFloat()).coerceIn(0f, 1f)
    }

    private fun findSplitIndex(text: String, start: Int, limit: Int): Int {
        val minPreferred = start + ((limit - start) * 0.35f).toInt()
        for (i in (limit - 1) downTo minPreferred) {
            val ch = text[i]
            if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') {
                return i + 1
            }
        }
        for (i in (limit - 1) downTo minPreferred) {
            if (text[i] == ';' || text[i] == ':') return i + 1
        }
        for (i in (limit - 1) downTo minPreferred) {
            if (text[i] == ',') return i + 1
        }
        for (i in (limit - 1) downTo start) {
            if (text[i].isWhitespace()) return i + 1
        }
        return limit
    }
}

/**
 * Reads article text aloud with Pause/Resume support using Android's default system TTS voice,
 * exposes a system [MediaSession] (lock screen, shade, Bluetooth/headset controls), requests
 * audio focus, and tracks smooth real-time progress.
 */
class ArticleSpeechController(private val context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private var isReleased = false
    private var pendingStart = false

    private var currentTitle: String = ""
    private var currentPublisher: String = ""
    private var fullText: String = ""
    private var chunks: List<SpeechChunk> = emptyList()
    private var currentCharOffset: Int = 0
    private var sessionId: String = ""
    private var lastUtteranceStartOffset: Int = 0
    private var totalUtterancesInRun: Int = 0
    private var completedUtterancesInRun: Int = 0

    private var mediaSession: MediaSession? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var receiverRegistered = false

    private val _state = MutableStateFlow<SpeechState>(SpeechState.Idle)
    val state: StateFlow<SpeechState> = _state.asStateFlow()

    private val mediaActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PLAY_PAUSE -> togglePlayPause(currentTitle, fullText, currentPublisher)
                ACTION_STOP -> stopAndReset()
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (_state.value is SpeechState.Playing) {
                    pause()
                }
            }
        }
    }

    fun togglePlayPause(title: String, body: String, publisher: String = "") {
        when (_state.value) {
            is SpeechState.Playing -> pause()
            is SpeechState.Initializing -> pause()
            is SpeechState.Paused -> {
                if (fullText.isNotEmpty() && title == currentTitle) {
                    resume()
                } else {
                    startNew(title, body, publisher)
                }
            }
            SpeechState.Idle, SpeechState.Error, SpeechState.Unavailable -> {
                startNew(title, body, publisher)
            }
        }
    }

    fun pause() {
        if (_state.value is SpeechState.Playing) {
            val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
            sessionId = ""
            runCatching { tts?.stop() }
            abandonAudioFocus()
            _state.value = SpeechState.Paused(progress)
            updateMediaSessionState(PlaybackState.STATE_PAUSED, progress)
            updateNotification(isPlaying = false)
        } else if (_state.value is SpeechState.Initializing) {
            pendingStart = false
            val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
            _state.value = if (currentCharOffset > 0) SpeechState.Paused(progress) else SpeechState.Idle
            updateMediaSessionState(PlaybackState.STATE_PAUSED, progress)
        }
    }

    fun resume() {
        if (fullText.isEmpty() || currentCharOffset >= fullText.length) {
            if (fullText.isNotEmpty()) {
                currentCharOffset = 0
                beginSpeakingFromCurrentOffset()
            }
            return
        }
        if (isInitialized && tts != null) {
            beginSpeakingFromCurrentOffset()
        } else {
            pendingStart = true
            _state.value = SpeechState.Initializing
            initTts()
        }
    }

    fun stopAndReset() {
        pendingStart = false
        sessionId = ""
        currentCharOffset = 0
        runCatching { tts?.stop() }
        abandonAudioFocus()
        cancelNotification()
        updateMediaSessionState(PlaybackState.STATE_STOPPED, 0f)
        if (_state.value !is SpeechState.Unavailable) {
            _state.value = SpeechState.Idle
        }
    }

    fun release() {
        isReleased = true
        stopAndReset()
        unregisterActionReceiver()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
        runCatching { tts?.shutdown() }
        tts = null
        isInitialized = false
    }

    private fun startNew(title: String, body: String, publisher: String) {
        val combined = buildString {
            if (title.isNotBlank()) {
                append(title.trim())
                append(". ")
            }
            append(body.trim())
        }
        if (combined.isBlank()) return

        currentTitle = title.trim()
        currentPublisher = publisher.trim().ifBlank { appContext.getString(R.string.app_name) }
        fullText = combined
        chunks = SpeechChunkPlanner.split(combined, maxChunkLength = maxChunkLen())
        currentCharOffset = 0

        ensureMediaSession()
        updateMediaMetadata()

        if (isInitialized && tts != null) {
            beginSpeakingFromCurrentOffset()
        } else {
            pendingStart = true
            _state.value = SpeechState.Initializing
            initTts()
        }
    }

    private fun maxChunkLen(): Int {
        val maxInput = runCatching { TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(4000)
        return maxInput.coerceAtMost(280).coerceAtLeast(120)
    }

    private fun initTts() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status ->
            if (isReleased) return@TextToSpeech
            if (status == TextToSpeech.SUCCESS) {
                isInitialized = true
                configureDefaultVoice()
                attachListener()
                if (pendingStart && fullText.isNotEmpty()) {
                    pendingStart = false
                    beginSpeakingFromCurrentOffset()
                } else {
                    _state.value = SpeechState.Idle
                }
            } else {
                isInitialized = false
                pendingStart = false
                _state.value = SpeechState.Unavailable
                updateMediaSessionState(PlaybackState.STATE_ERROR, 0f)
            }
        }
    }

    private fun configureDefaultVoice() {
        val engine = tts ?: return
        val locale = Locale.getDefault()
        val langResult = engine.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.US)
        }
        val defaultVoice: Voice? = runCatching { engine.defaultVoice }.getOrNull()
        if (defaultVoice != null) {
            runCatching { engine.voice = defaultVoice }
        } else {
            val bestVoice = runCatching {
                engine.voices
                    ?.filter { it.locale.language == locale.language }
                    ?.maxByOrNull { it.quality }
            }.getOrNull()
            if (bestVoice != null) {
                runCatching { engine.voice = bestVoice }
            }
        }
    }

    private fun attachListener() {
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                val parsed = parseUtteranceOffset(utteranceId) ?: return
                lastUtteranceStartOffset = parsed
                currentCharOffset = maxOf(currentCharOffset, parsed)
                val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
                _state.value = SpeechState.Playing(progress)
                updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                val base = parseUtteranceOffset(utteranceId) ?: lastUtteranceStartOffset
                val absoluteOffset = (base + start).coerceIn(0, fullText.length)
                currentCharOffset = maxOf(currentCharOffset, absoluteOffset)
                val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
                if (_state.value is SpeechState.Playing) {
                    _state.value = SpeechState.Playing(progress)
                    updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)
                }
            }

            override fun onDone(utteranceId: String?) {
                if (!matchesCurrentSession(utteranceId)) return
                completedUtterancesInRun++
                if (completedUtterancesInRun >= totalUtterancesInRun) {
                    currentCharOffset = 0
                    sessionId = ""
                    abandonAudioFocus()
                    cancelNotification()
                    _state.value = SpeechState.Idle
                    updateMediaSessionState(PlaybackState.STATE_STOPPED, 0f)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (!matchesCurrentSession(utteranceId)) return
                sessionId = ""
                abandonAudioFocus()
                _state.value = SpeechState.Error
                updateMediaSessionState(PlaybackState.STATE_ERROR, 0f)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (!matchesCurrentSession(utteranceId)) return
                sessionId = ""
                abandonAudioFocus()
                _state.value = SpeechState.Error
                updateMediaSessionState(PlaybackState.STATE_ERROR, 0f)
            }
        })
    }

    private fun beginSpeakingFromCurrentOffset() {
        val engine = tts ?: return
        if (chunks.isEmpty()) {
            _state.value = SpeechState.Idle
            return
        }

        // Find the chunk containing or immediately following currentCharOffset.
        val startIndex = chunks.indexOfFirst { chunk ->
            chunk.startOffset + chunk.text.length > currentCharOffset
        }.let { if (it < 0) 0 else it }

        val remainingChunks = chunks.subList(startIndex, chunks.size)
        if (remainingChunks.isEmpty()) {
            currentCharOffset = 0
            _state.value = SpeechState.Idle
            return
        }

        requestAudioFocus()
        ensureMediaSession()

        sessionId = UUID.randomUUID().toString()
        totalUtterancesInRun = remainingChunks.size
        completedUtterancesInRun = 0
        val initialProgress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
        _state.value = SpeechState.Playing(initialProgress)
        updateMediaSessionState(PlaybackState.STATE_PLAYING, initialProgress)
        updateNotification(isPlaying = true)

        remainingChunks.forEachIndexed { index, chunk ->
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            // For the resumed first chunk, slice from the exact saved word/character offset.
            val utteranceStart = if (index == 0 && currentCharOffset > chunk.startOffset) {
                currentCharOffset
            } else {
                chunk.startOffset
            }
            val textToSpeak = if (index == 0 && currentCharOffset > chunk.startOffset) {
                val sliceStart = (currentCharOffset - chunk.startOffset).coerceIn(0, chunk.text.length)
                chunk.text.substring(sliceStart).trim().ifEmpty { chunk.text }
            } else {
                chunk.text
            }
            val utteranceId = "${sessionId}|$utteranceStart"
            val result = engine.speak(textToSpeak, mode, null, utteranceId)
            if (result != TextToSpeech.SUCCESS) {
                _state.value = SpeechState.Error
                updateMediaSessionState(PlaybackState.STATE_ERROR, initialProgress)
                return
            }
        }
    }

    private fun matchesCurrentSession(utteranceId: String?): Boolean {
        return sessionId.isNotEmpty() && utteranceId?.startsWith("$sessionId|") == true
    }

    private fun parseUtteranceOffset(utteranceId: String?): Int? {
        if (!matchesCurrentSession(utteranceId)) return null
        return utteranceId?.substringAfter('|')?.toIntOrNull()
    }

    private fun ensureMediaSession() {
        if (mediaSession != null) return
        ensureNotificationChannel()
        registerActionReceiver()

        mediaSession = MediaSession(appContext, "DayfeedArticleSpeech").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    resume()
                }

                override fun onPause() {
                    pause()
                }

                override fun onStop() {
                    stopAndReset()
                }
            })
            val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            setSessionActivity(
                PendingIntent.getActivity(
                    appContext,
                    0,
                    openAppIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            isActive = true
        }
    }

    private fun updateMediaMetadata() {
        val session = mediaSession ?: return
        val estimatedDurationMs = estimateDurationMillis(fullText.length)
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, currentPublisher)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, estimatedDurationMs)
            .build()
        session.setMetadata(metadata)
    }

    private fun updateMediaSessionState(playbackState: Int, progress: Float) {
        val session = mediaSession ?: return
        val estimatedDurationMs = estimateDurationMillis(fullText.length)
        val positionMs = (estimatedDurationMs * progress.coerceIn(0f, 1f)).toLong()
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP

        val state = PlaybackState.Builder()
            .setActions(actions)
            .setState(playbackState, positionMs, if (playbackState == PlaybackState.STATE_PLAYING) 1f else 0f)
            .build()
        session.setPlaybackState(state)
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification(isPlaying: Boolean) {
        if (!canPostNotifications()) return
        val session = mediaSession ?: return

        val playPauseIntent = PendingIntent.getBroadcast(
            appContext,
            1,
            Intent(ACTION_PLAY_PAUSE).setPackage(appContext.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getBroadcast(
            appContext,
            2,
            Intent(ACTION_STOP).setPackage(appContext.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val contentIntent = PendingIntent.getActivity(
            appContext,
            3,
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val playPauseIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseLabel = appContext.getString(if (isPlaying) R.string.reader_pause else R.string.reader_resume)
        val stopLabel = appContext.getString(R.string.reader_stop)

        val notification = Notification.Builder(appContext, MEDIA_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(currentTitle)
            .setContentText(currentPublisher)
            .setContentIntent(contentIntent)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(playPauseIcon, playPauseLabel, playPauseIntent).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, stopLabel, stopIntent).build())
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1)
            )
            .build()

        runCatching { notificationManager.notify(NOTIFICATION_ID, notification) }
    }

    private fun cancelNotification() {
        runCatching { notificationManager.cancel(NOTIFICATION_ID) }
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            MEDIA_CHANNEL_ID,
            appContext.getString(R.string.media_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = appContext.getString(R.string.media_channel_description)
            setShowBadge(false)
        }
        runCatching { notificationManager.createNotificationChannel(channel) }
    }

    private fun registerActionReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_PLAY_PAUSE)
            addAction(ACTION_STOP)
        }
        ContextCompat.registerReceiver(
            appContext,
            mediaActionReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun unregisterActionReceiver() {
        if (!receiverRegistered) return
        runCatching { appContext.unregisterReceiver(mediaActionReceiver) }
        receiverRegistered = false
    }

    private fun requestAudioFocus() {
        val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
            .also { audioFocusRequest = it }
        runCatching { audioManager.requestAudioFocus(request) }
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
    }

    private fun estimateDurationMillis(charCount: Int): Long {
        // Average ~15 spoken characters per second (~150 wpm).
        return ((charCount / 15.0) * 1000.0).toLong().coerceAtLeast(1_000L)
    }

    companion object {
        private const val MEDIA_CHANNEL_ID = "dayfeed_media_playback"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_PLAY_PAUSE = "com.example.action.DAYFEED_MEDIA_PLAY_PAUSE"
        private const val ACTION_STOP = "com.example.action.DAYFEED_MEDIA_STOP"
    }
}
