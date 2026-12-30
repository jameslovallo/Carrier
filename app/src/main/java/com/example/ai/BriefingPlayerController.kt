package com.example.ai

import android.content.Context
import com.example.data.local.ArticleEntity
import com.example.data.local.ReaderPreferences
import com.example.data.repository.ArticleRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class BriefingScrollRequest(
    val sequence: Long,
    val completedArticleId: String,
    val nextArticleId: String?,
)

data class BriefingUiState(
    val isSheetVisible: Boolean = false,
    val isActive: Boolean = false,
    val isCompleted: Boolean = false,
    val queue: List<ArticleEntity> = emptyList(),
    val currentIndex: Int = 0,
    val isPreparingSummary: Boolean = false,
    val currentSummaryText: String? = null,
    val currentSpeechDocument: SpeechDocument = SpeechDocument.Empty,
    val summaryUsedHeadlineOnly: Boolean = false,
    val summaryError: String? = null,
    val isUserPaused: Boolean = false,
    val selectedVoiceId: String = ReaderVoices.DEFAULT_VOICE_ID,
    val scrollRequest: BriefingScrollRequest? = null,
) {
    val currentArticle: ArticleEntity?
        get() = queue.getOrNull(currentIndex)

    val canSkipPrevious: Boolean
        get() = currentIndex > 0

    val canSkipNext: Boolean
        get() = currentIndex + 1 < queue.size

    val queueCount: Int
        get() = queue.size
}

private sealed interface PreparedSummary {
    data class Ready(val text: String) : PreparedSummary
    data object HeadlineOnly : PreparedSummary
    data class Error(val message: String) : PreparedSummary
}

/**
 * App-scoped controller that reads aloud a continuous audio briefing of article titles and
 * Gemini summaries without opening each article, keeping the MediaSession alive in the background
 * across navigation and emitting scroll requests after each article finishes playing.
 */
