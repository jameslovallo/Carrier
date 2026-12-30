package com.example.ui.feed

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ai.BriefingUiState
import com.example.ai.ReaderVoice
import com.example.ai.ReaderVoices
import com.example.ai.SpeechState
import com.example.ui.components.RemoteArticleImage
import com.example.ui.components.VoicePickerSheet
import com.example.ui.util.DateHeaderFormatter
import com.example.ui.util.systemBottomInset
import com.example.ui.util.systemTopInset
import kotlinx.coroutines.launch

private val SheetEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * Full-screen Material 3 Expressive now-playing overlay that opens and closes from the bottom of
 * the screen for continuous audio catch-up briefings.
 */
@Composable
fun BriefingNowPlayingOverlay(
    uiState: BriefingUiState,
    speechState: SpeechState,
    systemVoices: List<ReaderVoice.SystemTts>,
    previewingVoiceId: String?,
    previewError: String?,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onRetry: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onLoadSystemVoices: () -> Unit,
    onPreviewVoice: (String, String) -> Unit,
    onStopVoicePreview: () -> Unit,
    onClearPreviewError: () -> Unit,
    onDismiss: () -> Unit,
    onStopAndClose: () -> Unit,
) {
    val visible = uiState.isSheetVisible

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + slideInVertically(
            animationSpec = tween(durationMillis = 340, easing = SheetEasing),
            initialOffsetY = { it },
        ),
        exit = slideOutVertically(
            animationSpec = tween(durationMillis = 280, easing = SheetEasing),
            targetOffsetY = { it },
        ) + fadeOut(tween(180)),
    ) {
        BriefingNowPlayingScreen(
            uiState = uiState,
            speechState = speechState,
            systemVoices = systemVoices,
            previewingVoiceId = previewingVoiceId,
            previewError = previewError,
            onTogglePlayPause = onTogglePlayPause,
            onSkipPrevious = onSkipPrevious,
            onSkipNext = onSkipNext,
            onRetry = onRetry,
            onSelectVoice = onSelectVoice,
            onLoadSystemVoices = onLoadSystemVoices,
            onPreviewVoice = onPreviewVoice,
            onStopVoicePreview = onStopVoicePreview,
            onClearPreviewError = onClearPreviewError,
            onDismiss = onDismiss,
            onStopAndClose = onStopAndClose,
        )
    }
}

