package com.example.ai

import android.content.Context
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface SummaryState {
    data object Idle : SummaryState
    data object Checking : SummaryState
    data class Downloading(val progressPercent: Int?) : SummaryState
    data object Summarizing : SummaryState
    data class Ready(val bullets: List<String>) : SummaryState
    data object Unavailable : SummaryState
    data object EmptyContent : SummaryState
    data class Error(val message: String) : SummaryState
}

/**
 * Runs on-device article summarization powered by Gemini Nano through ML Kit GenAI Summarization
 * and Android AICore. No article content leaves the device.
 */
class GeminiNanoSummarizer(private val context: Context) {

    fun summarize(articleTitle: String, articleText: String): Flow<SummaryState> = channelFlow {
        val cleanText = buildInputText(articleTitle, articleText)
        if (cleanText.length < MIN_INPUT_CHARS) {
            send(SummaryState.EmptyContent)
            return@channelFlow
        }

        send(SummaryState.Checking)

        val options = SummarizerOptions.builder(context.applicationContext)
            .setInputType(SummarizerOptions.InputType.ARTICLE)
            .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
            .setLanguage(SummarizerOptions.Language.ENGLISH)
            .setLongInputAutoTruncationEnabled(true)
            .build()

        var summarizer: Summarizer? = null
        try {
            summarizer = Summarization.getClient(options)
            val status = summarizer.checkFeatureStatus().await()

            when (status) {
                FeatureStatus.UNAVAILABLE -> {
                    send(SummaryState.Unavailable)
                    return@channelFlow
                }

                FeatureStatus.DOWNLOADABLE -> {
                    send(SummaryState.Downloading(progressPercent = 0))
                    downloadModel(summarizer) { percent ->
                        trySend(SummaryState.Downloading(progressPercent = percent))
                    }
                }

                FeatureStatus.DOWNLOADING -> {
                    send(SummaryState.Downloading(progressPercent = null))
                    downloadModel(summarizer) { percent ->
                        trySend(SummaryState.Downloading(progressPercent = percent))
                    }
                }

                FeatureStatus.AVAILABLE -> Unit
                else -> {
                    send(SummaryState.Unavailable)
                    return@channelFlow
                }
            }

            send(SummaryState.Summarizing)
            val request = SummarizationRequest.builder(cleanText).build()
            val result = summarizer.runInference(request).await()
            val bullets = parseBullets(result.summary)
            if (bullets.isEmpty()) {
                send(SummaryState.Error("Empty summary returned."))
            } else {
                send(SummaryState.Ready(bullets))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            if (e.errorCode == GenAiException.ErrorCode.BUSY) {
                send(SummaryState.Error("Gemini Nano is busy. Try again in a moment."))
            } else {
                send(SummaryState.Unavailable)
            }
        } catch (e: Throwable) {
            val message = e.message.orEmpty()
            if (message.contains("AICore", ignoreCase = true) ||
                message.contains("unavailable", ignoreCase = true) ||
                message.contains("not supported", ignoreCase = true) ||
                e is UnsupportedOperationException ||
                e is NoClassDefFoundError
            ) {
                send(SummaryState.Unavailable)
            } else {
                send(SummaryState.Error(message.ifBlank { "Unable to summarize on this device." }))
            }
        } finally {
            runCatching { summarizer?.close() }
        }
    }

    private suspend fun downloadModel(
        summarizer: Summarizer,
        onProgress: (Int?) -> Unit,
    ) = suspendCancellableCoroutine { continuation ->
        var totalBytes = 0L
        summarizer.downloadFeature(object : DownloadCallback {
            override fun onDownloadStarted(bytesToDownload: Long) {
                totalBytes = bytesToDownload
                onProgress(if (totalBytes > 0L) 0 else null)
            }

            override fun onDownloadProgress(totalBytesDownloaded: Long) {
                val pct = if (totalBytes > 0L) {
                    ((totalBytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                } else {
                    null
                }
                onProgress(pct)
            }

            override fun onDownloadCompleted() {
                if (continuation.isActive) continuation.resume(Unit)
            }

            override fun onDownloadFailed(e: GenAiException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
        })
    }

    private fun buildInputText(title: String, body: String): String {
        val trimmedTitle = title.trim()
        val trimmedBody = body.trim()
        return buildString {
            if (trimmedTitle.isNotEmpty()) {
                append(trimmedTitle)
                append("\n\n")
            }
            append(trimmedBody)
        }
    }

    private fun parseBullets(rawSummary: String): List<String> {
        return rawSummary
            .lineSequence()
            .map { line ->
                line.trim()
                    .removePrefix("•")
                    .removePrefix("-")
                    .removePrefix("*")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .toList()
    }

    companion object {
        private const val MIN_INPUT_CHARS = 80
    }
}