class BriefingPlayerController(
    context: Context,
    private val repository: ArticleRepository,
    private val summarizer: ArticleSummarizer,
    private val readerPreferences: ReaderPreferences,
    private val speechController: ArticleSpeechController = ArticleSpeechController(
        context = context.applicationContext,
        initialVoiceId = readerPreferences.cachedVoiceId,
    ),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(
        BriefingUiState(selectedVoiceId = readerPreferences.cachedVoiceId)
    )
    val uiState: StateFlow<BriefingUiState> = _uiState.asStateFlow()

    val speechState: StateFlow<SpeechState> = speechController.state
    val availableSystemVoices: StateFlow<List<ReaderVoice.SystemTts>> =
        speechController.availableSystemVoices
    val previewingVoiceId: StateFlow<String?> = speechController.previewingVoiceId
    val previewError: StateFlow<String?> = speechController.previewError

    private val preparedCache = ConcurrentHashMap<String, PreparedSummary>()
    private var activePrepareJob: Job? = null
    private var prefetchJob: Job? = null
    private var scrollSequence: Long = 0L

    init {
        speechController.keepSessionAliveOnNaturalCompletion = true
        speechController.onNaturalCompletion = {
            handleArticleFinishedNaturally()
        }
        speechController.onSkipNext = {
            skipNext()
        }
        speechController.onSkipPrevious = {
            skipPrevious()
        }
        speechController.onMediaStopRequested = {
            stopAndClose()
        }

        scope.launch {
            readerPreferences.selectedVoiceIdFlow.collect { voiceId ->
                _uiState.update { it.copy(selectedVoiceId = voiceId) }
                speechController.setVoice(voiceId)
            }
        }

        scope.launch {
            speechController.state.collect { state ->
                when (state) {
                    is SpeechState.Paused -> {
                        if (_uiState.value.isActive) {
                            _uiState.update { it.copy(isUserPaused = true) }
                        }
                    }
                    is SpeechState.Playing -> {
                        if (_uiState.value.isActive) {
                            _uiState.update { it.copy(isUserPaused = false) }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    /**
     * Opens the Now Playing screen. If a briefing is already active, restores the overlay
     * without interrupting playback; otherwise starts a new briefing from unread feed articles.
     */
    fun openOrStart(feedArticles: List<ArticleEntity>) {
        val current = _uiState.value
        if (current.isActive && !current.isCompleted && current.queue.isNotEmpty()) {
            _uiState.update { it.copy(isSheetVisible = true) }
            return
        }

        val queue = buildBriefingQueue(feedArticles)
        if (queue.isEmpty()) return

        preparedCache.clear()
        speechController.setVoice(readerPreferences.cachedVoiceId)
        _uiState.update {
            it.copy(
                isSheetVisible = true,
                isActive = true,
                isCompleted = false,
                queue = queue,
                currentIndex = 0,
                isPreparingSummary = true,
                currentSummaryText = null,
                currentSpeechDocument = SpeechDocument.Empty,
                summaryUsedHeadlineOnly = false,
                summaryError = null,
                isUserPaused = false,
            )
        }
        playIndex(0)
    }

    fun dismissSheet() {
        val wasCompleted = _uiState.value.isCompleted
        _uiState.update { state ->
            if (wasCompleted) {
                state.copy(
                    isSheetVisible = false,
                    isActive = false,
                    isCompleted = false,
                    queue = emptyList(),
                    currentIndex = 0,
                    currentSummaryText = null,
                    currentSpeechDocument = SpeechDocument.Empty,
                    summaryError = null,
                )
            } else {
                state.copy(isSheetVisible = false)
            }
        }
    }

    fun stopAndClose() {
        activePrepareJob?.cancel()
        prefetchJob?.cancel()
        speechController.stopAndReset()
        _uiState.update {
            BriefingUiState(
                selectedVoiceId = it.selectedVoiceId,
                scrollRequest = it.scrollRequest,
            )
        }
    }

    fun pause() {
        if (!_uiState.value.isActive) return
        _uiState.update { it.copy(isUserPaused = true) }
        speechController.pause()
    }

    fun togglePlayPause() {
        val state = _uiState.value
        if (!state.isActive) return
        if (state.isCompleted) {
            openOrStart(state.queue)
            return
        }
        if (state.summaryError != null) {
            retryCurrent()
            return
        }
        if (state.isPreparingSummary) {
            val nextPaused = !state.isUserPaused
            _uiState.update { it.copy(isUserPaused = nextPaused) }
            if (!nextPaused && state.currentArticle != null) {
                playIndex(state.currentIndex)
            }
            return
        }

        val doc = state.currentSpeechDocument
        val article = state.currentArticle ?: return
        if (doc.isEmpty) {
            playIndex(state.currentIndex)
            return
        }
        speechController.togglePlayPause(doc, publisher = article.publisher)
    }

    fun skipNext() {
        val state = _uiState.value
        if (!state.isActive || state.queue.isEmpty()) return
        val nextIndex = state.currentIndex + 1
        if (nextIndex >= state.queue.size) {
            finishBriefing()
        } else {
            playIndex(nextIndex)
        }
    }

    fun skipPrevious() {
        val state = _uiState.value
        if (!state.isActive || state.queue.isEmpty()) return
        val prevIndex = (state.currentIndex - 1).coerceAtLeast(0)
        playIndex(prevIndex)
    }

    fun retryCurrent() {
        val state = _uiState.value
        val article = state.currentArticle ?: return
        preparedCache.remove(article.id)
        playIndex(state.currentIndex)
    }

    fun selectVoice(voiceId: String) {
        val normalized = ReaderVoices.normalizeVoiceId(voiceId)
        _uiState.update { it.copy(selectedVoiceId = normalized) }
        speechController.setVoice(normalized)
        scope.launch {
            readerPreferences.setSelectedVoiceId(normalized)
        }
    }

    fun loadSystemVoices() {
        speechController.loadSystemVoices()
    }

    fun previewVoice(voiceId: String, sampleText: String) {
        speechController.previewVoice(voiceId, sampleText)
    }

    fun stopVoicePreview() {
        speechController.stopPreview()
    }

    fun clearPreviewError() {
        speechController.clearPreviewError()
    }

    fun consumeScrollRequest(sequence: Long) {
        _uiState.update { state ->
            if (state.scrollRequest?.sequence == sequence) {
                state.copy(scrollRequest = null)
            } else {
                state
            }
        }
    }

    private fun handleArticleFinishedNaturally() {
        val state = _uiState.value
        if (!state.isActive || state.isCompleted) return
        val finishedArticle = state.currentArticle ?: return
        val nextIndex = state.currentIndex + 1
        val nextArticleId = state.queue.getOrNull(nextIndex)?.id

        // Mark read and emit scroll request so the feed scrolls the finished article out of view.
        repository.keepInSession(finishedArticle.id)
        scope.launch {
            repository.markRead(finishedArticle.id)
        }
        val seq = ++scrollSequence
        _uiState.update {
            it.copy(
                scrollRequest = BriefingScrollRequest(
                    sequence = seq,
                    completedArticleId = finishedArticle.id,
                    nextArticleId = nextArticleId,
                )
            )
        }

        if (nextIndex >= state.queue.size) {
            finishBriefing()
        } else {
            playIndex(nextIndex)
        }
    }

    private fun finishBriefing() {
        activePrepareJob?.cancel()
        prefetchJob?.cancel()
        speechController.stopAndReset()
        _uiState.update {
            it.copy(
                isCompleted = true,
                isPreparingSummary = false,
                isUserPaused = false,
                summaryError = null,
            )
        }
    }

    private fun playIndex(index: Int) {
        val state = _uiState.value
        val article = state.queue.getOrNull(index) ?: run {
            finishBriefing()
            return
        }

        activePrepareJob?.cancel()
        speechController.stopPreview()
        speechController.showPreparingMetadata(
            title = article.title,
            subtitle = article.publisher,
        )

        _uiState.update {
            it.copy(
                currentIndex = index,
                isCompleted = false,
                isPreparingSummary = true,
                currentSummaryText = null,
                currentSpeechDocument = SpeechDocument.Empty,
                summaryUsedHeadlineOnly = false,
                summaryError = null,
                isUserPaused = false,
            )
        }

        // Start prefetching the next article immediately while preparing/playing the current one.
        state.queue.getOrNull(index + 1)?.let { nextArticle ->
            prefetchNextArticle(nextArticle)
        }

        activePrepareJob = scope.launch {
            val prepared = prepareSummary(article)
            // Bail out if user skipped or closed while summarizing.
            val latest = _uiState.value
            if (!latest.isActive || latest.currentIndex != index) return@launch

            when (prepared) {
                is PreparedSummary.Error -> {
                    _uiState.update {
                        it.copy(
                            isPreparingSummary = false,
                            summaryError = prepared.message,
                        )
                    }
                }

                PreparedSummary.HeadlineOnly -> {
                    val doc = buildBriefingSpeechDocument(
                        title = article.title,
                        summaryText = null,
                    )
                    _uiState.update {
                        it.copy(
                            isPreparingSummary = false,
                            currentSummaryText = null,
                            currentSpeechDocument = doc,
                            summaryUsedHeadlineOnly = true,
                            summaryError = null,
                        )
                    }
                    if (!_uiState.value.isUserPaused) {
                        speechController.seekToOffset(doc, 0, publisher = article.publisher)
                    }
                }

                is PreparedSummary.Ready -> {
                    val doc = buildBriefingSpeechDocument(
                        title = article.title,
                        summaryText = prepared.text,
                    )
                    _uiState.update {
                        it.copy(
                            isPreparingSummary = false,
                            currentSummaryText = prepared.text,
                            currentSpeechDocument = doc,
                            summaryUsedHeadlineOnly = false,
                            summaryError = null,
                        )
                    }
                    if (!_uiState.value.isUserPaused) {
                        speechController.seekToOffset(doc, 0, publisher = article.publisher)
                    }
                }
            }
        }
    }

    private fun prefetchNextArticle(article: ArticleEntity) {
        if (preparedCache.containsKey(article.id)) return
        prefetchJob?.cancel()
        prefetchJob = scope.launch(Dispatchers.IO) {
            try {
                prepareSummary(article)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Errors are surfaced cleanly if/when this article becomes active.
            }
        }
    }

    private suspend fun prepareSummary(article: ArticleEntity): PreparedSummary {
        preparedCache[article.id]?.let { return it }

        val cached = repository.deserializeSummary(article.summaryBulletsJson)
        if (!cached.isNullOrEmpty()) {
            val formatted = formatBriefingSummary(cached)
            val result = PreparedSummary.Ready(formatted)
            preparedCache[article.id] = result
            return result
        }

        val loaded = try {
            repository.loadFullArticle(article.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        val existingFromDb = loaded?.article?.summaryBulletsJson?.let { repository.deserializeSummary(it) }
        if (!existingFromDb.isNullOrEmpty()) {
            val formatted = formatBriefingSummary(existingFromDb)
            val result = PreparedSummary.Ready(formatted)
            preparedCache[article.id] = result
            return result
        }

        val bodyText = loaded?.plainText.orEmpty()
        if (bodyText.isBlank()) {
            return PreparedSummary.HeadlineOnly.also { preparedCache[article.id] = it }
        }

        var outcome: PreparedSummary = PreparedSummary.HeadlineOnly
        summarizer.summarize(loaded?.article?.title ?: article.title, bodyText).collect { state ->
            when (state) {
                is SummaryState.Streaming -> {
                    val current = _uiState.value
                    if (current.currentArticle?.id == article.id && current.isPreparingSummary) {
                        _uiState.update {
                            it.copy(currentSummaryText = formatBriefingSummary(state.bullets))
                        }
                    }
                }
                is SummaryState.Ready -> {
                    val formatted = formatBriefingSummary(state.bullets)
                    outcome = if (formatted.isNotBlank()) {
                        repository.saveSummary(article.id, state.bullets)
                        PreparedSummary.Ready(formatted)
                    } else {
                        PreparedSummary.HeadlineOnly
                    }
                }
                SummaryState.EmptyContent -> {
                    outcome = PreparedSummary.HeadlineOnly
                }
                is SummaryState.Error -> {
                    outcome = PreparedSummary.Error(state.message)
                }
                SummaryState.Idle,
                SummaryState.Summarizing -> Unit
            }
        }
        if (outcome !is PreparedSummary.Error) {
            preparedCache[article.id] = outcome
        }
        return outcome
    }
}

internal fun buildBriefingQueue(feedArticles: List<ArticleEntity>): List<ArticleEntity> {
    val unread = feedArticles.filterNot { it.isRead }
    return if (unread.isNotEmpty()) unread else feedArticles
}

internal fun formatBriefingSummary(sentences: List<String>): String {
    return sentences
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ") { sentence ->
            val last = sentence.lastOrNull()
            if (last == '.' || last == '!' || last == '?' || last == '"' || last == '”') {
                sentence
            } else {
                "$sentence."
            }
        }
}

internal fun buildBriefingSpeechDocument(
    title: String,
    summaryText: String?,
): SpeechDocument {
    val cleanSummary = summaryText?.trim().orEmpty()
    return SpeechChunkPlanner.buildDocument(
        title = title,
        bodyBlocks = if (cleanSummary.isNotEmpty()) listOf(0 to cleanSummary) else emptyList(),
    )
}
