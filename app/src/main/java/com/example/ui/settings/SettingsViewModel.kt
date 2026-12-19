package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.ArticleRepository
import com.example.data.repository.SyncResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val serverUrl: String = "",
    val username: String = "",
    val apiPassword: String = "",
    val isSyncing: Boolean = false,
    val errorMessage: String? = null,
    val syncSucceeded: Boolean = false,
)

class SettingsViewModel(
    private val repository: ArticleRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val existing = repository.getCredentials()
            _uiState.update {
                it.copy(
                    serverUrl = existing.serverUrl.removeSuffix("/api/greader.php"),
                    username = existing.username,
                    apiPassword = existing.apiPassword,
                )
            }
        }
    }

    fun onServerUrlChange(value: String) {
        _uiState.update { it.copy(serverUrl = value, errorMessage = null, syncSucceeded = false) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value, errorMessage = null, syncSucceeded = false) }
    }

    fun onApiPasswordChange(value: String) {
        _uiState.update { it.copy(apiPassword = value, errorMessage = null, syncSucceeded = false) }
    }

    fun sync() {
        val current = _uiState.value
        if (current.isSyncing) return

        val url = current.serverUrl.trim()
        val user = current.username.trim()
        val pass = current.apiPassword

        if (url.isEmpty() || user.isEmpty() || pass.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "missing_fields", syncSucceeded = false) }
            return
        }

        val withScheme = if (url.contains("://")) url else "https://$url"
        if (!withScheme.startsWith("https://", ignoreCase = true) &&
            !withScheme.startsWith("http://", ignoreCase = true)
        ) {
            _uiState.update { it.copy(errorMessage = "invalid_url", syncSucceeded = false) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null, syncSucceeded = false) }
            when (val result = repository.connectAndSync(url, user, pass)) {
                SyncResult.Success -> {
                    _uiState.update { it.copy(isSyncing = false, syncSucceeded = true, errorMessage = null) }
                }
                SyncResult.NotConfigured -> {
                    _uiState.update { it.copy(isSyncing = false, errorMessage = "missing_fields") }
                }
                is SyncResult.Error -> {
                    val code = when {
                        result.isAuthError -> "auth_error"
                        result.message.contains("URL", ignoreCase = true) -> "invalid_url"
                        else -> result.message
                    }
                    _uiState.update { it.copy(isSyncing = false, errorMessage = code, syncSucceeded = false) }
                }
            }
        }
    }

    class Factory(private val repository: ArticleRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(repository) as T
        }
    }
}
