package com.example.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.remote.RemoteFeedSearchResult
import com.example.data.repository.ArticleRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FeedSearchUiState(
    val query: String = "",
    val results: List<RemoteFeedSearchResult> = emptyList(),
    val isSearching: Boolean = false,
    val hasSearched: Boolean = false,
    val errorMessage: String? = null,
    val isAuthenticated: Boolean = false,
    val existingFeedUrls: Set<String> = emptySet(),
    val subscribingFeedUrls: Set<String> = emptySet(),
    val subscribedFeedUrls: Set<String> = emptySet(),
)

class FeedSearchViewModel(
    private val repository: ArticleRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FeedSearchUiState())
    val uiState: StateFlow<FeedSearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            repository.isConfiguredFlow.collect { configured ->
                _uiState.update { it.copy(isAuthenticated = configured) }
                if (configured) {
                    refreshSubscriptions()
                }
            }
        }
    }

    fun onQueryChange(value: String) {
        _uiState.update {
            it.copy(
                query = value,
                errorMessage = null,
            )
        }
    }

    fun search() {
        val query = _uiState.value.query.trim()
        if (query.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSearching = true,
                    hasSearched = true,
                    errorMessage = null,
                )
            }
            repository.searchFeeds(query)
                .onSuccess { items ->
                    _uiState.update { state ->
                        state.copy(
                            results = items,
                            isSearching = false,
                            errorMessage = null,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { state ->
                        state.copy(
                            results = emptyList(),
                            isSearching = false,
                            errorMessage = err.message ?: "Unable to search feeds right now.",
                        )
                    }
                }
        }
    }

    fun subscribe(result: RemoteFeedSearchResult) {
        val key = result.feedUrl.trimEnd('/').lowercase()
        if (key in _uiState.value.subscribingFeedUrls || !_uiState.value.isAuthenticated) return
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    subscribingFeedUrls = state.subscribingFeedUrls + key,
                    errorMessage = null,
                )
            }
            repository.subscribe(result.feedUrl, result.title)
                .onSuccess {
                    _uiState.update { state ->
                        state.copy(
                            subscribingFeedUrls = state.subscribingFeedUrls - key,
                            subscribedFeedUrls = state.subscribedFeedUrls + key,
                            existingFeedUrls = state.existingFeedUrls + key,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { state ->
                        state.copy(
                            subscribingFeedUrls = state.subscribingFeedUrls - key,
                            errorMessage = err.message ?: "Couldn't subscribe to this feed.",
                        )
                    }
                }
        }
    }

    fun refreshSubscriptions() {
        viewModelScope.launch {
            if (!repository.getCredentials().isConfigured) return@launch
            repository.fetchSubscriptions().onSuccess { subs ->
                val urls = subs.map { it.url.trimEnd('/').lowercase() }.toSet()
                _uiState.update { it.copy(existingFeedUrls = urls) }
            }
        }
    }

    class Factory(private val repository: ArticleRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return FeedSearchViewModel(repository) as T
        }
    }
}
