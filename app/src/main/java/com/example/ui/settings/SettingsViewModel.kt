package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.ai.ArticleSpeechController
import com.example.ai.ReaderVoice
import com.example.ai.ReaderVoices
import com.example.data.local.ReaderPreferences
import com.example.data.remote.RemoteFeedSearchResult
import com.example.data.remote.RemoteSubscription
import com.example.data.remote.isGoogleNewsUrl
import com.example.data.repository.ArticleRepository
import com.example.data.repository.SyncResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
    val showAddSubscriptionSheet: Boolean = false,
    val feedSearchQuery: String = "",
    val feedSearchResults: List<RemoteFeedSearchResult> = emptyList(),
    val isSearchingFeeds: Boolean = false,
    val hasSearchedFeeds: Boolean = false,
    val feedSearchError: String? = null,
    val subscribingFeedUrls: Set<String> = emptySet(),
    val subscribedFeedUrls: Set<String> = emptySet(),
    val serverUrl: String = "",
    val username: String = "",
    val apiPassword: String = "",
    val isSyncing: Boolean = false,
    val errorMessage: String? = null,
    val syncSucceeded: Boolean = false,
    val shouldNavigateBackAfterLogin: Boolean = false,
    val selectedVoiceId: String = ReaderVoices.DEFAULT_VOICE_ID,
)

class SettingsViewModel(
    private val repository: ArticleRepository,
    private val readerPreferences: ReaderPreferences? = null,
    private val speechController: ArticleSpeechController? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            selectedVoiceId = readerPreferences?.cachedVoiceId ?: ReaderVoices.DEFAULT_VOICE_ID,
        )
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    val availableSystemVoices: StateFlow<List<ReaderVoice.SystemTts>>? =
        speechController?.availableSystemVoices
    val voicesLoaded: StateFlow<Boolean>? = speechController?.voicesLoaded
    val previewingVoiceId: StateFlow<String?>? = speechController?.previewingVoiceId
    val previewError: StateFlow<String?>? = speechController?.previewError

    private var feedSearchJob: Job? = null
    private var iconEnrichJob: Job? = null
    private val iconSemaphore = Semaphore(4)

    init {
        if (readerPreferences != null) {
            viewModelScope.launch {
                readerPreferences.selectedVoiceIdFlow.collect { voiceId ->
                    _uiState.update { it.copy(selectedVoiceId = voiceId) }
                    speechController?.setVoice(voiceId)
                }
            }
        }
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
                enrichSubscriptionIcons(subs)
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

    private fun enrichSubscriptionIcons(subs: List<RemoteSubscription>) {
        if (subs.isEmpty()) return
        iconEnrichJob?.cancel()
        iconEnrichJob = viewModelScope.launch {
            for (sub in subs) {
                if (isGoogleNewsUrl(sub.url) || isGoogleNewsUrl(sub.htmlUrl)) continue
                val targetUrl = sub.htmlUrl.ifBlank { sub.url }
                if (targetUrl.isBlank()) continue
                launch {
                    val highResIcon = iconSemaphore.withPermit {
                        repository.discoverWebsiteIconUrl(targetUrl)
                    }
                    if (!highResIcon.isNullOrBlank() && highResIcon != sub.iconUrl) {
                        _uiState.update { state ->
                            if (!state.isAuthenticated) {
                                state
                            } else {
                                state.copy(
                                    subscriptions = state.subscriptions.map { current ->
                                        if (current.id == sub.id) {
                                            current.copy(iconUrl = highResIcon)
                                        } else {
                                            current
                                        }
                                    }
                                )
                            }
                        }
                    }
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
                val removedUrlKey = subscription.url.trimEnd('/').lowercase()
                _uiState.update { state ->
                    state.copy(
                        subscriptions = state.subscriptions.filterNot { it.id == subscription.id },
                        removingSubscriptionIds = state.removingSubscriptionIds - subscription.id,
                        subscribedFeedUrls = state.subscribedFeedUrls - removedUrlKey,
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

    fun openAddSubscriptionSheet() {
        _uiState.update {
            it.copy(
                showAddSubscriptionSheet = true,
                feedSearchError = null,
            )
        }
    }

    fun dismissAddSubscriptionSheet() {
        feedSearchJob?.cancel()
        _uiState.update {
            it.copy(
                showAddSubscriptionSheet = false,
                feedSearchQuery = "",
                feedSearchResults = emptyList(),
                isSearchingFeeds = false,
                hasSearchedFeeds = false,
                feedSearchError = null,
            )
        }
    }

    fun onFeedSearchQueryChange(value: String) {
        _uiState.update {
            it.copy(
                feedSearchQuery = value,
                feedSearchError = null,
            )
        }
    }

    fun searchFeeds() {
        val query = _uiState.value.feedSearchQuery.trim()
        if (query.isEmpty()) return
        feedSearchJob?.cancel()
        feedSearchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSearchingFeeds = true,
                    hasSearchedFeeds = true,
                    feedSearchError = null,
                )
            }
            val result = repository.searchFeeds(query)
            result.onSuccess { items ->
                _uiState.update { state ->
                    state.copy(
                        feedSearchResults = items,
                        isSearchingFeeds = false,
                        feedSearchError = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    state.copy(
                        feedSearchResults = emptyList(),
                        isSearchingFeeds = false,
                        feedSearchError = err.message ?: "Unable to search feeds right now.",
                    )
                }
            }
        }
    }

    fun subscribeToFeed(result: RemoteFeedSearchResult) {
        val key = result.feedUrl.trimEnd('/').lowercase()
        if (key in _uiState.value.subscribingFeedUrls) return
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    subscribingFeedUrls = state.subscribingFeedUrls + key,
                    feedSearchError = null,
                )
            }
            val outcome = repository.subscribe(result.feedUrl, result.title)
            outcome.onSuccess {
                _uiState.update { state ->
                    state.copy(
                        subscribingFeedUrls = state.subscribingFeedUrls - key,
                        subscribedFeedUrls = state.subscribedFeedUrls + key,
                    )
                }
                loadSubscriptions()
            }.onFailure { err ->
                _uiState.update { state ->
                    state.copy(
                        subscribingFeedUrls = state.subscribingFeedUrls - key,
                        feedSearchError = err.message ?: "Couldn't subscribe to this feed.",
                    )
                }
            }
        }
    }

    fun logout() {
        iconEnrichJob?.cancel()
        feedSearchJob?.cancel()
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

    fun selectVoice(voiceId: String) {
        val normalized = ReaderVoices.normalizeVoiceId(voiceId)
        _uiState.update { it.copy(selectedVoiceId = normalized) }
        speechController?.setVoice(normalized)
        if (readerPreferences != null) {
            viewModelScope.launch {
                readerPreferences.setSelectedVoiceId(normalized)
            }
        }
    }

    fun loadSystemVoices() {
        speechController?.loadSystemVoices()
    }

    fun previewVoice(voiceId: String, sampleText: String) {
        speechController?.previewVoice(voiceId, sampleText)
    }

    fun stopVoicePreview() {
        speechController?.stopPreview()
    }

    fun clearPreviewError() {
        speechController?.clearPreviewError()
    }

    override fun onCleared() {
        speechController?.release()
        super.onCleared()
    }

    class Factory(
        private val repository: ArticleRepository,
        private val readerPreferences: ReaderPreferences? = null,
        private val speechControllerFactory: (() -> ArticleSpeechController)? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(
                repository = repository,
                readerPreferences = readerPreferences,
                speechController = speechControllerFactory?.invoke(),
            ) as T
        }
    }
}