@Composable
private fun BriefingNowPlayingScreen(
    uiState: BriefingUiState,
    speechState: SpeechState,
    systemVoices: List<ReaderVoice.SystemTts>,
    previewingVoiceId: String?,
    previewError: String?,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onRetry: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onLoadSystemVoices: () -> Unit,
    onPreviewVoice: (String, String) -> Unit,
    onStopVoicePreview: () -> Unit,
    onClearPreviewError: () -> Unit,
    onDismiss: () -> Unit,
    onStopAndClose: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val statusBarTop = systemTopInset()
    val navBarBottom = systemBottomInset()

    var showVoiceSheet by remember { mutableStateOf(false) }
    val dragOffsetPx = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { 120.dp.toPx() }

    LaunchedEffect(uiState.isSheetVisible) {
        dragOffsetPx.snapTo(0f)
    }

    BackHandler(onBack = onDismiss)

    val dragState = rememberDraggableState { delta ->
        scope.launch {
            val next = (dragOffsetPx.value + delta).coerceAtLeast(0f)
            dragOffsetPx.snapTo(next)
        }
    }

    val isPlaying = speechState is SpeechState.Playing
    val isBuffering = uiState.isPreparingSummary ||
        (speechState is SpeechState.Initializing && !uiState.isUserPaused)
    val rawProgress = when (speechState) {
        is SpeechState.Playing -> speechState.progress
        is SpeechState.Paused -> speechState.progress
        else -> 0f
    }
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress.coerceIn(0f, 1f),
        label = "briefing_track_progress",
    )

    val selectedVoiceName = remember(uiState.selectedVoiceId, systemVoices) {
        ReaderVoices.displayNameFor(uiState.selectedVoiceId, systemVoices)
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = dragOffsetPx.value
            }
            .testTag("briefing_now_playing_screen"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = statusBarTop, bottom = navBarBottom),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Draggable top chrome with collapse handle, queue position, and stop button.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        onDragStopped = { velocity ->
                            if (dragOffsetPx.value >= dismissThresholdPx || velocity > 1_400f) {
                                onDismiss()
                            } else {
                                scope.launch {
                                    dragOffsetPx.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                }
                            }
                        },
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Row(
                    modifier = Modifier
                        .widthIn(max = 600.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("briefing_collapse_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.cd_briefing_collapse),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.briefing_eyebrow),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (uiState.queueCount > 0 && !uiState.isCompleted) {
                            Text(
                                text = stringResource(
                                    R.string.briefing_position,
                                    (uiState.currentIndex + 1).coerceAtMost(uiState.queueCount),
                                    uiState.queueCount,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    IconButton(
                        onClick = onStopAndClose,
                        modifier = Modifier.testTag("briefing_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.cd_briefing_close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (uiState.isCompleted) {
                BriefingCompletedContent(
                    onDone = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth(),
                )
            } else {
                val article = uiState.currentArticle
                val document = uiState.currentSpeechDocument
                val highlightStart = when (speechState) {
                    is SpeechState.Playing -> speechState.highlightStart
                    is SpeechState.Paused -> speechState.highlightStart
                    else -> -1
                }
                val highlightEnd = when (speechState) {
                    is SpeechState.Playing -> speechState.highlightEnd
                    is SpeechState.Paused -> speechState.highlightEnd
                    else -> -1
                }
                val isSessionActive = speechState is SpeechState.Playing || speechState is SpeechState.Paused
                val titleSegment = remember(document) { document.segments.firstOrNull { it.isTitle } }
                val summarySegment = remember(document) { document.segments.firstOrNull { !it.isTitle } }

                val highlightBg = MaterialTheme.colorScheme.primaryContainer
                val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
                val spokenColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                val upcomingColor = MaterialTheme.colorScheme.onSurface

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(12.dp))

                    if (article != null && !article.imageUrl.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(28.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shadowElevation = 4.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            RemoteArticleImage(
                                imageUrl = article.imageUrl,
                                contentDescription = stringResource(R.string.cd_article_image),
                                cornerRadius = 28.dp,
                                aspectRatio = 16f / 10f,
                                animateIn = true,
                            )
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(28.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(168.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.RssFeed,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                    modifier = Modifier.size(48.dp),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    if (article != null) {
                        val timeText = remember(article.publishedAtMillis, context) {
                            DateHeaderFormatter.compactTime(context, article.publishedAtMillis)
                        }
                        val voiceCd = stringResource(R.string.cd_reader_voice_selector, selectedVoiceName)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${article.publisher} · $timeText",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        onClearPreviewError()
                                        onLoadSystemVoices()
                                        showVoiceSheet = true
                                    }
                                    .semantics { contentDescription = voiceCd }
                                    .testTag("briefing_voice_button"),
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = CircleShape,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.RecordVoiceOver,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = selectedVoiceName,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        val titleText = buildBriefingHighlight(
                            text = titleSegment?.text ?: article.title,
                            segmentStartOffset = titleSegment?.startOffset ?: 0,
                            highlightStart = highlightStart,
                            highlightEnd = highlightEnd,
                            isSessionActive = isSessionActive && titleSegment != null,
                            highlightBg = highlightBg,
                            highlightFg = highlightFg,
                            spokenColor = spokenColor,
                            upcomingColor = upcomingColor,
                        )
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                                lineHeight = 32.sp,
                            ),
                            color = upcomingColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("briefing_article_title"),
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("briefing_summary_card"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            when {
                                uiState.summaryError != null -> {
                                    Text(
                                        text = stringResource(R.string.briefing_error_prefix, uiState.summaryError),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(
                                            onClick = onRetry,
                                            modifier = Modifier.testTag("briefing_retry_button"),
                                        ) {
                                            Text(stringResource(R.string.briefing_retry))
                                        }
                                        TextButton(
                                            onClick = onSkipNext,
                                            modifier = Modifier.testTag("briefing_error_skip_button"),
                                        ) {
                                            Text(stringResource(R.string.briefing_skip))
                                        }
                                    }
                                }

                                uiState.isPreparingSummary -> {
                                    if (!uiState.currentSummaryText.isNullOrBlank()) {
                                        Text(
                                            text = uiState.currentSummaryText,
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                lineHeight = 26.sp,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    Text(
                                        text = stringResource(R.string.briefing_preparing_summary),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                uiState.summaryUsedHeadlineOnly -> {
                                    Text(
                                        text = stringResource(R.string.briefing_no_summary),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                !uiState.currentSummaryText.isNullOrBlank() -> {
                                    val summaryAnnotated = buildBriefingHighlight(
                                        text = summarySegment?.text ?: uiState.currentSummaryText,
                                        segmentStartOffset = summarySegment?.startOffset ?: 0,
                                        highlightStart = highlightStart,
                                        highlightEnd = highlightEnd,
                                        isSessionActive = isSessionActive && summarySegment != null,
                                        highlightBg = highlightBg,
                                        highlightFg = highlightFg,
                                        spokenColor = spokenColor,
                                        upcomingColor = upcomingColor,
                                    )
                                    Text(
                                        text = summaryAnnotated,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 18.sp,
                                            lineHeight = 29.sp,
                                        ),
                                        color = upcomingColor,
                                    )
                                }
                            }

                            if (speechState is SpeechState.Error && !speechState.message.isNullOrBlank()) {
                                Text(
                                    text = speechState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))
                }

                // Bottom playback dock.
                Column(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(top = 8.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    LinearProgressIndicator(
                        progress = { if (isBuffering) 0f else animatedProgress },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape)
                            .testTag("briefing_progress_bar"),
                    )

                    val playCorner by animateDpAsState(
                        targetValue = if (isPlaying) 24.dp else 40.dp,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                        label = "briefing_play_corner",
                    )
                    val playBg by animateColorAsState(
                        targetValue = MaterialTheme.colorScheme.primary,
                        label = "briefing_play_bg",
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        FilledTonalIconButton(
                            onClick = onSkipPrevious,
                            enabled = uiState.canSkipPrevious,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ),
                            modifier = Modifier
                                .size(56.dp)
                                .testTag("briefing_previous_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = stringResource(R.string.cd_briefing_previous),
                                modifier = Modifier.size(28.dp),
                            )
                        }

                        FilledIconButton(
                            onClick = onTogglePlayPause,
                            shape = RoundedCornerShape(playCorner),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = playBg,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier
                                .size(width = 88.dp, height = 76.dp)
                                .testTag("briefing_play_pause_button"),
                        ) {
                            when {
                                isBuffering -> {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        strokeWidth = 3.dp,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                                isPlaying -> {
                                    Icon(
                                        imageVector = Icons.Rounded.Pause,
                                        contentDescription = stringResource(R.string.cd_briefing_pause),
                                        modifier = Modifier.size(36.dp),
                                    )
                                }
                                else -> {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(R.string.cd_briefing_play),
                                        modifier = Modifier.size(38.dp),
                                    )
                                }
                            }
                        }

                        FilledTonalIconButton(
                            onClick = onSkipNext,
                            enabled = uiState.queueCount > 0,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ),
                            modifier = Modifier
                                .size(56.dp)
                                .testTag("briefing_next_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = stringResource(R.string.cd_briefing_next),
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showVoiceSheet) {
        val sampleText = stringResource(R.string.reader_voice_sample_text)
        VoicePickerSheet(
            selectedVoiceId = uiState.selectedVoiceId,
            systemVoices = systemVoices,
            previewingVoiceId = previewingVoiceId,
            previewError = previewError,
            onSelectVoice = onSelectVoice,
            onPreviewVoice = { voiceId -> onPreviewVoice(voiceId, sampleText) },
            onDismiss = {
                onStopVoicePreview()
                onClearPreviewError()
                showVoiceSheet = false
            },
        )
    }
}

@Composable
private fun BriefingCompletedContent(
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(32.dp),
            modifier = Modifier.size(84.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(44.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.briefing_completed_title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.briefing_completed_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(28.dp))
        Button(
            onClick = onDone,
            shape = CircleShape,
            modifier = Modifier
                .height(52.dp)
                .testTag("briefing_done_button"),
        ) {
            Text(
                text = stringResource(R.string.briefing_done),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

private fun buildBriefingHighlight(
    text: String,
    segmentStartOffset: Int,
    highlightStart: Int,
    highlightEnd: Int,
    isSessionActive: Boolean,
    highlightBg: Color,
    highlightFg: Color,
    spokenColor: Color,
    upcomingColor: Color,
): AnnotatedString {
    if (!isSessionActive || highlightStart < 0 || text.isEmpty()) {
        return AnnotatedString(text)
    }
    val segmentEndOffset = segmentStartOffset + text.length
    return buildAnnotatedString {
        append(text)
        when {
            segmentEndOffset <= highlightStart -> {
                addStyle(SpanStyle(color = spokenColor), 0, text.length)
            }
            highlightStart < segmentEndOffset && highlightEnd > segmentStartOffset -> {
                val localStart = (highlightStart - segmentStartOffset).coerceIn(0, text.length)
                val localEnd = (highlightEnd - segmentStartOffset).coerceIn(localStart, text.length)
                if (localStart > 0) {
                    addStyle(SpanStyle(color = spokenColor), 0, localStart)
                }
                if (localEnd > localStart) {
                    addStyle(
                        SpanStyle(background = highlightBg, color = highlightFg),
                        localStart,
                        localEnd,
                    )
                }
                if (localEnd < text.length) {
                    addStyle(SpanStyle(color = upcomingColor), localEnd, text.length)
                }
            }
            else -> Unit
        }
    }
}
