package com.example.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.ai.ArticleSpeechController
import com.example.ai.ExtractiveSummarizer
import com.example.ai.GeminiNanoSummarizer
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

data class ArticleReaderUiState(
    val article: ArticleEntity? = null,
    val blocks: List<ArticleBlock> = emptyList(),
    val plainText: String = "",
    val heroImageUrl: String? = null,
    val isLoading: Boolean = true,
    val showSummarySheet: Boolean = false,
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
                _uiState.update {
                    it.copy(
                        article = loaded.article,
                        blocks = loaded.blocks,
                        plainText = loaded.plainText,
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
                // Warm up Gemini Nano quietly while the user reads if this article has no cached summary yet.
                if (cachedBullets == null && loaded.plainText.isNotBlank()) {
                    viewModelScope.launch { summarizer.prewarm() }
                }
            } else {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun toggleReadAloud() {
        val state = _uiState.value
        val title = state.article?.title.orEmpty()
        val publisher = state.article?.publisher.orEmpty()
        val body = state.plainText
        speechController.togglePlayPause(title = title, body = body, publisher = publisher)
    }

    fun openSummary() {
        val state = _uiState.value
        _uiState.update { it.copy(showSummarySheet = true) }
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

    fun dismissSummarySheet() {
        _uiState.update { it.copy(showSummarySheet = false) }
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
