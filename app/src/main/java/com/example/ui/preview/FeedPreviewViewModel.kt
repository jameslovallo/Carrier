package com.example.ui.preview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.ArticleEntity
import com.example.data.repository.ArticleRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FeedPreviewUiState(
    val feedUrl: String,
    val feedTitle: String,
    val siteUrl: String?,
    val iconUrl: String?,
    val articles: List<ArticleEntity> = emptyList(),
    val savedIds: Set<String> = emptySet(),
    val openedIds: Set<String> = emptySet(),
    val isLoading: Boolean = true,
    val isSubscribed: Boolean = false,
    val isSubscribing: Boolean = false,
    val isAuthenticated: Boolean = false,
    val errorMessage: String? = null,
    val subscribeErrorMessage: String? = null,
)

class FeedPreviewViewModel(
    private val feedUrl: String,
    private val feedTitle: String,
    private val siteUrl: String?,
    private val iconUrl: String?,
    private val repository: ArticleRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        FeedPreviewUiState(
            feedUrl = feedUrl,
            feedTitle = feedTitle,
            siteUrl = siteUrl,
            iconUrl = iconUrl,
        )
    )
    val uiState: StateFlow<FeedPreviewUiState> = _uiState.asStateFlow()

    val savedArticles: StateFlow<List<ArticleEntity>> = repository.observeSavedArticles()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    init {
        viewModelScope.launch {
            repository.observeSavedIds().collect { saved ->
                _uiState.update { state ->
                    state.copy(
                        savedIds = saved,
                        articles = state.articles.map { article ->
                            val shouldBeSaved = article.id in saved
                            if (article.isSaved == shouldBeSaved) article else article.copy(isSaved = shouldBeSaved)
                        },
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.isConfiguredFlow.collect { configured ->
                _uiState.update { it.copy(isAuthenticated = configured) }
                if (configured) {
                    refreshSubscriptionStatus()
                }
            }
        }
        loadPreview()
    }

    fun loadPreview() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            repository.previewFeed(
                feedUrl = feedUrl,
                fallbackPublisher = feedTitle,
            ).onSuccess { fetched ->
                val saved = _uiState.value.savedIds
                val hydrated = fetched.map { article ->
                    if (article.id in saved) article.copy(isSaved = true) else article
                }
                _uiState.update {
                    it.copy(
                        articles = hydrated,
                        isLoading = false,
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "Couldn't load this feed.",
                    )
                }
            }
        }
    }

    fun toggleSaveArticle(article: ArticleEntity) {
        viewModelScope.launch {
            val newSaved = repository.toggleSavedPreviewArticle(article)
            _uiState.update { state ->
                val updatedSavedIds = if (newSaved) {
                    state.savedIds + article.id
                } else {
                    state.savedIds - article.id
                }
                state.copy(
                    savedIds = updatedSavedIds,
                    articles = state.articles.map { item ->
                        if (item.id == article.id) item.copy(isSaved = newSaved) else item
                    },
                )
            }
        }
    }

    fun savePreviewArticle(article: ArticleEntity, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val newlySaved = repository.savePreviewArticle(article)
            _uiState.update { state ->
                state.copy(
                    savedIds = state.savedIds + article.id,
                    articles = state.articles.map { item ->
                        if (item.id == article.id) item.copy(isSaved = true) else item
                    },
                )
            }
            onResult(newlySaved)
        }
    }

    fun toggleSavedById(articleId: String) {
        viewModelScope.launch {
            repository.toggleSaved(articleId)
        }
    }

    fun openArticle(article: ArticleEntity, onReady: (String) -> Unit) {
        viewModelScope.launch {
            val stored = repository.ensurePreviewArticleInDb(article)
            _uiState.update { it.copy(openedIds = it.openedIds + stored.id) }
            onReady(stored.id)
        }
    }

    fun subscribe() {
        val state = _uiState.value
        if (state.isSubscribed || state.isSubscribing || !state.isAuthenticated) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSubscribing = true, subscribeErrorMessage = null) }
            repository.subscribe(feedUrl, feedTitle)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            isSubscribing = false,
                            isSubscribed = true,
                            subscribeErrorMessage = null,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSubscribing = false,
                            subscribeErrorMessage = err.message ?: "Couldn't subscribe to this feed.",
                        )
                    }
                }
        }
    }

    private fun refreshSubscriptionStatus() {
        viewModelScope.launch {
            val target = feedUrl.trimEnd('/').lowercase()
            repository.fetchSubscriptions().onSuccess { subs ->
                val subscribed = subs.any { it.url.trimEnd('/').lowercase() == target }
                _uiState.update { it.copy(isSubscribed = it.isSubscribed || subscribed) }
            }
        }
    }

    class Factory(
        private val feedUrl: String,
        private val feedTitle: String,
        private val siteUrl: String?,
        private val iconUrl: String?,
        private val repository: ArticleRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return FeedPreviewViewModel(
                feedUrl = feedUrl,
                feedTitle = feedTitle,
                siteUrl = siteUrl,
                iconUrl = iconUrl,
                repository = repository,
            ) as T
        }
    }
}
