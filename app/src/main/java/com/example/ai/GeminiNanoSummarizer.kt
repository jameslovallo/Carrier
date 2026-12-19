package com.example.ai

import android.content.Context
import android.os.Build
import com.google.ai.edge.aicore.DownloadCallback as EdgeDownloadCallback
import com.google.ai.edge.aicore.DownloadConfig as EdgeDownloadConfig
import com.google.ai.edge.aicore.GenerativeAIException as EdgeGenAiException
import com.google.ai.edge.aicore.GenerativeModel as EdgeGenerativeModel
import com.google.ai.edge.aicore.generationConfig as edgeGenerationConfig
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel as PromptGenerativeModel
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.generationConfig as promptGenerationConfig
import com.google.mlkit.genai.prompt.modelConfig as promptModelConfig
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface SummaryState {
    data object Idle : SummaryState
    data object Checking : SummaryState
    data class Downloading(val progressPercent: Int?) : SummaryState
    data object Summarizing : SummaryState
    data class Ready(val bullets: List<String>) : SummaryState
    data class Unavailable(val detail: String? = null) : SummaryState
    data object EmptyContent : SummaryState
    data class Error(val message: String) : SummaryState
}

/**
 * Runs strictly on-device article summarization powered by Gemini Nano via Android AICore.
 *
 * Uses a multi-tier fallback chain so Pixel 8 / 8a (including devices with Preview models such as
 * Gemini Nano 4 Fast/Full installed in AICore Developer Preview) can run on-device Gemini Nano:
 * 1. ML Kit GenAI Summarization API (`com.google.mlkit:genai-summarization`)
 * 2. ML Kit GenAI Prompt API (`com.google.mlkit:genai-prompt`) — STABLE, then PREVIEW FAST, then PREVIEW FULL
 * 3. Google AI Edge AICore SDK (`com.google.ai.edge.aicore:aicore`, API 31+)
 */
class GeminiNanoSummarizer(private val context: Context) {

