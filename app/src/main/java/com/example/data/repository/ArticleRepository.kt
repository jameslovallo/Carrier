package com.example.data.repository

import com.example.data.local.ArticleDao
import com.example.data.local.ArticleEntity
import com.example.data.local.CredentialStore
import com.example.data.local.FreshRssCredentials
import com.example.data.parser.ArticleBlock
import com.example.data.parser.ArticleContentParser
import com.example.data.remote.FreshRssAuthException
import com.example.data.remote.FreshRssClient
import com.example.data.remote.RemoteSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface SyncResult {
    data object Success : SyncResult
    data object NotConfigured : SyncResult
    data class Error(val message: String, val isAuthError: Boolean = false) : SyncResult
}

data class LoadedArticleContent(
    val article: ArticleEntity,
    val blocks: List<ArticleBlock>,
    val plainText: String,
    val heroImageUrl: String?,
)

class ArticleRepository(
    private val articleDao: ArticleDao,
    private val credentialStore: CredentialStore,
    private val freshRssClient: FreshRssClient,
    private val contentParser: ArticleContentParser,
) {
    private val syncMutex = Mutex()
    private val _sessionKeepIds = MutableStateFlow<Set<String>>(emptySet())

    // Keeps articles marked read during the current session (by scrolling past or opening them)
    // visible in place until pull-to-refresh or app restart.
    val sessionKeepIds: StateFlow<Set<String>> = _sessionKeepIds.asStateFlow()

    val isConfiguredFlow: Flow<Boolean> = credentialStore.isConfiguredFlow
    val credentialsFlow: Flow<FreshRssCredentials> = credentialStore.credentialsFlow

    fun keepInSession(id: String) {
        _sessionKeepIds.update { it + id }
    }

    fun clearSessionKeepIds() {
        _sessionKeepIds.value = emptySet()
    }

    fun observeFeed(sessionKeepIds: List<String>): Flow<List<ArticleEntity>> {
        return if (sessionKeepIds.isEmpty()) {
            articleDao.observeUnreadAndSaved()
        } else {
            articleDao.observeFeed(sessionKeepIds)
        }
    }

    fun observeSavedArticles(): Flow<List<ArticleEntity>> = articleDao.observeSavedArticles()

    fun observeArticle(id: String): Flow<ArticleEntity?> = articleDao.observeArticle(id)

    suspend fun getCredentials(): FreshRssCredentials = credentialStore.getCredentials()

    /**
     * Authenticates with FreshRSS, stores encrypted credentials, and immediately runs an initial sync.
     */
    suspend fun connectAndSync(
        serverUrl: String,
        username: String,
        apiPassword: String,
    ): SyncResult {
        return try {
            val previous = credentialStore.getCredentials()
            val (normalizedUrl, authToken) = freshRssClient.authenticate(
                rawServerUrl = serverUrl,
                username = username,
                apiPassword = apiPassword,
            )
            // Clear stale articles if connecting to a different account or server.
            if (previous.serverUrl.isNotBlank() &&
                (previous.serverUrl != normalizedUrl || previous.username != username.trim())
            ) {
                clearSessionKeepIds()
                articleDao.deleteAll()
            }
            credentialStore.saveCredentials(
                serverUrl = normalizedUrl,
                username = username.trim(),
                apiPassword = apiPassword,
                authToken = authToken,
            )
            syncArticles()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FreshRssAuthException) {
            SyncResult.Error(e.message ?: "Authentication failed.", isAuthError = true)
        } catch (e: Exception) {
            SyncResult.Error(e.message ?: "Connection failed.")
        }
    }

    suspend fun logout() {
        clearSessionKeepIds()
        credentialStore.clearCredentials()
        articleDao.deleteAll()
    }

    suspend fun discoverServerIconUrl(serverUrl: String): String? {
        return runCatching {
            val baseUrl = freshRssClient.normalizeApiBaseUrl(serverUrl)
            freshRssClient.discoverServerIconUrl(baseUrl)
        }.getOrNull()
    }

    suspend fun fetchSubscriptions(): Result<List<RemoteSubscription>> {
        val creds = credentialStore.getCredentials()
        if (!creds.isConfigured) return Result.success(emptyList())
        return try {
            val (baseUrl, authToken) = ensureAuthToken(creds)
            val (_, subs) = executeWithReauth(creds, baseUrl, authToken) { activeToken ->
                freshRssClient.fetchSubscriptions(baseUrl, activeToken)
            }
            Result.success(subs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun unsubscribe(streamId: String): Result<Unit> {
        val creds = credentialStore.getCredentials()
        if (!creds.isConfigured) return Result.failure(IllegalStateException("Not connected."))
        return try {
            val (baseUrl, authToken) = ensureAuthToken(creds)
            executeWithReauth(creds, baseUrl, authToken) { activeToken ->
                val actionToken = freshRssClient.fetchActionToken(baseUrl, activeToken)
                freshRssClient.unsubscribe(baseUrl, activeToken, actionToken, streamId)
            }
            // Refresh local feed cache so removed subscription's articles are reconciled with FreshRSS.
            syncArticles()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Flushes pending local read/save changes to FreshRSS, then pulls latest unread and starred items.
     */
    suspend fun syncArticles(): SyncResult = syncMutex.withLock {
        val creds = credentialStore.getCredentials()
        if (!creds.isConfigured) return SyncResult.NotConfigured

        return try {
            val (baseUrl, authToken) = ensureAuthToken(creds)
            val activeAuthToken = executeWithReauth(creds, baseUrl, authToken) { token ->
                freshRssClient.fetchActionToken(baseUrl, token)
            }.let { (activeToken, csrfToken) ->
                pushPendingChanges(baseUrl, activeToken, csrfToken)
                activeToken
            }

            val remoteItems = freshRssClient.fetchUnreadAndStarred(baseUrl, activeAuthToken)
            val existingById = articleDao.getArticlesByIds(remoteItems.map { it.id })
                .associateBy { it.id }

            val merged = remoteItems.map { remote ->
                val existing = existingById[remote.id]
                if (existing != null) {
                    ArticleEntity(
                        id = remote.id,
                        title = remote.title,
                        url = remote.url,
                        imageUrl = remote.imageUrl ?: existing.imageUrl,
                        publisher = remote.publisher,
                        publishedAtMillis = remote.publishedAtMillis,
                        rawContentHtml = remote.rawContentHtml.ifBlank { existing.rawContentHtml },
                        parsedContentJson = existing.parsedContentJson,
                        parsedPlainText = existing.parsedPlainText,
                        isRead = if (existing.pendingReadSync) existing.isRead else remote.isRead,
                        isSaved = if (existing.pendingSaveSync) existing.isSaved else remote.isSaved,
                        pendingReadSync = existing.pendingReadSync,
                        pendingSaveSync = existing.pendingSaveSync,
                    )
                } else {
                    ArticleEntity(
                        id = remote.id,
                        title = remote.title,
                        url = remote.url,
                        imageUrl = remote.imageUrl,
                        publisher = remote.publisher,
                        publishedAtMillis = remote.publishedAtMillis,
                        rawContentHtml = remote.rawContentHtml,
                        isRead = remote.isRead,
                        isSaved = remote.isSaved,
                    )
                }
            }

            val keepIds = _sessionKeepIds.value
            if (merged.isNotEmpty() || keepIds.isNotEmpty()) {
                if (merged.isNotEmpty()) {
                    articleDao.upsertArticles(merged)
                }
                val activeIds = (merged.map { it.id } + keepIds).distinct()
                articleDao.pruneOldReadArticles(activeIds)
            } else {
                articleDao.pruneAllUnpinnedReadArticles()
            }

            credentialStore.updateLastSync()
            SyncResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: FreshRssAuthException) {
            SyncResult.Error(e.message ?: "Authentication failed.", isAuthError = true)
        } catch (e: Exception) {
            SyncResult.Error(e.message ?: "Unable to sync right now.")
        }
    }

    suspend fun markRead(id: String) {
        val existing = articleDao.getArticle(id) ?: return
        if (existing.isRead) return
        keepInSession(id)
        val creds = credentialStore.getCredentials()
        articleDao.markRead(id = id, pendingSync = creds.isConfigured)

        if (!creds.isConfigured) return
        runCatching {
            val (baseUrl, authToken) = ensureAuthToken(creds)
            executeWithReauth(creds, baseUrl, authToken) { activeToken ->
                val actionToken = freshRssClient.fetchActionToken(baseUrl, activeToken)
                freshRssClient.editTag(
                    baseUrl = baseUrl,
                    authToken = activeToken,
                    actionToken = actionToken,
                    itemId = id,
                    addTag = FreshRssClient.TAG_READ,
                )
            }
            articleDao.clearPendingReadSync(id)
        }
    }

    suspend fun toggleSaved(id: String): Boolean {
        val existing = articleDao.getArticle(id) ?: return false
        val targetSaved = !existing.isSaved
        val creds = credentialStore.getCredentials()
        articleDao.setSaved(id = id, isSaved = targetSaved, pendingSync = creds.isConfigured)

        if (creds.isConfigured) {
            runCatching {
                val (baseUrl, authToken) = ensureAuthToken(creds)
                executeWithReauth(creds, baseUrl, authToken) { activeToken ->
                    val actionToken = freshRssClient.fetchActionToken(baseUrl, activeToken)
                    freshRssClient.editTag(
                        baseUrl = baseUrl,
                        authToken = activeToken,
                        actionToken = actionToken,
                        itemId = id,
                        addTag = if (targetSaved) FreshRssClient.TAG_STARRED else null,
                        removeTag = if (!targetSaved) FreshRssClient.TAG_STARRED else null,
                    )
                }
                articleDao.clearPendingSaveSync(id)
            }
        }
        return targetSaved
    }

    suspend fun loadFullArticle(articleId: String): LoadedArticleContent? {
        val article = articleDao.getArticle(articleId)
            ?: articleDao.observeArticle(articleId).first()
            ?: return null

        val cached = contentParser.deserializeCached(article.parsedContentJson)
        if (cached != null && !article.parsedPlainText.isNullOrBlank()) {
            return LoadedArticleContent(
                article = article,
                blocks = cached.first,
                plainText = article.parsedPlainText,
                heroImageUrl = cached.second ?: article.imageUrl,
            )
        }

        val parsed = contentParser.parseArticle(
            articleUrl = article.url,
            articleTitle = article.title,
            fallbackHtml = article.rawContentHtml,
            existingHeroImageUrl = article.imageUrl,
        )
        if (parsed.blocks.isNotEmpty()) {
            articleDao.saveParsedContent(
                id = article.id,
                json = contentParser.serializeCached(parsed.blocks, parsed.heroImageUrl),
                plainText = parsed.plainText,
            )
        }
        return LoadedArticleContent(
            article = article,
            blocks = parsed.blocks,
            plainText = parsed.plainText,
            heroImageUrl = parsed.heroImageUrl,
        )
    }

    private suspend fun pushPendingChanges(
        baseUrl: String,
        authToken: String,
        actionToken: String,
    ) {
        val pending = articleDao.getPendingSyncArticles()
        for (article in pending) {
            if (article.pendingReadSync && article.isRead) {
                runCatching {
                    freshRssClient.editTag(
                        baseUrl = baseUrl,
                        authToken = authToken,
                        actionToken = actionToken,
                        itemId = article.id,
                        addTag = FreshRssClient.TAG_READ,
                    )
                    articleDao.clearPendingReadSync(article.id)
                }
            }
            if (article.pendingSaveSync) {
                runCatching {
                    freshRssClient.editTag(
                        baseUrl = baseUrl,
                        authToken = authToken,
                        actionToken = actionToken,
                        itemId = article.id,
                        addTag = if (article.isSaved) FreshRssClient.TAG_STARRED else null,
                        removeTag = if (!article.isSaved) FreshRssClient.TAG_STARRED else null,
                    )
                    articleDao.clearPendingSaveSync(article.id)
                }
            }
        }
    }

    private suspend fun ensureAuthToken(creds: FreshRssCredentials): Pair<String, String> {
        val baseUrl = freshRssClient.normalizeApiBaseUrl(creds.serverUrl)
        if (creds.authToken.isNotBlank()) return baseUrl to creds.authToken
        val (freshUrl, token) = freshRssClient.authenticate(
            rawServerUrl = baseUrl,
            username = creds.username,
            apiPassword = creds.apiPassword,
        )
        credentialStore.updateAuthToken(token)
        return freshUrl to token
    }

    private suspend fun <T> executeWithReauth(
        creds: FreshRssCredentials,
        baseUrl: String,
        authToken: String,
        block: suspend (String) -> T,
    ): Pair<String, T> {
        return try {
            authToken to block(authToken)
        } catch (e: FreshRssAuthException) {
            val (_, refreshedToken) = freshRssClient.authenticate(
                rawServerUrl = baseUrl,
                username = creds.username,
                apiPassword = creds.apiPassword,
            )
            credentialStore.updateAuthToken(refreshedToken)
            refreshedToken to block(refreshedToken)
        }
    }
}
