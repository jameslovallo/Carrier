package com.example.data.remote

import com.example.data.parser.ArticleContentParser
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class GReaderStreamResponse(
    val items: List<GReaderItem> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class GReaderItem(
    val id: String = "",
    val title: String? = null,
    val published: Long? = null,
    val crawlTimeMsec: String? = null,
    val timestampUsec: String? = null,
    val categories: List<String> = emptyList(),
    val canonical: List<GReaderLink> = emptyList(),
    val alternate: List<GReaderLink> = emptyList(),
    val origin: GReaderOrigin? = null,
    val summary: GReaderContent? = null,
    val content: GReaderContent? = null,
    val enclosure: List<GReaderEnclosure> = emptyList(),
    val visual: GReaderVisual? = null,
)

@JsonClass(generateAdapter = true)
data class GReaderLink(val href: String? = null)

@JsonClass(generateAdapter = true)
data class GReaderOrigin(
    val streamId: String? = null,
    val title: String? = null,
    val htmlUrl: String? = null,
)

@JsonClass(generateAdapter = true)
data class GReaderContent(val content: String? = null)

@JsonClass(generateAdapter = true)
data class GReaderEnclosure(
    val href: String? = null,
    val type: String? = null,
)

@JsonClass(generateAdapter = true)
data class GReaderVisual(val url: String? = null)

@JsonClass(generateAdapter = true)
data class GReaderSubscriptionListResponse(
    val subscriptions: List<GReaderSubscription> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class GReaderSubscription(
    val id: String = "",
    val title: String? = null,
    val url: String? = null,
    val htmlUrl: String? = null,
    val iconUrl: String? = null,
)

@JsonClass(generateAdapter = true)
data class GReaderUnreadCountResponse(
    val unreadcounts: List<GReaderUnreadCount> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class GReaderUnreadCount(
    val id: String = "",
    val count: Int = 0,
)

data class RemoteSubscription(
    val id: String,
    val title: String,
    val url: String,
    val htmlUrl: String,
    val iconUrl: String?,
    val unreadCount: Int,
)

data class RemoteArticle(
    val id: String,
    val title: String,
    val url: String,
    val imageUrl: String?,
    val publisher: String,
    val publishedAtMillis: Long,
    val rawContentHtml: String,
    val isRead: Boolean,
    val isSaved: Boolean,
)

class FreshRssAuthException(message: String) : IOException(message)
class FreshRssUrlException(message: String) : IOException(message)

/**
 * Minimal client for FreshRSS's Google Reader API (`/api/greader.php`).
 * Never logs credentials, passwords, or session tokens.
 */
class FreshRssClient(
    private val okHttpClient: OkHttpClient = defaultHttpClient(),
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val streamAdapter = moshi.adapter(GReaderStreamResponse::class.java)
    private val subscriptionListAdapter = moshi.adapter(GReaderSubscriptionListResponse::class.java)
    private val unreadCountAdapter = moshi.adapter(GReaderUnreadCountResponse::class.java)

    /**
     * Normalizes a user-provided FreshRSS base URL into its `/api/greader.php` root.
     * Validates that the scheme is strictly http or https and the host is present.
     */
    fun normalizeApiBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) throw FreshRssUrlException("Server URL is empty.")
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val parsed = withScheme.toHttpUrlOrNull()
            ?: throw FreshRssUrlException("Enter a valid http:// or https:// server URL.")
        if (parsed.scheme != "https" && parsed.scheme != "http") {
            throw FreshRssUrlException("Only http:// and https:// URLs are supported.")
        }
        val clean = parsed.newBuilder()
            .query(null)
            .fragment(null)
            .build()
            .toString()
            .trimEnd('/')
        return when {
            clean.lowercase().endsWith("/api/greader.php") -> clean
            else -> "$clean/api/greader.php"
        }
    }

    suspend fun authenticate(
        rawServerUrl: String,
        username: String,
        apiPassword: String,
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val baseUrl = normalizeApiBaseUrl(rawServerUrl)
        val body = FormBody.Builder()
            .add("Email", username.trim())
            .add("Passwd", apiPassword)
            .build()
        val request = Request.Builder()
            .url("$baseUrl/accounts/ClientLogin")
            .post(body)
            .header("User-Agent", USER_AGENT)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            val responseText = response.body?.string().orEmpty()
            if (response.code == 401 || response.code == 403) {
                throw FreshRssAuthException("Invalid username or API password.")
            }
            if (!response.isSuccessful) {
                throw IOException("Server returned HTTP ${response.code}")
            }
            val authToken = responseText.lineSequence()
                .firstOrNull { it.startsWith("Auth=") }
                ?.removePrefix("Auth=")
                ?.trim()
                .orEmpty()
            if (authToken.isEmpty() || authToken.equals("null", ignoreCase = true)) {
                throw FreshRssAuthException("Authentication failed.")
            }
            baseUrl to authToken
        }
    }

    suspend fun fetchActionToken(baseUrl: String, authToken: String): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$baseUrl/reader/api/0/token")
                .get()
                .header("Authorization", "GoogleLogin auth=$authToken")
                .header("User-Agent", USER_AGENT)
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    throw FreshRssAuthException("Session expired.")
                }
                if (!response.isSuccessful) {
                    throw IOException("Token request failed (HTTP ${response.code})")
                }
                response.body?.string()?.trim().orEmpty()
            }
        }

    suspend fun fetchUnreadAndStarred(
        baseUrl: String,
        authToken: String,
        maxItems: Int = 120,
    ): List<RemoteArticle> = withContext(Dispatchers.IO) {
        val unread = fetchStream(
            baseUrl = baseUrl,
            authToken = authToken,
            streamId = "user/-/state/com.google/reading-list",
            excludeTag = "user/-/state/com.google/read",
            count = maxItems,
        )
        val starred = fetchStream(
            baseUrl = baseUrl,
            authToken = authToken,
            streamId = "user/-/state/com.google/starred",
            excludeTag = null,
            count = maxItems,
        )
        val merged = LinkedHashMap<String, RemoteArticle>()
        for (item in unread) merged[item.id] = item
        for (item in starred) {
            val existing = merged[item.id]
            merged[item.id] = if (existing != null) {
                existing.copy(isSaved = true)
            } else {
                item.copy(isSaved = true)
            }
        }
        merged.values.sortedByDescending { it.publishedAtMillis }
    }

    suspend fun editTag(
        baseUrl: String,
        authToken: String,
        actionToken: String,
        itemId: String,
        addTag: String? = null,
        removeTag: String? = null,
    ) = withContext(Dispatchers.IO) {
        val formBuilder = FormBody.Builder()
            .add("T", actionToken)
            .add("i", itemId)
        if (!addTag.isNullOrBlank()) formBuilder.add("a", addTag)
        if (!removeTag.isNullOrBlank()) formBuilder.add("r", removeTag)

        val request = Request.Builder()
            .url("$baseUrl/reader/api/0/edit-tag")
            .post(formBuilder.build())
            .header("Authorization", "GoogleLogin auth=$authToken")
            .header("User-Agent", USER_AGENT)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw FreshRssAuthException("Session expired.")
            }
            if (!response.isSuccessful) {
                throw IOException("Failed to update article state (HTTP ${response.code})")
            }
        }
    }

    suspend fun fetchSubscriptions(
        baseUrl: String,
        authToken: String,
    ): List<RemoteSubscription> = withContext(Dispatchers.IO) {
        val serverRoot = baseUrl.removeSuffix("/api/greader.php").trimEnd('/')
        val serverHttpUrl = serverRoot.toHttpUrlOrNull()

        val subscriptions = fetchSubscriptionList(baseUrl, authToken)
        val unreadCounts = runCatching { fetchUnreadCounts(baseUrl, authToken) }
            .getOrDefault(emptyMap())

        subscriptions.mapNotNull { sub ->
            if (sub.id.isBlank()) return@mapNotNull null
            val feedUrl = sub.url?.trim().orEmpty()
            val htmlUrl = sub.htmlUrl?.trim().orEmpty()
            val displayTitle = Jsoup.parse(sub.title.orEmpty()).text().trim()
                .ifBlank { htmlUrl.toHttpUrlOrNull()?.host?.removePrefix("www.").orEmpty() }
                .ifBlank { feedUrl.toHttpUrlOrNull()?.host?.removePrefix("www.").orEmpty() }
                .ifBlank { "Subscription" }

            val resolvedIcon = resolveSafeIconUrl(sub.iconUrl, serverHttpUrl)
                ?: htmlUrl.toHttpUrlOrNull()?.let { parsed ->
                    if (parsed.scheme == "http" || parsed.scheme == "https") {
                        parsed.newBuilder().encodedPath("/favicon.ico").query(null).fragment(null).build().toString()
                    } else {
                        null
                    }
                }

            RemoteSubscription(
                id = sub.id,
                title = displayTitle,
                url = feedUrl,
                htmlUrl = htmlUrl,
                iconUrl = resolvedIcon,
                unreadCount = unreadCounts[sub.id] ?: 0,
            )
        }.sortedBy { it.title.lowercase() }
    }

    suspend fun subscribe(
        baseUrl: String,
        authToken: String,
        actionToken: String,
        feedUrl: String,
        title: String? = null,
    ) = withContext(Dispatchers.IO) {
        val cleanFeedUrl = feedUrl.trim().removePrefix("feed/")
        if (!isSafeWebUrl(cleanFeedUrl)) {
            throw FreshRssUrlException("Invalid feed URL.")
        }
        val bodyBuilder = FormBody.Builder()
            .add("ac", "subscribe")
            .add("s", "feed/$cleanFeedUrl")
            .add("T", actionToken)
        if (!title.isNullOrBlank()) {
            bodyBuilder.add("t", title.trim())
        }

        val request = Request.Builder()
            .url("$baseUrl/reader/api/0/subscription/edit")
            .post(bodyBuilder.build())
            .header("Authorization", "GoogleLogin auth=$authToken")
            .header("User-Agent", USER_AGENT)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw FreshRssAuthException("Session expired.")
            }
            if (!response.isSuccessful) {
                throw IOException("Failed to subscribe (HTTP ${response.code})")
            }
        }
    }

    suspend fun unsubscribe(
        baseUrl: String,
        authToken: String,
        actionToken: String,
        streamId: String,
    ) = withContext(Dispatchers.IO) {
        val body = FormBody.Builder()
            .add("ac", "unsubscribe")
            .add("s", streamId)
            .add("T", actionToken)
            .build()

        val request = Request.Builder()
            .url("$baseUrl/reader/api/0/subscription/edit")
            .post(body)
            .header("Authorization", "GoogleLogin auth=$authToken")
            .header("User-Agent", USER_AGENT)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw FreshRssAuthException("Session expired.")
            }
            if (!response.isSuccessful) {
                throw IOException("Failed to remove subscription (HTTP ${response.code})")
            }
        }
    }

    private val websiteIconCache = ConcurrentHashMap<String, String>()

    /**
     * Attempts to resolve the FreshRSS server's web app manifest icon or HTML favicon.
     * Falls back to `/favicon.ico` on the server origin if discoverable.
     */
    suspend fun discoverServerIconUrl(baseUrl: String): String? {
        val serverRoot = baseUrl.removeSuffix("/api/greader.php").trimEnd('/')
        return discoverWebsiteIconUrl("$serverRoot/")
    }

    /**
     * Resolves a high-resolution raster icon for any website by inspecting its web app manifest
     * (`<link rel="manifest">`), then `apple-touch-icon` / sized `<link rel="icon">` tags,
     * falling back to `/favicon.ico`. Caches results by origin and sends no FreshRSS credentials.
     */
    suspend fun discoverWebsiteIconUrl(siteUrl: String): String? = withContext(Dispatchers.IO) {
        val targetHttpUrl = siteUrl.trim().toHttpUrlOrNull() ?: return@withContext null
        if (targetHttpUrl.scheme != "https" && targetHttpUrl.scheme != "http") return@withContext null

        val originKey = buildString {
            append(targetHttpUrl.scheme)
            append("://")
            append(targetHttpUrl.host.lowercase())
            if (targetHttpUrl.port != okhttp3.HttpUrl.defaultPort(targetHttpUrl.scheme)) {
                append(':')
                append(targetHttpUrl.port)
            }
        }
        websiteIconCache[originKey]?.let { return@withContext it }

        val originFavicon = targetHttpUrl.newBuilder()
            .encodedPath("/favicon.ico")
            .query(null)
            .fragment(null)
            .build()
            .toString()

        val htmlResult = runCatching {
            val request = Request.Builder()
                .url(targetHttpUrl)
                .get()
                .header("User-Agent", BROWSER_ICON_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val contentType = response.header("Content-Type").orEmpty()
                if (!contentType.contains("html", ignoreCase = true)) return@use null
                val finalUrl = response.request.url
                val body = readCappedString(response, 128_000L)
                if (body.isBlank()) return@use null
                finalUrl to body
            }
        }.getOrNull() ?: return@withContext originFavicon

        val (pageUrl, html) = htmlResult
        val doc = Jsoup.parse(html, pageUrl.toString())

        // 1. Prefer Web App Manifest icon (highest resolution raster icon, skipping monochrome masks).
        val manifestHref = doc.selectFirst("link[rel=manifest]")?.attr("href")?.trim()
        val manifestUrl = manifestHref?.takeIf { it.isNotBlank() }?.let { pageUrl.resolve(it) }
        if (manifestUrl != null && isSafeWebUrl(manifestUrl.toString())) {
            val manifestIcon = runCatching {
                val req = Request.Builder()
                    .url(manifestUrl)
                    .get()
                    .header("User-Agent", BROWSER_ICON_USER_AGENT)
                    .header("Accept", "application/manifest+json,application/json;q=0.9,*/*;q=0.8")
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = readCappedString(resp, 64_000L)
                    pickBestManifestIcon(raw, manifestUrl)
                }
            }.getOrNull()
            if (manifestIcon != null) {
                websiteIconCache[originKey] = manifestIcon
                return@withContext manifestIcon
            }
        }

        // 2. HTML apple-touch-icon / icon / shortcut icon links ranked by resolution.
        val iconCandidates = doc.select("link[rel~=^(?i)(apple-touch-icon(-precomposed)?|icon|shortcut\\s+icon)$]")
            .mapNotNull { el ->
                val href = el.attr("href").trim()
                if (href.isBlank()) return@mapNotNull null
                val resolved = pageUrl.resolve(href)?.toString() ?: return@mapNotNull null
                if (!isSafeWebUrl(resolved)) return@mapNotNull null
                val sizeScore = parseIconSizeScore(el.attr("sizes"))
                val rel = el.attr("rel").lowercase()
                val type = el.attr("type").lowercase()
                val isSvg = resolved.substringBefore('?').lowercase().endsWith(".svg") || type.contains("svg")
                val relBoost = when {
                    rel.contains("apple-touch-icon") -> 100
                    rel.contains("icon") -> 10
                    else -> 0
                }
                val svgPenalty = if (isSvg) -500 else 0
                resolved to (sizeScore + relBoost + svgPenalty)
            }
            .sortedByDescending { it.second }

        val best = iconCandidates
            .firstOrNull { !it.first.substringBefore('?').lowercase().endsWith(".svg") }
            ?.first
            ?: originFavicon
        websiteIconCache[originKey] = best
        best
    }

    private fun readCappedString(response: okhttp3.Response, maxBytes: Long): String {
        val body = response.body ?: return ""
        val bytes = body.source().let { source ->
            source.request(maxBytes + 1L)
            val size = minOf(source.buffer.size, maxBytes)
            source.buffer.readByteArray(size)
        }
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        return String(bytes, charset)
    }

    private fun fetchSubscriptionList(
        baseUrl: String,
        authToken: String,
    ): List<GReaderSubscription> {
        val request = Request.Builder()
            .url("$baseUrl/reader/api/0/subscription/list?output=json")
            .get()
            .header("Authorization", "GoogleLogin auth=$authToken")
            .header("User-Agent", USER_AGENT)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw FreshRssAuthException("Session expired.")
            }
            if (!response.isSuccessful) {
                throw IOException("Failed to fetch subscriptions (HTTP ${response.code})")
            }
            val body = response.body?.string().orEmpty()
            return subscriptionListAdapter.fromJson(body)?.subscriptions.orEmpty()
        }
    }

    private fun fetchUnreadCounts(
        baseUrl: String,
        authToken: String,
    ): Map<String, Int> {
        val request = Request.Builder()
            .url("$baseUrl/reader/api/0/unread-count?output=json")
            .get()
            .header("Authorization", "GoogleLogin auth=$authToken")
            .header("User-Agent", USER_AGENT)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw FreshRssAuthException("Session expired.")
            }
            if (!response.isSuccessful) return emptyMap()
            val body = response.body?.string().orEmpty()
            return unreadCountAdapter.fromJson(body)?.unreadcounts
                ?.associate { it.id to it.count }
                .orEmpty()
        }
    }

    private fun pickBestManifestIcon(jsonText: String, manifestUrl: okhttp3.HttpUrl): String? {
        if (jsonText.isBlank()) return null
        val root = JSONObject(jsonText)
        val icons = root.optJSONArray("icons") ?: return null
        var bestUrl: String? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until icons.length()) {
            val item = icons.optJSONObject(i) ?: continue
            val src = item.optString("src").trim()
            if (src.isBlank()) continue
            val resolved = manifestUrl.resolve(src)?.toString() ?: continue
            if (!isSafeWebUrl(resolved)) continue
            val type = item.optString("type").lowercase()
            if (type.contains("svg") || resolved.substringBefore('?').lowercase().endsWith(".svg")) {
                continue
            }
            val purpose = item.optString("purpose").lowercase().trim()
            if (purpose == "monochrome") {
                continue
            }
            val score = parseIconSizeScore(item.optString("sizes"))
            if (score > bestScore) {
                bestScore = score
                bestUrl = resolved
            }
        }
        return bestUrl
    }

    private fun parseIconSizeScore(sizes: String?): Int {
        if (sizes.isNullOrBlank()) return 0
        return sizes.split(' ')
            .mapNotNull { token ->
                val parts = token.lowercase().split('x')
                if (parts.size == 2) parts[0].toIntOrNull() else null
            }
            .maxOrNull() ?: 0
    }

    private fun resolveSafeIconUrl(rawIconUrl: String?, serverBaseUrl: okhttp3.HttpUrl?): String? {
        val trimmed = rawIconUrl?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        val resolved = if (trimmed.contains("://")) {
            trimmed
        } else {
            serverBaseUrl?.resolve(trimmed)?.toString()
        }
        return resolved?.takeIf { isSafeWebUrl(it) }
    }

    private fun fetchStream(
        baseUrl: String,
        authToken: String,
        streamId: String,
        excludeTag: String?,
        count: Int,
    ): List<RemoteArticle> {
        val urlBuilder = "$baseUrl/reader/api/0/stream/contents/$streamId"
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("output", "json")
            ?.addQueryParameter("n", count.toString())
            ?: throw FreshRssUrlException("Invalid server URL.")
        if (!excludeTag.isNullOrBlank()) {
            urlBuilder.addQueryParameter("xt", excludeTag)
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .get()
            .header("Authorization", "GoogleLogin auth=$authToken")
            .header("User-Agent", USER_AGENT)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw FreshRssAuthException("Session expired.")
            }
            if (!response.isSuccessful) {
                throw IOException("Failed to fetch articles (HTTP ${response.code})")
            }
            val body = response.body?.string().orEmpty()
            val parsed = streamAdapter.fromJson(body) ?: return emptyList()
            return parsed.items.mapNotNull { it.toRemoteArticle() }
        }
    }

    private fun GReaderItem.toRemoteArticle(): RemoteArticle? {
        if (id.isBlank()) return null
        val articleUrl = (canonical.firstOrNull()?.href ?: alternate.firstOrNull()?.href)
            ?.trim()
            ?.takeIf { isSafeWebUrl(it) }
            .orEmpty()

        val rawHtml = content?.content?.takeIf { it.isNotBlank() }
            ?: summary?.content.orEmpty()

        val decodedTitle = Jsoup.parse(title.orEmpty()).text().trim()
            .ifBlank { "Untitled article" }

        val publisherName = Jsoup.parse(origin?.title.orEmpty()).text().trim()
            .ifBlank {
                articleUrl.toHttpUrlOrNull()?.host?.removePrefix("www.").orEmpty()
            }
            .ifBlank { "RSS" }

        val timestampMillis = when {
            published != null && published > 0L -> published * 1000L
            !crawlTimeMsec.isNullOrBlank() -> crawlTimeMsec.toLongOrNull() ?: System.currentTimeMillis()
            !timestampUsec.isNullOrBlank() -> (timestampUsec.toLongOrNull() ?: 0L) / 1000L
            else -> System.currentTimeMillis()
        }

        val isRead = categories.any { it.endsWith(STATE_READ_SUFFIX) }
        val isSaved = categories.any { it.endsWith(STATE_STARRED_SUFFIX) }

        val bestImage = extractBestImageUrl(rawHtml, articleUrl)

        return RemoteArticle(
            id = id,
            title = decodedTitle,
            url = articleUrl,
            imageUrl = bestImage,
            publisher = publisherName,
            publishedAtMillis = timestampMillis,
            rawContentHtml = rawHtml,
            isRead = isRead,
            isSaved = isSaved,
        )
    }

    private fun GReaderItem.extractBestImageUrl(html: String, baseUrl: String): String? {
        // 1. Visual URL (provided by FreshRSS for some feeds)
        val visualCandidate = visual?.url
            ?.let { ArticleContentParser.resolveCandidateUrl(it, baseUrl) }
            ?.takeIf { ArticleContentParser.isCandidateContentImage(it) }
            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }

        if (visualCandidate != null && !ArticleContentParser.isLikelyLowResThumbnail(visualCandidate)) {
            return visualCandidate
        }

        // 2. Image enclosure
        val enclosureCandidate = enclosure.firstOrNull { enc ->
            val resolved = ArticleContentParser.resolveCandidateUrl(enc.href, baseUrl) ?: return@firstOrNull false
            val isImageType = enc.type?.startsWith("image/") == true
            val isImageExt = resolved.substringBefore('?').lowercase().let { path ->
                path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                    path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".avif")
            }
            (isImageType || isImageExt) && ArticleContentParser.isCandidateContentImage(resolved)
        }?.href
            ?.let { ArticleContentParser.resolveCandidateUrl(it, baseUrl) }
            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }

        if (enclosureCandidate != null && !ArticleContentParser.isLikelyLowResThumbnail(enclosureCandidate)) {
            return enclosureCandidate
        }

        // 3. Meta tags, JSON-LD, <picture>/<source srcset>, and lazy-loaded <img> inside feed HTML
        val htmlCandidate = ArticleContentParser.extractHeroImageFromHtml(html, baseUrl)
            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }

        return when {
            htmlCandidate != null && !ArticleContentParser.isLikelyLowResThumbnail(htmlCandidate) -> htmlCandidate
            htmlCandidate != null -> htmlCandidate
            visualCandidate != null -> visualCandidate
            else -> enclosureCandidate
        }
    }

    companion object {
        const val TAG_READ = "user/-/state/com.google/read"
        const val TAG_STARRED = "user/-/state/com.google/starred"
        private const val STATE_READ_SUFFIX = "/state/com.google/read"
        private const val STATE_STARRED_SUFFIX = "/state/com.google/starred"
        private const val USER_AGENT = "Dayfeed/1.0 (Android)"
        private const val BROWSER_ICON_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        fun isSafeWebUrl(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            return parsed.scheme == "https" || parsed.scheme == "http"
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
