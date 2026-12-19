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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FeedUiState(
    val articles: List<ArticleEntity> = emptyList(),
    val isConfigured: Boolean = false,
    val isRefreshing: Boolean = false,
    val syncError: String? = null,
    val sessionMarkedReadIds: Set<String> = emptySet(),
    val hasLoadedInitialState: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class FeedViewModel(
    private val repository: ArticleRepository,
) : ViewModel() {

    // Keeps articles marked read during the current scroll session visible in place so the list
    // never jumps underneath the user's thumb. Cleared on pull-to-refresh or app restart.
    private val sessionKeepIds = MutableStateFlow<Set<String>>(emptySet())
    private val isRefreshing = MutableStateFlow(false)
    private val syncError = MutableStateFlow<String?>(null)

    private val articlesFlow = sessionKeepIds.flatMapLatest { keepSet ->
        repository.observeFeed(keepSet.toList())
    }

    val uiState: StateFlow<FeedUiState> = combine(
        articlesFlow,
        repository.isConfiguredFlow,
        isRefreshing,
        syncError,
        sessionKeepIds,
    ) { articles, configured, refreshing, error, readIds ->
        FeedUiState(
            articles = articles,
            isConfigured = configured,
            isRefreshing = refreshing,
            syncError = error,
            sessionMarkedReadIds = readIds,
            hasLoadedInitialState = true,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FeedUiState(),
    )

    init {
        refresh(clearSessionRead = true)
    }

    fun refresh(clearSessionRead: Boolean = true) {
        if (isRefreshing.value) return
        viewModelScope.launch {
            val creds = repository.getCredentials()
            if (!creds.isConfigured) {
                syncError.value = null
                return@launch
            }
            if (clearSessionRead) {
                sessionKeepIds.value = emptySet()
            }
            isRefreshing.value = true
            syncError.value = null
            when (val result = repository.syncArticles()) {
                SyncResult.Success, SyncResult.NotConfigured -> syncError.value = null
                is SyncResult.Error -> syncError.value = result.message
            }
            isRefreshing.value = false
        }
    }

    fun markScrolledPastAsRead(article: ArticleEntity) {
        if (article.isRead || article.id in sessionKeepIds.value) return
        sessionKeepIds.update { it + article.id }
        viewModelScope.launch {
            repository.markRead(article.id)
        }
    }

    fun toggleSaved(articleId: String) {
        viewModelScope.launch {
            repository.toggleSaved(articleId)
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
