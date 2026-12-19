package com.example.ai

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

sealed interface SpeechState {
    data object Idle : SpeechState
    data object Initializing : SpeechState
    data object Speaking : SpeechState
    data object Unavailable : SpeechState
    data object Error : SpeechState
}

/**
 * Reads article text aloud using Android's default system Text-to-Speech voice
 * (matching the device's configured default Google Speech / system voice).
 */
class ArticleSpeechController(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private var pendingText: String? = null
    private var activeChunks: Int = 0
    private var completedChunks: Int = 0
    private var sessionId: String = ""

    private val _state = MutableStateFlow<SpeechState>(SpeechState.Idle)
    val state: StateFlow<SpeechState> = _state.asStateFlow()

    fun toggleSpeech(title: String, body: String) {
        if (_state.value is SpeechState.Speaking || _state.value is SpeechState.Initializing) {
            stop()
            return
        }
        val combined = buildString {
            if (title.isNotBlank()) {
                append(title.trim())
                append(". ")
            }
            append(body.trim())
        }
        if (combined.isBlank()) return

        if (isInitialized && tts != null) {
            speakInternal(combined)
        } else {
            pendingText = combined
            _state.value = SpeechState.Initializing
            initTts()
        }
    }

    fun stop() {
        pendingText = null
        activeChunks = 0
        completedChunks = 0
        sessionId = ""
        runCatching { tts?.stop() }
        if (_state.value !is SpeechState.Unavailable) {
            _state.value = SpeechState.Idle
        }
    }

    fun release() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        isInitialized = false
    }

    private fun initTts() {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isInitialized = true
                configureDefaultVoice()
                attachListener()
                val text = pendingText
                pendingText = null
                if (!text.isNullOrBlank()) {
                    speakInternal(text)
                } else {
                    _state.value = SpeechState.Idle
                }
            } else {
                isInitialized = false
                pendingText = null
                _state.value = SpeechState.Unavailable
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
        // Respect the system default voice if configured, otherwise pick the highest-quality voice for the locale.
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
                if (utteranceId?.startsWith(sessionId) == true && sessionId.isNotEmpty()) {
                    _state.value = SpeechState.Speaking
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId?.startsWith(sessionId) == true && sessionId.isNotEmpty()) {
                    completedChunks++
                    if (completedChunks >= activeChunks) {
                        _state.value = SpeechState.Idle
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId?.startsWith(sessionId) == true && sessionId.isNotEmpty()) {
                    _state.value = SpeechState.Error
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId?.startsWith(sessionId) == true && sessionId.isNotEmpty()) {
                    _state.value = SpeechState.Error
                }
            }
        })
    }

    private fun speakInternal(text: String) {
        val engine = tts ?: return
        val maxLen = maxOf(TextToSpeech.getMaxSpeechInputLength() - 100, 1000)
        val chunks = splitIntoChunks(text, maxLen)
        if (chunks.isEmpty()) {
            _state.value = SpeechState.Idle
            return
        }

        sessionId = UUID.randomUUID().toString()
        activeChunks = chunks.size
        completedChunks = 0
        _state.value = SpeechState.Speaking

        chunks.forEachIndexed { index, chunk ->
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val result = engine.speak(chunk, mode, null, "${sessionId}_$index")
            if (result != TextToSpeech.SUCCESS) {
                _state.value = SpeechState.Error
                return
            }
        }
    }

    private fun splitIntoChunks(text: String, maxChunkLength: Int): List<String> {
        val result = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.isNotEmpty()) {
            if (remaining.length <= maxChunkLength) {
                result += remaining
                break
            }
            var splitIdx = remaining.lastIndexOf('.', maxChunkLength)
            if (splitIdx < maxChunkLength / 2) {
                splitIdx = remaining.lastIndexOf('\n', maxChunkLength)
            }
            if (splitIdx < maxChunkLength / 2) {
                splitIdx = remaining.lastIndexOf(' ', maxChunkLength)
            }
            if (splitIdx <= 0) splitIdx = maxChunkLength
            else splitIdx += 1
            result += remaining.substring(0, splitIdx).trim()
            remaining = remaining.substring(splitIdx).trim()
        }
        return result.filter { it.isNotBlank() }
    }
}
