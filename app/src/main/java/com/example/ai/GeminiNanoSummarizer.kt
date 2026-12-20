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
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface SummaryState {
    data object Idle : SummaryState
    data object Checking : SummaryState
    data class Downloading(val progressPercent: Int?) : SummaryState
    data object Summarizing : SummaryState
    data class Streaming(val bullets: List<String>) : SummaryState
    data class Ready(
        val bullets: List<String>,
        val isExtractiveFallback: Boolean = false,
    ) : SummaryState
    data class Unavailable(val detail: String? = null) : SummaryState
    data object EmptyContent : SummaryState
    data class Error(val message: String) : SummaryState
}

/**
 * Runs strictly on-device article summarization powered by Gemini Nano via Android AICore.
 *
 * Optimizations for fast latency (especially on CPU-backed Pixel 8 Preview models):
 * - Pre-condenses long articles via `ExtractiveSummarizer` to ~1,800 chars before prefill.
 * - Uses greedy decoding (`temperature = 0f`, `topK = 1`), disables thinking tokens, and caps
 *   output at 96 tokens for two crisp sentences.
 * - Caches the winning backend key in SharedPreferences and keeps both Prompt API and Edge AICore
 *   models warm in memory with live `generateContentStream()` output.
 */
class GeminiNanoSummarizer(private val context: Context) {

    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val inferenceMutex = Mutex()

    @Volatile
    private var cachedPromptLabel: String? = null

    @Volatile
    private var cachedPromptModel: PromptGenerativeModel? = null

    @Volatile
    private var cachedPromptMaxChars: Int = MAX_PROMPT_CHARS

    @Volatile
    private var cachedEdgeModel: EdgeGenerativeModel? = null

