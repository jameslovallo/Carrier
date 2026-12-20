package com.example.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

data class RemoteFeedSearchResult(
    val title: String,
    val feedUrl: String,
    val siteUrl: String? = null,
    val iconUrl: String? = null,
    val description: String? = null,
)

/**
 * Discovers real RSS/Atom feeds either by resolving a site/feed URL directly or by searching
 * the public Feedly search index. Never sends FreshRSS credentials to external hosts.
 */
class FeedDiscoveryClient(
    private val okHttpClient: OkHttpClient = defaultDiscoveryClient(),
) {
    suspend fun search(rawQuery: String): List<RemoteFeedSearchResult> = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isBlank()) return@withContext emptyList()

        val results = LinkedHashMap<String, RemoteFeedSearchResult>()

        if (looksLikeUrlOrDomain(query)) {
            val normalizedUrl = normalizeCandidateUrl(query)
            if (normalizedUrl != null) {
                val targetUrl = rewriteGoogleNewsTopicUrl(normalizedUrl) ?: normalizedUrl
                discoverFromUrl(targetUrl).forEach { result ->
                    results.putIfAbsent(result.feedUrl.lowercase(), result)
                }
            }
            if (results.isNotEmpty()) {
                return@withContext results.values.toList()
            }
        }

        // Include the Google News topic RSS feed at the top for keyword/topic searches.
        val googleNewsFeed = buildGoogleNewsSearchFeed(query)
        if (googleNewsFeed != null) {
            results.putIfAbsent(googleNewsFeed.feedUrl.lowercase(), googleNewsFeed)
        }

        // Also search Feedly Cloud Search for matching publications/blogs.
        val feedlyError = try {
            searchFeedly(query).forEach { result ->
                results.putIfAbsent(result.feedUrl.lowercase(), result)
            }
            null
        } catch (e: IOException) {
            e
        }
        if (results.isEmpty() && feedlyError != null) {
            throw feedlyError
        }

        results.values.toList()
    }

    internal fun looksLikeUrlOrDomain(input: String): Boolean {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("feed://", ignoreCase = true)
        ) {
            return true
        }
        return DOMAIN_REGEX.matches(trimmed)
    }

    internal fun normalizeCandidateUrl(input: String): String? {
        val trimmed = input.trim()
        val withScheme = when {
            trimmed.startsWith("feed://", ignoreCase = true) -> "https://${trimmed.substring(7)}"
            trimmed.contains("://") -> trimmed
            else -> "https://$trimmed"
        }
        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "https" && parsed.scheme != "http") return null
        return parsed.toString()
    }

    internal fun buildGoogleNewsSearchFeed(
        query: String,
        locale: Locale = Locale.getDefault(),
    ): RemoteFeedSearchResult? {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || looksLikeUrlOrDomain(trimmed)) return null

        val (hl, gl, ceid) = googleNewsLocaleParams(locale)
        val filteredQuery = appendGoogleNewsRecencyFilter(trimmed)
        val feedUrl = GOOGLE_NEWS_RSS_SEARCH_URL
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("q", filteredQuery)
            ?.addQueryParameter("hl", hl)
            ?.addQueryParameter("gl", gl)
            ?.addQueryParameter("ceid", ceid)
            ?.build()
            ?.toString()
            ?: return null

        return RemoteFeedSearchResult(
            title = "Google News — $trimmed",
            feedUrl = feedUrl,
            siteUrl = GOOGLE_NEWS_SITE_URL,
            iconUrl = GOOGLE_NEWS_ICON_URL,
            description = "Google News topic feed for \"$trimmed\" (past 30 days)",
        )
    }

    internal fun rewriteGoogleNewsTopicUrl(
        url: String,
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (!isGoogleNewsUrl(url)) return null
        val parsed = url.toHttpUrlOrNull() ?: return null

        val path = parsed.encodedPath
        val (hl, gl, ceid) = googleNewsLocaleParams(locale)

        val rewrittenPath = when {
            path.startsWith("/topics/") -> "/rss$path"
            path == "/search" && !parsed.queryParameter("q").isNullOrBlank() -> "/rss/search"
            else -> return null
        }

        val builder = parsed.newBuilder().encodedPath(rewrittenPath)
        if (rewrittenPath == "/rss/search") {
            val rawQuery = parsed.queryParameter("q").orEmpty()
            builder.setQueryParameter("q", appendGoogleNewsRecencyFilter(rawQuery))
        }
        if (parsed.queryParameter("hl").isNullOrBlank()) builder.setQueryParameter("hl", hl)
        if (parsed.queryParameter("gl").isNullOrBlank()) builder.setQueryParameter("gl", gl)
        if (parsed.queryParameter("ceid").isNullOrBlank()) builder.setQueryParameter("ceid", ceid)
        return builder.build().toString()
    }

    private fun googleNewsLocaleParams(locale: Locale): Triple<String, String, String> {
        val lang = locale.language.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT) ?: "en"
        val country = locale.country.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT) ?: "US"
        return Triple("$lang-$country", country, "$country:$lang")
    }

    private fun discoverFromUrl(url: String): List<RemoteFeedSearchResult> {
        val fetched = fetchLimited(url) ?: return emptyList()
        val (finalUrl, contentType, body) = fetched

        // 1. Direct RSS / Atom / RDF feed URL
        if (isFeedDocument(contentType, body)) {
            val parsed = parseFeedMetadata(body, finalUrl)
            return listOf(parsed)
        }

        // 2. HTML page containing <link rel="alternate" ...> feed discovery tags
        val discovered = discoverFeedsFromHtml(body, finalUrl)
        if (discovered.isNotEmpty()) return discovered

        // 3. Probe common feed paths on the site origin
        val root = finalUrl.toHttpUrlOrNull() ?: return emptyList()
        val originFavicon = originFaviconUrl(root)
        val found = mutableListOf<RemoteFeedSearchResult>()
        for (path in COMMON_FEED_PATHS) {
            val candidateUrl = root.newBuilder()
                .encodedPath(path)
                .query(null)
                .fragment(null)
                .build()
                .toString()
            val probe = fetchLimited(candidateUrl) ?: continue
            if (isFeedDocument(probe.contentType, probe.body)) {
                val meta = parseFeedMetadata(probe.body, probe.finalUrl)
                found += if (meta.iconUrl == null) meta.copy(iconUrl = originFavicon) else meta
                if (found.size >= 3) break
            }
        }
        return found
    }

    internal fun discoverFeedsFromHtml(html: String, baseUrl: String): List<RemoteFeedSearchResult> {
        val baseHttpUrl = baseUrl.toHttpUrlOrNull() ?: return emptyList()
        val doc = Jsoup.parse(html, baseUrl)
        val siteTitle = doc.title().trim()
        val favicon = extractFavicon(doc, baseHttpUrl) ?: originFaviconUrl(baseHttpUrl)
        val results = LinkedHashMap<String, RemoteFeedSearchResult>()

        val selector = "link[rel~=alternate][type~=rss|atom|feed\\+json|xml]"
        for (link in doc.select(selector)) {
            val href = link.attr("href").trim()
            if (href.isBlank()) continue
            val type = link.attr("type").lowercase()
            if (type.contains("xml") && !type.contains("rss") && !type.contains("atom") &&
                !href.contains("rss", ignoreCase = true) && !href.contains("feed", ignoreCase = true) &&
                !href.contains("atom", ignoreCase = true)
            ) {
                continue
            }
            val resolved = baseHttpUrl.resolve(href)?.toString() ?: continue
            if (!FreshRssClient.isSafeWebUrl(resolved)) continue

            val rawTitle = Jsoup.parse(link.attr("title")).text().trim()
            val displayTitle = when {
                rawTitle.isNotBlank() && !isGenericFeedTitle(rawTitle) -> rawTitle
                siteTitle.isNotBlank() && rawTitle.isNotBlank() -> "$siteTitle — $rawTitle"
                siteTitle.isNotBlank() -> siteTitle
                else -> baseHttpUrl.host.removePrefix("www.")
            }

            results.putIfAbsent(
                resolved.lowercase(),
                RemoteFeedSearchResult(
                    title = displayTitle,
                    feedUrl = resolved,
                    siteUrl = baseUrl,
                    iconUrl = favicon,
                ),
            )
        }
        return results.values.toList()
    }

    internal fun isFeedDocument(contentType: String, body: String): Boolean {
        val ct = contentType.lowercase()
        val prefix = body.trimStart().take(600).lowercase()
        if (prefix.startsWith("<!doctype html") || prefix.startsWith("<html")) return false
        if (ct.contains("application/rss") || ct.contains("application/atom") || ct.contains("application/feed+json")) {
            return true
        }
        return prefix.contains("<rss") || prefix.contains("<feed") || prefix.contains("<rdf:rdf")
    }

    internal fun parseFeedMetadata(xml: String, feedUrl: String): RemoteFeedSearchResult {
        val feedHttpUrl = feedUrl.toHttpUrlOrNull()
        val doc = Jsoup.parse(xml, feedUrl, Parser.xmlParser())

        val title = sequenceOf(
            doc.selectFirst("channel > title")?.text(),
            doc.selectFirst("feed > title")?.text(),
            doc.selectFirst("title")?.text(),
        ).mapNotNull { it?.trim()?.takeIf(String::isNotBlank) }
            .firstOrNull()
            ?: feedHttpUrl?.host?.removePrefix("www.")
            ?: feedUrl

        val description = sequenceOf(
            doc.selectFirst("channel > description")?.text(),
            doc.selectFirst("feed > subtitle")?.text(),
        ).mapNotNull { raw ->
            raw?.let { Jsoup.parse(it).text().trim() }?.takeIf(String::isNotBlank)
        }.firstOrNull()

        val siteUrl = sequenceOf(
            doc.selectFirst("channel > link")?.text()?.trim(),
            doc.selectFirst("feed > link[rel=alternate]")?.attr("href")?.trim(),
            doc.selectFirst("feed > link:not([rel=self])")?.attr("href")?.trim(),
        ).mapNotNull { raw ->
            if (raw.isNullOrBlank()) null else feedHttpUrl?.resolve(raw)?.toString() ?: raw
        }.firstOrNull { FreshRssClient.isSafeWebUrl(it) }

        val rawIcon = sequenceOf(
            doc.selectFirst("channel > image > url")?.text(),
            doc.selectFirst("feed > icon")?.text(),
            doc.selectFirst("feed > logo")?.text(),
        ).mapNotNull { it?.trim()?.takeIf(String::isNotBlank) }.firstOrNull()

        val iconUrl = rawIcon?.let { feedHttpUrl?.resolve(it)?.toString() ?: it }
            ?.takeIf { FreshRssClient.isSafeWebUrl(it) }
            ?: siteUrl?.toHttpUrlOrNull()?.let { originFaviconUrl(it) }
            ?: feedHttpUrl?.let { originFaviconUrl(it) }

        return RemoteFeedSearchResult(
            title = title,
            feedUrl = feedUrl,
            siteUrl = siteUrl,
            iconUrl = iconUrl,
            description = description,
        )
    }

    private fun searchFeedly(query: String): List<RemoteFeedSearchResult> {
        val url = "https://cloud.feedly.com/v3/search/feeds"
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("query", query)
            ?.addQueryParameter("count", "15")
            ?.addQueryParameter("locale", "en")
            ?.build()
            ?: return emptyList()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Search failed (HTTP ${response.code})")
                }
                val body = readCappedUtf8(response)
                parseFeedlyResults(body)
            }
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    internal fun parseFeedlyResults(jsonText: String): List<RemoteFeedSearchResult> {
        if (jsonText.isBlank()) return emptyList()
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("results") ?: return emptyList()
        val results = mutableListOf<RemoteFeedSearchResult>()

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val rawFeedId = item.optString("feedId").trim()
            val feedUrl = rawFeedId.removePrefix("feed/").trim()
            if (!FreshRssClient.isSafeWebUrl(feedUrl)) continue

            val title = Jsoup.parse(item.optString("title")).text().trim()
                .ifBlank { feedUrl.toHttpUrlOrNull()?.host?.removePrefix("www.").orEmpty() }
                .ifBlank { continue }

            val website = item.optString("website").trim()
                .takeIf { FreshRssClient.isSafeWebUrl(it) }

            val iconUrl = sequenceOf(
                item.optString("visualUrl").trim(),
                item.optString("iconUrl").trim(),
                website?.toHttpUrlOrNull()?.let { originFaviconUrl(it) }.orEmpty(),
            ).firstOrNull { FreshRssClient.isSafeWebUrl(it) }

            val description = item.optString("description").trim()
                .takeIf { it.isNotBlank() }
                ?.let { Jsoup.parse(it).text().trim() }
                ?.takeIf { it.isNotBlank() }

            results += RemoteFeedSearchResult(
                title = title,
                feedUrl = feedUrl,
                siteUrl = website,
                iconUrl = iconUrl,
                description = description,
            )
        }
        return results
    }

    private fun extractFavicon(doc: Document, baseHttpUrl: HttpUrl): String? {
        return doc.select("link[rel~=^(?i)(apple-touch-icon(-precomposed)?|icon|shortcut\\s+icon)$]")
            .mapNotNull { el ->
                val href = el.attr("href").trim()
                if (href.isBlank()) return@mapNotNull null
                val resolved = baseHttpUrl.resolve(href)?.toString() ?: return@mapNotNull null
                if (!FreshRssClient.isSafeWebUrl(resolved)) return@mapNotNull null
                if (resolved.substringBefore('?').lowercase().endsWith(".svg")) return@mapNotNull null
                resolved
            }
            .firstOrNull()
    }

    private fun originFaviconUrl(url: HttpUrl): String {
        return url.newBuilder()
            .encodedPath("/favicon.ico")
            .query(null)
            .fragment(null)
            .build()
            .toString()
    }

    private fun isGenericFeedTitle(title: String): Boolean {
        val lower = title.lowercase()
        return lower == "rss" || lower == "atom" || lower == "feed" ||
            lower == "rss feed" || lower == "atom feed" || lower == "rss 2.0"
    }

    private data class FetchResult(
        val finalUrl: String,
        val contentType: String,
        val body: String,
    )

    private fun fetchLimited(url: String): FetchResult? {
        if (!FreshRssClient.isSafeWebUrl(url)) return null
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/rss+xml,application/atom+xml,application/xml,text/html;q=0.9,*/*;q=0.8")
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val finalUrl = response.request.url.toString()
                val contentType = response.header("Content-Type").orEmpty()
                val body = readCappedUtf8(response)
                if (body.isBlank()) return@use null
                FetchResult(finalUrl, contentType, body)
            }
        }.getOrNull()
    }

    private fun readCappedUtf8(response: okhttp3.Response): String {
        val body = response.body ?: return ""
        val bytes = body.source().let { source ->
            source.request(MAX_BYTES + 1L)
            val size = minOf(source.buffer.size, MAX_BYTES.toLong())
            source.buffer.readByteArray(size)
        }
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        return String(bytes, charset)
    }

    companion object {
        private const val MAX_BYTES = 256 * 1024 // 256 KB cap
        private const val USER_AGENT = "MoodRead/1.0 (Android; RSS Discovery)"
        private const val GOOGLE_NEWS_SITE_URL = "https://news.google.com/"
        private const val GOOGLE_NEWS_RSS_SEARCH_URL = "https://news.google.com/rss/search"
        private const val GOOGLE_NEWS_ICON_URL = "https://news.google.com/favicon.ico"
        internal const val GOOGLE_NEWS_RECENCY_OPERATOR = "when:30d"

        private val DOMAIN_REGEX = Regex("""^(?:[a-zA-Z0-9-]+\.)+[a-zA-Z]{2,}(?::\d{1,5})?(?:/.*)?$""")

        private val COMMON_FEED_PATHS = listOf(
            "/feed",
            "/rss",
            "/rss.xml",
            "/feed.xml",
            "/atom.xml",
            "/index.xml",
        )

        fun defaultDiscoveryClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

private val GOOGLE_NEWS_DATE_OPERATOR_REGEX =
    Regex("""\b(?:when|after|before):\S+""", RegexOption.IGNORE_CASE)

internal fun isGoogleNewsUrl(url: String?): Boolean {
    val host = url?.trim()?.toHttpUrlOrNull()?.host ?: return false
    return host.equals("news.google.com", ignoreCase = true)
}

internal fun appendGoogleNewsRecencyFilter(query: String): String {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return trimmed
    if (GOOGLE_NEWS_DATE_OPERATOR_REGEX.containsMatchIn(trimmed)) {
        return trimmed
    }
    return "$trimmed ${FeedDiscoveryClient.GOOGLE_NEWS_RECENCY_OPERATOR}"
}
