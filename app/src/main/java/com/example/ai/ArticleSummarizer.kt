package com.example.ai

import android.content.Context
import android.util.Log
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "OnDeviceSummarizer"
private const val MIN_INPUT_CHARS = 120
internal const val MAX_ON_DEVICE_INPUT_CHARS = 12_000

sealed interface SummaryState {
    data object Idle : SummaryState
    data class Summarizing(val statusMessage: String? = null) : SummaryState
    data class Streaming(val bullets: List<String>) : SummaryState
    data class Ready(val bullets: List<String>) : SummaryState
    data object EmptyContent : SummaryState
    data class Error(val message: String) : SummaryState
}

interface ArticleSummarizer {
    fun summarize(articleTitle: String, articleText: String): Flow<SummaryState>
    fun warmUp() {}
    fun close() {}
}

/**
 * Optimized on-device article summarizer backed by ML Kit GenAI Summarization (Gemini Nano via
 * AICore). Reuses a single bound client, pre-warms the inference engine on demand when opening
 * Review mode, trims long inputs at clean boundaries to minimize prefill latency, and streams
 * partial bullets as they are generated.
 */
class OnDeviceSummarizer(
    context: Context,
) : ArticleSummarizer {

    private val appContext = context.applicationContext
    private val clientMutex = Mutex()
    private val inferenceMutex = Mutex()

    @Volatile
    private var cachedLanguage: Int? = null

    @Volatile
    private var cachedClient: Summarizer? = null

    @Volatile
    private var isEnginePrepared: Boolean = false

    private suspend fun getOrCreateClient(language: Int): Summarizer = clientMutex.withLock {
        val existing = cachedClient
        if (existing != null && cachedLanguage == language) {
            return@withLock existing
        }
        runCatching { existing?.close() }
        val options = SummarizerOptions.builder(appContext)
            .setInputType(SummarizerOptions.InputType.ARTICLE)
            .setOutputType(SummarizerOptions.OutputType.TWO_BULLETS)
            .setLanguage(language)
            .build()
        val created = Summarization.getClient(options)
        cachedLanguage = language
        cachedClient = created
        isEnginePrepared = false
        created
    }

    override fun warmUp() {
        // Pre-warm only when a client is already bound to avoid waking AICore unnecessarily.
        val language = resolveSummarizerLanguage(Locale.getDefault())
        val client = cachedClient?.takeIf { cachedLanguage == language } ?: return
        if (isEnginePrepared) return
        runCatching {
            client.prepareInferenceEngine()
            isEnginePrepared = true
        }
    }

    override fun summarize(articleTitle: String, articleText: String): Flow<SummaryState> = channelFlow {
        val preparedInput = prepareOnDeviceInput(articleTitle, articleText)
        if (preparedInput == null) {
            send(SummaryState.EmptyContent)
            return@channelFlow
        }

        send(SummaryState.Summarizing())

        val language = resolveSummarizerLanguage(Locale.getDefault())
        val summarizer = try {
            getOrCreateClient(language)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize on-device summarizer", e)
            send(SummaryState.Error(formatGenAiErrorMessage(e)))
            return@channelFlow
        }

        try {
            inferenceMutex.withLock {
                when (val status = summarizer.checkFeatureStatus().await()) {
                    FeatureStatus.UNAVAILABLE -> {
                        send(
                            SummaryState.Error(
                                "On-device summarization isn't supported on this device."
                            )
                        )
                        return@withLock
                    }

                    FeatureStatus.DOWNLOADABLE -> {
                        send(SummaryState.Summarizing("Downloading on-device model…"))
                        downloadModel(summarizer) { percent ->
                            trySend(SummaryState.Summarizing("Downloading on-device model… ($percent%)"))
                        }
                    }

                    FeatureStatus.DOWNLOADING -> {
                        send(SummaryState.Summarizing("Finishing on-device model download…"))
                    }

                    FeatureStatus.AVAILABLE -> Unit
                }

                if (!isEnginePrepared) {
                    runCatching {
                        summarizer.prepareInferenceEngine().await()
                        isEnginePrepared = true
                    }.onFailure { err ->
                        Log.w(TAG, "prepareInferenceEngine skipped or failed", err)
                    }
                }

                val request = SummarizationRequest.builder(preparedInput).build()
                val streamed = StringBuilder()

                val result = summarizer.runInference(request) { newText ->
                    if (newText.isNotEmpty()) {
                        val partial = synchronized(streamed) {
                            streamed.append(newText)
                            streamed.toString()
                        }
                        val partialBullets = parseOnDeviceBullets(partial)
                        if (partialBullets.isNotEmpty()) {
                            trySend(SummaryState.Streaming(partialBullets))
                        }
                    }
                }.await()

                val finalRaw = result.summary?.takeIf { it.isNotBlank() } ?: synchronized(streamed) {
                    streamed.toString()
                }
                val bullets = parseOnDeviceBullets(finalRaw)
                if (bullets.isNotEmpty()) {
                    send(SummaryState.Ready(bullets))
                } else {
                    send(SummaryState.Error("The on-device model returned an empty summary."))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "On-device summarization failed", e)
            send(SummaryState.Error(formatGenAiErrorMessage(e)))
        }
    }.flowOn(Dispatchers.Default)

    private suspend fun downloadModel(
        summarizer: Summarizer,
        onProgressPercent: (Int) -> Unit,
    ) = suspendCancellableCoroutine<Unit> { continuation ->
        var totalBytes = 0L
        val future = summarizer.downloadFeature(object : DownloadCallback {
            override fun onDownloadStarted(bytesToDownload: Long) {
                totalBytes = bytesToDownload.coerceAtLeast(0L)
            }

            override fun onDownloadProgress(totalBytesDownloaded: Long) {
                if (totalBytes > 0L) {
                    val percent = ((totalBytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                    onProgressPercent(percent)
                }
            }

            override fun onDownloadCompleted() {
                if (continuation.isActive) {
                    continuation.resume(Unit)
                }
            }

            override fun onDownloadFailed(e: GenAiException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }
        })
        continuation.invokeOnCancellation {
            runCatching { future.cancel(true) }
        }
    }

    override fun close() {
        runCatching { cachedClient?.close() }
        cachedClient = null
        cachedLanguage = null
        isEnginePrepared = false
    }
}

internal fun resolveSummarizerLanguage(locale: Locale): Int {
    return when (locale.language.lowercase(Locale.ROOT)) {
        "ja" -> SummarizerOptions.Language.JAPANESE
        "ko" -> SummarizerOptions.Language.KOREAN
        else -> SummarizerOptions.Language.ENGLISH
    }
}

/**
 * Normalizes whitespace and trims long article bodies at a clean sentence or word boundary so
 * Gemini Nano prefill stays fast while keeping the headline and core opening sections intact.
 */
internal fun prepareOnDeviceInput(
    articleTitle: String,
    articleText: String,
    maxChars: Int = MAX_ON_DEVICE_INPUT_CHARS,
): String? {
    val cleanTitle = articleTitle.replace(Regex("\\s+"), " ").trim()
    val cleanBody = articleText
        .replace(Regex("[ \\t\\r]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    val combinedLength = cleanTitle.length + cleanBody.length
    if (cleanBody.length < MIN_INPUT_CHARS && combinedLength < MIN_INPUT_CHARS) {
        return null
    }

    val headerPrefix = if (cleanTitle.isNotEmpty()) "$cleanTitle\n\n" else ""
    val bodyBudget = (maxChars - headerPrefix.length).coerceAtLeast(MIN_INPUT_CHARS)
    val truncatedBody = if (cleanBody.length > bodyBudget) {
        val slice = cleanBody.take(bodyBudget)
        val sentenceEnd = maxOf(
            slice.lastIndexOf(". "),
            slice.lastIndexOf("! "),
            slice.lastIndexOf("? "),
            slice.lastIndexOf('\n'),
        )
        if (sentenceEnd > bodyBudget * 0.65) {
            slice.substring(0, sentenceEnd + 1).trimEnd()
        } else {
            val lastSpace = slice.lastIndexOf(' ')
            if (lastSpace > bodyBudget / 2) slice.substring(0, lastSpace).trimEnd() else slice.trimEnd()
        }
    } else {
        cleanBody
    }

    return (headerPrefix + truncatedBody).trim().ifEmpty { null }
}

/**
 * Strips markdown bullet markers (`* `, `- `, `• `) emitted by ML Kit GenAI Summarization into
 * clean display sentences.
 */
internal fun parseOnDeviceBullets(raw: String): List<String> {
    val normalized = raw.replace("\r\n", "\n").trim()
    if (normalized.isEmpty()) return emptyList()

    val lines = normalized
        .lines()
        .map { line ->
            line.trim()
                .replace(Regex("^(?:[•*\\-–—]+\\s+|\\d+\\.\\s+)"), "")
                .replace(Regex("^(?:summary\\s*:\\s*)+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
        .filter { it.isNotEmpty() }

    return if (lines.isNotEmpty()) lines else listOf(normalized)
}

internal fun formatGenAiErrorMessage(e: Throwable): String {
    if (e is GenAiException) {
        return when (e.errorCode) {
            GenAiException.ErrorCode.BUSY ->
                "On-device AI is busy right now. Please try again in a moment."
            GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE ->
                "Not enough storage space to download the on-device model."
            GenAiException.ErrorCode.AICORE_INCOMPATIBLE ->
                "Please update Android System Intelligence / AICore to use on-device summaries."
            GenAiException.ErrorCode.REQUEST_TOO_LARGE ->
                "This article is too long to summarize on device."
            else -> e.localizedMessage?.takeIf { it.isNotBlank() }
                ?: "Couldn't generate on-device summary."
        }
    }
    return e.localizedMessage?.takeIf { it.isNotBlank() }
        ?: "Couldn't generate on-device summary."
}
