package com.example.data.repository

import com.example.data.local.ArticleDao
import com.example.data.local.ArticleEntity
import com.example.data.local.CredentialStore
import com.example.data.local.FreshRssCredentials
import com.example.data.parser.ArticleBlock
import com.example.data.parser.ArticleContentParser
import com.example.data.remote.FeedDiscoveryClient
import com.example.data.remote.FeedPreviewClient
import com.example.data.remote.FreshRssAuthException
import com.example.data.remote.FreshRssClient
import com.example.data.remote.RemoteFeedSearchResult
import com.example.data.remote.RemoteSubscription
import com.example.data.remote.isGoogleNewsUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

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
    private val feedDiscoveryClient: FeedDiscoveryClient = FeedDiscoveryClient(),
    private val feedPreviewClient: FeedPreviewClient = FeedPreviewClient(),
) {
    private val syncMutex = Mutex()
    private val enrichSemaphore = Semaphore(4)
    private val attemptedImageLookupIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val summaryListAdapter = Moshi.Builder().build()
        .adapter<List<String>>(Types.newParameterizedType(List::class.java, String::class.java))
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
        val baseFlow = if (sessionKeepIds.isEmpty()) {
            articleDao.observeUnreadAndSaved()
        } else {
            articleDao.observeFeed(sessionKeepIds)
        }
        return baseFlow.map { articles ->
            val nowMillis = System.currentTimeMillis()
            articles
                .filter { shouldKeepForGoogleNewsRecency(it.url, it.publishedAtMillis, it.isSaved, nowMillis) }
                .sortedByDescending { it.publishedAtMillis }
        }
    }

    fun observeSavedArticles(): Flow<List<ArticleEntity>> = articleDao.observeSavedArticles()

    fun observeSavedCount(): Flow<Int> = articleDao.observeSavedCount()

    fun observeSavedIds(): Flow<Set<String>> = articleDao.observeSavedIds().map { it.toSet() }

    fun observeArticle(id: String): Flow<ArticleEntity?> = articleDao.observeArticle(id)

    suspend fun previewFeed(
        feedUrl: String,
        fallbackPublisher: String,
    ): Result<List<ArticleEntity>> {
        return runCatching {
            feedPreviewClient.fetchPreviewArticles(
                feedUrl = feedUrl,
                fallbackPublisher = fallbackPublisher,
            )
        }
    }

    suspend fun ensurePreviewArticleInDb(article: ArticleEntity): ArticleEntity {
        val localCandidate = article.copy(
            isLocalOnly = true,
            pendingReadSync = false,
            pendingSaveSync = false,
        )
        articleDao.insertArticleIfMissing(localCandidate)
        return articleDao.getArticle(localCandidate.id) ?: localCandidate
    }

    suspend fun toggleSavedPreviewArticle(article: ArticleEntity): Boolean {
        val stored = ensurePreviewArticleInDb(article)
        val targetSaved = !stored.isSaved
        articleDao.setSaved(id = stored.id, isSaved = targetSaved, pendingSync = false)
        return targetSaved
    }

    suspend fun savePreviewArticle(article: ArticleEntity): Boolean {
        val stored = ensurePreviewArticleInDb(article)
        if (stored.isSaved) return false
        articleDao.setSaved(id = stored.id, isSaved = true, pendingSync = false)
        return true
    }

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
                attemptedImageLookupIds.clear()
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
        attemptedImageLookupIds.clear()
        credentialStore.clearCredentials()
        articleDao.deleteAll()
    }

    suspend fun discoverServerIconUrl(serverUrl: String): String? {
        return runCatching {
            val baseUrl = freshRssClient.normalizeApiBaseUrl(serverUrl)
            freshRssClient.discoverServerIconUrl(baseUrl)
        }.getOrNull()
    }

    suspend fun discoverWebsiteIconUrl(siteUrl: String): String? {
        return runCatching {
            freshRssClient.discoverWebsiteIconUrl(siteUrl)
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

    suspend fun searchFeeds(query: String): Result<List<RemoteFeedSearchResult>> {
        return try {
            Result.success(feedDiscoveryClient.search(query))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun subscribe(feedUrl: String, title: String? = null): Result<Unit> {
        val creds = credentialStore.getCredentials()
        if (!creds.isConfigured) return Result.failure(IllegalStateException("Not connected."))
        return try {
            val (baseUrl, authToken) = ensureAuthToken(creds)
            executeWithReauth(creds, baseUrl, authToken) { activeToken ->
                val actionToken = freshRssClient.fetchActionToken(baseUrl, activeToken)
                freshRssClient.subscribe(baseUrl, activeToken, actionToken, feedUrl, title)
            }
            syncArticles()
            Result.success(Unit)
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
            // Refresh local feed cache so removed subscription's articles are immediately dropped from Room.
            syncArticles(pruneMissingUnread = true)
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
    suspend fun syncArticles(pruneMissingUnread: Boolean = false): SyncResult = syncMutex.withLock {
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

            val nowMillis = System.currentTimeMillis()
            val remoteItems = freshRssClient.fetchUnreadAndStarred(baseUrl, activeAuthToken)
                .filter { shouldKeepForGoogleNewsRecency(it.url, it.publishedAtMillis, it.isSaved, nowMillis) }
                .sortedByDescending { it.publishedAtMillis }
            val existingById = articleDao.getArticlesByIds(remoteItems.map { it.id })
                .associateBy { it.id }

            val merged = remoteItems.map { remote ->
                val existing = existingById[remote.id]
                if (existing != null) {
                    val remoteImage = remote.imageUrl?.takeIf { it.isNotBlank() }
                        ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
                    val existingImage = existing.imageUrl?.takeIf { it.isNotBlank() }
                        ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
                    val mergedImage = when {
                        remoteImage != null && !ArticleContentParser.isLikelyLowResThumbnail(remoteImage) -> remoteImage
                        existingImage != null && !ArticleContentParser.isLikelyLowResThumbnail(existingImage) -> existingImage
                        else -> remoteImage ?: existingImage
                    }
                    ArticleEntity(
                        id = remote.id,
                        title = remote.title,
                        url = remote.url,
                        imageUrl = mergedImage,
                        publisher = remote.publisher,
                        publishedAtMillis = remote.publishedAtMillis,
                        rawContentHtml = remote.rawContentHtml.ifBlank { existing.rawContentHtml },
                        parsedContentJson = existing.parsedContentJson,
                        parsedPlainText = existing.parsedPlainText,
                        summaryBulletsJson = existing.summaryBulletsJson,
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
            if (pruneMissingUnread) {
                val activeIds = merged.map { it.id }.distinct()
                if (activeIds.isNotEmpty()) {
                    articleDao.upsertArticles(merged)
                    articleDao.pruneRemovedArticles(activeIds)
                    val activeSet = activeIds.toSet()
                    _sessionKeepIds.update { it.intersect(activeSet) }
                } else {
                    articleDao.pruneAllUnpinnedArticles()
                    _sessionKeepIds.value = emptySet()
                }
            } else if (merged.isNotEmpty() || keepIds.isNotEmpty()) {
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
        if (existing.isLocalOnly) {
            if (!existing.isRead) {
                articleDao.markRead(id = id, pendingSync = false)
            }
            return
        }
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
        if (existing.isLocalOnly) {
            articleDao.setSaved(id = id, isSaved = targetSaved, pendingSync = false)
            return targetSaved
        }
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

    suspend fun saveArticle(id: String): Boolean {
        val existing = articleDao.getArticle(id) ?: return false
        if (existing.isSaved) return false
        if (existing.isLocalOnly) {
            articleDao.setSaved(id = id, isSaved = true, pendingSync = false)
            return true
        }
        val creds = credentialStore.getCredentials()
        articleDao.setSaved(id = id, isSaved = true, pendingSync = creds.isConfigured)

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
                        addTag = FreshRssClient.TAG_STARRED,
                    )
                }
                articleDao.clearPendingSaveSync(id)
            }
        }
        return true
    }

    suspend fun loadFullArticle(articleId: String): LoadedArticleContent? {
        val article = articleDao.getArticle(articleId)
            ?: articleDao.observeArticle(articleId).first()
            ?: return null

        val cached = contentParser.deserializeCached(article.parsedContentJson)
        if (cached != null && !article.parsedPlainText.isNullOrBlank()) {
            val cachedHero = cached.second?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
            val currentHero = article.imageUrl?.takeIf { it.isNotBlank() }
                ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
            val heroImageUrl = selectHigherQualityImage(currentHero, cachedHero)
            val updatedArticle = if (heroImageUrl != null && heroImageUrl != article.imageUrl) {
                articleDao.upgradeImageUrl(article.id, heroImageUrl)
                article.copy(imageUrl = heroImageUrl)
            } else {
                article
            }
            return LoadedArticleContent(
                article = updatedArticle,
                blocks = cached.first,
                plainText = article.parsedPlainText,
                heroImageUrl = heroImageUrl,
            )
        }

        val parsed = contentParser.parseArticle(
            articleUrl = article.url,
            articleTitle = article.title,
            fallbackHtml = article.rawContentHtml,
            existingHeroImageUrl = article.imageUrl,
        )
        val parsedHero = parsed.heroImageUrl?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
        val currentHero = article.imageUrl?.takeIf { it.isNotBlank() }
            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
        val bestHero = selectHigherQualityImage(currentHero, parsedHero)
        val updatedArticle = if (bestHero != null && bestHero != article.imageUrl) {
            articleDao.upgradeImageUrl(article.id, bestHero)
            article.copy(imageUrl = bestHero)
        } else {
            article
        }
        if (parsed.blocks.isNotEmpty() && parsed.isRemoteContent) {
            articleDao.saveParsedContent(
                id = article.id,
                json = contentParser.serializeCached(parsed.blocks, bestHero),
                plainText = parsed.plainText,
            )
        }
        return LoadedArticleContent(
            article = updatedArticle,
            blocks = parsed.blocks,
            plainText = parsed.plainText,
            heroImageUrl = bestHero,
        )
    }

    /**
     * Backfills missing or low-resolution article thumbnail URLs by upgrading Photon/WordPress URLs
     * directly, re-scanning stored feed HTML (no network), and then fetching article `<head>`
     * metadata with bounded concurrency.
     */
    suspend fun enrichMissingImages(limit: Int = 30) {
        val candidates = articleDao.getArticlesMissingImages(limit)
            .filter { article ->
                val url = article.imageUrl?.trim().orEmpty()
                url.isEmpty() ||
                    ArticleContentParser.upgradeThumbnailUrl(url) != url ||
                    ArticleContentParser.isLikelyLowResThumbnail(url)
            }
            .filter { attemptedImageLookupIds.add(it.id) }
        if (candidates.isEmpty()) return

        coroutineScope {
            for (article in candidates) {
                launch {
                    try {
                        val existingUrl = article.imageUrl?.trim().orEmpty()
                        val upgradedExisting = existingUrl.takeIf { it.isNotEmpty() }
                            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
                        if (upgradedExisting != null &&
                            upgradedExisting != existingUrl &&
                            !ArticleContentParser.isLikelyLowResThumbnail(upgradedExisting)
                        ) {
                            articleDao.upgradeImageUrl(article.id, upgradedExisting)
                            return@launch
                        }

                        val fromFeedHtml = ArticleContentParser.extractHeroImageFromHtml(
                            html = article.rawContentHtml,
                            baseUrl = article.url,
                        )?.let { ArticleContentParser.upgradeThumbnailUrl(it) }

                        val resolvedImage = when {
                            fromFeedHtml != null && !ArticleContentParser.isLikelyLowResThumbnail(fromFeedHtml) ->
                                fromFeedHtml
                            else -> enrichSemaphore.withPermit {
                                contentParser.fetchHeroImageUrl(article.url)
                                    ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
                            } ?: fromFeedHtml
                        }
                        val best = selectHigherQualityImage(upgradedExisting, resolvedImage)
                        if (best != null && best != existingUrl) {
                            articleDao.upgradeImageUrl(article.id, best)
                        }
                    } catch (e: CancellationException) {
                        attemptedImageLookupIds.remove(article.id)
                        throw e
                    } catch (_: Exception) {
                        // Best-effort enrichment; article reader will still retry on open.
                    }
                }
            }
        }
    }

    private fun selectHigherQualityImage(existingUrl: String?, candidateUrl: String?): String? {
        val current = existingUrl?.takeIf { it.isNotBlank() }
        val candidate = candidateUrl?.takeIf { it.isNotBlank() }
        return when {
            candidate == null -> current
            current == null -> candidate
            ArticleContentParser.isLikelyLowResThumbnail(current) &&
                !ArticleContentParser.isLikelyLowResThumbnail(candidate) -> candidate
            else -> current
        }
    }

    suspend fun saveSummary(articleId: String, bullets: List<String>) {
        if (bullets.isEmpty()) return
        articleDao.saveSummary(
            id = articleId,
            summaryJson = summaryListAdapter.toJson(bullets),
        )
    }

    fun deserializeSummary(json: String?): List<String>? {
        if (json.isNullOrBlank()) return null
        return runCatching { summaryListAdapter.fromJson(json) }
            .getOrNull()
            ?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }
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

internal const val GOOGLE_NEWS_MAX_AGE_MILLIS: Long = 30L * 24L * 60L * 60L * 1000L

internal fun shouldKeepForGoogleNewsRecency(
    url: String,
    publishedAtMillis: Long,
    isSaved: Boolean,
    nowMillis: Long,
): Boolean {
    if (isSaved || !isGoogleNewsUrl(url)) return true
    return publishedAtMillis >= nowMillis - GOOGLE_NEWS_MAX_AGE_MILLIS
}