    private val promptCandidates: List<PromptCandidate> by lazy {
        listOf(
            PromptCandidate(BACKEND_PROMPT_STABLE) { Generation.getClient() },
            PromptCandidate(BACKEND_PROMPT_PREVIEW_FAST) {
                Generation.getClient(
                    promptGenerationConfig {
                        modelConfig = promptModelConfig {
                            releaseStage = ModelReleaseStage.PREVIEW
                            preference = ModelPreference.FAST
                        }
                    }
                )
            },
            PromptCandidate(BACKEND_PROMPT_PREVIEW_FULL) {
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
    }

    /**
     * Best-effort non-blocking model warmup called when an article opens so AICore is already
     * loaded before the user taps Summarize. Never triggers model downloads.
     */
    suspend fun prewarm() = withContext(Dispatchers.IO) {
        if (!inferenceMutex.tryLock()) return@withContext
        try {
            val activeModel = cachedPromptModel
            if (activeModel != null) {
                runCatching { activeModel.warmup() }
                return@withContext
            }

            val savedBackend = prefs.getString(KEY_PREFERRED_BACKEND, null)
            if (savedBackend == BACKEND_AICORE_EDGE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                warmEdgeModel()
                return@withContext
            }
            val orderedCandidates = if (savedBackend != null) {
                val match = promptCandidates.firstOrNull { it.label == savedBackend }
                if (match != null) listOf(match) else return@withContext
            } else {
                promptCandidates
            }

            for (candidate in orderedCandidates) {
                var probe: PromptGenerativeModel? = null
                try {
                    probe = candidate.createClient()
                    if (probe.checkStatus() == FeatureStatus.AVAILABLE) {
                        val maxChars = resolvePromptMaxChars(probe)
                        cachedPromptLabel = candidate.label
                        cachedPromptModel = probe
                        cachedPromptMaxChars = maxChars
                        prefs.edit().putString(KEY_PREFERRED_BACKEND, candidate.label).apply()
                        runCatching { probe.warmup() }
                        probe = null
                        return@withContext
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort warmup only.
                } finally {
                    runCatching { probe?.close() }
                }
            }
        } finally {
            inferenceMutex.unlock()
        }
    }

    fun summarize(articleTitle: String, articleText: String): Flow<SummaryState> = channelFlow {
        val cleanText = buildInputText(articleTitle, articleText)
        if (cleanText.length < MIN_INPUT_CHARS) {
            send(SummaryState.EmptyContent)
            return@channelFlow
        }
        val condensedBody = ExtractiveSummarizer.condenseForPrompt(
            articleTitle = articleTitle,
            articleText = articleText,
            maxSentences = CONDENSED_MAX_SENTENCES,
            maxChars = MAX_PROMPT_CHARS,
        )
        val condensedInput = buildInputText(articleTitle, condensedBody)

        send(SummaryState.Checking)
        val diagnostics = mutableListOf<String>()

        inferenceMutex.withLock {
            val savedBackend = cachedPromptLabel ?: prefs.getString(KEY_PREFERRED_BACKEND, null)

            // Fast path: run immediately on the warm or previously working backend.
            if (savedBackend != null) {
                val fastOutcome = when (savedBackend) {
                    BACKEND_MLKIT_SUMMARIZER -> tryMlKitSummarizer(condensedInput) { trySend(it) }
                    BACKEND_AICORE_EDGE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        tryAiEdgeAicore(condensedInput) { trySend(it) }
                    } else {
                        TierOutcome.Fallback("API < 31")
                    }
                    else -> tryFastPathPrompt(savedBackend, condensedInput) { trySend(it) }
                }
                when (fastOutcome) {
                    is TierOutcome.Success -> {
                        send(SummaryState.Ready(fastOutcome.bullets))
                        return@channelFlow
                    }
                    is TierOutcome.Busy -> {
                        send(SummaryState.Error("Gemini Nano is busy. Try again in a moment."))
                        return@channelFlow
                    }
                    is TierOutcome.Fallback -> {
                        invalidateCachedBackend()
                        diagnostics += "Cached($savedBackend): ${fastOutcome.reason}"
                    }
                }
            }

            // Tier 1: Turnkey ML Kit GenAI Summarization API (Pixel 9+, S25+, etc.)
            if (savedBackend != BACKEND_MLKIT_SUMMARIZER) {
                val summarizerOutcome = tryMlKitSummarizer(condensedInput) { trySend(it) }
                when (summarizerOutcome) {
                    is TierOutcome.Success -> {
                        prefs.edit().putString(KEY_PREFERRED_BACKEND, BACKEND_MLKIT_SUMMARIZER).apply()
                        send(SummaryState.Ready(summarizerOutcome.bullets))
                        return@channelFlow
                    }
                    is TierOutcome.Busy -> {
                        send(SummaryState.Error("Gemini Nano is busy. Try again in a moment."))
                        return@channelFlow
                    }
                    is TierOutcome.Fallback -> diagnostics += "Summarizer: ${summarizerOutcome.reason}"
                }
            }

            // Tier 2: ML Kit GenAI Prompt API (STABLE, then PREVIEW FAST, then PREVIEW FULL)
            val promptOutcome = tryMlKitPromptApi(condensedInput) { trySend(it) }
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && savedBackend != BACKEND_AICORE_EDGE) {
                val edgeOutcome = tryAiEdgeAicore(condensedInput) { trySend(it) }
                when (edgeOutcome) {
                    is TierOutcome.Success -> {
                        prefs.edit().putString(KEY_PREFERRED_BACKEND, BACKEND_AICORE_EDGE).apply()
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
        }

        send(SummaryState.Unavailable(detail = diagnostics.joinToString("; ").ifBlank { null }))
    }

    private fun invalidateCachedBackend() {
        val oldPrompt = cachedPromptModel
        cachedPromptModel = null
        cachedPromptLabel = null
        cachedPromptMaxChars = MAX_PROMPT_CHARS
        runCatching { oldPrompt?.close() }
        val oldEdge = cachedEdgeModel
        cachedEdgeModel = null
        runCatching { oldEdge?.close() }
        prefs.edit().remove(KEY_PREFERRED_BACKEND).apply()
    }

    private suspend fun tryFastPathPrompt(
        label: String,
        cleanText: String,
        emitState: (SummaryState) -> Unit,
    ): TierOutcome {
        val candidate = promptCandidates.firstOrNull { it.label == label }
            ?: return TierOutcome.Fallback("unknown candidate")

        val warmModel = cachedPromptModel
        if (warmModel != null && cachedPromptLabel == label) {
            return runStreamingInference(
                model = warmModel,
                maxChars = cachedPromptMaxChars,
                cleanText = cleanText,
                emitState = emitState,
            )
        }

        var model: PromptGenerativeModel? = null
        return try {
            model = candidate.createClient()
            val status = model.checkStatus()
            if (status != FeatureStatus.AVAILABLE) {
                return TierOutcome.Fallback("status=$status")
            }
            val maxChars = resolvePromptMaxChars(model)
            val outcome = runStreamingInference(model, maxChars, cleanText, emitState)
            if (outcome is TierOutcome.Success) {
                cachedPromptLabel = candidate.label
                cachedPromptModel = model
                cachedPromptMaxChars = maxChars
                model = null
            }
            outcome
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
            runCatching { model?.close() }
        }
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
            .setOutputType(SummarizerOptions.OutputType.TWO_BULLETS)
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
            val truncated = truncateForPrompt(cleanText, MAX_PROMPT_CHARS)
            val request = SummarizationRequest.builder(truncated).build()
            val result = summarizer.runInference(request).await()
            val bullets = parseSentences(result.summary)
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
        val reasons = mutableListOf<String>()
        val availableCandidates = mutableListOf<PromptCandidate>()
        val downloadableCandidates = mutableListOf<Pair<PromptCandidate, Int>>()

        // Pass 1: inspect statuses first so an already-installed Preview FAST model is used
        // immediately instead of triggering an unnecessary download for another tier.
        for (candidate in promptCandidates) {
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
            when (
                val outcome = runPromptCandidate(
                    candidate = candidate,
                    needsDownload = false,
                    initialStatus = FeatureStatus.AVAILABLE,
                    cleanText = cleanText,
                    emitState = emitState,
                )
            ) {
                is TierOutcome.Success, TierOutcome.Busy -> return outcome
                is TierOutcome.Fallback -> reasons += "${candidate.label}=${outcome.reason}"
            }
        }
        for ((candidate, status) in downloadableCandidates) {
            when (
                val outcome = runPromptCandidate(
                    candidate = candidate,
                    needsDownload = true,
                    initialStatus = status,
                    cleanText = cleanText,
                    emitState = emitState,
                )
            ) {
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

            val maxChars = resolvePromptMaxChars(model)
            val outcome = runStreamingInference(model, maxChars, cleanText, emitState)
            if (outcome is TierOutcome.Success) {
                cachedPromptLabel = candidate.label
                cachedPromptModel = model
                cachedPromptMaxChars = maxChars
                prefs.edit().putString(KEY_PREFERRED_BACKEND, candidate.label).apply()
                model = null
            }
            outcome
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

    private suspend fun runStreamingInference(
        model: PromptGenerativeModel,
        maxChars: Int,
        cleanText: String,
        emitState: (SummaryState) -> Unit,
    ): TierOutcome {
        emitState(SummaryState.Summarizing)
        val prompt = buildSummaryPrompt(cleanText, maxChars)
        val request = generateContentRequest(TextPart(prompt)) {
            temperature = 0f
            topK = 1
            maxOutputTokens = MAX_OUTPUT_TOKENS
            enableThinking = false
        }

        val accumulated = StringBuilder()
        var streamProducedText = false
        try {
            model.generateContentStream(request).collect { response ->
                val chunk = response.candidates.firstOrNull()?.text.orEmpty()
                if (chunk.isEmpty()) return@collect
                streamProducedText = true
                // Guard against both delta-style and cumulative streaming implementations.
                val current = accumulated.toString()
                if (current.length >= 8 && chunk.startsWith(current)) {
                    accumulated.setLength(0)
                    accumulated.append(chunk)
                } else {
                    accumulated.append(chunk)
                }
                val partialSentences = parseSentences(accumulated.toString())
                if (partialSentences.isNotEmpty()) {
                    emitState(SummaryState.Streaming(partialSentences))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            if (e.errorCode == GenAiException.ErrorCode.BUSY) return TierOutcome.Busy
            if (!streamProducedText) {
                val fallbackResponse = model.generateContent(request)
                accumulated.setLength(0)
                accumulated.append(fallbackResponse.candidates.firstOrNull()?.text.orEmpty())
            }
        } catch (_: Throwable) {
            if (!streamProducedText) {
                val fallbackResponse = model.generateContent(request)
                accumulated.setLength(0)
                accumulated.append(fallbackResponse.candidates.firstOrNull()?.text.orEmpty())
            }
        }

        val sentences = parseSentences(accumulated.toString())
        return if (sentences.isEmpty()) {
            TierOutcome.Fallback("empty result")
        } else {
            TierOutcome.Success(sentences)
        }
    }

    private suspend fun resolvePromptMaxChars(model: PromptGenerativeModel): Int {
        return runCatching {
            val tokenLimit = model.getTokenLimit()
            if (tokenLimit > 256) {
                ((tokenLimit - 256) * 3).coerceIn(1_500, MAX_PROMPT_CHARS)
            } else {
                MAX_PROMPT_CHARS
            }
        }.getOrDefault(MAX_PROMPT_CHARS)
    }

    private suspend fun warmEdgeModel() {
        if (cachedEdgeModel != null) {
            runCatching { cachedEdgeModel?.prepareInferenceEngine() }
            return
        }
        var model: EdgeGenerativeModel? = null
        try {
            val config = edgeGenerationConfig {
                context = this@GeminiNanoSummarizer.context.applicationContext
                temperature = 0f
                topK = 1
                maxOutputTokens = MAX_OUTPUT_TOKENS
            }
            model = EdgeGenerativeModel(generationConfig = config)
            model.prepareInferenceEngine()
            cachedEdgeModel = model
            model = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Best-effort warmup only.
        } finally {
            runCatching { model?.close() }
        }
    }

    private suspend fun tryAiEdgeAicore(
        cleanText: String,
        emitState: (SummaryState) -> Unit,
    ): TierOutcome = withContext(Dispatchers.IO) {
        var ownsModel = false
        var model: EdgeGenerativeModel? = cachedEdgeModel
        try {
            if (model == null) {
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
                    temperature = 0f
                    topK = 1
                    maxOutputTokens = MAX_OUTPUT_TOKENS
                }

                model = EdgeGenerativeModel(
                    generationConfig = config,
                    downloadConfig = downloadConfig,
                )
                ownsModel = true
                model.prepareInferenceEngine()
            }

            emitState(SummaryState.Summarizing)
            val prompt = buildSummaryPrompt(cleanText, MAX_EDGE_CHARS)
            val accumulated = StringBuilder()
            var streamProducedText = false
            try {
                model.generateContentStream(prompt).collect { response ->
                    val chunk = response.text.orEmpty()
                    if (chunk.isEmpty()) return@collect
                    streamProducedText = true
                    val current = accumulated.toString()
                    if (current.length >= 8 && chunk.startsWith(current)) {
                        accumulated.setLength(0)
                        accumulated.append(chunk)
                    } else {
                        accumulated.append(chunk)
                    }
                    val partialSentences = parseSentences(accumulated.toString())
                    if (partialSentences.isNotEmpty()) {
                        emitState(SummaryState.Streaming(partialSentences))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: EdgeGenAiException) {
                if (e.message.orEmpty().contains("busy", ignoreCase = true)) {
                    return@withContext TierOutcome.Busy
                }
                if (!streamProducedText) {
                    val response = model.generateContent(prompt)
                    accumulated.setLength(0)
                    accumulated.append(response.text.orEmpty())
                }
            } catch (_: Throwable) {
                if (!streamProducedText) {
                    val response = model.generateContent(prompt)
                    accumulated.setLength(0)
                    accumulated.append(response.text.orEmpty())
                }
            }

            val sentences = parseSentences(accumulated.toString())
            if (sentences.isEmpty()) {
                if (!ownsModel) {
                    cachedEdgeModel = null
                    runCatching { model.close() }
                }
                TierOutcome.Fallback("empty result")
            } else {
                // Keep the warm model alive for fast subsequent summaries.
                cachedEdgeModel = model
                ownsModel = false
                TierOutcome.Success(sentences)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: EdgeGenAiException) {
            if (!ownsModel) {
                cachedEdgeModel = null
                runCatching { model?.close() }
            }
            val msg = e.message.orEmpty()
            if (msg.contains("busy", ignoreCase = true)) {
                TierOutcome.Busy
            } else {
                TierOutcome.Fallback("errorCode=${e.errorCode} ${msg.take(180)}".trim())
            }
        } catch (e: Throwable) {
            if (!ownsModel) {
                cachedEdgeModel = null
                runCatching { model?.close() }
            }
            TierOutcome.Fallback(e.javaClass.simpleName)
        } finally {
            if (ownsModel) {
                runCatching { model?.close() }
            }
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

    private fun truncateForPrompt(cleanText: String, maxChars: Int): String {
        return if (cleanText.length > maxChars) {
            cleanText.substring(0, maxChars).substringBeforeLast(' ')
        } else {
            cleanText
        }
    }

    private fun buildSummaryPrompt(cleanText: String, maxChars: Int): String {
        val truncated = truncateForPrompt(cleanText, maxChars)
        return "Summarize in exactly 2 short, clear sentences. Plain text only, no bullets:\n\n$truncated"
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

    private fun parseSentences(rawSummary: String): List<String> {
        val cleaned = rawSummary
            .lineSequence()
            .map { line ->
                line.trim()
                    .removePrefix("•")
                    .removePrefix("-")
                    .removePrefix("*")
                    .replace(Regex("""^\d+[.)]\s*"""), "")
                    .replace("**", "")
                    .trim()
            }
            .filter { line ->
                line.isNotBlank() &&
                    !line.startsWith("here is a", ignoreCase = true) &&
                    !line.startsWith("here's a", ignoreCase = true) &&
                    !line.equals("summary:", ignoreCase = true)
            }
            .toList()
        if (cleaned.isEmpty()) return emptyList()

        // If the model emitted multiple lines (e.g. TWO_BULLETS), keep up to 2 crisp sentences.
        if (cleaned.size >= 2) {
            return cleaned.take(2).map(::ensureTrailingPeriod)
        }

        // Otherwise split a single paragraph into sentences and take at most 2.
        val iterator = java.text.BreakIterator.getSentenceInstance(java.util.Locale.US)
        val single = cleaned.first()
        iterator.setText(single)
        val sentences = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != java.text.BreakIterator.DONE && sentences.size < 2) {
            val part = single.substring(start, end).trim()
            if (part.isNotEmpty()) {
                sentences += part
            }
            start = end
            end = iterator.next()
        }
        return if (sentences.isNotEmpty()) sentences else listOf(single)
    }

    private fun ensureTrailingPeriod(sentence: String): String {
        val last = sentence.lastOrNull() ?: return sentence
        return if (last == '.' || last == '!' || last == '?' || last == '"' || last == '”') {
            sentence
        } else {
            "$sentence."
        }
    }

    companion object {
        private const val PREFS_NAME = "dayfeed_ai_prefs"
        private const val KEY_PREFERRED_BACKEND = "preferred_backend"

        private const val BACKEND_MLKIT_SUMMARIZER = "mlkit-summarizer"
        private const val BACKEND_PROMPT_STABLE = "stable"
        private const val BACKEND_PROMPT_PREVIEW_FAST = "preview-fast"
        private const val BACKEND_PROMPT_PREVIEW_FULL = "preview-full"
        private const val BACKEND_AICORE_EDGE = "aicore-edge"

        private const val MIN_INPUT_CHARS = 80
        private const val CONDENSED_MAX_SENTENCES = 7
        private const val MAX_PROMPT_CHARS = 1_800
        private const val MAX_EDGE_CHARS = 1_800
        private const val MAX_OUTPUT_TOKENS = 96
    }
}
