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
import android.os.Handler
import android.os.Looper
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
    data class Playing(
        val progress: Float,
        val highlightStart: Int = -1,
        val highlightEnd: Int = -1,
        val isFallbackTiming: Boolean = false,
    ) : SpeechState

    data class Paused(
        val progress: Float,
        val highlightStart: Int = -1,
        val highlightEnd: Int = -1,
    ) : SpeechState

    data object Unavailable : SpeechState
    data class Error(val message: String? = null) : SpeechState
}

data class SpeechWordRange(
    val start: Int,
    val end: Int,
)

data class SpeechTextSegment(
    val blockIndex: Int,
    val isTitle: Boolean,
    val text: String,
    val startOffset: Int,
    val endOffset: Int,
)

data class SpeechDocument(
    val title: String,
    val fullText: String,
    val segments: List<SpeechTextSegment>,
) {
    val isEmpty: Boolean get() = fullText.isBlank()

    companion object {
        val Empty = SpeechDocument(title = "", fullText = "", segments = emptyList())
    }
}

internal data class SpeechChunk(
    val text: String,
    val startOffset: Int,
)

/**
 * Splits article text into sentence-sized chunks with character offsets and computes word ranges
 * so pause/resume and word-level highlighting stay smooth across all Android TTS engines.
 */
internal object SpeechChunkPlanner {
    private const val DEFAULT_MAX_CHUNK_CHARS = 280
    private const val BASE_CHARS_PER_SEC = 14.8

    fun buildDocument(
        title: String,
        bodyBlocks: List<Pair<Int, String>>,
    ): SpeechDocument {
        val cleanTitle = title.trim()
        val builder = StringBuilder()
        val segments = mutableListOf<SpeechTextSegment>()

        if (cleanTitle.isNotEmpty()) {
            val start = builder.length
            builder.append(cleanTitle)
            val end = builder.length
            segments += SpeechTextSegment(
                blockIndex = -1,
                isTitle = true,
                text = cleanTitle,
                startOffset = start,
                endOffset = end,
            )
        }

        bodyBlocks.forEach { (blockIndex, rawText) ->
            val clean = rawText.trim()
            if (clean.isEmpty()) return@forEach
            if (builder.isNotEmpty()) {
                builder.append("\n\n")
            }
            val start = builder.length
            builder.append(clean)
            val end = builder.length
            segments += SpeechTextSegment(
                blockIndex = blockIndex,
                isTitle = false,
                text = clean,
                startOffset = start,
                endOffset = end,
            )
        }

        return SpeechDocument(
            title = cleanTitle,
            fullText = builder.toString(),
            segments = segments,
        )
    }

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

    fun wordRanges(text: String, baseOffset: Int = 0): List<SpeechWordRange> {
        if (text.isEmpty()) return emptyList()
        val ranges = mutableListOf<SpeechWordRange>()
        var i = 0
        val length = text.length
        while (i < length) {
            while (i < length && text[i].isWhitespace()) i++
            if (i >= length) break
            val wordStart = i
            while (i < length && !text[i].isWhitespace()) i++
            ranges += SpeechWordRange(start = baseOffset + wordStart, end = baseOffset + i)
        }
        return ranges
    }

    fun expandToWordBounds(fullText: String, start: Int, end: Int): SpeechWordRange {
        if (fullText.isEmpty()) return SpeechWordRange(0, 0)
        val safeStart = start.coerceIn(0, fullText.length - 1)
        if (end > start && start >= 0 && start < fullText.length) {
            var s = start.coerceIn(0, fullText.length - 1)
            var e = end.coerceIn(s + 1, fullText.length)
            while (s < e && fullText[s].isWhitespace()) s++
            while (e > s && fullText[e - 1].isWhitespace()) e--
            if (e > s) return SpeechWordRange(s, e)
        }
        var s = safeStart
        var e = safeStart
        while (s > 0 && !fullText[s - 1].isWhitespace()) s--
        while (e < fullText.length && !fullText[e].isWhitespace()) e++
        if (e <= s) {
            e = (s + 1).coerceAtMost(fullText.length)
        }
        return SpeechWordRange(s, e)
    }

    fun firstWordAtOrAfter(fullText: String, offset: Int): SpeechWordRange? {
        if (fullText.isEmpty()) return null
        var s = offset.coerceIn(0, fullText.length)
        while (s < fullText.length && fullText[s].isWhitespace()) s++
        if (s >= fullText.length) return null
        var e = s
        while (e < fullText.length && !fullText[e].isWhitespace()) e++
        return SpeechWordRange(s, e)
    }

