package com.example.data.remote

import com.example.data.local.ArticleEntity
import com.example.data.parser.ArticleContentParser
import com.example.data.repository.shouldKeepForGoogleNewsRecency
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class FeedPreviewClient(
    private val httpClient: OkHttpClient = defaultPreviewClient(),
) {
    suspend fun fetchPreviewArticles(
        feedUrl: String,
        fallbackPublisher: String,
        maxItems: Int = 50,
    ): List<ArticleEntity> = withContext(Dispatchers.IO) {
        val cleanUrl = feedUrl.trim()
        require(FreshRssClient.isSafeWebUrl(cleanUrl)) { "Invalid feed URL." }

        val request = Request.Builder()
            .url(cleanUrl)
            .header("User-Agent", PREVIEW_USER_AGENT)
            .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8")
            .get()
            .build()

        val (xml, finalUrl) = httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Couldn't load feed (HTTP ${response.code}).")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) {
                throw IOException("This feed returned no content.")
            }
            body to response.request.url.toString()
        }

        parseFeedXml(
            xml = xml,
            feedUrl = finalUrl,
            fallbackPublisher = fallbackPublisher,
            maxItems = maxItems,
        )
    }

    internal fun parseFeedXml(
        xml: String,
        feedUrl: String,
        fallbackPublisher: String,
        maxItems: Int = 50,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<ArticleEntity> {
        val safeBase = if (FreshRssClient.isSafeWebUrl(feedUrl)) feedUrl else "https://localhost/"
        val doc = Jsoup.parse(xml, safeBase, Parser.xmlParser())
        val isAtom = doc.selectFirst("feed > entry") != null ||
            (doc.selectFirst("entry") != null && doc.selectFirst("item") == null)

        val publisher = resolveFeedTitle(doc, isAtom, fallbackPublisher)
        val rawItems = if (isAtom) {
            doc.select("entry")
        } else {
            doc.select("item")
        }

        return rawItems
            .mapNotNull { element ->
                if (isAtom) {
                    parseAtomEntry(element, safeBase, publisher, nowMillis)
                } else {
                    parseRssItem(element, safeBase, publisher, nowMillis)
                }
            }
            .filter {
                shouldKeepForGoogleNewsRecency(
                    url = it.url,
                    publishedAtMillis = it.publishedAtMillis,
                    isSaved = false,
                    nowMillis = nowMillis,
                )
            }
            .distinctBy { it.id }
            .sortedByDescending { it.publishedAtMillis }
            .take(maxItems)
    }

    private fun resolveFeedTitle(
        doc: Document,
        isAtom: Boolean,
        fallbackPublisher: String,
    ): String {
        val selector = if (isAtom) "feed > title" else "channel > title"
        val parsed = doc.selectFirst(selector)?.text()?.trim()?.let { decodeHtmlText(it) }
        return when {
            !parsed.isNullOrBlank() -> parsed
            fallbackPublisher.isNotBlank() -> fallbackPublisher.trim()
            else -> doc.baseUri().removePrefix("https://").removePrefix("http://").substringBefore('/')
        }
    }

    private fun parseRssItem(
        item: Element,
        baseUrl: String,
        publisher: String,
        nowMillis: Long,
    ): ArticleEntity? {
        val rawLink = firstNonBlank(
            item.selectFirst("link")?.text(),
            item.selectFirst("link[href]")?.attr("href"),
            item.selectFirst("guid[isPermaLink=true]")?.text(),
            item.selectFirst("guid")?.text()?.takeIf { FreshRssClient.isSafeWebUrl(it.trim()) },
        )
        val articleUrl = rawLink?.let { resolveUrl(it, baseUrl) }.orEmpty()
        val guid = item.selectFirst("guid")?.text()?.trim().orEmpty()
        val rawTitle = item.selectFirst("title")?.text()?.trim().orEmpty()
        val title = decodeHtmlText(rawTitle).ifBlank {
            articleUrl.ifBlank { return null }
        }

        val contentEncoded = firstChildTextByTagName(item, "content:encoded", "encoded")
        val description = item.selectFirst("description")?.text().orEmpty()
        val rawHtml = contentEncoded?.takeIf { it.isNotBlank() } ?: description

        val publishedMillis = parseDateMillis(
            firstNonBlank(
                item.selectFirst("pubDate")?.text(),
                firstChildTextByTagName(item, "dc:date", "date"),
                item.selectFirst("published")?.text(),
                item.selectFirst("updated")?.text(),
            ),
            fallbackMillis = nowMillis,
        )

        val itemPublisher = firstNonBlank(
            item.selectFirst("source")?.text(),
            firstChildTextByTagName(item, "dc:creator", "creator"),
        )?.let { decodeHtmlText(it) }
            ?.takeIf { it.isNotBlank() && item.selectFirst("source") != null }
            ?: publisher

        val imageUrl = extractBestImageUrl(
            element = item,
            html = rawHtml,
            baseUrl = articleUrl.ifBlank { baseUrl },
        )

        val idSeed = firstNonBlank(guid, articleUrl, "$publisher|$title|$publishedMillis") ?: return null
        return ArticleEntity(
            id = buildLocalArticleId(idSeed),
            title = title,
            url = articleUrl,
            imageUrl = imageUrl,
            publisher = itemPublisher,
            publishedAtMillis = publishedMillis,
            rawContentHtml = rawHtml,
            isRead = false,
            isSaved = false,
            pendingReadSync = false,
            pendingSaveSync = false,
            isLocalOnly = true,
        )
    }

    private fun parseAtomEntry(
        entry: Element,
        baseUrl: String,
        publisher: String,
        nowMillis: Long,
    ): ArticleEntity? {
        val links = entry.select("link")
        val preferredLink = links.firstOrNull {
            val rel = it.attr("rel").lowercase()
            (rel.isBlank() || rel == "alternate") && it.attr("href").isNotBlank()
        } ?: links.firstOrNull { it.attr("href").isNotBlank() }

        val rawLink = firstNonBlank(
            preferredLink?.attr("href"),
            preferredLink?.text(),
            entry.selectFirst("id")?.text()?.takeIf { FreshRssClient.isSafeWebUrl(it.trim()) },
        )
        val articleUrl = rawLink?.let { resolveUrl(it, baseUrl) }.orEmpty()
        val entryId = entry.selectFirst("id")?.text()?.trim().orEmpty()
        val rawTitle = entry.selectFirst("title")?.text()?.trim().orEmpty()
        val title = decodeHtmlText(rawTitle).ifBlank {
            articleUrl.ifBlank { return null }
        }

        val contentEl = entry.selectFirst("content")
        val summaryEl = entry.selectFirst("summary")
        val contentText = contentEl?.text().orEmpty()
        val summaryText = summaryEl?.text().orEmpty()
        val rawHtml = contentText.ifBlank { summaryText }

        val publishedMillis = parseDateMillis(
            firstNonBlank(
                entry.selectFirst("published")?.text(),
                entry.selectFirst("updated")?.text(),
                firstChildTextByTagName(entry, "dc:date", "date"),
            ),
            fallbackMillis = nowMillis,
        )

        val imageUrl = extractBestImageUrl(
            element = entry,
            html = rawHtml,
            baseUrl = articleUrl.ifBlank { baseUrl },
        )

        val idSeed = firstNonBlank(entryId, articleUrl, "$publisher|$title|$publishedMillis") ?: return null
        return ArticleEntity(
            id = buildLocalArticleId(idSeed),
            title = title,
            url = articleUrl,
            imageUrl = imageUrl,
            publisher = publisher,
            publishedAtMillis = publishedMillis,
            rawContentHtml = rawHtml,
            isRead = false,
            isSaved = false,
            pendingReadSync = false,
            pendingSaveSync = false,
            isLocalOnly = true,
        )
    }

    private fun extractBestImageUrl(
        element: Element,
        html: String,
        baseUrl: String,
    ): String? {
        val mediaCandidates = buildList {
            for (child in element.allElements) {
                val tag = child.tagName().lowercase()
                when {
                    tag == "media:content" || tag == "media:thumbnail" -> {
                        val url = child.attr("url").trim()
                        val type = child.attr("type").lowercase()
                        val medium = child.attr("medium").lowercase()
                        val isImage = medium == "image" || type.startsWith("image/") ||
                            medium.isBlank() && type.isBlank()
                        if (url.isNotBlank() && isImage) {
                            val width = child.attr("width").toIntOrNull() ?: 0
                            add(url to width)
                        }
                    }
                    tag == "enclosure" || (tag == "link" && child.attr("rel").equals("enclosure", ignoreCase = true)) -> {
                        val url = child.attr("url").ifBlank { child.attr("href") }.trim()
                        val type = child.attr("type").lowercase()
                        val isImageExt = url.substringBefore('?').lowercase().let { path ->
                            path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                                path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".avif")
                        }
                        if (url.isNotBlank() && (type.startsWith("image/") || isImageExt)) {
                            add(url to 0)
                        }
                    }
                }
            }
        }
            .sortedByDescending { it.second }
            .mapNotNull { (raw, _) ->
                ArticleContentParser.resolveCandidateUrl(raw, baseUrl)
                    ?.takeIf { ArticleContentParser.isCandidateContentImage(it) }
                    ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
            }

        val bestMedia = mediaCandidates.firstOrNull { !ArticleContentParser.isLikelyLowResThumbnail(it) }
        if (bestMedia != null) return bestMedia

        val fromHtml = ArticleContentParser.extractHeroImageFromHtml(html, baseUrl)
            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }

        return when {
            fromHtml != null && !ArticleContentParser.isLikelyLowResThumbnail(fromHtml) -> fromHtml
            fromHtml != null -> fromHtml
            else -> mediaCandidates.firstOrNull()
        }
    }

    private fun firstChildTextByTagName(parent: Element, vararg tagNames: String): String? {
        val targets = tagNames.map { it.lowercase() }.toSet()
        return parent.children()
            .firstOrNull { it.tagName().lowercase() in targets }
            ?.text()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    private fun resolveUrl(raw: String, baseUrl: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return ArticleContentParser.resolveCandidateUrl(trimmed, baseUrl).orEmpty()
    }

    private fun decodeHtmlText(raw: String): String {
        if (raw.isBlank()) return ""
        return Jsoup.parseBodyFragment(raw).text().trim()
    }

    private fun firstNonBlank(vararg values: String?): String? {
        return values.firstOrNull { !it.isNullOrBlank() }?.trim()
    }

    companion object {
        const val LOCAL_ARTICLE_ID_PREFIX = "local:"
        private const val PREVIEW_USER_AGENT = "Dayfeed/1.0 (Android)"

        internal fun buildLocalArticleId(seed: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(seed.trim().toByteArray(Charsets.UTF_8))
            val hex = buildString(digest.size * 2) {
                for (byte in digest) {
                    val v = byte.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }
            return "$LOCAL_ARTICLE_ID_PREFIX${hex.take(24)}"
        }

        internal fun parseDateMillis(raw: String?, fallbackMillis: Long): Long {
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return fallbackMillis
            return runCatching { OffsetDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
                ?: runCatching { OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
                ?: runCatching { LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
                ?: fallbackMillis
        }

        fun defaultPreviewClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
