package com.example.data.parser

import com.example.data.remote.FreshRssClient
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dankito.readability4j.extended.Readability4JExtended
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class ArticleBlock(
    val type: String,
    val text: String = "",
    val imageUrl: String? = null,
    val level: Int = 0,
) {
    companion object {
        const val TYPE_HEADING = "heading"
        const val TYPE_PARAGRAPH = "paragraph"
        const val TYPE_QUOTE = "quote"
        const val TYPE_LIST_ITEM = "list_item"
        const val TYPE_IMAGE = "image"
        const val TYPE_CODE = "code"
    }
}

@JsonClass(generateAdapter = true)
internal data class CachedParsedPayload(
    val version: Int,
    val blocks: List<ArticleBlock>,
    val heroImageUrl: String? = null,
)

data class ParsedArticle(
    val blocks: List<ArticleBlock>,
    val plainText: String,
    val heroImageUrl: String?,
)

/**
 * Extracts clean, readable full article content using Mozilla Readability (Readability4JExtended)
 * with post-processing to strip duplicate titles, affiliate disclosures, datelines, and duplicate
 * resized hero images. Renders strictly to native Compose blocks (no WebView).
 */
class ArticleContentParser(
    private val okHttpClient: OkHttpClient = defaultParserClient(),
    private val googleNewsUrlResolver: GoogleNewsUrlResolver = GoogleNewsUrlResolver(okHttpClient),
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val payloadAdapter = moshi.adapter(CachedParsedPayload::class.java)

    fun serializeCached(blocks: List<ArticleBlock>, heroImageUrl: String?): String {
        return payloadAdapter.toJson(
            CachedParsedPayload(
                version = PARSER_VERSION,
                blocks = blocks,
                heroImageUrl = heroImageUrl,
            )
        )
    }

    /**
     * Returns cached blocks only if produced by the current [PARSER_VERSION].
     * Older cached entries return null so the article is transparently re-parsed.
     */
    fun deserializeCached(json: String?): Pair<List<ArticleBlock>, String?>? {
        if (json.isNullOrBlank()) return null
        val payload = runCatching { payloadAdapter.fromJson(json) }.getOrNull() ?: return null
        if (payload.version != PARSER_VERSION || payload.blocks.isEmpty()) return null
        return payload.blocks to payload.heroImageUrl
    }

    suspend fun parseArticle(
        articleUrl: String,
        articleTitle: String,
        fallbackHtml: String,
        existingHeroImageUrl: String?,
    ): ParsedArticle = withContext(Dispatchers.IO) {
        val feedParsed = if (fallbackHtml.isNotBlank()) {
            extractFromHtml(
                html = fallbackHtml,
                baseUrl = articleUrl,
                articleTitle = articleTitle,
                existingHeroImageUrl = existingHeroImageUrl,
            )
        } else {
            null
        }

        val isGoogleNewsLink = GoogleNewsUrlResolver.isGoogleNewsArticleUrl(articleUrl)
        val fetchTargetUrl = if (isGoogleNewsLink) {
            googleNewsUrlResolver.resolve(articleUrl)
        } else {
            articleUrl
        }

        val remoteParsed = if (!fetchTargetUrl.isNullOrBlank() && FreshRssClient.isSafeWebUrl(fetchTargetUrl)) {
            runCatching {
                val html = fetchPageHtml(fetchTargetUrl)
                extractFromHtml(
                    html = html,
                    baseUrl = fetchTargetUrl,
                    articleTitle = articleTitle,
                    existingHeroImageUrl = existingHeroImageUrl,
                )
            }.getOrNull()
        } else {
            null
        }

        when {
            remoteParsed == null && feedParsed == null -> ParsedArticle(emptyList(), "", validHeroOrNull(existingHeroImageUrl))
            remoteParsed == null -> feedParsed!!
            feedParsed == null -> remoteParsed
            remoteParsed.plainText.length >= (feedParsed.plainText.length * 0.85).toInt() &&
                remoteParsed.plainText.length >= 160 -> remoteParsed
            feedParsed.plainText.length > remoteParsed.plainText.length -> feedParsed
            else -> remoteParsed
        }
    }

    /**
     * Fetches just enough of the article page to locate its best hero image, returning early as
     * soon as `</head>` is parsed when an Open Graph / Twitter / JSON-LD image is found.
     * Never sends FreshRSS credentials to external article hosts.
     */
    suspend fun fetchHeroImageUrl(articleUrl: String): String? = withContext(Dispatchers.IO) {
        if (!FreshRssClient.isSafeWebUrl(articleUrl)) return@withContext null
        val targetUrl = if (GoogleNewsUrlResolver.isGoogleNewsArticleUrl(articleUrl)) {
            googleNewsUrlResolver.resolve(articleUrl) ?: return@withContext null
        } else {
            articleUrl
        }
        runCatching {
            val request = Request.Builder()
                .url(targetUrl)
                .get()
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.isNotEmpty() && !contentType.contains("html") && !contentType.contains("xml")) {
                    return@use null
                }
                val body = response.body ?: return@use null
                val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val finalUrl = response.request.url.toString()
                val source = body.source()
                var totalRead = 0L
                var checkedHead = false
                val chunks = java.io.ByteArrayOutputStream()
                val scratch = ByteArray(16 * 1024)

                while (totalRead < MAX_IMAGE_SCAN_BYTES) {
                    val toRead = minOf(scratch.size.toLong(), MAX_IMAGE_SCAN_BYTES - totalRead).toInt()
                    val count = source.read(scratch, 0, toRead)
                    if (count <= 0) break
                    chunks.write(scratch, 0, count)
                    totalRead += count

                    if (!checkedHead && totalRead >= 2048L) {
                        val partialHtml = String(chunks.toByteArray(), charset)
                        if (partialHtml.contains("</head>", ignoreCase = true) || totalRead >= MAX_HEAD_BYTES) {
                            checkedHead = true
                            val headDoc = Jsoup.parse(partialHtml, finalUrl)
                            val headHero = extractMetaHeroImage(headDoc)
                            if (headHero != null) return@use headHero
                        }
                    }
                }

                val fullHtml = String(chunks.toByteArray(), charset)
                extractHeroImageFromHtml(fullHtml, finalUrl)
            }
        }.getOrNull()
    }

    private fun fetchPageHtml(url: String): String {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.isNotEmpty() && !contentType.contains("html") && !contentType.contains("xml")) {
                throw IOException("Unsupported content type")
            }
            val body = response.body ?: return ""
            val bytes = body.source().let { source ->
                source.request(MAX_HTML_BYTES + 1L)
                val size = minOf(source.buffer.size, MAX_HTML_BYTES.toLong())
                source.buffer.readByteArray(size)
            }
            val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
            return String(bytes, charset)
        }
    }

    internal fun extractFromHtml(
        html: String,
        baseUrl: String,
        articleTitle: String = "",
        existingHeroImageUrl: String? = null,
    ): ParsedArticle {
        val safeBase = if (FreshRssClient.isSafeWebUrl(baseUrl)) baseUrl else "https://localhost/"
        val rawDoc = Jsoup.parse(html, safeBase)

        val metaHeroImage = extractMetaHeroImage(rawDoc)
        preprocessDocument(rawDoc)

        val readabilityArticle = runCatching {
            Readability4JExtended(safeBase, rawDoc.outerHtml()).parse()
        }.getOrNull()

        val extractedRoot: Element = readabilityArticle?.articleContent
            ?.let { Jsoup.parseBodyFragment(it.outerHtml(), safeBase).body() }
            ?: rawDoc.body()

        val seenImages = HashSet<String>()
        val seenText = HashSet<String>()

        // Pick the cleanest hero image and pre-register its canonical key to avoid duplicates in body.
        val resolvedHero = sequenceOf(metaHeroImage, validHeroOrNull(existingHeroImageUrl))
            .filterNotNull()
            .firstOrNull()

        if (resolvedHero != null) {
            seenImages += canonicalImageKey(resolvedHero)
        }

        val rawBlocks = mutableListOf<ArticleBlock>()
        collectBlocks(extractedRoot, rawBlocks, seenText, seenImages)

        // If Readability returned almost no prose, fall back to walking the preprocessed body.
        if (rawBlocks.sumOf { it.text.length } < 140) {
            rawBlocks.clear()
            seenText.clear()
            seenImages.clear()
            if (resolvedHero != null) {
                seenImages += canonicalImageKey(resolvedHero)
            }
            collectBlocks(rawDoc.body(), rawBlocks, seenText, seenImages)
        }

        val cleanedBlocks = postProcessBlocks(
            blocks = rawBlocks,
            articleTitle = articleTitle,
            heroImageUrl = resolvedHero,
        )

        val finalHero = resolvedHero
            ?: cleanedBlocks.firstOrNull { it.type == ArticleBlock.TYPE_IMAGE }?.imageUrl

        val finalBlocks = if (finalHero != null && resolvedHero == null) {
            val heroKey = canonicalImageKey(finalHero)
            var dropped = false
            cleanedBlocks.filter { block ->
                if (!dropped && block.type == ArticleBlock.TYPE_IMAGE && block.imageUrl != null &&
                    canonicalImageKey(block.imageUrl) == heroKey
                ) {
                    dropped = true
                    false
                } else {
                    true
                }
            }
        } else {
            cleanedBlocks
        }

        val plainText = finalBlocks
            .filter { it.type != ArticleBlock.TYPE_IMAGE && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text }

        return ParsedArticle(
            blocks = finalBlocks,
            plainText = plainText,
            heroImageUrl = finalHero,
        )
    }

    private fun extractMetaHeroImage(doc: Document): String? {
        val candidates = listOf(
            doc.selectFirst("meta[property=og:image:secure_url]")?.attr("content"),
            doc.selectFirst("meta[property=og:image]")?.attr("content"),
            doc.selectFirst("meta[name=twitter:image]")?.attr("content"),
            doc.selectFirst("meta[name=twitter:image:src]")?.attr("content"),
        )
        return candidates
            .mapNotNull { it?.trim() }
            .firstOrNull { isCandidateContentImage(it) }
    }

    private fun preprocessDocument(doc: Document) {
        doc.select(PRE_NOISE_TAGS).remove()

        // Remove known affiliate / disclosure / newsletter / promo containers before Readability scores.
        doc.select(PRE_NOISE_SELECTORS).forEach { element ->
            val tag = element.tagName().lowercase()
            if (tag == "body" || tag == "html" || tag == "main" || tag == "article") return@forEach
            if (element.text().length < 700) {
                element.remove()
            }
        }

        // Promote lazy-loaded or <picture> srcset images onto <img> src attributes.
        promoteLazyImages(doc)
    }

    private fun postProcessBlocks(
        blocks: List<ArticleBlock>,
        articleTitle: String,
        heroImageUrl: String?,
    ): List<ArticleBlock> {
        val normalizedTitle = normalizeForCompare(articleTitle)
        val heroKey = heroImageUrl?.let { canonicalImageKey(it) }
        val result = mutableListOf<ArticleBlock>()
        var seenSubstantiveParagraph = false

        for (block in blocks) {
            if (block.type == ArticleBlock.TYPE_IMAGE) {
                val url = block.imageUrl ?: continue
                if (!isCandidateContentImage(url)) continue
                if (heroKey != null && canonicalImageKey(url) == heroKey) continue
                result += block
                continue
            }

            val text = block.text.trim()
            if (text.isEmpty()) continue

            // Drop affiliate disclosure / commission / promo boilerplate anywhere in short blocks.
            if (isBoilerplateText(text)) continue

            // Drop duplicate headline matching the article title near the top of the article.
            if (!seenSubstantiveParagraph && normalizedTitle.length >= 12 &&
                (block.type == ArticleBlock.TYPE_HEADING || block.type == ArticleBlock.TYPE_PARAGRAPH)
            ) {
                val normalizedBlock = normalizeForCompare(text)
                if (isDuplicateTitle(normalizedBlock, normalizedTitle)) continue
            }

            // Drop standalone datelines / timestamps / short bylines before the real article prose starts.
            if (!seenSubstantiveParagraph && isLeadingDatelineOrByline(text)) continue

            if (block.type == ArticleBlock.TYPE_PARAGRAPH && text.length >= 80) {
                seenSubstantiveParagraph = true
            }
            result += block
        }
        return result
    }

    private fun isBoilerplateText(text: String): Boolean {
        if (text.length > 320) return false
        val lower = text.lowercase()
        return AFFILIATE_PATTERNS.any { it.containsMatchIn(lower) }
    }

    private fun isLeadingDatelineOrByline(text: String): Boolean {
        if (text.length > 90) return false
        val trimmed = text.trim()
        if (DATELINE_REGEX.matches(trimmed)) return true
        if (PUBLISHED_UPDATED_REGEX.containsMatchIn(trimmed.lowercase())) return true
        if (BYLINE_PREFIX_REGEX.containsMatchIn(trimmed) && !trimmed.contains(". ")) return true
        return false
    }

    private fun isDuplicateTitle(normalizedCandidate: String, normalizedTitle: String): Boolean {
        if (normalizedCandidate.isEmpty() || normalizedTitle.isEmpty()) return false
        if (normalizedCandidate == normalizedTitle) return true
        if (normalizedCandidate.length >= 20 && normalizedTitle.length >= 20) {
            if (normalizedCandidate.contains(normalizedTitle) || normalizedTitle.contains(normalizedCandidate)) {
                return true
            }
        }
        val titleTokens = normalizedTitle.split(' ').filter { it.length > 2 }.toSet()
        val candidateTokens = normalizedCandidate.split(' ').filter { it.length > 2 }.toSet()
        if (titleTokens.size >= 4 && candidateTokens.size >= 4) {
            val overlap = titleTokens.intersect(candidateTokens).size.toDouble()
            val ratio = overlap / maxOf(titleTokens.size, candidateTokens.size).toDouble()
            if (ratio >= 0.85) return true
        }
        return false
    }

    private fun collectBlocks(
        root: Element,
        out: MutableList<ArticleBlock>,
        seenText: MutableSet<String>,
        seenImages: MutableSet<String>,
    ) {
        for (child in root.children()) {
            when (val tag = child.tagName().lowercase()) {
                "h1", "h2", "h3", "h4" -> {
                    val text = child.text().trim()
                    if (text.length in 3..260 && seenText.add(text)) {
                        out += ArticleBlock(
                            type = ArticleBlock.TYPE_HEADING,
                            text = text,
                            level = tag.removePrefix("h").toIntOrNull() ?: 2,
                        )
                    }
                }

                "p" -> {
                    child.select("img").forEach { img ->
                        addImageBlock(img, out, seenImages)
                    }
                    val text = child.text().trim()
                    if (text.length >= 16 && seenText.add(text)) {
                        out += ArticleBlock(
                            type = ArticleBlock.TYPE_PARAGRAPH,
                            text = text,
                        )
                    }
                }

                "blockquote" -> {
                    val text = child.text().trim()
                    if (text.length >= 12 && seenText.add(text)) {
                        out += ArticleBlock(
                            type = ArticleBlock.TYPE_QUOTE,
                            text = text,
                        )
                    }
                }

                "pre" -> {
                    val text = child.text().trim()
                    if (text.isNotEmpty() && seenText.add(text)) {
                        out += ArticleBlock(
                            type = ArticleBlock.TYPE_CODE,
                            text = text,
                        )
                    }
                }

                "ul", "ol" -> {
                    for (li in child.select("> li")) {
                        val text = li.text().trim()
                        if (text.length >= 4 && seenText.add(text)) {
                            out += ArticleBlock(
                                type = ArticleBlock.TYPE_LIST_ITEM,
                                text = text,
                            )
                        }
                    }
                }

                "figure" -> {
                    val img = child.selectFirst("img")
                    if (img != null) {
                        val caption = child.selectFirst("figcaption")?.text()?.trim().orEmpty()
                        addImageBlock(img, out, seenImages, caption)
                    }
                }

                "img" -> addImageBlock(child, out, seenImages)

                else -> {
                    if (child.children().isNotEmpty()) {
                        collectBlocks(child, out, seenText, seenImages)
                    } else if (tag == "div" || tag == "span") {
                        val text = child.ownText().trim()
                        if (text.length >= 40 && seenText.add(text)) {
                            out += ArticleBlock(
                                type = ArticleBlock.TYPE_PARAGRAPH,
                                text = text,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun addImageBlock(
        img: Element,
        out: MutableList<ArticleBlock>,
        seenImages: MutableSet<String>,
        caption: String = "",
    ) {
        val src = img.absUrl("src")
            .ifBlank { img.absUrl("data-src") }
            .ifBlank { img.absUrl("data-lazy-src") }
            .ifBlank { img.attr("src") }
            .trim()
        if (!isCandidateContentImage(src)) return
        val width = img.attr("width").toIntOrNull()
        val height = img.attr("height").toIntOrNull()
        if ((width != null && width in 1..120) || (height != null && height in 1..80)) return

        val key = canonicalImageKey(src)
        if (!seenImages.add(key)) return

        out += ArticleBlock(
            type = ArticleBlock.TYPE_IMAGE,
            text = caption.ifBlank { img.attr("alt").trim() },
            imageUrl = src,
        )
    }

    private fun validHeroOrNull(url: String?): String? {
        val trimmed = url?.trim().orEmpty()
        return if (isCandidateContentImage(trimmed)) trimmed else null
    }

    /**
     * Produces a canonical image key ignoring query params, CDN resize paths, and trailing size
     * suffixes (e.g. Guardian `?width=620` vs `?width=1200`, WordPress `-840w.jpg` vs `.jpg`).
     */
    internal fun canonicalImageKey(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url.substringBefore('?').lowercase()
        // Unwrap Next.js or proxy image URLs if present.
        val nested = parsed.queryParameter("url")
        if (!nested.isNullOrBlank() && FreshRssClient.isSafeWebUrl(nested)) {
            return canonicalImageKey(nested)
        }
        val normalizedPath = parsed.encodedPath
            .lowercase()
            .replace(CDN_SIZE_SEGMENT_REGEX, "/")
            .replace(FILE_SIZE_SUFFIX_REGEX, "")
            .replace(IMAGE_EXT_REGEX, "")
            .trimEnd('/')
        return "${parsed.host.lowercase().removePrefix("www.")}$normalizedPath"
    }

    private fun pickLargestFromSrcset(srcset: String, baseUri: String): String? {
        if (srcset.isBlank()) return null
        return srcset.split(',')
            .mapNotNull { entry ->
                val parts = entry.trim().split(Regex("\\s+"))
                val rawUrl = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val resolved = runCatching {
                    Jsoup.parse("<a href=\"$rawUrl\"></a>", baseUri).selectFirst("a")?.absUrl("href")
                }.getOrNull() ?: rawUrl
                val descriptor = parts.getOrNull(1).orEmpty()
                val score = descriptor.removeSuffix("w").removeSuffix("x").toDoubleOrNull() ?: 1.0
                resolved to score
            }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun normalizeForCompare(text: String): String {
        return text.lowercase()
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    companion object {
        const val PARSER_VERSION = 5

        private const val MAX_HTML_BYTES = 5 * 1024 * 1024 // 5 MB cap
        private const val MAX_HEAD_BYTES = 256L * 1024L // 256 KB head scan target
        private const val MAX_IMAGE_SCAN_BYTES = 512L * 1024L // 512 KB cap for image backfill
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private const val PRE_NOISE_TAGS =
            "script, style, noscript, iframe, nav, footer, aside, form, button, svg, canvas, video, audio"

        private const val PRE_NOISE_SELECTORS =
            "[class*=affiliate], [id*=affiliate], [class*=disclosure], [class*=disclaimer], " +
                "[class*=byline], [class*=dateline], [class*=timestamp], [class*=meta-info], " +
                "[class*=article-meta], [class*=sidebar], [id*=sidebar], [class*=comment], " +
                "[id*=comment], [class*=newsletter], [class*=subscribe], [class*=social], " +
                "[class*=share], [class*=related], [class*=promo], [class*=advert], " +
                "[class*=cookie], [class*=popup], [class*=modal], [class*=breadcrumb], " +
                "[role=navigation], [role=banner], [role=contentinfo], [aria-hidden=true]"

        private val AFFILIATE_PATTERNS = listOf(
            Regex("affiliate links?\\b"),
            Regex("may earn (us )?a commission"),
            Regex("earn a commission from qualifying purchases"),
            Regex("contains? affiliate"),
            Regex("editorial independence.*commission"),
            Regex("sponsored content\\b"),
        )

        private val DATELINE_REGEX = Regex(
            """^(?:[A-Z][a-z]{2,8}\s+\d{1,2},?\s+\d{4}|\d{1,2}\s+[A-Z][a-z]{2,8}\s+\d{4})(?:\s*[—–\-•|·,]\s*\d{1,2}:\d{2}(?:\s*[APap][Mm])?(?:\s*[A-Z]{2,4})?)?$"""
        )

        private val PUBLISHED_UPDATED_REGEX = Regex(
            """^(published|updated|posted|last modified)\b"""
        )

        private val BYLINE_PREFIX_REGEX = Regex("""^By\s+[A-Z][\w.\-']+(?:\s+[A-Z][\w.\-']+){0,4}$""")

        private val CDN_SIZE_SEGMENT_REGEX = Regex("""/(?:w|h|width|height|resize|fit)_\d+[^/]*/|/\d{2,4}x\d{2,4}/""")
        // Matches trailing resize/crop suffixes including stacked dimensions such as
        // Futurecdn's `-1200-80.jpg` and WordPress's `-scaled.jpg`.
        private val FILE_SIZE_SUFFIX_REGEX = Regex(
            """(?:[_-]\d{2,4}(?:x\d{2,4})?|[_-]\d{2,4}[wh]|(?:-\d{2,4}){2,})(?=\.[a-z]{3,4}(?:\.[a-z]{3,4})?$)|-scaled(?=\.[a-z]{3,4}(?:\.[a-z]{3,4})?$)"""
        )
        private val IMAGE_EXT_REGEX = Regex("""\.(?:jpe?g|png|webp|avif)(?:\.(?:jpe?g|png|webp|avif))?$""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")
        private val MULTI_SPACE_REGEX = Regex("""\s+""")

        private val JSON_LD_IMAGE_PATTERNS = listOf(
            Regex(""""image"\s*:\s*"([^"]+)""""),
            Regex(""""image"\s*:\s*\{[^{}]*?"url"\s*:\s*"([^"]+)""""),
            Regex(""""image"\s*:\s*\[\s*"([^"]+)""""),
            Regex(""""image"\s*:\s*\[\s*\{[^{}]*?"url"\s*:\s*"([^"]+)""""),
        )

        /**
         * Zero-network hero image extractor shared by both feed ingestion and background backfill.
         * Checks Open Graph / Twitter / link / JSON-LD metadata first, then promotes `<picture>`,
         * `srcset`, and lazy-loaded `<img>` elements.
         */
        fun extractHeroImageFromHtml(html: String, baseUrl: String): String? {
            if (html.isBlank()) return null
            val safeBase = if (FreshRssClient.isSafeWebUrl(baseUrl)) baseUrl else "https://localhost/"
            val doc = Jsoup.parse(html, safeBase)

            extractMetaHeroImage(doc)?.let { return it }

            // Strip clearly non-article containers before scanning body images.
            doc.select("nav, footer, aside, script, style, noscript, [aria-hidden=true]").remove()
            promoteLazyImages(doc)

            for (picture in doc.select("picture")) {
                val img = picture.selectFirst("img")
                if (img != null && isTinyImageElement(img, minWidth = 120, minHeight = 80)) continue
                val sourceUrl = picture.select("source")
                    .mapNotNull {
                        pickLargestFromSrcset(it.attr("data-srcset"), it.baseUri())
                            ?: pickLargestFromSrcset(it.attr("srcset"), it.baseUri())
                    }
                    .firstOrNull { isCandidateContentImage(it) }
                if (sourceUrl != null) return sourceUrl
            }

            for (img in doc.select("img")) {
                if (isTinyImageElement(img, minWidth = 120, minHeight = 80)) continue
                val candidate = sequenceOf(
                    resolveCandidateUrl(img.attr("src"), img.baseUri()),
                    resolveCandidateUrl(img.attr("data-src"), img.baseUri()),
                    resolveCandidateUrl(img.attr("data-lazy-src"), img.baseUri()),
                    resolveCandidateUrl(img.attr("data-original"), img.baseUri()),
                    pickLargestFromSrcset(img.attr("data-srcset"), img.baseUri()),
                    pickLargestFromSrcset(img.attr("srcset"), img.baseUri()),
                ).firstOrNull { it != null && isCandidateContentImage(it) }
                if (candidate != null) return candidate
            }

            return null
        }

        internal fun extractMetaHeroImage(doc: Document): String? {
            val baseUri = doc.baseUri()
            val metaSelectors = listOf(
                "meta[property=og:image:secure_url]" to "content",
                "meta[property=og:image:url]" to "content",
                "meta[property=og:image]" to "content",
                "meta[name=og:image]" to "content",
                "meta[name=twitter:image:src]" to "content",
                "meta[name=twitter:image]" to "content",
                "meta[property=twitter:image]" to "content",
                "meta[itemprop=image]" to "content",
                "link[rel=image_src]" to "href",
            )
            for ((selector, attr) in metaSelectors) {
                for (element in doc.select(selector)) {
                    val resolved = resolveCandidateUrl(element.attr(attr), baseUri)
                    if (resolved != null && isCandidateContentImage(resolved)) {
                        return resolved
                    }
                }
            }

            for (script in doc.select("script[type=application/ld+json]")) {
                val rawJson = script.data().ifBlank { script.html() }
                extractJsonLdImageUrl(rawJson, baseUri)?.let { return it }
            }

            return null
        }

        private fun extractJsonLdImageUrl(rawJson: String, baseUri: String): String? {
            if (rawJson.isBlank() || !rawJson.contains("\"image\"")) return null
            for (pattern in JSON_LD_IMAGE_PATTERNS) {
                for (match in pattern.findAll(rawJson)) {
                    val unescaped = match.groupValues[1]
                        .replace("\\/", "/")
                        .replace("\\u0026", "&")
                        .replace("\\u003d", "=")
                    val resolved = resolveCandidateUrl(unescaped, baseUri)
                    if (resolved != null && isCandidateContentImage(resolved)) {
                        return resolved
                    }
                }
            }
            return null
        }

        internal fun promoteLazyImages(doc: Document) {
            doc.select("picture").forEach { picture ->
                val img = picture.selectFirst("img") ?: return@forEach
                val current = resolveCandidateUrl(img.attr("src"), img.baseUri())
                if (current == null || !isCandidateContentImage(current)) {
                    val sourceUrl = picture.select("source")
                        .mapNotNull {
                            pickLargestFromSrcset(it.attr("data-srcset"), it.baseUri())
                                ?: pickLargestFromSrcset(it.attr("srcset"), it.baseUri())
                        }
                        .firstOrNull { isCandidateContentImage(it) }
                    if (sourceUrl != null) {
                        img.attr("src", sourceUrl)
                    }
                }
            }

            doc.select("img").forEach { img ->
                val currentSrc = resolveCandidateUrl(img.attr("src"), img.baseUri())
                if (currentSrc == null || !isCandidateContentImage(currentSrc)) {
                    val promoted = sequenceOf(
                        resolveCandidateUrl(img.attr("data-src"), img.baseUri()),
                        resolveCandidateUrl(img.attr("data-lazy-src"), img.baseUri()),
                        resolveCandidateUrl(img.attr("data-original"), img.baseUri()),
                        pickLargestFromSrcset(img.attr("data-srcset"), img.baseUri()),
                        pickLargestFromSrcset(img.attr("srcset"), img.baseUri()),
                    ).firstOrNull { it != null && isCandidateContentImage(it) }
                    if (promoted != null) {
                        img.attr("src", promoted)
                    }
                }
            }
        }

        internal fun resolveCandidateUrl(raw: String?, baseUri: String): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
            if (trimmed.startsWith("data:", ignoreCase = true)) return null
            if (FreshRssClient.isSafeWebUrl(trimmed)) return trimmed
            val base = baseUri.toHttpUrlOrNull() ?: return null
            return base.resolve(trimmed)?.toString()?.takeIf { FreshRssClient.isSafeWebUrl(it) }
        }

        internal fun isCandidateContentImage(url: String): Boolean {
            if (!FreshRssClient.isSafeWebUrl(url)) return false
            val lower = url.lowercase()
            val path = lower.substringBefore('?')
            if (path.endsWith(".svg") || path.endsWith(".gif") || path.endsWith(".ico")) return false
            if (lower.contains("pixel") || lower.contains("tracking") || lower.contains("beacon") ||
                lower.contains("avatar") || lower.contains("favicon") || lower.contains("sprite") ||
                lower.contains("spacer") || lower.contains("1x1")
            ) {
                return false
            }
            return true
        }

        private fun isTinyImageElement(img: Element, minWidth: Int, minHeight: Int): Boolean {
            val width = img.attr("width").toIntOrNull()
            val height = img.attr("height").toIntOrNull()
            return (width != null && width in 1..minWidth) || (height != null && height in 1..minHeight)
        }

        internal fun pickLargestFromSrcset(srcset: String, baseUri: String): String? {
            if (srcset.isBlank()) return null
            return srcset.split(',')
                .mapNotNull { entry ->
                    val parts = entry.trim().split(Regex("\\s+"))
                    val rawUrl = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val resolved = resolveCandidateUrl(rawUrl, baseUri) ?: return@mapNotNull null
                    val descriptor = parts.getOrNull(1).orEmpty()
                    val score = descriptor.removeSuffix("w").removeSuffix("x").toDoubleOrNull() ?: 1.0
                    resolved to score
                }
                .maxByOrNull { it.second }
                ?.first
        }

        fun defaultParserClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
