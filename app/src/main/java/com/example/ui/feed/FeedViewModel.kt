package com.example.ui.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.ArticleEntity
import com.example.data.repository.ArticleRepository
import com.example.data.repository.SyncResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class FeedUiState(
    val articles: List<ArticleEntity> = emptyList(),
    val savedCount: Int = 0,
    val isConfigured: Boolean = false,
    val isRefreshing: Boolean = false,
    val syncError: String? = null,
    val sessionMarkedReadIds: Set<String> = emptySet(),
    val hasLoadedInitialState: Boolean = false,
    val isInitialSyncPending: Boolean = true,
)

@OptIn(ExperimentalCoroutinesApi::class)
class FeedViewModel(
    private val repository: ArticleRepository,
) : ViewModel() {

    private val isRefreshing = MutableStateFlow(false)
    private val isInitialSyncPending = MutableStateFlow(true)
    private val syncError = MutableStateFlow<String?>(null)

    private val articlesFlow = repository.sessionKeepIds.flatMapLatest { keepSet ->
        repository.observeFeed(keepSet.toList())
    }

    private val baseStateFlow = combine(
        articlesFlow,
        repository.isConfiguredFlow,
        isRefreshing,
        syncError,
        repository.sessionKeepIds,
    ) { articles, configured, refreshing, error, readIds ->
        FeedUiState(
            articles = articles,
            isConfigured = configured,
            isRefreshing = refreshing,
            syncError = error,
            sessionMarkedReadIds = readIds,
            hasLoadedInitialState = true,
        )
    }

    val uiState: StateFlow<FeedUiState> = combine(
        baseStateFlow,
        repository.observeSavedCount(),
        isInitialSyncPending,
    ) { state, savedCount, initialPending ->
        state.copy(
            savedCount = savedCount,
            isInitialSyncPending = initialPending,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FeedUiState(),
    )

    val savedArticles: StateFlow<List<ArticleEntity>> = repository.observeSavedArticles()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    init {
        viewModelScope.launch {
            repository.enrichMissingImages()
        }
        refresh(clearSessionRead = false)
    }

    fun refresh(clearSessionRead: Boolean = true) {
        if (isRefreshing.value) return
        viewModelScope.launch {
            try {
                val creds = repository.getCredentials()
                if (!creds.isConfigured) {
                    syncError.value = null
                    return@launch
                }
                if (clearSessionRead) {
                    repository.clearSessionKeepIds()
                }
                isRefreshing.value = true
                syncError.value = null
                when (val result = repository.syncArticles()) {
                    SyncResult.Success -> {
                        syncError.value = null
                        viewModelScope.launch { repository.enrichMissingImages() }
                    }
                    SyncResult.NotConfigured -> syncError.value = null
                    is SyncResult.Error -> syncError.value = result.message
                }
            } finally {
                isRefreshing.value = false
                isInitialSyncPending.value = false
            }
        }
    }

    fun markScrolledPastAsRead(article: ArticleEntity) {
        if (article.isRead || article.id in repository.sessionKeepIds.value) return
        repository.keepInSession(article.id)
        viewModelScope.launch {
            repository.markRead(article.id)
        }
    }

    fun toggleSaved(articleId: String) {
        viewModelScope.launch {
            repository.toggleSaved(articleId)
        }
    }

    fun saveArticle(articleId: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val newlySaved = repository.saveArticle(articleId)
            onResult(newlySaved)
        }
    }

    fun clearError() {
        syncError.value = null
    }

    class Factory(private val repository: ArticleRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return FeedViewModel(repository) as T
        }
    }
}
