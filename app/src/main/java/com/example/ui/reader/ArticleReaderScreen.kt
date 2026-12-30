package com.example.ui.reader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ai.ReaderVoices
import com.example.ai.SpeechState
import com.example.data.parser.ArticleBlock
import com.example.ui.components.RemoteArticleImage
import com.example.ui.components.VoicePickerSheet
import com.example.ui.util.DateHeaderFormatter
import com.example.ui.util.systemBottomInset
import com.example.ui.util.systemTopInset
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleReaderScreen(
    viewModel: ArticleReaderViewModel,
    onBack: () -> Unit,
    onOpenNextArticle: (String) -> Unit = {},
    onBeforePlayAudio: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val speechState by viewModel.speechState.collectAsStateWithLifecycle()
    val availableSystemVoices by viewModel.availableSystemVoices.collectAsStateWithLifecycle()
    val previewingVoiceId by viewModel.previewingVoiceId.collectAsStateWithLifecycle()
    val previewError by viewModel.previewError.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    var showVoiceSheet by remember { mutableStateOf(false) }
    val selectedVoiceName = remember(uiState.selectedVoiceId, availableSystemVoices) {
        ReaderVoices.displayNameFor(uiState.selectedVoiceId, availableSystemVoices)
    }

    val pagerState = rememberPagerState(
        initialPage = uiState.selectedMode.ordinal,
        pageCount = { ReaderMode.entries.size },
    )
    val capsuleMode = ReaderMode.entries[pagerState.targetPage.coerceIn(0, ReaderMode.entries.lastIndex)]

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Proceed regardless; MediaSession still works for Bluetooth/headset controls if denied.
        onBeforePlayAudio()
        viewModel.toggleReadAloud()
    }

    val statusBarTop = systemTopInset()
    val navBarBottom = systemBottomInset()
    val backgroundColor = MaterialTheme.colorScheme.background

    // Stop playback and MediaSession immediately as soon as the user swipes away from Play mode.
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != ReaderMode.PLAY.ordinal) {
            viewModel.stopPlayback()
        }
    }

    // Trigger mode-specific work (such as loading inline summary) only when the pager settles,
    // so jumping directly between Full text and Play never kicks off summarization unnecessarily.
    LaunchedEffect(pagerState.settledPage) {
        val settledMode = ReaderMode.entries[pagerState.settledPage.coerceIn(0, ReaderMode.entries.lastIndex)]
        viewModel.selectMode(settledMode)
    }

    LaunchedEffect(speechState) {
        when (val state = speechState) {
            SpeechState.Unavailable -> snackbarHostState.showSnackbar(
                context.getString(R.string.reader_tts_unavailable)
            )
            is SpeechState.Error -> {
                val msg = if (!state.message.isNullOrBlank()) {
                    context.getString(R.string.reader_tts_error_detail, state.message)
                } else {
                    context.getString(R.string.reader_tts_error)
                }
                snackbarHostState.showSnackbar(msg)
            }
            else -> Unit
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = backgroundColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = navBarBottom + 84.dp),
            )
        },
    ) { _ ->
        Box(modifier = Modifier.fillMaxSize()) {
            val article = uiState.article
            val nextArticle = uiState.nextArticle
            val currentNextArticle by rememberUpdatedState(nextArticle)
            val currentOnOpenNext by rememberUpdatedState(onOpenNextArticle)
            val pullOffsetPx = remember { Animatable(0f) }
            var isAdvancingToNext by remember { mutableStateOf(false) }

            val pullThresholdPx = with(density) { 88.dp.toPx() }
            val maxPullPx = pullThresholdPx * 1.45f
            val isPullPastThreshold by remember(pullThresholdPx) {
                derivedStateOf { pullOffsetPx.value >= pullThresholdPx }
            }
            val pullProgress by remember(pullThresholdPx) {
                derivedStateOf { (pullOffsetPx.value / pullThresholdPx).coerceIn(0f, 1f) }
            }

            LaunchedEffect(isPullPastThreshold) {
                if (isPullPastThreshold && nextArticle != null && !isAdvancingToNext) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            }

            val pullToNextConnection = remember(pullThresholdPx, maxPullPx) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source == NestedScrollSource.UserInput &&
                            available.y > 0f &&
                            pullOffsetPx.value > 0f
                        ) {
                            val consumed = available.y.coerceAtMost(pullOffsetPx.value)
                            coroutineScope.launch {
                                pullOffsetPx.snapTo((pullOffsetPx.value - consumed).coerceAtLeast(0f))
                            }
                            return Offset(0f, consumed)
                        }
                        return Offset.Zero
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (currentNextArticle == null || isAdvancingToNext) return Offset.Zero
                        if (source == NestedScrollSource.UserInput && available.y < 0f) {
                            val resistance = if (pullOffsetPx.value >= pullThresholdPx) 0.24f else 0.48f
                            val next = (pullOffsetPx.value + (-available.y) * resistance)
                                .coerceIn(0f, maxPullPx)
                            coroutineScope.launch {
                                pullOffsetPx.snapTo(next)
                            }
                            return Offset(0f, available.y)
                        }
                        return Offset.Zero
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        if (pullOffsetPx.value <= 0f) return Velocity.Zero
                        val shouldAdvance = pullOffsetPx.value >= pullThresholdPx &&
                            currentNextArticle != null &&
                            !isAdvancingToNext
                        if (shouldAdvance) {
                            isAdvancingToNext = true
                            viewModel.advanceToNextArticle(currentOnOpenNext)
                            return available
                        }
                        pullOffsetPx.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        )
                        return available
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(pullToNextConnection),
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationY = -pullOffsetPx.value
                        }
                        .testTag("reader_mode_pager"),
                ) { page ->
                    when (ReaderMode.entries[page]) {
                        ReaderMode.FULL_TEXT -> FullTextPageContent(
                            uiState = uiState,
                            statusBarTop = statusBarTop,
                            navBarBottom = navBarBottom,
                        )
                        ReaderMode.SUMMARY -> SummaryPageContent(
                            uiState = uiState,
                            statusBarTop = statusBarTop,
                            navBarBottom = navBarBottom,
                            onRetrySummary = viewModel::retrySummary,
                        )
                        ReaderMode.PLAY -> PlayPageContent(
                            uiState = uiState,
                            speechState = speechState,
                            selectedVoiceName = selectedVoiceName,
                            statusBarTop = statusBarTop,
                            navBarBottom = navBarBottom,
                            onSeekToOffset = { offset ->
                                onBeforePlayAudio()
                                viewModel.seekToSegment(offset)
                            },
                            onOpenVoicePicker = {
                                viewModel.clearPreviewError()
                                viewModel.loadSystemVoices()
                                showVoiceSheet = true
                            },
                        )
                    }
                }

                if (nextArticle != null && pullOffsetPx.value > 1f) {
                    PullToNextIndicator(
                        nextTitle = nextArticle.title,
                        progress = pullProgress,
                        isPastThreshold = isPullPastThreshold,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(
                                start = 20.dp,
                                end = 20.dp,
                                bottom = navBarBottom + 84.dp,
                            )
                            .graphicsLayer {
                                alpha = (pullProgress * 2.2f).coerceIn(0f, 1f)
                                translationY = (1f - pullProgress) * 18.dp.toPx()
                            }
                            .testTag("reader_pull_next_indicator"),
                    )
                }
            }

            val isPlaying = speechState is SpeechState.Playing
            val isPaused = speechState is SpeechState.Paused
            val isSessionActive = isPlaying || isPaused
            val rawProgress = when (val s = speechState) {
                is SpeechState.Playing -> s.progress
                is SpeechState.Paused -> s.progress
                else -> 0f
            }
            val animatedProgress by animateFloatAsState(
                targetValue = rawProgress.coerceIn(0f, 1f),
                label = "speech_progress",
            )

            // Standard Material 3 docked bottom toolbar with the linked Full text / Summary / Play capsule.
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 3.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .testTag("reader_bottom_toolbar"),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (capsuleMode == ReaderMode.PLAY && isSessionActive) {
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                                .testTag("reader_read_progress_indicator"),
                        )
                    } else {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = navBarBottom),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 640.dp)
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.testTag("reader_back_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.cd_back),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }

                            ReaderModeCapsule(
                                selectedMode = capsuleMode,
                                speechState = speechState,
                                enabled = uiState.plainText.isNotBlank() || !uiState.speechDocument.isEmpty,
                                onSelectMode = { mode ->
                                    if (mode != ReaderMode.PLAY) {
                                        viewModel.stopPlayback()
                                    }
                                    if (mode == ReaderMode.SUMMARY) {
                                        viewModel.ensureSummaryLoaded()
                                    }
                                    coroutineScope.launch {
                                        pagerState.animateScrollToPage(
                                            page = mode.ordinal,
                                            animationSpec = tween(
                                                durationMillis = 280,
                                                easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
                                            ),
                                        )
                                    }
                                },
                                onTogglePlayPause = {
                                    if (speechState is SpeechState.Idle &&
                                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        onBeforePlayAudio()
                                        viewModel.toggleReadAloud()
                                    }
                                },
                            )

                            IconButton(
                                onClick = {
                                    val current = article ?: return@IconButton
                                    val shareText = if (current.url.isNotBlank()) {
                                        "${current.title}\n${current.url}"
                                    } else {
                                        current.title
                                    }
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, current.title)
                                        putExtra(Intent.EXTRA_TEXT, shareText)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(sendIntent, null))
                                    }
                                },
                                enabled = article != null &&
                                    (article.url.isNotBlank() || article.title.isNotBlank()),
                                modifier = Modifier.testTag("reader_share_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = stringResource(R.string.cd_share_article),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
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
            systemVoices = availableSystemVoices,
            previewingVoiceId = previewingVoiceId,
            previewError = previewError,
            onSelectVoice = { voiceId ->
                viewModel.selectVoice(voiceId)
            },
            onPreviewVoice = { voiceId ->
                viewModel.previewVoice(voiceId, sampleText)
            },
            onDismiss = {
                viewModel.stopVoicePreview()
                viewModel.clearPreviewError()
                showVoiceSheet = false
            },
        )
    }
}