    fun estimateWordDurationMs(word: String, speechRate: Float = 1f): Long {
        val safeRate = speechRate.coerceIn(0.5f, 2.5f)
        val charWeight = word.length.coerceIn(2, 16)
        val baseMs = (charWeight / BASE_CHARS_PER_SEC) * 1000.0
        val punctuationBonus = when (word.lastOrNull()) {
            '.', '!', '?' -> 210.0
            ';', ':', '—' -> 130.0
            ',' -> 90.0
            else -> 0.0
        }
        return (((baseMs + punctuationBonus) / safeRate).toLong()).coerceIn(95L, 1_100L)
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
 * Reads article text aloud using Android's system TextToSpeech with resilient cross-OEM engine
 * discovery, language/voice fallbacks, MediaSession + audio focus management, and smooth
 * word-level highlighting (falling back to estimated timing if an OEM engine omits onRangeStart).
 */
class ArticleSpeechController(
    private val context: Context,
    private val geminiSynthesizer: GeminiTtsSynthesizer = GeminiTtsSynthesizer(context.applicationContext),
    initialVoiceId: String = ReaderVoices.DEFAULT_VOICE_ID,
) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val geminiPlayer = GeminiAudioPlayer(geminiSynthesizer)
    private var selectedVoiceId: String = ReaderVoices.normalizeVoiceId(initialVoiceId)
    private var activePlaybackUsesGemini: Boolean = false
    private var isPreviewActive: Boolean = false
    private var pendingPreviewVoiceId: String? = null
    private var pendingPreviewText: String? = null

    private var tts: TextToSpeech? = null
    private var initGeneration = 0
    private var candidateEngines: List<String?> = emptyList()
    private var nextEngineIndex = 0
    private var isInitialized = false
    private var isReleased = false
    private var pendingStart = false
    private var hasRetriedSpeakFailure = false

    private var currentTitle: String = ""
    private var currentPublisher: String = ""
    private var currentDocument: SpeechDocument = SpeechDocument.Empty
    private var fullText: String = ""
    private var chunks: List<SpeechChunk> = emptyList()
    private var currentCharOffset: Int = 0
    private var currentHighlightStart: Int = -1
    private var currentHighlightEnd: Int = -1
    private var sessionId: String = ""
    private var totalUtterancesInRun: Int = 0
    private var completedUtterancesInRun: Int = 0

    // Per-utterance word highlighting & OEM fallback state (main thread).
    private var activeUtteranceId: String = ""
    private var activeUtteranceStartOffset: Int = 0
    private var activeUtteranceText: String = ""
    private var activeUtteranceReceivedRange: Boolean = false
    private var engineReportsWordRanges: Boolean = false
    private var activeWordRanges: List<SpeechWordRange> = emptyList()
    private var activeWordIndex: Int = 0

    private var mediaSession: MediaSession? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var receiverRegistered = false

    private val _state = MutableStateFlow<SpeechState>(SpeechState.Idle)
    val state: StateFlow<SpeechState> = _state.asStateFlow()

    private val _availableSystemVoices = MutableStateFlow<List<ReaderVoice.SystemTts>>(emptyList())
    val availableSystemVoices: StateFlow<List<ReaderVoice.SystemTts>> = _availableSystemVoices.asStateFlow()

    private val _previewingVoiceId = MutableStateFlow<String?>(null)
    val previewingVoiceId: StateFlow<String?> = _previewingVoiceId.asStateFlow()

    private val _previewError = MutableStateFlow<String?>(null)
    val previewError: StateFlow<String?> = _previewError.asStateFlow()

    var onNaturalCompletion: (() -> Unit)? = null
    var onSkipNext: (() -> Unit)? = null
    var onSkipPrevious: (() -> Unit)? = null
    var onMediaStopRequested: (() -> Unit)? = null
    var keepSessionAliveOnNaturalCompletion: Boolean = false

    private val initTimeoutRunnable = Runnable {
        if (!isReleased && !isInitialized && pendingStart) {
            tryNextEngineOrFail()
        }
    }

    private val fallbackWordRunnable = object : Runnable {
        override fun run() {
            if (isReleased || _state.value !is SpeechState.Playing) return
            if (activeUtteranceReceivedRange) return
            val words = activeWordRanges
            if (activeWordIndex >= words.size) return

            val word = words[activeWordIndex]
            currentCharOffset = maxOf(currentCharOffset, word.start)
            currentHighlightStart = word.start
            currentHighlightEnd = word.end
            val progress = SpeechChunkPlanner.progressForOffset(word.start, fullText.length)
            _state.value = SpeechState.Playing(
                progress = progress,
                highlightStart = word.start,
                highlightEnd = word.end,
                isFallbackTiming = true,
            )
            updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)

            val wordText = runCatching {
                fullText.substring(word.start.coerceIn(0, fullText.length), word.end.coerceIn(0, fullText.length))
            }.getOrDefault("")
            activeWordIndex++
            if (activeWordIndex < words.size) {
                mainHandler.postDelayed(
                    this,
                    SpeechChunkPlanner.estimateWordDurationMs(wordText, DEFAULT_SPEECH_RATE),
                )
            }
        }
    }

