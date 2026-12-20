package com.example.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ai.SpeechState
import com.example.ai.SummaryState
import com.example.data.parser.ArticleBlock
import com.example.ui.util.DateHeaderFormatter

/**
 * Floating-style capsule segmented control for Full text / Summary / Play.
 * Shows an icon for each mode and expands the label text only for the currently selected mode.
 */
@Composable
internal fun ReaderModeCapsule(
    selectedMode: ReaderMode,
    speechState: SpeechState,
    enabled: Boolean,
    onSelectMode: (ReaderMode) -> Unit,
    onTogglePlayPause: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPlaying = speechState is SpeechState.Playing
    val isInitializing = speechState is SpeechState.Initializing

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.testTag("reader_mode_capsule"),
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            CapsuleSegment(
                isSelected = selectedMode == ReaderMode.FULL_TEXT,
                enabled = true,
                label = stringResource(R.string.reader_mode_full_text),
                contentDesc = stringResource(R.string.cd_reader_mode_full_text),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { onSelectMode(ReaderMode.FULL_TEXT) },
                testTag = "reader_mode_full_text_button",
                icon = { tint ->
                    Icon(
                        imageVector = if (selectedMode == ReaderMode.FULL_TEXT) {
                            Icons.AutoMirrored.Filled.Article
                        } else {
                            Icons.AutoMirrored.Outlined.Article
                        },
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )

            CapsuleSegment(
                isSelected = selectedMode == ReaderMode.SUMMARY,
                enabled = enabled || selectedMode == ReaderMode.SUMMARY,
                label = stringResource(R.string.reader_mode_summary),
                contentDesc = stringResource(R.string.cd_reader_mode_summary),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { onSelectMode(ReaderMode.SUMMARY) },
                testTag = "reader_mode_summary_button",
                icon = { tint ->
                    Icon(
                        imageVector = if (selectedMode == ReaderMode.SUMMARY) {
                            Icons.Filled.AutoAwesome
                        } else {
                            Icons.Outlined.AutoAwesome
                        },
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )

            val isPlaySelected = selectedMode == ReaderMode.PLAY
            val playLabel = stringResource(
                if (isPlaySelected && isPlaying) R.string.reader_pause else R.string.reader_mode_play
            )
            val playContentDesc = stringResource(
                if (isPlaySelected && isPlaying) R.string.cd_reader_mode_pause else R.string.cd_reader_mode_play
            )
            val playContainer = if (isPlaySelected && isPlaying) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.primaryContainer
            }
            val playContent = if (isPlaySelected && isPlaying) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onPrimaryContainer
            }

            CapsuleSegment(
                isSelected = isPlaySelected,
                enabled = enabled || isPlaySelected,
                label = playLabel,
                contentDesc = playContentDesc,
                containerColor = playContainer,
                contentColor = playContent,
                onClick = {
                    if (isPlaySelected) {
                        onTogglePlayPause()
                    } else {
                        onSelectMode(ReaderMode.PLAY)
                    }
                },
                testTag = "reader_mode_play_button",
                icon = { tint ->
                    when {
                        isPlaySelected && isInitializing -> {
                            CircularProgressIndicator(
                                color = tint,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        isPlaySelected && isPlaying -> {
                            Icon(
                                imageVector = Icons.Filled.Pause,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        else -> {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun CapsuleSegment(
    isSelected: Boolean,
    enabled: Boolean,
    label: String,
    contentDesc: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    testTag: String,
    icon: @Composable (tint: Color) -> Unit,
) {
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) containerColor else Color.Transparent,
        label = "capsule_segment_bg",
    )
    val fgColor by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
            isSelected -> contentColor
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "capsule_segment_fg",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            )
            .semantics {
                contentDescription = contentDesc
                selected = isSelected
            }
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .height(40.dp)
                .clip(CircleShape)
                .background(bgColor)
                .padding(horizontal = if (isSelected) 14.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            icon(fgColor)
            AnimatedVisibility(
                visible = isSelected,
                enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                    expandHorizontally(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                    shrinkHorizontally(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = fgColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }
    }
}

/**
 * Inline summary view rendered inside the reader pager (not a modal bottom sheet).
 */
@Composable
internal fun SummaryPageContent(
    uiState: ArticleReaderUiState,
    statusBarTop: Dp,
    navBarBottom: Dp,
) {
    val context = LocalContext.current
    val article = uiState.article
    val summaryState = uiState.summaryState

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("reader_summary_inline"),
        contentPadding = PaddingValues(
            top = statusBarTop + 20.dp,
            bottom = navBarBottom + 96.dp,
            start = 24.dp,
            end = 24.dp,
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (article != null) {
            item(key = "summary_header") {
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
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                }
            }
        }

        item(key = "summary_body") {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.reader_summary_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                val badgeRes = if (summaryState is SummaryState.Ready && summaryState.isExtractiveFallback) {
                    R.string.reader_summary_badge_quick
                } else {
                    R.string.reader_summary_badge
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = stringResource(badgeRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Spacer(modifier = Modifier.height(22.dp))

                when {
                    uiState.isLoading ||
                        summaryState is SummaryState.Idle ||
                        summaryState is SummaryState.Checking ||
                        summaryState is SummaryState.Summarizing -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = stringResource(R.string.reader_summary_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    summaryState is SummaryState.Downloading -> {
                        val pct = summaryState.progressPercent
                        if (pct != null) {
                            LinearProgressIndicator(
                                progress = { pct / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = stringResource(R.string.reader_summary_downloading, pct),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = stringResource(R.string.reader_summary_downloading_unknown),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    summaryState is SummaryState.Streaming -> {
                        SummaryBulletList(bullets = summaryState.bullets)
                        Spacer(modifier = Modifier.height(16.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    summaryState is SummaryState.Ready -> {
                        SummaryBulletList(bullets = summaryState.bullets)
                    }

                    summaryState is SummaryState.Unavailable -> {
                        val text = if (!summaryState.detail.isNullOrBlank()) {
                            stringResource(R.string.reader_summary_unavailable_detail, summaryState.detail)
                        } else {
                            stringResource(R.string.reader_summary_unavailable)
                        }
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    summaryState is SummaryState.EmptyContent -> {
                        Text(
                            text = stringResource(R.string.reader_summary_empty_content),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    summaryState is SummaryState.Error -> {
                        Text(
                            text = stringResource(R.string.reader_summary_error, summaryState.message),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryBulletList(bullets: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        bullets.forEach { bullet ->
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "•",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 14.dp, top = 1.dp),
                )
                Text(
                    text = bullet,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 18.sp,
                        lineHeight = 30.sp,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * Audio follow-along reading view: larger text, generous line spacing, and real-time
 * word highlighting using the Monet accent color with gentle auto-scrolling.
 */
@Composable
internal fun PlayPageContent(
    uiState: ArticleReaderUiState,
    speechState: SpeechState,
    statusBarTop: Dp,
    navBarBottom: Dp,
    onSeekToOffset: (Int) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val article = uiState.article
    val document = uiState.speechDocument

    val isPlaying = speechState is SpeechState.Playing
    val isSessionActive = speechState is SpeechState.Playing || speechState is SpeechState.Paused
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

    val titleSegment = remember(document) { document.segments.firstOrNull { it.isTitle } }
    val bodySegments = remember(document) { document.segments.filterNot { it.isTitle } }

    // Map the active character offset to its LazyColumn item index (0 = title header, 1+ = body blocks).
    val activeItemIndex = remember(highlightStart, titleSegment, bodySegments) {
        if (highlightStart < 0) return@remember -1
        if (titleSegment != null && highlightStart < titleSegment.endOffset) return@remember 0
        val bodyIndex = bodySegments.indexOfFirst { seg ->
            highlightStart >= seg.startOffset && highlightStart <= seg.endOffset
        }
        if (bodyIndex >= 0) bodyIndex + 1 else -1
    }

    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
    val upcomingColor = MaterialTheme.colorScheme.onBackground
    val spokenColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)
    val accentBarColor = MaterialTheme.colorScheme.primary

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val scrollBiasPx = with(density) { (maxHeight * 0.22f).roundToPx() }
        LaunchedEffect(activeItemIndex, isPlaying) {
            if (isPlaying && activeItemIndex >= 0 && !listState.isScrollInProgress) {
                runCatching {
                    listState.animateScrollToItem(
                        index = activeItemIndex,
                        scrollOffset = -scrollBiasPx,
                    )
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("reader_play_list"),
            contentPadding = PaddingValues(
                top = statusBarTop + 28.dp,
                bottom = navBarBottom + 112.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (article != null) {
                item(key = "play_title_header") {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .clickable(
                                enabled = titleSegment != null,
                                onClick = {
                                    if (titleSegment != null) {
                                        onSeekToOffset(titleSegment.startOffset)
                                    }
                                },
                            )
                            .padding(horizontal = 24.dp)
                            .padding(bottom = 28.dp)
                            .testTag("play_paragraph_title"),
                    ) {
                        val timeText = remember(article.publishedAtMillis, context) {
                            DateHeaderFormatter.compactTime(context, article.publishedAtMillis)
                        }
                        Text(
                            text = "${article.publisher} · $timeText",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        val titleAnnotated = buildHighlightedText(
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
                            text = titleAnnotated,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = 28.sp,
                                lineHeight = 38.sp,
                                letterSpacing = (-0.4).sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = upcomingColor,
                        )
                    }
                }
            }

            when {
                uiState.isLoading -> {
                    item(key = "play_loading") {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 640.dp)
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }

                bodySegments.isEmpty() -> {
                    item(key = "play_empty") {
                        Text(
                            text = stringResource(R.string.reader_no_content),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 20.sp,
                                lineHeight = 34.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .widthIn(max = 640.dp)
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                        )
                    }
                }

                else -> {
                    itemsIndexed(
                        items = bodySegments,
                        key = { index, seg -> "play_${index}_${seg.startOffset}" },
                    ) { index, segment ->
                        val block = uiState.blocks.getOrNull(segment.blockIndex)
                        val annotated = buildHighlightedText(
                            text = segment.text,
                            segmentStartOffset = segment.startOffset,
                            highlightStart = highlightStart,
                            highlightEnd = highlightEnd,
                            isSessionActive = isSessionActive,
                            highlightBg = highlightBg,
                            highlightFg = highlightFg,
                            spokenColor = spokenColor,
                            upcomingColor = upcomingColor,
                        )
                        val baseModifier = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .clickable(onClick = { onSeekToOffset(segment.startOffset) })
                            .padding(horizontal = 24.dp)
                            .testTag("play_paragraph_$index")

                        when (block?.type) {
                            ArticleBlock.TYPE_HEADING -> {
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontSize = 24.sp,
                                        lineHeight = 34.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = upcomingColor,
                                    modifier = baseModifier.padding(top = 18.dp, bottom = 14.dp),
                                )
                            }

                            ArticleBlock.TYPE_QUOTE -> {
                                Box(
                                    modifier = baseModifier
                                        .padding(vertical = 14.dp)
                                        .drawBehind {
                                            drawLine(
                                                color = accentBarColor,
                                                start = Offset(0f, 6f),
                                                end = Offset(0f, size.height - 6f),
                                                strokeWidth = 3.dp.toPx(),
                                            )
                                        }
                                        .padding(start = 18.dp, top = 2.dp, bottom = 2.dp),
                                ) {
                                    Text(
                                        text = annotated,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 22.sp,
                                            lineHeight = 36.sp,
                                            fontStyle = FontStyle.Italic,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            ArticleBlock.TYPE_LIST_ITEM -> {
                                Row(
                                    modifier = baseModifier.padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Text(
                                        text = "•",
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 22.sp,
                                            lineHeight = 36.sp,
                                        ),
                                        color = accentBarColor,
                                        modifier = Modifier.padding(end = 14.dp),
                                    )
                                    Text(
                                        text = annotated,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 22.sp,
                                            lineHeight = 36.sp,
                                        ),
                                        color = upcomingColor,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            ArticleBlock.TYPE_CODE -> {
                                Box(modifier = baseModifier.padding(vertical = 14.dp)) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shape = RoundedCornerShape(16.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = annotated,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 16.sp,
                                                lineHeight = 28.sp,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(16.dp),
                                        )
                                    }
                                }
                            }

                            else -> {
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 22.sp,
                                        lineHeight = 36.sp,
                                    ),
                                    color = upcomingColor,
                                    modifier = baseModifier.padding(vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildHighlightedText(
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
            // Entire segment has already been spoken.
            segmentEndOffset <= highlightStart -> {
                addStyle(
                    style = SpanStyle(color = spokenColor),
                    start = 0,
                    end = text.length,
                )
            }
            // Active word overlaps this segment.
            highlightStart < segmentEndOffset && highlightEnd > segmentStartOffset -> {
                val localStart = (highlightStart - segmentStartOffset).coerceIn(0, text.length)
                val localEnd = (highlightEnd - segmentStartOffset).coerceIn(localStart, text.length)
                if (localStart > 0) {
                    addStyle(
                        style = SpanStyle(color = spokenColor),
                        start = 0,
                        end = localStart,
                    )
                }
                if (localEnd > localStart) {
                    addStyle(
                        style = SpanStyle(
                            background = highlightBg,
                            color = highlightFg,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        start = localStart,
                        end = localEnd,
                    )
                }
                if (localEnd < text.length) {
                    addStyle(
                        style = SpanStyle(color = upcomingColor),
                        start = localEnd,
                        end = text.length,
                    )
                }
            }
            // Segment has not been spoken yet.
            else -> Unit
        }
    }
}
