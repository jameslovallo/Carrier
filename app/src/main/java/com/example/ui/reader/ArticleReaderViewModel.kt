package com.example.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.ai.ArticleSpeechController
import com.example.ai.ExtractiveSummarizer
import com.example.ai.GeminiNanoSummarizer
import com.example.ai.SpeechChunkPlanner
import com.example.ai.SpeechDocument
import com.example.ai.SpeechState
import com.example.ai.SummaryState
import com.example.data.local.ArticleEntity
import com.example.data.parser.ArticleBlock
import com.example.data.repository.ArticleRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    val blocks: List<ArticleBlock> = emptyList(),
    val plainText: String = "",
    val speechDocument: SpeechDocument = SpeechDocument.Empty,
    val heroImageUrl: String? = null,
    val isLoading: Boolean = true,
    val selectedMode: ReaderMode = ReaderMode.FULL_TEXT,
    val summaryState: SummaryState = SummaryState.Idle,
)

class ArticleReaderViewModel(
    private val articleId: String,
    private val repository: ArticleRepository,
    private val summarizer: GeminiNanoSummarizer,
    private val speechController: ArticleSpeechController,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ArticleReaderUiState())
    val uiState: StateFlow<ArticleReaderUiState> = _uiState.asStateFlow()

    val speechState: StateFlow<SpeechState> = speechController.state

    private var summaryJob: Job? = null
    private var fallbackWatchdogJob: Job? = null

    init {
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
                            SummaryState.Ready(bullets = cachedBullets, isExtractiveFallback = false)
                        } else {
                            it.summaryState
                        },
                    )
                }
                repository.markRead(articleId)
                // Kick off the summary quietly in the background while the user reads so the
                // Summary mode is already ready (or streaming) when selected.
                if (cachedBullets == null && loaded.plainText.isNotBlank()) {
                    ensureSummaryLoaded()
                } else if (_uiState.value.selectedMode == ReaderMode.SUMMARY) {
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
        }
        if (mode != ReaderMode.PLAY) {
            speechController.stopAndReset()
        }
        if (mode == ReaderMode.SUMMARY) {
            ensureSummaryLoaded()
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

    fun ensureSummaryLoaded() {
        val state = _uiState.value
        if (state.isLoading) return
        if (state.summaryState is SummaryState.Ready ||
            state.summaryState is SummaryState.Checking ||
            state.summaryState is SummaryState.Downloading ||
            state.summaryState is SummaryState.Summarizing ||
            state.summaryState is SummaryState.Streaming
        ) {
            return
        }
        val title = state.article?.title.orEmpty()
        val body = state.plainText
        summaryJob?.cancel()
        fallbackWatchdogJob?.cancel()

        val extractiveFallback = {
            ExtractiveSummarizer.summarize(title, body)
        }

        fallbackWatchdogJob = viewModelScope.launch {
            delay(EXTRACTIVE_FALLBACK_TIMEOUT_MS)
            val current = _uiState.value.summaryState
            if (current is SummaryState.Idle ||
                current is SummaryState.Checking ||
                current is SummaryState.Summarizing
            ) {
                val quickBullets = extractiveFallback()
                if (quickBullets.isNotEmpty()) {
                    summaryJob?.cancel()
                    _uiState.update {
                        it.copy(
                            summaryState = SummaryState.Ready(
                                bullets = quickBullets,
                                isExtractiveFallback = true,
                            )
                        )
                    }
                }
            }
        }

        summaryJob = viewModelScope.launch {
            summarizer.summarize(title, body).collect { nextState ->
                when (nextState) {
                    is SummaryState.Streaming, is SummaryState.Downloading, SummaryState.EmptyContent -> {
                        fallbackWatchdogJob?.cancel()
                        _uiState.update { it.copy(summaryState = nextState) }
                    }
                    is SummaryState.Ready -> {
                        fallbackWatchdogJob?.cancel()
                        _uiState.update { it.copy(summaryState = nextState) }
                        if (!nextState.isExtractiveFallback) {
                            repository.saveSummary(articleId, nextState.bullets)
                        }
                    }
                    is SummaryState.Unavailable, is SummaryState.Error -> {
                        fallbackWatchdogJob?.cancel()
                        val quickBullets = extractiveFallback()
                        if (quickBullets.isNotEmpty()) {
                            _uiState.update {
                                it.copy(
                                    summaryState = SummaryState.Ready(
                                        bullets = quickBullets,
                                        isExtractiveFallback = true,
                                    )
                                )
                            }
                        } else {
                            _uiState.update { it.copy(summaryState = nextState) }
                        }
                    }
                    else -> {
                        _uiState.update { it.copy(summaryState = nextState) }
                    }
                }
            }
        }
    }

    override fun onCleared() {
        fallbackWatchdogJob?.cancel()
        summaryJob?.cancel()
        speechController.release()
        super.onCleared()
    }

    companion object {
        private const val EXTRACTIVE_FALLBACK_TIMEOUT_MS = 12_000L
    }

    class Factory(
        private val articleId: String,
        private val repository: ArticleRepository,
        private val summarizer: GeminiNanoSummarizer,
        private val speechController: ArticleSpeechController,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ArticleReaderViewModel(
                articleId = articleId,
                repository = repository,
                summarizer = summarizer,
                speechController = speechController,
            ) as T
        }
    }
}
