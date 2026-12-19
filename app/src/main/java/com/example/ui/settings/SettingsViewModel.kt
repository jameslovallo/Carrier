package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.remote.RemoteSubscription
import com.example.data.repository.ArticleRepository
import com.example.data.repository.SyncResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val isInitialized: Boolean = false,
    val isAuthenticated: Boolean = false,
    val connectedServerUrl: String = "",
    val connectedUsername: String = "",
    val serverIconUrl: String? = null,
    val subscriptions: List<RemoteSubscription> = emptyList(),
    val isLoadingSubscriptions: Boolean = false,
    val subscriptionsError: String? = null,
    val removingSubscriptionIds: Set<String> = emptySet(),
    val serverUrl: String = "",
    val username: String = "",
    val apiPassword: String = "",
    val isSyncing: Boolean = false,
    val errorMessage: String? = null,
    val syncSucceeded: Boolean = false,
    val shouldNavigateBackAfterLogin: Boolean = false,
)

class SettingsViewModel(
    private val repository: ArticleRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val existing = repository.getCredentials()
            val cleanUrl = existing.serverUrl.removeSuffix("/api/greader.php").trimEnd('/')
            if (existing.isConfigured) {
                _uiState.update {
                    it.copy(
                        isInitialized = true,
                        isAuthenticated = true,
                        connectedServerUrl = cleanUrl,
                        connectedUsername = existing.username,
                        serverUrl = cleanUrl,
                        username = existing.username,
                        apiPassword = existing.apiPassword,
                    )
                }
                loadServerIcon(cleanUrl)
                loadSubscriptions()
            } else {
                _uiState.update {
                    it.copy(
                        isInitialized = true,
                        isAuthenticated = false,
                        serverUrl = cleanUrl,
                        username = existing.username,
                        apiPassword = existing.apiPassword,
                    )
                }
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

        if (current.isAuthenticated) {
            syncConnectedAccount()
            return
        }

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
                    val saved = repository.getCredentials()
                    val cleanUrl = saved.serverUrl.removeSuffix("/api/greader.php").trimEnd('/')
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            isAuthenticated = true,
                            connectedServerUrl = cleanUrl,
                            connectedUsername = saved.username,
                            syncSucceeded = true,
                            errorMessage = null,
                            shouldNavigateBackAfterLogin = true,
                        )
                    }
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

    private fun syncConnectedAccount() {
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null, syncSucceeded = false) }
            when (val result = repository.syncArticles()) {
                SyncResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            syncSucceeded = true,
                            errorMessage = null,
                        )
                    }
                    loadSubscriptions()
                }
                SyncResult.NotConfigured -> {
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            isAuthenticated = false,
                            errorMessage = null,
                        )
                    }
                }
                is SyncResult.Error -> {
                    val code = if (result.isAuthError) "auth_error" else result.message
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            errorMessage = code,
                            syncSucceeded = false,
                        )
                    }
                }
            }
        }
    }

    fun loadSubscriptions() {
        if (_uiState.value.isLoadingSubscriptions) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingSubscriptions = true, subscriptionsError = null) }
            val result = repository.fetchSubscriptions()
            result.onSuccess { subs ->
                _uiState.update {
                    it.copy(
                        subscriptions = subs,
                        isLoadingSubscriptions = false,
                        subscriptionsError = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingSubscriptions = false,
                        subscriptionsError = err.message ?: "Unable to load subscriptions.",
                    )
                }
            }
        }
    }

    fun removeSubscription(subscription: RemoteSubscription) {
        if (subscription.id in _uiState.value.removingSubscriptionIds) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    removingSubscriptionIds = it.removingSubscriptionIds + subscription.id,
                    subscriptionsError = null,
                )
            }
            val result = repository.unsubscribe(subscription.id)
            result.onSuccess {
                _uiState.update { state ->
                    state.copy(
                        subscriptions = state.subscriptions.filterNot { it.id == subscription.id },
                        removingSubscriptionIds = state.removingSubscriptionIds - subscription.id,
                    )
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    state.copy(
                        removingSubscriptionIds = state.removingSubscriptionIds - subscription.id,
                        subscriptionsError = err.message ?: "Couldn't remove subscription.",
                    )
                }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout()
            _uiState.value = SettingsUiState(isInitialized = true, isAuthenticated = false)
        }
    }

    fun consumeLoginNavigation() {
        _uiState.update { it.copy(shouldNavigateBackAfterLogin = false) }
    }

    private fun loadServerIcon(serverUrl: String) {
        if (serverUrl.isBlank()) return
        viewModelScope.launch {
            val iconUrl = repository.discoverServerIconUrl(serverUrl)
            _uiState.update { state ->
                if (state.connectedServerUrl == serverUrl) {
                    state.copy(serverIconUrl = iconUrl)
                } else {
                    state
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
