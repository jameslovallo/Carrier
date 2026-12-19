package com.example.data.remote

import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException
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
        visual?.url?.takeIf { isSafeWebUrl(it) }?.let { return it }

        // 2. Image enclosure
        enclosure.firstOrNull { enc ->
            val href = enc.href ?: return@firstOrNull false
            val isImageType = enc.type?.startsWith("image/") == true
            val isImageExt = href.substringBefore('?').lowercase().let { path ->
                path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                    path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".avif")
            }
            (isImageType || isImageExt) && isSafeWebUrl(href)
        }?.href?.let { return it }

        // 3. First non-tracking <img> inside the feed HTML
        if (html.isNotBlank()) {
            val doc = Jsoup.parse(html, baseUrl)
            for (img in doc.select("img")) {
                val src = img.absUrl("src")
                    .ifBlank { img.absUrl("data-src") }
                    .ifBlank { img.attr("src") }
                    .trim()
                if (!isSafeWebUrl(src)) continue
                val width = img.attr("width").toIntOrNull()
                val height = img.attr("height").toIntOrNull()
                if ((width != null && width in 1..40) || (height != null && height in 1..40)) {
                    continue
                }
                val lower = src.lowercase()
                if (lower.contains("pixel") || lower.contains("tracking") || lower.contains("beacon") || lower.endsWith(".svg")) {
                    continue
                }
                return src
            }
        }
        return null
    }

    companion object {
        const val TAG_READ = "user/-/state/com.google/read"
        const val TAG_STARRED = "user/-/state/com.google/starred"
        private const val STATE_READ_SUFFIX = "/state/com.google/read"
        private const val STATE_STARRED_SUFFIX = "/state/com.google/starred"
        private const val USER_AGENT = "Dayfeed/1.0 (Android)"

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