    fun summarize(articleTitle: String, articleText: String): Flow<SummaryState> = channelFlow {
        val cleanText = buildInputText(articleTitle, articleText)
        if (cleanText.length < MIN_INPUT_CHARS) {
            send(SummaryState.EmptyContent)
            return@channelFlow
        }

        send(SummaryState.Checking)
        val diagnostics = mutableListOf<String>()

        // Tier 1: Turnkey ML Kit GenAI Summarization API (Pixel 9+, S25+, etc.)
        val summarizerOutcome = tryMlKitSummarizer(cleanText) { state ->
            trySend(state)
        }
        when (summarizerOutcome) {
            is TierOutcome.Success -> {
                send(SummaryState.Ready(summarizerOutcome.bullets))
                return@channelFlow
            }
            is TierOutcome.Busy -> {
                send(SummaryState.Error("Gemini Nano is busy. Try again in a moment."))
                return@channelFlow
            }
            is TierOutcome.Fallback -> diagnostics += "Summarizer: ${summarizerOutcome.reason}"
        }

        // Tier 2: ML Kit GenAI Prompt API (broader Gemini Nano support)
        val promptOutcome = tryMlKitPromptApi(cleanText) { state ->
            trySend(state)
        }
        when (promptOutcome) {
            is TierOutcome.Success -> {
                send(SummaryState.Ready(promptOutcome.bullets))
                return@channelFlow
            }
            is TierOutcome.Busy -> {
                send(SummaryState.Error("Gemini Nano is busy. Try again in a moment."))
                return@channelFlow
            }
            is TierOutcome.Fallback -> diagnostics += "Prompt: ${promptOutcome.reason}"
        }

        // Tier 3: Direct Google AI Edge AICore SDK (Pixel 8 / 8 Pro / 8a on Android 12+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val edgeOutcome = tryAiEdgeAicore(cleanText) { state ->
                trySend(state)
            }
            when (edgeOutcome) {
                is TierOutcome.Success -> {
                    send(SummaryState.Ready(edgeOutcome.bullets))
                    return@channelFlow
                }
                is TierOutcome.Busy -> {
                    send(SummaryState.Error("Gemini Nano is busy. Try again in a moment."))
                    return@channelFlow
                }
                is TierOutcome.Fallback -> diagnostics += "AICore: ${edgeOutcome.reason}"
            }
        }

        send(SummaryState.Unavailable(detail = diagnostics.joinToString("; ").ifBlank { null }))
    }

    private sealed interface TierOutcome {
        data class Success(val bullets: List<String>) : TierOutcome
        data object Busy : TierOutcome
        data class Fallback(val reason: String) : TierOutcome
    }

    private suspend fun tryMlKitSummarizer(
        cleanText: String,
        emitState: (SummaryState) -> Unit,
    ): TierOutcome {
        val options = SummarizerOptions.builder(context.applicationContext)
            .setInputType(SummarizerOptions.InputType.ARTICLE)
            .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
            .setLanguage(SummarizerOptions.Language.ENGLISH)
            .setLongInputAutoTruncationEnabled(true)
            .build()

        var summarizer: Summarizer? = null
        return try {
            summarizer = Summarization.getClient(options)
            val status = summarizer.checkFeatureStatus().await()

            when (status) {
                FeatureStatus.UNAVAILABLE -> return TierOutcome.Fallback("UNAVAILABLE")
                FeatureStatus.DOWNLOADABLE -> {
                    emitState(SummaryState.Downloading(progressPercent = 0))
                    downloadSummarizerModel(summarizer) { pct ->
                        emitState(SummaryState.Downloading(progressPercent = pct))
                    }
                }
                FeatureStatus.DOWNLOADING -> {
                    emitState(SummaryState.Downloading(progressPercent = null))
                    downloadSummarizerModel(summarizer) { pct ->
                        emitState(SummaryState.Downloading(progressPercent = pct))
                    }
                }
                FeatureStatus.AVAILABLE -> Unit
                else -> return TierOutcome.Fallback("status=$status")
            }

            emitState(SummaryState.Summarizing)
            val request = SummarizationRequest.builder(cleanText).build()
            val result = summarizer.runInference(request).await()
            val bullets = parseBullets(result.summary)
            if (bullets.isEmpty()) {
                TierOutcome.Fallback("empty result")
            } else {
                TierOutcome.Success(bullets)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            if (e.errorCode == GenAiException.ErrorCode.BUSY) {
                TierOutcome.Busy
            } else {
                val detail = e.message?.take(120)?.takeIf { it.isNotBlank() }
                TierOutcome.Fallback(if (detail != null) "code=${e.errorCode} $detail" else "code=${e.errorCode}")
            }
        } catch (e: Throwable) {
            TierOutcome.Fallback(e.javaClass.simpleName)
        } finally {
            runCatching { summarizer?.close() }
        }
    }

    private data class PromptCandidate(
        val label: String,
        val createClient: () -> PromptGenerativeModel,
    )

    private suspend fun tryMlKitPromptApi(
        cleanText: String,
        emitState: (SummaryState) -> Unit,
    ): TierOutcome {
        val candidates = listOf(
            PromptCandidate("stable") { Generation.getClient() },
            PromptCandidate("preview-fast") {
                Generation.getClient(
                    promptGenerationConfig {
                        modelConfig = promptModelConfig {
                            releaseStage = ModelReleaseStage.PREVIEW
                            preference = ModelPreference.FAST
                        }
                    }
                )
            },
            PromptCandidate("preview-full") {
                Generation.getClient(
                    promptGenerationConfig {
                        modelConfig = promptModelConfig {
                            releaseStage = ModelReleaseStage.PREVIEW
                            preference = ModelPreference.FULL
                        }
                    }
                )
            },
        )

        val reasons = mutableListOf<String>()
        val availableCandidates = mutableListOf<PromptCandidate>()
        val downloadableCandidates = mutableListOf<Pair<PromptCandidate, Int>>()

        // Pass 1: inspect statuses first so an already-installed Preview model is used immediately
        // instead of triggering an unnecessary download for another tier.
        for (candidate in candidates) {
            var probe: PromptGenerativeModel? = null
            try {
                probe = candidate.createClient()
                when (val status = probe.checkStatus()) {
                    FeatureStatus.AVAILABLE -> availableCandidates += candidate
                    FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                        downloadableCandidates += candidate to status
                    }
                    FeatureStatus.UNAVAILABLE -> reasons += "${candidate.label}=UNAVAILABLE"
                    else -> reasons += "${candidate.label}=status:$status"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GenAiException) {
                val detail = e.message?.take(80)?.takeIf { it.isNotBlank() }
                reasons += "${candidate.label}=code:${e.errorCode}${if (detail != null) " $detail" else ""}"
            } catch (e: Throwable) {
                reasons += "${candidate.label}=${e.javaClass.simpleName}"
            } finally {
                runCatching { probe?.close() }
            }
        }

        // Pass 2: run inference on available candidates first, then downloadable ones if none available.
        for (candidate in availableCandidates) {
            when (val outcome = runPromptCandidate(candidate, needsDownload = false, initialStatus = FeatureStatus.AVAILABLE, cleanText = cleanText, emitState = emitState)) {
                is TierOutcome.Success, TierOutcome.Busy -> return outcome
                is TierOutcome.Fallback -> reasons += "${candidate.label}=${outcome.reason}"
            }
        }
        for ((candidate, status) in downloadableCandidates) {
            when (val outcome = runPromptCandidate(candidate, needsDownload = true, initialStatus = status, cleanText = cleanText, emitState = emitState)) {
                is TierOutcome.Success, TierOutcome.Busy -> return outcome
                is TierOutcome.Fallback -> reasons += "${candidate.label}=${outcome.reason}"
            }
        }

        return TierOutcome.Fallback(reasons.joinToString(", ").ifBlank { "UNAVAILABLE" })
    }

    private suspend fun runPromptCandidate(
        candidate: PromptCandidate,
        needsDownload: Boolean,
        initialStatus: Int,
        cleanText: String,
        emitState: (SummaryState) -> Unit,
    ): TierOutcome {
        var model: PromptGenerativeModel? = null
        return try {
            model = candidate.createClient()
            if (needsDownload) {
                emitState(
                    SummaryState.Downloading(
                        progressPercent = if (initialStatus == FeatureStatus.DOWNLOADABLE) 0 else null
                    )
                )
                var totalBytes = 0L
                model.download().collect { downloadStatus ->
                    when (downloadStatus) {
                        is DownloadStatus.DownloadStarted -> {
                            totalBytes = downloadStatus.bytesToDownload
                            emitState(SummaryState.Downloading(if (totalBytes > 0L) 0 else null))
                        }
                        is DownloadStatus.DownloadProgress -> {
                            val pct = if (totalBytes > 0L) {
                                ((downloadStatus.totalBytesDownloaded * 100L) / totalBytes)
                                    .toInt()
                                    .coerceIn(0, 100)
                            } else null
                            emitState(SummaryState.Downloading(pct))
                        }
                        DownloadStatus.DownloadCompleted -> Unit
                        is DownloadStatus.DownloadFailed -> throw downloadStatus.e
                    }
                }
            }

            emitState(SummaryState.Summarizing)
            val maxChars = runCatching {
                val tokenLimit = model.getTokenLimit()
                if (tokenLimit > 256) ((tokenLimit - 256) * 3).coerceIn(1_500, MAX_PROMPT_CHARS) else MAX_PROMPT_CHARS
            }.getOrDefault(MAX_PROMPT_CHARS)

            val prompt = buildSummaryPrompt(cleanText, maxChars)
            val response = model.generateContent(prompt)
            val raw = response.candidates.firstOrNull()?.text.orEmpty()
            val bullets = parseBullets(raw)
            if (bullets.isEmpty()) {
                TierOutcome.Fallback("empty result")
            } else {
                TierOutcome.Success(bullets)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            if (e.errorCode == GenAiException.ErrorCode.BUSY) {
                TierOutcome.Busy
            } else {
                val detail = e.message?.take(120)?.takeIf { it.isNotBlank() }
                TierOutcome.Fallback(if (detail != null) "code=${e.errorCode} $detail" else "code=${e.errorCode}")
            }
        } catch (e: Throwable) {
            TierOutcome.Fallback("${e.javaClass.simpleName}: ${e.message?.take(100).orEmpty()}".trim())
        } finally {
            runCatching { model?.close() }
        }
    }

    private suspend fun tryAiEdgeAicore(
        cleanText: String,
        emitState: (SummaryState) -> Unit,
    ): TierOutcome = withContext(Dispatchers.IO) {
        var model: EdgeGenerativeModel? = null
        try {
            var totalBytes = 0L
            val downloadConfig = EdgeDownloadConfig(object : EdgeDownloadCallback {
                override fun onDownloadStarted(bytesToDownload: Long) {
                    totalBytes = bytesToDownload
                    emitState(SummaryState.Downloading(if (totalBytes > 0L) 0 else null))
                }

                override fun onDownloadProgress(totalBytesDownloaded: Long) {
                    val pct = if (totalBytes > 0L) {
                        ((totalBytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                    } else null
                    emitState(SummaryState.Downloading(pct))
                }

                override fun onDownloadCompleted() = Unit

                override fun onDownloadFailed(failureStatus: String, e: EdgeGenAiException) = Unit
            })

            val config = edgeGenerationConfig {
                context = this@GeminiNanoSummarizer.context.applicationContext
                temperature = 0.2f
                topK = 16
                maxOutputTokens = 256
            }

            model = EdgeGenerativeModel(
                generationConfig = config,
                downloadConfig = downloadConfig,
            )

            model.prepareInferenceEngine()
            emitState(SummaryState.Summarizing)

            val prompt = buildSummaryPrompt(cleanText, MAX_EDGE_CHARS)
            val response = model.generateContent(prompt)
            val bullets = parseBullets(response.text.orEmpty())
            if (bullets.isEmpty()) {
                TierOutcome.Fallback("empty result")
            } else {
                TierOutcome.Success(bullets)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: EdgeGenAiException) {
            val msg = e.message.orEmpty()
            if (msg.contains("busy", ignoreCase = true)) {
                TierOutcome.Busy
            } else {
                TierOutcome.Fallback("errorCode=${e.errorCode} ${msg.take(180)}".trim())
            }
        } catch (e: Throwable) {
            TierOutcome.Fallback(e.javaClass.simpleName)
        } finally {
            runCatching { model?.close() }
        }
    }

    private suspend fun downloadSummarizerModel(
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

    private fun buildSummaryPrompt(cleanText: String, maxChars: Int): String {
        val truncated = if (cleanText.length > maxChars) {
            cleanText.substring(0, maxChars).substringBeforeLast(' ')
        } else {
            cleanText
        }
        return "Summarize the following news article in exactly 3 concise bullet points. " +
            "Return only the 3 bullet points starting with '- '.\n\n$truncated"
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
                    .replace(Regex("""^\d+[.)]\s*"""), "")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .take(5)
            .toList()
    }

    companion object {
        private const val MIN_INPUT_CHARS = 80
        private const val MAX_PROMPT_CHARS = 10_000
        private const val MAX_EDGE_CHARS = 9_000
    }
}
