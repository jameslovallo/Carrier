package com.example.ui.saved

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.ArticleEntity
import com.example.data.repository.ArticleRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SavedUiState(
    val articles: List<ArticleEntity> = emptyList(),
    val hasLoaded: Boolean = false,
)

class SavedViewModel(
    private val repository: ArticleRepository,
) : ViewModel() {

    val uiState: StateFlow<SavedUiState> = repository.observeSavedArticles()
        .map { SavedUiState(articles = it, hasLoaded = true) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SavedUiState(),
        )

    fun toggleSaved(articleId: String) {
        viewModelScope.launch {
            repository.toggleSaved(articleId)
        }
    }

    fun setReadingQueue(articles: List<ArticleEntity>) {
        repository.setReadingQueue(articles)
    }

    class Factory(private val repository: ArticleRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SavedViewModel(repository) as T
        }
    }
}