@Composable
private fun PullToNextIndicator(
    nextTitle: String,
    progress: Float,
    isPastThreshold: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor by animateColorAsState(
        targetValue = if (isPastThreshold) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "pull_next_container",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isPastThreshold) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        label = "pull_next_content",
    )

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
        modifier = modifier.widthIn(max = 360.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(2.dp),
            ) {
                CircularProgressIndicator(
                    progress = { progress },
                    strokeWidth = 2.dp,
                    color = contentColor,
                    trackColor = contentColor.copy(alpha = 0.2f),
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer {
                            val scale = 0.9f + progress * 0.1f
                            scaleX = scale
                            scaleY = scale
                        },
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
            }

            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = stringResource(
                        if (isPastThreshold) R.string.reader_pull_next_release else R.string.reader_pull_next_keep
                    ),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = contentColor,
                    maxLines = 1,
                )
                Text(
                    text = nextTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FullTextPageContent(
    uiState: ArticleReaderUiState,
    statusBarTop: Dp,
    navBarBottom: Dp,
) {
    val context = LocalContext.current
    val article = uiState.article
    val heroUrl = uiState.heroImageUrl

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("reader_content_list"),
        contentPadding = PaddingValues(
            top = statusBarTop + 20.dp,
            bottom = navBarBottom + 96.dp,
            start = 24.dp,
            end = 24.dp,
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (article != null) {
            item(key = "header_meta") {
                Column(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth(),
                ) {
                    val timeText = remember(article.publishedAtMillis, context) {
                        DateHeaderFormatter.compactTime(context, article.publishedAtMillis)
                    }
                    Text(
                        text = "${article.publisher} · $timeText",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = article.title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(modifier = Modifier.height(20.dp))

                    RemoteArticleImage(
                        imageUrl = heroUrl,
                        contentDescription = stringResource(R.string.cd_article_image),
                        cornerRadius = 24.dp,
                        aspectRatio = 16f / 10f,
                        bottomSpacing = 24.dp,
                    )
                }
            }
        }

        when {
            uiState.isLoading -> {
                item(key = "loading") {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = stringResource(R.string.reader_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            uiState.blocks.isEmpty() -> {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.reader_no_content),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                    )
                }
            }

            else -> {
                itemsIndexed(
                    items = uiState.blocks,
                    key = { index, block -> "${index}_${block.type}_${block.text.hashCode()}" },
                ) { _, block ->
                    ArticleBlockItem(
                        block = block,
                        modifier = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArticleBlockItem(
    block: ArticleBlock,
    modifier: Modifier = Modifier,
) {
    when (block.type) {
        ArticleBlock.TYPE_HEADING -> {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = block.text,
                style = when (block.level) {
                    1, 2 -> MaterialTheme.typography.headlineSmall
                    else -> MaterialTheme.typography.titleLarge
                },
                color = MaterialTheme.colorScheme.onBackground,
                modifier = modifier.padding(top = 12.dp, bottom = 10.dp),
            )
        }

        ArticleBlock.TYPE_QUOTE -> {
            val accentColor = MaterialTheme.colorScheme.primary
            Box(
                modifier = modifier
                    .padding(vertical = 12.dp)
                    .drawBehind {
                        drawLine(
                            color = accentColor,
                            start = Offset(0f, 4f),
                            end = Offset(0f, size.height - 4f),
                            strokeWidth = 3.dp.toPx(),
                        )
                    }
                    .padding(start = 18.dp, top = 2.dp, bottom = 2.dp),
            ) {
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        ArticleBlock.TYPE_LIST_ITEM -> {
            Row(
                modifier = modifier.padding(vertical = 6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = "•",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 12.dp),
                )
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        ArticleBlock.TYPE_CODE -> {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(16.dp),
                modifier = modifier.padding(vertical = 12.dp),
            ) {
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        ArticleBlock.TYPE_IMAGE -> {
            if (!block.imageUrl.isNullOrBlank()) {
                Column(modifier = modifier.padding(vertical = 14.dp)) {
                    RemoteArticleImage(
                        imageUrl = block.imageUrl,
                        contentDescription = block.text.ifBlank {
                            stringResource(R.string.cd_article_image)
                        },
                        cornerRadius = 20.dp,
                        fillNaturalHeight = true,
                    )
                    if (block.text.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = block.text,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        else -> {
            Text(
                text = block.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = modifier.padding(vertical = 8.dp),
            )
        }
    }
}
