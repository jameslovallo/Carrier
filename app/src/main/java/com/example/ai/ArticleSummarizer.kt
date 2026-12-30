package com.example.ai

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout

private const val TAG = "GeminiApiSummarizer"
private const val PRIMARY_MODEL_NAME = "gemini-3.5-flash-lite"
private const val FALLBACK_MODEL_NAME = "gemini-4-hydrogen"
private const val PRIMARY_TIMEOUT_MS = 12_000L
private const val FALLBACK_TIMEOUT_MS = 20_000L
private const val MIN_INPUT_CHARS = 120
internal const val MAX_ARTICLE_CHARS = 8_000

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private const val SYSTEM_INSTRUCTION_TEXT =
    "You summarize news and blog articles for busy readers. Write exactly 2 concise, clear, " +
        "neutral sentences that capture the core takeaway and key detail. Use plain text only—" +
        "no bullet points, no markdown, no title, and no preamble. Rely only on the provided text."

sealed interface SummaryState {
    data object Idle : SummaryState
    data object Summarizing : SummaryState
    data class Streaming(val bullets: List<String>) : SummaryState
    data class Ready(val bullets: List<String>) : SummaryState
    data object EmptyContent : SummaryState
    data class Error(val message: String) : SummaryState
}

interface ArticleSummarizer {
    fun summarize(articleTitle: String, articleText: String): Flow<SummaryState>
}

/**
 * Summarizes articles via Firebase AI Logic using ultra-fast Gemini (`gemini-3.5-flash-lite`,
 * ThinkingLevel.MINIMAL) with split-timeout automatic failover to `gemini-4-hydrogen`
 * (ThinkingLevel.LOW) on transient availability failures only.
 */
class GeminiApiSummarizer(
    private val appContext: Context? = null,
) : ArticleSummarizer {

    private val sharedSystemInstruction by lazy {
        content {
            text(SYSTEM_INSTRUCTION_TEXT)
        }
    }

    private fun createModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                maxOutputTokens = 256
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = sharedSystemInstruction,
        )

    private val primaryModel by lazy {
        createModel(modelName = PRIMARY_MODEL_NAME, level = ThinkingLevel.MINIMAL)
    }

    private val fallbackModel by lazy {
        // gemini-4-hydrogen defaults to HIGH and rejects MINIMAL with HTTP 400.
        createModel(modelName = FALLBACK_MODEL_NAME, level = ThinkingLevel.LOW)
    }

    override fun summarize(articleTitle: String, articleText: String): Flow<SummaryState> = flow {
        val prompt = buildSummaryPrompt(articleTitle, articleText)
        if (prompt == null) {
            emit(SummaryState.EmptyContent)
            return@flow
        }

        emit(SummaryState.Summarizing)

        if (appContext != null && ensureFirebaseAppInitialized(appContext) == null) {
            emit(
                SummaryState.Error(
                    "Firebase isn't configured in this build. Please reinstall the latest build " +
                        "that includes google-services.json.",
                ),
            )
            return@flow
        }

        try {
            val finalSummary = try {
                streamWithTimeout(primaryModel, prompt, PRIMARY_TIMEOUT_MS) { partial ->
                    emit(SummaryState.Streaming(listOf(partial)))
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
                emit(SummaryState.Summarizing)
                streamWithTimeout(fallbackModel, prompt, FALLBACK_TIMEOUT_MS) { partial ->
                    emit(SummaryState.Streaming(listOf(partial)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e)) {
                    throw e
                }
                Log.w(TAG, "Primary model hit transient error; falling back", e)
                emit(SummaryState.Summarizing)
                streamWithTimeout(fallbackModel, prompt, FALLBACK_TIMEOUT_MS) { partial ->
                    emit(SummaryState.Streaming(listOf(partial)))
                }
            }

            if (finalSummary.isNotBlank()) {
                emit(SummaryState.Ready(listOf(finalSummary)))
            } else {
                emit(SummaryState.Error("Gemini returned an empty summary."))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Summary generation timed out after fallback attempt", e)
            emit(SummaryState.Error("Summary timed out. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini summary generation failed", e)
            emit(SummaryState.Error(e.localizedMessage ?: "Couldn't generate summary."))
        }
    }

    private suspend fun streamWithTimeout(
        model: GenerativeModel,
        prompt: String,
        timeoutMs: Long,
        onPartial: suspend (String) -> Unit,
    ): String = withTimeout(timeoutMs) {
        val accumulated = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                accumulated.append(delta)
                val clean = cleanSummaryOutput(accumulated.toString())
                if (clean.isNotEmpty()) {
                    onPartial(clean)
                }
            }
        }
        cleanSummaryOutput(accumulated.toString())
    }
}

internal fun buildSummaryPrompt(articleTitle: String, articleText: String): String? {
    val cleanTitle = articleTitle.trim()
    val cleanBody = articleText
        .replace(Regex("\\s+"), " ")
        .trim()
    val combinedLength = cleanTitle.length + cleanBody.length
    if (cleanBody.length < MIN_INPUT_CHARS && combinedLength < MIN_INPUT_CHARS) {
        return null
    }
    val truncatedBody = if (cleanBody.length > MAX_ARTICLE_CHARS) {
        val slice = cleanBody.take(MAX_ARTICLE_CHARS)
        val lastBoundary = slice.lastIndexOf(' ')
        if (lastBoundary > MAX_ARTICLE_CHARS / 2) slice.substring(0, lastBoundary).trimEnd() else slice
    } else {
        cleanBody
    }
    return buildString {
        if (cleanTitle.isNotEmpty()) {
            append("Title: ")
            append(cleanTitle)
            append("\n\n")
        }
        append("Article:\n")
        append(truncatedBody)
    }
}

internal fun cleanSummaryOutput(raw: String): String {
    return raw
        .replace(Regex("\\s+"), " ")
        .trim()
        .replace(Regex("^(?:summary\\s*:\\s*)+", RegexOption.IGNORE_CASE), "")
        .trim()
}

internal fun isTransientAiFailure(e: Exception): Boolean {
    if (e is RequestTimeoutException || e is QuotaExceededException) {
        return true
    }
    if (e is ServerException) {
        return isTransientServerErrorMessage(e.message)
    }
    return false
}

internal fun isTransientServerErrorMessage(rawMessage: String?): Boolean {
    val message = rawMessage.orEmpty().lowercase()
    if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
        return false
    }
    return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
        TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
}
