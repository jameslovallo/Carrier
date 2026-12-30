package com.example.ui.reader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Share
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ai.SpeechState
import com.example.data.parser.ArticleBlock
import com.example.ui.components.RemoteArticleImage
import com.example.ui.util.DateHeaderFormatter
import com.example.ui.util.systemBottomInset
import com.example.ui.util.systemTopInset
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleReaderScreen(
    viewModel: ArticleReaderViewModel,
    onBack: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val speechState by viewModel.speechState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val pagerState = rememberPagerState(
        initialPage = uiState.selectedMode.ordinal,
        pageCount = { ReaderMode.entries.size },
    )
    val capsuleMode = ReaderMode.entries[pagerState.targetPage.coerceIn(0, ReaderMode.entries.lastIndex)]

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Proceed regardless; MediaSession still works for Bluetooth/headset controls if denied.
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
        when (speechState) {
            SpeechState.Unavailable -> snackbarHostState.showSnackbar(
                context.getString(R.string.reader_tts_unavailable)
            )
            SpeechState.Error -> snackbarHostState.showSnackbar(
                context.getString(R.string.reader_tts_error)
            )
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

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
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
                        statusBarTop = statusBarTop,
                        navBarBottom = navBarBottom,
                        onSeekToOffset = viewModel::seekToSegment,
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