    private val mediaActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PLAY_PAUSE -> {
                    if (currentDocument.isEmpty) {
                        togglePlayPause(currentTitle, fullText, currentPublisher)
                    } else {
                        togglePlayPause(currentDocument, currentPublisher)
                    }
                }
                ACTION_NEXT -> onSkipNext?.invoke()
                ACTION_PREVIOUS -> onSkipPrevious?.invoke()
                ACTION_STOP -> {
                    onMediaStopRequested?.invoke()
                    stopAndReset()
                }
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    if (_state.value is SpeechState.Playing) {
                        pause()
                    }
                }
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                mainHandler.post {
                    if (_state.value is SpeechState.Playing) {
                        pause()
                    }
                }
            }
        }
    }

    fun loadSystemVoices() {
        mainHandler.post {
            if (isReleased) return@post
            if (isInitialized && tts != null) {
                refreshAvailableSystemVoices()
            } else if (tts == null) {
                initTts(resetCandidates = candidateEngines.isEmpty())
            }
        }
    }

    fun setVoice(voiceId: String) {
        val normalized = ReaderVoices.normalizeVoiceId(voiceId)
        mainHandler.post {
            if (selectedVoiceId == normalized) return@post
            selectedVoiceId = normalized
            _previewError.value = null

            if (tts != null && isInitialized && !ReaderVoices.isGeminiVoice(normalized)) {
                applySelectedVoiceToTts(tts)
            }

            val current = _state.value
            if (!isPreviewActive && (current is SpeechState.Playing || current is SpeechState.Initializing) && fullText.isNotEmpty()) {
                val restartOffset = currentCharOffset
                geminiPlayer.stop()
                stopFallbackTimer()
                sessionId = ""
                activeUtteranceId = ""
                runCatching { tts?.stop() }
                currentCharOffset = restartOffset
                startWithSelectedVoice()
            }
        }
    }

    fun previewVoice(voiceId: String, sampleText: String) {
        val normalized = ReaderVoices.normalizeVoiceId(voiceId)
        val cleanSample = sampleText.trim()
        if (cleanSample.isEmpty()) return
        mainHandler.post {
            if (isReleased) return@post
            if (_previewingVoiceId.value == normalized) {
                stopPreviewInternal()
                return@post
            }
            stopAndResetInternal()
            _previewError.value = null
            isPreviewActive = true
            _previewingVoiceId.value = normalized
            requestAudioFocus()

            when (val parsed = ReaderVoices.parseVoiceId(normalized)) {
                is ParsedVoiceSelection.Gemini -> {
                    activePlaybackUsesGemini = true
                    geminiPlayer.startChunks(
                        voiceName = parsed.voiceName,
                        chunks = listOf(0 to cleanSample),
                        listener = object : GeminiAudioPlayer.Listener {
                            override fun onPlaybackStarted(firstWord: SpeechWordRange?) = Unit
                            override fun onWordChanged(word: SpeechWordRange) = Unit
                            override fun onCompleted() {
                                if (_previewingVoiceId.value == normalized) {
                                    stopPreviewInternal()
                                }
                            }
                            override fun onError(message: String) {
                                if (_previewingVoiceId.value == normalized) {
                                    _previewError.value = message
                                    stopPreviewInternal()
                                }
                            }
                        },
                    )
                }

                ParsedVoiceSelection.SystemDefault,
                is ParsedVoiceSelection.SystemTts -> {
                    activePlaybackUsesGemini = false
                    pendingPreviewVoiceId = normalized
                    pendingPreviewText = cleanSample
                    if (isInitialized && tts != null) {
                        speakPendingPreview()
                    } else {
                        initTts(resetCandidates = candidateEngines.isEmpty())
                    }
                }
            }
        }
    }

    fun stopPreview() {
        mainHandler.post {
            stopPreviewInternal()
        }
    }

    fun clearPreviewError() {
        _previewError.value = null
    }

    private fun stopPreviewInternal() {
        if (!isPreviewActive && _previewingVoiceId.value == null) return
        isPreviewActive = false
        pendingPreviewVoiceId = null
        pendingPreviewText = null
        _previewingVoiceId.value = null
        geminiPlayer.stop()
        runCatching { tts?.stop() }
        abandonAudioFocus()
    }

    private fun speakPendingPreview() {
        val engine = tts ?: return
        val voiceId = pendingPreviewVoiceId ?: return
        val text = pendingPreviewText ?: return
        pendingPreviewVoiceId = null
        pendingPreviewText = null

        applyVoiceIdToTts(engine, voiceId)
        val utteranceId = "$PREVIEW_UTTERANCE_PREFIX${UUID.randomUUID()}"
        activeUtteranceId = utteranceId
        val result = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) {
            _previewError.value = appContext.getString(R.string.reader_tts_error)
            stopPreviewInternal()
        }
    }

    fun togglePlayPause(document: SpeechDocument, publisher: String = "") {
        if (document.isEmpty) return
        when (_state.value) {
            is SpeechState.Playing, is SpeechState.Initializing -> pause()
            is SpeechState.Paused -> {
                if (fullText.isNotEmpty() && fullText == document.fullText) {
                    resume()
                } else {
                    startNew(document, publisher)
                }
            }
            SpeechState.Idle, is SpeechState.Error, SpeechState.Unavailable -> {
                startNew(document, publisher)
            }
        }
    }

    fun togglePlayPause(title: String, body: String, publisher: String = "") {
        val doc = SpeechChunkPlanner.buildDocument(
            title = title,
            bodyBlocks = if (body.isNotBlank()) listOf(0 to body) else emptyList(),
        )
        togglePlayPause(doc, publisher)
    }

    /**
     * Skips playback and word highlighting directly to the given character offset (e.g. when the
     * user taps a paragraph in the Play view), starting playback immediately if idle or paused.
     */
    fun seekToOffset(document: SpeechDocument, charOffset: Int, publisher: String = "") {
        if (document.isEmpty) return
        mainHandler.post {
            stopPreviewInternal()
            stopFallbackTimer()
            geminiPlayer.stop()
            val needsNewDocument = fullText != document.fullText || chunks.isEmpty()
            if (needsNewDocument) {
                currentDocument = document
                currentTitle = document.title
                currentPublisher = publisher.trim().ifBlank { appContext.getString(R.string.app_name) }
                fullText = document.fullText
                chunks = SpeechChunkPlanner.split(fullText, maxChunkLength = maxChunkLen())
                hasRetriedSpeakFailure = false
            }

            val safeOffset = charOffset.coerceIn(0, (fullText.length - 1).coerceAtLeast(0))
            val firstWord = SpeechChunkPlanner.firstWordAtOrAfter(fullText, safeOffset)
            currentCharOffset = firstWord?.start ?: safeOffset
            currentHighlightStart = firstWord?.start ?: -1
            currentHighlightEnd = firstWord?.end ?: -1

            // Invalidate any previous utterance callbacks before starting the new jump.
            sessionId = ""
            activeUtteranceId = ""
            runCatching { tts?.stop() }

            ensureMediaSession()
            updateMediaMetadata()

            startWithSelectedVoice(resetCandidates = needsNewDocument || candidateEngines.isEmpty())
        }
    }

    fun pause() {
        mainHandler.post {
            stopFallbackTimer()
            if (_state.value is SpeechState.Playing) {
                val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
                if (activePlaybackUsesGemini) {
                    geminiPlayer.pause()
                } else {
                    sessionId = ""
                    activeUtteranceId = ""
                    runCatching { tts?.stop() }
                }
                abandonAudioFocus()
                _state.value = SpeechState.Paused(
                    progress = progress,
                    highlightStart = currentHighlightStart,
                    highlightEnd = currentHighlightEnd,
                )
                updateMediaSessionState(PlaybackState.STATE_PAUSED, progress)
                updateNotification(isPlaying = false)
            } else if (_state.value is SpeechState.Initializing) {
                pendingStart = false
                mainHandler.removeCallbacks(initTimeoutRunnable)
                if (activePlaybackUsesGemini) {
                    geminiPlayer.stop()
                }
                val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
                _state.value = if (currentCharOffset > 0) {
                    SpeechState.Paused(
                        progress = progress,
                        highlightStart = currentHighlightStart,
                        highlightEnd = currentHighlightEnd,
                    )
                } else {
                    SpeechState.Idle
                }
                updateMediaSessionState(PlaybackState.STATE_PAUSED, progress)
            }
        }
    }

    fun resume() {
        mainHandler.post {
            if (fullText.isEmpty()) return@post
            if (currentCharOffset >= fullText.length) {
                currentCharOffset = 0
                currentHighlightStart = -1
                currentHighlightEnd = -1
            }
            if (activePlaybackUsesGemini && ReaderVoices.isGeminiVoice(selectedVoiceId)) {
                if (geminiPlayer.resume()) {
                    val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
                    requestAudioFocus()
                    ensureMediaSession()
                    updateMediaMetadata()
                    _state.value = SpeechState.Playing(
                        progress = progress,
                        highlightStart = currentHighlightStart,
                        highlightEnd = currentHighlightEnd,
                        isFallbackTiming = true,
                    )
                    updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)
                    updateNotification(isPlaying = true)
                } else {
                    startWithSelectedVoice(resetCandidates = false)
                }
            } else {
                startWithSelectedVoice(resetCandidates = false)
            }
        }
    }

    /**
     * Stops playback immediately and completely tears down the MediaSession, notification,
     * audio focus, broadcast receiver, and word-highlighting timers while keeping the bound
     * TTS engine warm for quick restart while the reader screen stays open.
     */
    fun stopAndReset() {
        mainHandler.post {
            stopAndResetInternal()
        }
    }

    private fun stopAndResetInternal() {
        pendingStart = false
        hasRetriedSpeakFailure = false
        isPreviewActive = false
        pendingPreviewVoiceId = null
        pendingPreviewText = null
        _previewingVoiceId.value = null
        sessionId = ""
        activeUtteranceId = ""
        currentCharOffset = 0
        currentHighlightStart = -1
        currentHighlightEnd = -1
        stopFallbackTimer()
        geminiPlayer.stop()
        mainHandler.removeCallbacks(initTimeoutRunnable)
        runCatching { tts?.stop() }
        abandonAudioFocus()
        cancelNotification()
        unregisterActionReceiver()
        releaseMediaSession()
        if (_state.value !is SpeechState.Unavailable) {
            _state.value = SpeechState.Idle
        }
    }

    fun release() {
        isReleased = true
        mainHandler.removeCallbacksAndMessages(null)
        stopAndResetInternal()
        geminiPlayer.release()
        shutdownTts()
    }

    private fun startNew(document: SpeechDocument, publisher: String) {
        stopPreviewInternal()
        currentDocument = document
        currentTitle = document.title
        currentPublisher = publisher.trim().ifBlank { appContext.getString(R.string.app_name) }
        fullText = document.fullText
        chunks = SpeechChunkPlanner.split(fullText, maxChunkLength = maxChunkLen())
        currentCharOffset = 0
        currentHighlightStart = -1
        currentHighlightEnd = -1
        hasRetriedSpeakFailure = false

        ensureMediaSession()
        updateMediaMetadata()

        startWithSelectedVoice(resetCandidates = true)
    }

    private fun startWithSelectedVoice(resetCandidates: Boolean = false) {
        when (val parsed = ReaderVoices.parseVoiceId(selectedVoiceId)) {
            is ParsedVoiceSelection.Gemini -> {
                activePlaybackUsesGemini = true
                beginGeminiPlayback(parsed.voiceName)
            }
            ParsedVoiceSelection.SystemDefault,
            is ParsedVoiceSelection.SystemTts -> {
                activePlaybackUsesGemini = false
                if (isInitialized && tts != null) {
                    applySelectedVoiceToTts(tts)
                    beginSpeakingFromCurrentOffset()
                } else {
                    pendingStart = true
                    _state.value = SpeechState.Initializing
                    initTts(resetCandidates = resetCandidates || candidateEngines.isEmpty())
                }
            }
        }
    }

    private fun beginGeminiPlayback(voiceName: String) {
        val geminiChunks = buildGeminiChunks(fullText, currentCharOffset)
        if (geminiChunks.isEmpty()) {
            stopAndResetInternal()
            return
        }

        requestAudioFocus()
        ensureMediaSession()
        updateMediaMetadata()
        _state.value = SpeechState.Initializing
        updateMediaSessionState(
            PlaybackState.STATE_BUFFERING,
            SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length),
        )

        geminiPlayer.startChunks(
            voiceName = voiceName,
            chunks = geminiChunks,
            listener = object : GeminiAudioPlayer.Listener {
                override fun onPlaybackStarted(firstWord: SpeechWordRange?) {
                    if (isReleased || !activePlaybackUsesGemini) return
                    if (firstWord != null) {
                        currentCharOffset = maxOf(currentCharOffset, firstWord.start)
                        currentHighlightStart = firstWord.start
                        currentHighlightEnd = firstWord.end
                    }
                    val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
                    _state.value = SpeechState.Playing(
                        progress = progress,
                        highlightStart = currentHighlightStart,
                        highlightEnd = currentHighlightEnd,
                        isFallbackTiming = true,
                    )
                    updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)
                    updateNotification(isPlaying = true)
                }

                override fun onWordChanged(word: SpeechWordRange) {
                    if (isReleased || !activePlaybackUsesGemini || _state.value !is SpeechState.Playing) return
                    currentCharOffset = maxOf(currentCharOffset, word.start)
                    currentHighlightStart = word.start
                    currentHighlightEnd = word.end
                    val progress = SpeechChunkPlanner.progressForOffset(word.start, fullText.length)
                    _state.value = SpeechState.Playing(
                        progress = progress,
                        highlightStart = word.start,
                        highlightEnd = word.end,
                        isFallbackTiming = true,
                    )
                    updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)
                }

                override fun onCompleted() {
                    if (isReleased || !activePlaybackUsesGemini) return
                    handleNaturalCompletion()
                }

                override fun onError(message: String) {
                    if (isReleased || !activePlaybackUsesGemini) return
                    abandonAudioFocus()
                    cancelNotification()
                    unregisterActionReceiver()
                    releaseMediaSession()
                    _state.value = SpeechState.Error(message = message)
                }
            },
        )
    }

    private fun buildGeminiChunks(text: String, startOffset: Int): List<Pair<Int, String>> {
        val safeStart = startOffset.coerceIn(0, text.length)
        if (safeStart >= text.length) return emptyList()
        val tail = text.substring(safeStart)
        val firstPass = SpeechChunkPlanner.split(tail, maxChunkLength = GEMINI_FIRST_CHUNK_CHARS)
        val firstChunk = firstPass.firstOrNull() ?: return emptyList()
        val result = mutableListOf<Pair<Int, String>>()
        result += (safeStart + firstChunk.startOffset) to firstChunk.text

        val afterFirst = (safeStart + firstChunk.startOffset + firstChunk.text.length).coerceAtMost(text.length)
        if (afterFirst < text.length) {
            val remaining = SpeechChunkPlanner.split(text.substring(afterFirst), maxChunkLength = GEMINI_CHUNK_CHARS)
            remaining.forEach { chunk ->
                result += (afterFirst + chunk.startOffset) to chunk.text
            }
        }
        return result
    }

    private fun maxChunkLen(): Int {
        val maxInput = runCatching { TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(4000)
        return maxInput.coerceIn(120, 4000).coerceAtMost(280)
    }

    private fun buildCandidateEngines(): List<String?> {
        val discovered = runCatching {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.queryIntentServices(intent, 0)
            }
            resolved.mapNotNull { it.serviceInfo?.packageName }.distinct()
        }.getOrDefault(emptyList())

        val preferredOrder = listOf(
            "com.google.android.tts",
            "com.samsung.SMT",
        )
        val ordered = mutableListOf<String?>()
        // Always try the user's configured default engine first.
        ordered += null
        preferredOrder.filterTo(ordered) { it in discovered }
        discovered.filterNotTo(ordered) { it in ordered }
        return ordered
    }

    private fun initTts(resetCandidates: Boolean) {
        if (tts != null && isInitialized) return
        if (resetCandidates || candidateEngines.isEmpty()) {
            candidateEngines = buildCandidateEngines()
            nextEngineIndex = 0
        }
        tryNextEngineOrFail()
    }

    private fun tryNextEngineOrFail() {
        mainHandler.removeCallbacks(initTimeoutRunnable)
        shutdownTts()

        if (isReleased) return
        if (nextEngineIndex >= candidateEngines.size) {
            isInitialized = false
            pendingStart = false
            releaseMediaSession()
            unregisterActionReceiver()
            _state.value = SpeechState.Unavailable
            return
        }

        val enginePackage = candidateEngines[nextEngineIndex++]
        val generation = ++initGeneration
        val listener = TextToSpeech.OnInitListener { status ->
            mainHandler.post {
                if (isReleased || generation != initGeneration) return@post
                mainHandler.removeCallbacks(initTimeoutRunnable)
                if (status == TextToSpeech.SUCCESS) {
                    val configured = configureTtsEngine()
                    if (!configured) {
                        tryNextEngineOrFail()
                        return@post
                    }
                    isInitialized = true
                    attachListener()
                    refreshAvailableSystemVoices()
                    if (pendingPreviewText != null && pendingPreviewVoiceId != null) {
                        speakPendingPreview()
                    } else if (pendingStart && fullText.isNotEmpty()) {
                        pendingStart = false
                        applySelectedVoiceToTts(tts)
                        beginSpeakingFromCurrentOffset()
                    } else if (_state.value is SpeechState.Initializing) {
                        _state.value = SpeechState.Idle
                    }
                } else {
                    tryNextEngineOrFail()
                }
            }
        }

        mainHandler.postDelayed(initTimeoutRunnable, INIT_TIMEOUT_MS)
        val created = runCatching {
            if (enginePackage == null) {
                TextToSpeech(appContext, listener)
            } else {
                TextToSpeech(appContext, listener, enginePackage)
            }
        }.getOrNull()

        if (created == null) {
            mainHandler.removeCallbacks(initTimeoutRunnable)
            tryNextEngineOrFail()
        } else {
            tts = created
        }
    }

    private fun shutdownTts() {
        isInitialized = false
        val previous = tts
        tts = null
        if (previous != null) {
            runCatching { previous.stop() }
            runCatching { previous.shutdown() }
        }
    }

    private fun configureTtsEngine(): Boolean {
        val engine = tts ?: return false
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        }
        runCatching { engine.setSpeechRate(DEFAULT_SPEECH_RATE) }

        val locale = Locale.getDefault()
        val candidateLocales = listOf(
            locale,
            Locale(locale.language),
            Locale.US,
            Locale.ENGLISH,
        ).distinct()

        var languageAccepted = false
        for (candidate in candidateLocales) {
            val result = runCatching { engine.setLanguage(candidate) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                languageAccepted = true
                break
            }
        }

        val defaultVoice: Voice? = runCatching { engine.defaultVoice }.getOrNull()
        if (defaultVoice != null && !defaultVoice.isNetworkConnectionRequired) {
            runCatching { engine.voice = defaultVoice }
            if (!languageAccepted) languageAccepted = true
        } else {
            val localBestVoice = runCatching {
                val voices = engine.voices.orEmpty()
                voices
                    .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                    .maxByOrNull { it.quality }
                    ?: voices.firstOrNull { !it.isNetworkConnectionRequired }
            }.getOrNull()
            if (localBestVoice != null) {
                runCatching { engine.voice = localBestVoice }
                if (!languageAccepted) languageAccepted = true
            }
        }
        // Even if setLanguage reported missing data, some OEM engines still synthesize via default voice.
        return languageAccepted || defaultVoice != null
    }

    private fun refreshAvailableSystemVoices() {
        val engine = tts ?: return
        val voices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptyList())
        _availableSystemVoices.value = ReaderVoices.fromAndroidVoices(voices)
    }

    private fun applySelectedVoiceToTts(engine: TextToSpeech?) {
        if (engine == null) return
        applyVoiceIdToTts(engine, selectedVoiceId)
    }

    private fun applyVoiceIdToTts(engine: TextToSpeech, voiceId: String) {
        when (val parsed = ReaderVoices.parseVoiceId(voiceId)) {
            is ParsedVoiceSelection.SystemTts -> {
                val match = runCatching {
                    engine.voices.orEmpty().firstOrNull { it.name == parsed.voiceName }
                }.getOrNull()
                if (match != null) {
                    runCatching { engine.voice = match }
                } else {
                    configureTtsEngine()
                }
            }
            ParsedVoiceSelection.SystemDefault,
            is ParsedVoiceSelection.Gemini -> {
                configureTtsEngine()
            }
        }
    }

    private fun attachListener() {
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post {
                    val info = parseUtteranceInfo(utteranceId) ?: return@post
                    activeUtteranceId = utteranceId.orEmpty()
                    activeUtteranceStartOffset = info.startOffset
                    activeUtteranceText = info.text
                    activeUtteranceReceivedRange = false
                    activeWordRanges = SpeechChunkPlanner.wordRanges(info.text, info.startOffset)
                    activeWordIndex = 0

                    val firstWord = activeWordRanges.firstOrNull()
                    if (firstWord != null) {
                        currentCharOffset = maxOf(currentCharOffset, firstWord.start)
                        currentHighlightStart = firstWord.start
                        currentHighlightEnd = firstWord.end
                    } else {
                        currentCharOffset = maxOf(currentCharOffset, info.startOffset)
                    }
                    val progress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
                    _state.value = SpeechState.Playing(
                        progress = progress,
                        highlightStart = currentHighlightStart,
                        highlightEnd = currentHighlightEnd,
                        isFallbackTiming = !engineReportsWordRanges,
                    )
                    updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)
                    scheduleFallbackWordTimer()
                }
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                mainHandler.post {
                    if (!matchesCurrentSession(utteranceId)) return@post
                    val base = parseUtteranceOffset(utteranceId) ?: activeUtteranceStartOffset
                    val expanded = SpeechChunkPlanner.expandToWordBounds(
                        fullText = fullText,
                        start = base + start,
                        end = base + end,
                    )
                    engineReportsWordRanges = true
                    activeUtteranceReceivedRange = true
                    stopFallbackTimer()

                    currentCharOffset = maxOf(currentCharOffset, expanded.start)
                    currentHighlightStart = expanded.start
                    currentHighlightEnd = expanded.end
                    val progress = SpeechChunkPlanner.progressForOffset(expanded.start, fullText.length)
                    if (_state.value is SpeechState.Playing) {
                        _state.value = SpeechState.Playing(
                            progress = progress,
                            highlightStart = expanded.start,
                            highlightEnd = expanded.end,
                            isFallbackTiming = false,
                        )
                        updateMediaSessionState(PlaybackState.STATE_PLAYING, progress)
                    }
                }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post {
                    if (isPreviewActive && utteranceId == activeUtteranceId &&
                        utteranceId.startsWith(PREVIEW_UTTERANCE_PREFIX)
                    ) {
                        stopPreviewInternal()
                        return@post
                    }
                    if (!matchesCurrentSession(utteranceId)) return@post
                    if (activeUtteranceId == utteranceId) {
                        stopFallbackTimer()
                    }
                    completedUtterancesInRun++
                    if (completedUtterancesInRun >= totalUtterancesInRun) {
                        handleNaturalCompletion()
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post {
                    if (isPreviewActive && utteranceId == activeUtteranceId &&
                        utteranceId.startsWith(PREVIEW_UTTERANCE_PREFIX)
                    ) {
                        _previewError.value = appContext.getString(R.string.reader_tts_error)
                        stopPreviewInternal()
                        return@post
                    }
                    if (!matchesCurrentSession(utteranceId)) return@post
                    handleSpeakError()
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post {
                    if (isPreviewActive && utteranceId == activeUtteranceId &&
                        utteranceId.startsWith(PREVIEW_UTTERANCE_PREFIX)
                    ) {
                        _previewError.value = appContext.getString(R.string.reader_tts_error)
                        stopPreviewInternal()
                        return@post
                    }
                    if (!matchesCurrentSession(utteranceId)) return@post
                    handleSpeakError()
                }
            }
        })
    }

    private fun handleSpeakError() {
        stopFallbackTimer()
        sessionId = ""
        activeUtteranceId = ""
        if (!hasRetriedSpeakFailure && nextEngineIndex < candidateEngines.size && fullText.isNotEmpty()) {
            hasRetriedSpeakFailure = true
            pendingStart = true
            _state.value = SpeechState.Initializing
            tryNextEngineOrFail()
            return
        }
        abandonAudioFocus()
        cancelNotification()
        unregisterActionReceiver()
        releaseMediaSession()
        _state.value = SpeechState.Error()
    }

    private fun handleNaturalCompletion() {
        val callback = onNaturalCompletion
        if (keepSessionAliveOnNaturalCompletion && callback != null) {
            stopFallbackTimer()
            sessionId = ""
            activeUtteranceId = ""
            currentCharOffset = 0
            currentHighlightStart = -1
            currentHighlightEnd = -1
            _state.value = SpeechState.Idle
            callback()
        } else {
            stopAndResetInternal()
            callback?.invoke()
        }
    }

    /**
     * Publishes metadata and buffering state on the active MediaSession while preparing the next
     * briefing track (e.g., generating its summary) so lock-screen and headset controls stay alive.
     */
    fun showPreparingMetadata(title: String, subtitle: String) {
        mainHandler.post {
            currentTitle = title
            currentPublisher = subtitle.ifBlank { appContext.getString(R.string.app_name) }
            ensureMediaSession()
            updateMediaMetadata()
            updateMediaSessionState(PlaybackState.STATE_BUFFERING, 0f)
            updateNotification(isPlaying = true)
        }
    }

    private fun scheduleFallbackWordTimer() {
        stopFallbackTimer()
        if (activeWordRanges.size <= 1) return
        // Give real onRangeStart callbacks a brief head start; if the OEM engine never sends them,
        // advance smoothly word-by-word using length-weighted durations.
        activeWordIndex = 1
        val initialDelay = if (engineReportsWordRanges) 450L else 260L
        mainHandler.postDelayed(fallbackWordRunnable, initialDelay)
    }

    private fun stopFallbackTimer() {
        mainHandler.removeCallbacks(fallbackWordRunnable)
    }

    private val utteranceTextById = mutableMapOf<String, Pair<Int, String>>()

    private data class UtteranceInfo(val startOffset: Int, val text: String)

    private fun beginSpeakingFromCurrentOffset() {
        val engine = tts ?: return
        if (chunks.isEmpty()) {
            stopAndResetInternal()
            return
        }

        val startIndex = chunks.indexOfFirst { chunk ->
            chunk.startOffset + chunk.text.length > currentCharOffset
        }.let { if (it < 0) 0 else it }

        val remainingChunks = chunks.subList(startIndex, chunks.size)
        if (remainingChunks.isEmpty()) {
            stopAndResetInternal()
            return
        }

        requestAudioFocus()
        ensureMediaSession()
        updateMediaMetadata()

        sessionId = UUID.randomUUID().toString()
        utteranceTextById.clear()
        totalUtterancesInRun = remainingChunks.size
        completedUtterancesInRun = 0
        val initialProgress = SpeechChunkPlanner.progressForOffset(currentCharOffset, fullText.length)
        _state.value = SpeechState.Playing(
            progress = initialProgress,
            highlightStart = currentHighlightStart,
            highlightEnd = currentHighlightEnd,
        )
        updateMediaSessionState(PlaybackState.STATE_PLAYING, initialProgress)
        updateNotification(isPlaying = true)

        remainingChunks.forEachIndexed { index, chunk ->
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val rawStart = if (index == 0 && currentCharOffset > chunk.startOffset) {
                currentCharOffset
            } else {
                chunk.startOffset
            }
            val sliceStart = (rawStart - chunk.startOffset).coerceIn(0, chunk.text.length)
            val textToSpeak = if (sliceStart > 0) {
                val trimmedStart = chunk.text.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
                val actualStart = sliceStart.coerceAtLeast(trimmedStart)
                val sub = chunk.text.substring(actualStart)
                val leadingTrim = sub.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
                if (sub.isBlank()) {
                    chunk.text
                } else {
                    sub.trim()
                }.also {
                    // Keep exact offset aligned to the first spoken character.
                    if (sub.isNotBlank()) {
                        val utteranceId = "$sessionId|${chunk.startOffset + actualStart + leadingTrim}"
                        utteranceTextById[utteranceId] = (chunk.startOffset + actualStart + leadingTrim) to it
                        val result = runCatching { engine.speak(it, mode, null, utteranceId) }
                            .getOrDefault(TextToSpeech.ERROR)
                        if (result != TextToSpeech.SUCCESS) {
                            handleSpeakError()
                            return
                        }
                        return@forEachIndexed
                    }
                }
            } else {
                chunk.text
            }
            val utteranceId = "$sessionId|${chunk.startOffset}"
            utteranceTextById[utteranceId] = chunk.startOffset to textToSpeak
            val result = runCatching { engine.speak(textToSpeak, mode, null, utteranceId) }
                .getOrDefault(TextToSpeech.ERROR)
            if (result != TextToSpeech.SUCCESS) {
                handleSpeakError()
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

    private fun parseUtteranceInfo(utteranceId: String?): UtteranceInfo? {
        if (!matchesCurrentSession(utteranceId) || utteranceId == null) return null
        val pair = utteranceTextById[utteranceId] ?: return null
        return UtteranceInfo(startOffset = pair.first, text = pair.second)
    }

    private fun ensureMediaSession() {
        if (mediaSession != null) return
        ensureNotificationChannel()
        registerActionReceiver()

        mediaSession = runCatching {
            MediaSession(appContext, "DayfeedArticleSpeech").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() {
                        resume()
                    }

                    override fun onPause() {
                        pause()
                    }

                    override fun onSkipToNext() {
                        onSkipNext?.invoke()
                    }

                    override fun onSkipToPrevious() {
                        onSkipPrevious?.invoke()
                    }

                    override fun onStop() {
                        onMediaStopRequested?.invoke()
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
        }.getOrNull()
    }

    private fun releaseMediaSession() {
        val session = mediaSession ?: return
        mediaSession = null
        runCatching {
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                    .build()
            )
            session.isActive = false
            session.release()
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
        runCatching { session.setMetadata(metadata) }
    }

    private fun updateMediaSessionState(playbackState: Int, progress: Float) {
        val session = mediaSession ?: return
        val estimatedDurationMs = estimateDurationMillis(fullText.length)
        val positionMs = (estimatedDurationMs * progress.coerceIn(0f, 1f)).toLong()
        var actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP
        if (onSkipNext != null) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        }
        if (onSkipPrevious != null) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        }

        val state = PlaybackState.Builder()
            .setActions(actions)
            .setState(playbackState, positionMs, if (playbackState == PlaybackState.STATE_PLAYING) 1f else 0f)
            .build()
        runCatching { session.setPlaybackState(state) }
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
        val hasNext = onSkipNext != null

        val builder = Notification.Builder(appContext, MEDIA_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(currentTitle)
            .setContentText(currentPublisher)
            .setContentIntent(contentIntent)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(playPauseIcon, playPauseLabel, playPauseIntent).build())

        if (hasNext) {
            val nextIntent = PendingIntent.getBroadcast(
                appContext,
                4,
                Intent(ACTION_NEXT).setPackage(appContext.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_next,
                    appContext.getString(R.string.briefing_next),
                    nextIntent,
                ).build()
            )
            builder.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, stopLabel, stopIntent).build())
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        } else {
            builder.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, stopLabel, stopIntent).build())
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1)
            )
        }

        runCatching { notificationManager.notify(NOTIFICATION_ID, builder.build()) }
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
            addAction(ACTION_NEXT)
            addAction(ACTION_PREVIOUS)
            addAction(ACTION_STOP)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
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
        return ((charCount / 14.8) * 1000.0).toLong().coerceAtLeast(1_000L)
    }

    companion object {
        private const val MEDIA_CHANNEL_ID = "dayfeed_media_playback"
        private const val NOTIFICATION_ID = 4102
        private const val INIT_TIMEOUT_MS = 8_000L
        private const val DEFAULT_SPEECH_RATE = 1.0f
        private const val GEMINI_FIRST_CHUNK_CHARS = 180
        private const val GEMINI_CHUNK_CHARS = 480
        private const val PREVIEW_UTTERANCE_PREFIX = "preview|"
        private const val ACTION_PLAY_PAUSE = "com.example.action.DAYFEED_MEDIA_PLAY_PAUSE"
        private const val ACTION_NEXT = "com.example.action.DAYFEED_MEDIA_NEXT"
        private const val ACTION_PREVIOUS = "com.example.action.DAYFEED_MEDIA_PREVIOUS"
        private const val ACTION_STOP = "com.example.action.DAYFEED_MEDIA_STOP"
    }
}
