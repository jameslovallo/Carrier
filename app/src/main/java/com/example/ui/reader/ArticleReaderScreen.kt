package com.example.ui.reader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ai.SpeechState
import com.example.ai.SummaryState
import com.example.data.parser.ArticleBlock
import com.example.ui.components.RemoteArticleImage
import com.example.ui.util.DateHeaderFormatter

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

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Proceed regardless; MediaSession still works for Bluetooth/headset controls if denied.
        viewModel.toggleReadAloud()
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val backgroundColor = MaterialTheme.colorScheme.background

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

            val isPlaying = speechState is SpeechState.Playing
            val isPaused = speechState is SpeechState.Paused
            val isInitializing = speechState is SpeechState.Initializing
            val isSessionActive = isPlaying || isPaused || isInitializing
            val rawProgress = when (val s = speechState) {
                is SpeechState.Playing -> s.progress
                is SpeechState.Paused -> s.progress
                else -> 0f
            }
            val animatedProgress by animateFloatAsState(
                targetValue = rawProgress.coerceIn(0f, 1f),
                label = "speech_progress",
            )

            // Standard Material 3 docked bottom toolbar extending seamlessly below the system drag handle.
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 3.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .testTag("reader_bottom_toolbar"),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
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

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val readButtonContainer = if (isPlaying || isPaused) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                }
                                val readButtonContent = if (isPlaying || isPaused) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                }

                                FilledTonalButton(
                                    onClick = {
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
                                    enabled = uiState.plainText.isNotBlank() || isSessionActive,
                                    shape = CircleShape,
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = readButtonContainer,
                                        contentColor = readButtonContent,
                                    ),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                    modifier = Modifier.testTag("reader_read_aloud_button"),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        when {
                                            isInitializing -> {
                                                CircularProgressIndicator(
                                                    color = readButtonContent,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            }
                                            isPlaying || isPaused -> {
                                                CircularProgressIndicator(
                                                    progress = { animatedProgress },
                                                    color = readButtonContent,
                                                    trackColor = readButtonContent.copy(alpha = 0.28f),
                                                    strokeWidth = 2.5.dp,
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .testTag("reader_read_progress_indicator"),
                                                )
                                            }
                                        }
                                        AnimatedContent(
                                            targetState = when {
                                                isPlaying -> "pause"
                                                isPaused -> "resume"
                                                else -> "read"
                                            },
                                            label = "read_icon",
                                        ) { mode ->
                                            when (mode) {
                                                "pause" -> Icon(
                                                    imageVector = Icons.Filled.Pause,
                                                    contentDescription = stringResource(R.string.cd_pause_reading),
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                "resume" -> Icon(
                                                    imageVector = Icons.Filled.PlayArrow,
                                                    contentDescription = stringResource(R.string.cd_resume_reading),
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                else -> Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                                    contentDescription = stringResource(R.string.cd_read_aloud),
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(
                                            when {
                                                isPlaying -> R.string.reader_pause
                                                isPaused -> R.string.reader_resume
                                                else -> R.string.reader_read_aloud
                                            }
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }

                                FilledTonalButton(
                                    onClick = viewModel::openSummary,
                                    enabled = uiState.plainText.isNotBlank(),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    ),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                    modifier = Modifier.testTag("reader_summarize_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AutoAwesome,
                                        contentDescription = stringResource(R.string.cd_summarize),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.reader_summarize),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }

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

        if (uiState.showSummarySheet) {
            SummaryBottomSheet(
                summaryState = uiState.summaryState,
                onDismiss = viewModel::dismissSummarySheet,
            )
        }
    }
}

@Composable
private fun ArticleBlockItem(
    block: ArticleBlock,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SummaryBottomSheet(
    summaryState: SummaryState,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
                .testTag("summary_sheet"),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.reader_summary_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            val badgeRes = if (summaryState is SummaryState.Ready && summaryState.isExtractiveFallback) {
                R.string.reader_summary_badge_quick
            } else {
                R.string.reader_summary_badge
            }
            Text(
                text = stringResource(badgeRes),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(20.dp))

            when (summaryState) {
                SummaryState.Idle, SummaryState.Checking, SummaryState.Summarizing -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.reader_summary_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is SummaryState.Downloading -> {
                    val pct = summaryState.progressPercent
                    if (pct != null) {
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.reader_summary_downloading, pct),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.reader_summary_downloading_unknown),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is SummaryState.Streaming -> {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        summaryState.bullets.forEach { bullet ->
                            Row(
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "•",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(end = 12.dp),
                                )
                                Text(
                                    text = bullet,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                        )
                    }
                }

                is SummaryState.Ready -> {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        summaryState.bullets.forEach { bullet ->
                            Row(
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "•",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(end = 12.dp),
                                )
                                Text(
                                    text = bullet,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                is SummaryState.Unavailable -> {
                    val text = if (!summaryState.detail.isNullOrBlank()) {
                        stringResource(R.string.reader_summary_unavailable_detail, summaryState.detail)
                    } else {
                        stringResource(R.string.reader_summary_unavailable)
                    }
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                SummaryState.EmptyContent -> {
                    Text(
                        text = stringResource(R.string.reader_summary_empty_content),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is SummaryState.Error -> {
                    Text(
                        text = stringResource(R.string.reader_summary_error, summaryState.message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}
