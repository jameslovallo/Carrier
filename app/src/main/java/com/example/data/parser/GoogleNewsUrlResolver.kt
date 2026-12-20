package com.example.data.parser

import com.example.data.remote.FreshRssClient
import com.example.data.remote.isGoogleNewsUrl
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.jsoup.Jsoup
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves Google News RSS wrapper links (`https://news.google.com/rss/articles/...`,
 * `/articles/...`, `/read/...`) to their canonical publisher URLs using Google News's
 * `batchexecute` (`Fbv4je`) RPC endpoint, with a legacy base64 fallback for older IDs.
 *
 * Results are cached in memory per article ID so thumbnail enrichment and reader parsing
 * share a single network resolution. Never sends FreshRSS credentials.
 */
class GoogleNewsUrlResolver(
    private val okHttpClient: OkHttpClient,
) {
    private val resolvedCache = ConcurrentHashMap<String, String>()

    suspend fun resolve(url: String): String? = withContext(Dispatchers.IO) {
        val articleId = extractArticleId(url) ?: return@withContext null
        resolvedCache[articleId]?.let { return@withContext it }

        val resolved = resolveViaBatchExecute(articleId)
            ?: decodeLegacyBase64Url(articleId)

        if (resolved != null && FreshRssClient.isSafeWebUrl(resolved) && !isGoogleNewsUrl(resolved)) {
            cacheResolved(articleId, resolved)
            resolved
        } else {
            null
        }
    }

    private fun resolveViaBatchExecute(articleId: String): String? {
        val candidatePages = listOf(
            "https://news.google.com/rss/articles/$articleId",
            "https://news.google.com/articles/$articleId",
        )

        var params: BatchExecuteParams? = null
        for (pageUrl in candidatePages) {
            val outcome = fetchArticleWrapperPage(pageUrl, articleId)
            if (outcome.redirectedPublisherUrl != null) {
                return outcome.redirectedPublisherUrl
            }
            if (outcome.params != null) {
                params = outcome.params
                break
            }
        }
        val activeParams = params ?: return null

        return runCatching {
            val formBody = FormBody.Builder()
                .add("f.req", buildBatchExecutePayload(activeParams))
                .build()

            val request = Request.Builder()
                .url(BATCH_EXECUTE_URL)
                .post(formBody)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .header("Cookie", CONSENT_COOKIE)
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val bodyText = response.body?.string().orEmpty()
                parseBatchExecuteUrl(bodyText)
            }
        }.getOrNull()
    }

    private fun fetchArticleWrapperPage(
        pageUrl: String,
        fallbackArticleId: String,
    ): WrapperPageOutcome {
        return runCatching {
            val request = Request.Builder()
                .url(pageUrl)
                .get()
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Cookie", CONSENT_COOKIE)
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use WrapperPageOutcome()
                val finalUrl = response.request.url.toString()
                if (!isGoogleNewsUrl(finalUrl) && FreshRssClient.isSafeWebUrl(finalUrl)) {
                    return@use WrapperPageOutcome(redirectedPublisherUrl = finalUrl)
                }
                val html = response.body?.source()?.let { source ->
                    source.request(MAX_WRAPPER_HTML_BYTES + 1L)
                    val size = minOf(source.buffer.size, MAX_WRAPPER_HTML_BYTES)
                    source.buffer.readUtf8(size)
                }.orEmpty()
                WrapperPageOutcome(
                    params = extractBatchExecuteParams(html, fallbackArticleId),
                )
            }
        }.getOrDefault(WrapperPageOutcome())
    }

    private fun cacheResolved(articleId: String, resolvedUrl: String) {
        if (resolvedCache.size >= MAX_CACHE_ENTRIES) {
            resolvedCache.clear()
        }
        resolvedCache[articleId] = resolvedUrl
    }

    private data class WrapperPageOutcome(
        val redirectedPublisherUrl: String? = null,
        val params: BatchExecuteParams? = null,
    )

    internal data class BatchExecuteParams(
        val articleId: String,
        val timestamp: String,
        val signature: String,
    )

    companion object {
        private const val BATCH_EXECUTE_URL =
            "https://news.google.com/_/DotsSplashUi/data/batchexecute?rpcids=Fbv4je"
        // Google News wrapper HTML is ~600 KB (/rss/articles/) to ~1.1 MB (/articles/),
        // and data-n-a-sg / data-n-a-ts appear near the very end of the document.
        private const val MAX_WRAPPER_HTML_BYTES = 4L * 1024L * 1024L
        private const val MAX_CACHE_ENTRIES = 500
        private val ATTR_SIGNATURE_REGEX = Regex("""data-n-a-sg\s*=\s*["']([^"']+)["']""")
        private val ATTR_TIMESTAMP_REGEX = Regex("""data-n-a-ts\s*=\s*["']([^"']+)["']""")
        private val ATTR_ARTICLE_ID_REGEX = Regex("""data-n-a-id\s*=\s*["']([^"']+)["']""")
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val CONSENT_COOKIE =
            "SOCS=CAESHAgBEhJnd3NfMjAyNDAxMDFfMF9SQzEaAmVuIAEaBgiA_LyaBg"

        private val ARTICLE_PATH_PREFIXES = listOf("/rss/articles/", "/articles/", "/read/")

        fun isGoogleNewsArticleUrl(url: String?): Boolean = extractArticleId(url) != null

        internal fun extractArticleId(url: String?): String? {
            if (!isGoogleNewsUrl(url)) return null
            val path = url?.trim()?.toHttpUrlOrNull()?.encodedPath ?: return null
            for (prefix in ARTICLE_PATH_PREFIXES) {
                if (path.startsWith(prefix, ignoreCase = true)) {
                    val remainder = path.substring(prefix.length)
                        .substringBefore('/')
                        .trim()
                    if (remainder.isNotEmpty()) return remainder
                }
            }
            return null
        }

        internal fun extractBatchExecuteParams(
            html: String,
            fallbackArticleId: String,
        ): BatchExecuteParams? {
            if (html.isBlank()) return null

            val fastSignature = ATTR_SIGNATURE_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
            val fastTimestamp = ATTR_TIMESTAMP_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
            if (!fastSignature.isNullOrEmpty() && !fastTimestamp.isNullOrEmpty()) {
                val fastId = ATTR_ARTICLE_ID_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: fallbackArticleId
                return BatchExecuteParams(
                    articleId = fastId,
                    timestamp = fastTimestamp,
                    signature = fastSignature,
                )
            }

            val doc = Jsoup.parse(html)
            val element = doc.selectFirst("[data-n-a-sg][data-n-a-ts]") ?: return null
            val signature = element.attr("data-n-a-sg").trim().takeIf { it.isNotEmpty() } ?: return null
            val timestamp = element.attr("data-n-a-ts").trim().takeIf { it.isNotEmpty() } ?: return null
            val articleId = element.attr("data-n-a-id").trim().takeIf { it.isNotEmpty() } ?: fallbackArticleId
            return BatchExecuteParams(
                articleId = articleId,
                timestamp = timestamp,
                signature = signature,
            )
        }

        internal fun buildBatchExecutePayload(params: BatchExecuteParams): String {
            val innerBuffer = Buffer()
            JsonWriter.of(innerBuffer).use { w ->
                w.beginArray()
                w.value("garturlreq")
                w.beginArray()
                w.beginArray()
                w.value("X")
                w.value("X")
                w.beginArray()
                w.value("X")
                w.value("X")
                w.endArray()
                w.serializeNulls = true
                w.nullValue()
                w.nullValue()
                w.serializeNulls = false
                w.value(1)
                w.value(1)
                w.value("US:en")
                w.serializeNulls = true
                w.nullValue()
                w.serializeNulls = false
                w.value(1)
                w.serializeNulls = true
                w.nullValue()
                w.nullValue()
                w.nullValue()
                w.nullValue()
                w.nullValue()
                w.serializeNulls = false
                w.value(0)
                w.value(1)
                w.endArray()
                w.value("X")
                w.value("X")
                w.value(1)
                w.beginArray()
                w.value(1)
                w.value(1)
                w.value(1)
                w.endArray()
                w.value(1)
                w.value(1)
                w.serializeNulls = true
                w.nullValue()
                w.serializeNulls = false
                w.value(0)
                w.value(0)
                w.serializeNulls = true
                w.nullValue()
                w.serializeNulls = false
                w.value(0)
                w.endArray()
                w.value(params.articleId)
                w.value(params.timestamp)
                w.value(params.signature)
                w.endArray()
            }
            val innerJson = innerBuffer.readUtf8()

            val outerBuffer = Buffer()
            JsonWriter.of(outerBuffer).use { w ->
                w.beginArray()
                w.beginArray()
                w.beginArray()
                w.value("Fbv4je")
                w.value(innerJson)
                w.serializeNulls = true
                w.nullValue()
                w.serializeNulls = false
                w.value("generic")
                w.endArray()
                w.endArray()
                w.endArray()
            }
            return outerBuffer.readUtf8()
        }

        internal fun parseBatchExecuteUrl(responseBody: String): String? {
            if (responseBody.isBlank()) return null
            val cleaned = responseBody.removePrefix(")]}'")
            for (rawLine in cleaned.lineSequence()) {
                val line = rawLine.trim()
                if (!line.startsWith("[") || !line.contains("Fbv4je")) continue
                val innerJson = extractWrbPayloadString(line) ?: continue
                val resolved = extractResolvedUrlFromInnerJson(innerJson)
                if (resolved != null && FreshRssClient.isSafeWebUrl(resolved) && !isGoogleNewsUrl(resolved)) {
                    return resolved
                }
            }
            return null
        }

        private fun extractWrbPayloadString(outerArrayJson: String): String? {
            return runCatching {
                JsonReader.of(Buffer().writeUtf8(outerArrayJson)).use { reader ->
                    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) return null
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
                            reader.skipValue()
                            continue
                        }
                        reader.beginArray()
                        val tag = if (reader.hasNext() && reader.peek() == JsonReader.Token.STRING) {
                            reader.nextString()
                        } else {
                            skipRemainingArray(reader)
                            continue
                        }
                        val rpcId = if (reader.hasNext() && reader.peek() == JsonReader.Token.STRING) {
                            reader.nextString()
                        } else {
                            skipRemainingArray(reader)
                            continue
                        }
                        val payload = if (reader.hasNext() && reader.peek() == JsonReader.Token.STRING) {
                            reader.nextString()
                        } else {
                            null
                        }
                        skipRemainingArray(reader)
                        if (tag == "wrb.fr" && rpcId == "Fbv4je" && !payload.isNullOrBlank()) {
                            return payload
                        }
                    }
                    reader.endArray()
                    null
                }
            }.getOrNull()
        }

        private fun extractResolvedUrlFromInnerJson(innerJson: String): String? {
            return runCatching {
                JsonReader.of(Buffer().writeUtf8(innerJson)).use { reader ->
                    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) return null
                    reader.beginArray()
                    val header = if (reader.hasNext() && reader.peek() == JsonReader.Token.STRING) {
                        reader.nextString()
                    } else {
                        return null
                    }
                    if (header != "garturlres") return null
                    if (reader.hasNext() && reader.peek() == JsonReader.Token.STRING) {
                        reader.nextString().trim().takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }

        private fun skipRemainingArray(reader: JsonReader) {
            while (reader.hasNext()) {
                reader.skipValue()
            }
            reader.endArray()
        }

        /**
         * Decodes older Google News article IDs that directly embed the publisher URL inside a
         * base64url-encoded protobuf wrapper (before Google migrated to opaque server-side IDs).
         */
        internal fun decodeLegacyBase64Url(articleId: String): String? {
            val padded = articleId.trim()
                .replace('-', '+')
                .replace('_', '/')
                .let { raw ->
                    val remainder = raw.length % 4
                    if (remainder == 0) raw else raw + "=".repeat(4 - remainder)
                }

            val bytes = runCatching { Base64.getDecoder().decode(padded) }.getOrNull() ?: return null
            if (bytes.isEmpty()) return null

            val startIndex = findAsciiSequence(bytes, "https://".toByteArray(Charsets.US_ASCII))
                .takeIf { it >= 0 }
                ?: findAsciiSequence(bytes, "http://".toByteArray(Charsets.US_ASCII))
                ?: return null
            if (startIndex < 0) return null

            var endIndex = startIndex
            while (endIndex < bytes.size) {
                val b = bytes[endIndex].toInt() and 0xFF
                if (b <= 0x20 || b >= 0x7F) break
                endIndex++
            }
            if (endIndex <= startIndex) return null

            val candidate = String(bytes, startIndex, endIndex - startIndex, Charsets.US_ASCII)
            return candidate.takeIf { FreshRssClient.isSafeWebUrl(it) && !isGoogleNewsUrl(it) }
        }

        private fun findAsciiSequence(haystack: ByteArray, needle: ByteArray): Int {
            if (needle.isEmpty() || haystack.size < needle.size) return -1
            outer@ for (i in 0..haystack.size - needle.size) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return i
            }
            return -1
        }
    }
}
