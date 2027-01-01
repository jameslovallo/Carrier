package com.example.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.ai.ArticleSpeechController
import com.example.ai.ArticleSummarizer
import com.example.ai.ReaderVoice
import com.example.ai.ReaderVoices
import com.example.ai.SpeechChunkPlanner
import com.example.ai.SpeechDocument
import com.example.ai.SpeechState
import com.example.ai.SummaryState
import com.example.data.local.ArticleEntity
import com.example.data.local.ReaderPreferences
import com.example.data.parser.ArticleBlock
import com.example.data.repository.ArticleRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ReaderMode {
    FULL_TEXT,
    SUMMARY,
    PLAY,
}

data class ArticleReaderUiState(
    val article: ArticleEntity? = null,
    val nextArticle: ArticleEntity? = null,
    val blocks: List<ArticleBlock> = emptyList(),
    val plainText: String = "",
    val speechDocument: SpeechDocument = SpeechDocument.Empty,
    val heroImageUrl: String? = null,
    val isLoading: Boolean = true,
    val selectedMode: ReaderMode = ReaderMode.FULL_TEXT,
    val selectedVoiceId: String = ReaderVoices.DEFAULT_VOICE_ID,
    val summaryState: SummaryState = SummaryState.Idle,
)

class ArticleReaderViewModel(
    private val articleId: String,
    private val repository: ArticleRepository,
    private val summarizer: ArticleSummarizer,
    private val speechController: ArticleSpeechController,
    private val readerPreferences: ReaderPreferences,
    initialMode: ReaderMode = readerPreferences.cachedMode,
    initialVoiceId: String = readerPreferences.cachedVoiceId,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ArticleReaderUiState(
            nextArticle = repository.getNextArticle(articleId),
            selectedMode = initialMode,
            selectedVoiceId = ReaderVoices.normalizeVoiceId(initialVoiceId),
        )
    )
    val uiState: StateFlow<ArticleReaderUiState> = _uiState.asStateFlow()

    val speechState: StateFlow<SpeechState> = speechController.state
    val availableSystemVoices: StateFlow<List<ReaderVoice.SystemTts>> =
        speechController.availableSystemVoices
    val voicesLoaded: StateFlow<Boolean> = speechController.voicesLoaded
    val previewingVoiceId: StateFlow<String?> = speechController.previewingVoiceId
    val previewError: StateFlow<String?> = speechController.previewError

    private var summaryJob: Job? = null

    init {
        speechController.setVoice(initialVoiceId)
        viewModelScope.launch {
            readerPreferences.selectedVoiceIdFlow.collect { voiceId ->
                _uiState.update { it.copy(selectedVoiceId = voiceId) }
                speechController.setVoice(voiceId)
            }
        }
        loadArticle()
    }

    private fun loadArticle() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val loaded = repository.loadFullArticle(articleId)
            if (loaded != null) {
                val cachedBullets = repository.deserializeSummary(loaded.article.summaryBulletsJson)
                val spokenBlocks = loaded.blocks.mapIndexedNotNull { index, block ->
                    if (block.type == ArticleBlock.TYPE_IMAGE || block.text.isBlank()) {
                        null
                    } else {
                        index to block.text
                    }
                }
                val speechDocument = if (spokenBlocks.isNotEmpty()) {
                    SpeechChunkPlanner.buildDocument(
                        title = loaded.article.title,
                        bodyBlocks = spokenBlocks,
                    )
                } else {
                    SpeechChunkPlanner.buildDocument(
                        title = loaded.article.title,
                        bodyBlocks = if (loaded.plainText.isNotBlank()) {
                            listOf(0 to loaded.plainText)
                        } else {
                            emptyList()
                        },
                    )
                }
                _uiState.update {
                    it.copy(
                        article = loaded.article,
                        blocks = loaded.blocks,
                        plainText = loaded.plainText,
                        speechDocument = speechDocument,
                        heroImageUrl = loaded.heroImageUrl,
                        isLoading = false,
                        summaryState = if (cachedBullets != null) {
                            SummaryState.Ready(bullets = cachedBullets)
                        } else {
                            it.summaryState
                        },
                    )
                }
                repository.markRead(articleId)
                // Only generate an on-device summary when the user explicitly opens Review mode.
                if (_uiState.value.selectedMode == ReaderMode.SUMMARY && cachedBullets == null) {
                    summarizer.warmUp()
                    ensureSummaryLoaded()
                }
            } else {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun selectMode(mode: ReaderMode) {
        val previous = _uiState.value.selectedMode
        if (previous != mode) {
            _uiState.update { it.copy(selectedMode = mode) }
            viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                readerPreferences.setSelectedMode(mode)
            }
        }
        if (mode != ReaderMode.PLAY) {
            speechController.stopAndReset()
        }
        if (mode == ReaderMode.SUMMARY) {
            if (_uiState.value.summaryState !is SummaryState.Ready) {
                summarizer.warmUp()
            }
            ensureSummaryLoaded()
        }
    }

    fun advanceToNextArticle(onReady: (String) -> Unit) {
        speechController.stopAndReset()
        viewModelScope.launch {
            val nextId = repository.prepareNextArticle(articleId) ?: return@launch
            onReady(nextId)
        }
    }

    fun stopPlayback() {
        speechController.stopAndReset()
    }

    fun toggleReadAloud() {
        val state = _uiState.value
        val publisher = state.article?.publisher.orEmpty()
        if (!state.speechDocument.isEmpty) {
            speechController.togglePlayPause(document = state.speechDocument, publisher = publisher)
        } else {
            speechController.togglePlayPause(
                title = state.article?.title.orEmpty(),
                body = state.plainText,
                publisher = publisher,
            )
        }
    }

    fun seekToSegment(startOffset: Int) {
        val state = _uiState.value
        if (state.speechDocument.isEmpty) return
        speechController.seekToOffset(
            document = state.speechDocument,
            charOffset = startOffset,
            publisher = state.article?.publisher.orEmpty(),
        )
    }

    fun selectVoice(voiceId: String) {
        val normalized = ReaderVoices.normalizeVoiceId(voiceId)
        _uiState.update { it.copy(selectedVoiceId = normalized) }
        speechController.setVoice(normalized)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            readerPreferences.setSelectedVoiceId(normalized)
        }
    }

    fun loadSystemVoices() {
        speechController.loadSystemVoices()
    }

    fun previewVoice(voiceId: String, sampleText: String) {
        speechController.previewVoice(voiceId, sampleText)
    }

    fun stopVoicePreview() {
        speechController.stopPreview()
    }

    fun clearPreviewError() {
        speechController.clearPreviewError()
    }

    fun ensureSummaryLoaded() {
        val state = _uiState.value
        if (state.isLoading) return
        if (state.summaryState is SummaryState.Ready ||
            state.summaryState is SummaryState.Summarizing ||
            state.summaryState is SummaryState.Streaming
        ) {
            return
        }
        startSummarization(state)
    }

    fun retrySummary() {
        val state = _uiState.value
        if (state.isLoading) return
        startSummarization(state)
    }

    private fun startSummarization(state: ArticleReaderUiState) {
        val title = state.article?.title.orEmpty()
        val body = state.plainText
        summaryJob?.cancel()

        summaryJob = viewModelScope.launch {
            summarizer.summarize(title, body).collect { nextState ->
                _uiState.update { it.copy(summaryState = nextState) }
                if (nextState is SummaryState.Ready) {
                    repository.saveSummary(articleId, nextState.bullets)
                }
            }
        }
    }

    override fun onCleared() {
        summaryJob?.cancel()
        speechController.release()
        super.onCleared()
    }

    class Factory(
        private val articleId: String,
        private val repository: ArticleRepository,
        private val summarizer: ArticleSummarizer,
        private val speechControllerFactory: () -> ArticleSpeechController,
        private val readerPreferences: ReaderPreferences,
        private val initialMode: ReaderMode = readerPreferences.cachedMode,
        private val initialVoiceId: String = readerPreferences.cachedVoiceId,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ArticleReaderViewModel(
                articleId = articleId,
                repository = repository,
                summarizer = summarizer,
                speechController = speechControllerFactory(),
                readerPreferences = readerPreferences,
                initialMode = initialMode,
                initialVoiceId = initialVoiceId,
            ) as T
        }
    }
}
