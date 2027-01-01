package com.example.ui.feed

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.ArticleEntity
import com.example.data.remote.RemoteFeedSearchResult
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.example.ui.components.RemoteArticleImage
import com.example.ui.saved.SavedArticlesBottomSheet
import com.example.ui.saved.SavedFolderIconButton
import com.example.ui.util.DateHeaderFormatter
import com.example.ui.util.systemBottomInset
import com.example.ui.util.systemTopInset
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    viewModel: FeedViewModel,
    onOpenArticle: (String) -> Unit,
    onOpenSaved: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onPreviewFeed: (RemoteFeedSearchResult) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val savedArticles by viewModel.savedArticles.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSavedSheet by rememberSaveable { mutableStateOf(false) }

    val statusBarTop = systemTopInset()
    val navBarBottom = systemBottomInset()

    var headerHeightPx by rememberSaveable { mutableIntStateOf(0) }
    val headerHeightDp = with(density) { headerHeightPx.toDp() }.coerceAtLeast(statusBarTop + 76.dp)

    // Dynamically compute the header title from the topmost visible article.
    val currentHeaderTitle by remember(uiState.articles, context) {
        derivedStateOf {
            val topIndex = listState.firstVisibleItemIndex.coerceIn(
                0,
                (uiState.articles.size - 1).coerceAtLeast(0),
            )
            val topArticle = uiState.articles.getOrNull(topIndex)
            DateHeaderFormatter.headerTitle(context, topArticle?.publishedAtMillis)
        }
    }

    // Track whether the user has actually scrolled away from the top so automatic list loads
    // or newly prepended articles keep the viewport fixed to the top without jumping.
    val currentArticles by rememberUpdatedState(uiState.articles)
    val currentIsRefreshing by rememberUpdatedState(uiState.isRefreshing)
    val currentIsInitialSyncPending by rememberUpdatedState(uiState.isInitialSyncPending)
    val firstArticleId = uiState.articles.firstOrNull()?.id
    var previousFirstArticleId by rememberSaveable { mutableStateOf<String?>(null) }
    var userScrolledAwayFromTop by rememberSaveable { mutableStateOf(false) }

    val pendingSnapToTop = firstArticleId != null &&
        previousFirstArticleId != firstArticleId &&
        !userScrolledAwayFromTop
    val currentPendingSnapToTop by rememberUpdatedState(pendingSnapToTop)

    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
            )
        }
            .distinctUntilChanged()
            .collect { (firstVisible, scrollOffset, isScrolling) ->
                if (!isScrolling || currentIsRefreshing || currentIsInitialSyncPending || currentPendingSnapToTop) {
                    return@collect
                }
                userScrolledAwayFromTop = firstVisible > 0 || scrollOffset > 0
                if (firstVisible <= 0) return@collect

                val list = currentArticles
                val endIndex = minOf(firstVisible, list.size)
                for (index in 0 until endIndex) {
                    val article = list[index]
                    if (!article.isRead) {
                        viewModel.markScrolledPastAsRead(article)
                    }
                }
            }
    }

    LaunchedEffect(firstArticleId, uiState.isRefreshing, uiState.isInitialSyncPending) {
        if (uiState.isInitialSyncPending) return@LaunchedEffect
        if (firstArticleId == null) {
            userScrolledAwayFromTop = false
            previousFirstArticleId = null
            return@LaunchedEffect
        }
        val isInitialPopulation = previousFirstArticleId == null
        val topItemChanged = previousFirstArticleId != firstArticleId
        if (isInitialPopulation || (topItemChanged && !userScrolledAwayFromTop)) {
            listState.scrollToItem(0, 0)
            userScrolledAwayFromTop = false
        }
        previousFirstArticleId = firstArticleId
    }

    LaunchedEffect(uiState.syncError) {
        val message = uiState.syncError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            context.getString(R.string.feed_sync_error, message)
        )
        viewModel.clearError()
    }

    val backgroundColor = MaterialTheme.colorScheme.background

    val onTriggerRefresh = {
        userScrolledAwayFromTop = false
        viewModel.refresh(clearSessionRead = true)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = backgroundColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = navBarBottom + 12.dp),
            )
        },
    ) { _ ->
        Box(modifier = Modifier.fillMaxSize()) {
            PullToRefreshBox(
                isRefreshing = uiState.isRefreshing,
                onRefresh = onTriggerRefresh,
                state = pullState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("feed_pull_refresh"),
                indicator = {
                    if (!uiState.isInitialSyncPending &&
                        (uiState.isRefreshing || pullState.distanceFraction > 0.05f)
                    ) {
                        PullToRefreshDefaults.Indicator(
                            state = pullState,
                            isRefreshing = uiState.isRefreshing,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = (headerHeightDp - 16.dp).coerceAtLeast(statusBarTop + 48.dp))
                                .testTag("feed_refresh_indicator"),
                        )
                    }
                },
            ) {
                when {
                    !uiState.hasLoadedInitialState ||
                        uiState.isInitialSyncPending ||
                        (uiState.articles.isEmpty() && uiState.isRefreshing) -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = headerHeightDp, bottom = navBarBottom),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.testTag("feed_initial_loading"),
                            )
                        }
                    }

                    uiState.hasLoadedInitialState && uiState.articles.isEmpty() && !uiState.isConfigured -> {
                        EmptyFeedState(
                            title = stringResource(R.string.feed_empty_unconfigured_title),
                            subtitle = stringResource(R.string.feed_empty_unconfigured_subtitle),
                            actionLabel = stringResource(R.string.feed_open_settings),
                            onAction = onOpenSettings,
                            topPadding = headerHeightDp + 32.dp,
                            bottomPadding = navBarBottom + 32.dp,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    uiState.hasLoadedInitialState && uiState.articles.isEmpty() && uiState.isConfigured && !uiState.isRefreshing -> {
                        PullUpToRefreshBox(
                            isRefreshing = uiState.isRefreshing,
                            onRefresh = onTriggerRefresh,
                            navBarBottom = navBarBottom,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                item {
                                    EmptyFeedState(
                                        title = stringResource(R.string.feed_empty_caught_up_title),
                                        subtitle = stringResource(R.string.feed_empty_caught_up_subtitle),
                                        actionLabel = null,
                                        onAction = null,
                                        topPadding = headerHeightDp + 32.dp,
                                        bottomPadding = navBarBottom + 32.dp,
                                        modifier = Modifier.fillParentMaxSize(),
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val endCaughtUpHeight = (maxHeight - navBarBottom - 32.dp).coerceAtLeast(240.dp)
                            PullUpToRefreshBox(
                                isRefreshing = uiState.isRefreshing,
                                onRefresh = onTriggerRefresh,
                                navBarBottom = navBarBottom,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag("article_list"),
                                    contentPadding = PaddingValues(
                                        top = (headerHeightDp - 16.dp).coerceAtLeast(0.dp),
                                        bottom = navBarBottom + 32.dp,
                                    ),
                                    verticalArrangement = Arrangement.Top,
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    itemsIndexed(
                                        items = uiState.articles,
                                        key = { _, it -> it.id },
                                    ) { index, article ->
                                        val isSessionRead = !article.isSaved &&
                                            article.id in uiState.sessionMarkedReadIds
                                        Column(
                                            modifier = Modifier
                                                .widthIn(max = 640.dp)
                                                .fillMaxWidth(),
                                        ) {
                                            SwipeableArticleRow(
                                                article = article,
                                                isDimmed = isSessionRead,
                                                onOpen = {
                                                    if (listState.firstVisibleItemIndex > 0 ||
                                                        listState.firstVisibleItemScrollOffset > 0
                                                    ) {
                                                        userScrolledAwayFromTop = true
                                                    }
                                                    viewModel.setReadingQueue(uiState.articles)
                                                    onOpenArticle(article.id)
                                                },
                                                onToggleSave = { viewModel.toggleSaved(article.id) },
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            if (index < uiState.articles.lastIndex) {
                                                HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 16.dp),
                                                )
                                            }
                                        }
                                    }

                                    // Caught-up screen occupying one trailing viewport so even the last article can scroll past the top to be marked read.
                                    if (uiState.articles.isNotEmpty()) {
                                        item(key = "feed_end_spacer") {
                                            EmptyFeedState(
                                                title = stringResource(R.string.feed_empty_caught_up_title),
                                                subtitle = stringResource(R.string.feed_empty_caught_up_subtitle),
                                                actionLabel = null,
                                                onAction = null,
                                                topPadding = headerHeightDp,
                                                bottomPadding = 0.dp,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(endCaughtUpHeight)
                                                    .testTag("feed_end_spacer"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Always-visible top header with seamless matching background fade gradient.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .onSizeChanged { headerHeightPx = it.height }
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to backgroundColor,
                                0.38f to backgroundColor.copy(alpha = 0.92f),
                                0.58f to backgroundColor.copy(alpha = 0.78f),
                                0.72f to backgroundColor.copy(alpha = 0.52f),
                                0.86f to backgroundColor.copy(alpha = 0.20f),
                                0.95f to backgroundColor.copy(alpha = 0.05f),
                                1.0f to Color.Transparent,
                            )
                        )
                    )
                    .padding(
                        top = statusBarTop + 10.dp,
                        bottom = 44.dp,
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp)
                        .align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    AnimatedContent(
                        targetState = currentHeaderTitle,
                        transitionSpec = {
                            (fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                                slideInVertically { it / 5 }) togetherWith
                                (fadeOut(spring(stiffness = Spring.StiffnessMediumLow)) +
                                    slideOutVertically { -it / 5 })
                        },
                        label = "header_date_title",
                        modifier = Modifier.weight(1f),
                    ) { title ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("feed_header_title"),
                        )
                    }

                    val iconTint = MaterialTheme.colorScheme.onSurfaceVariant

                    IconButton(
                        onClick = onOpenSearch,
                        modifier = Modifier.testTag("feed_search_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = stringResource(R.string.cd_search_feeds),
                            tint = iconTint,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    SavedFolderIconButton(
                        savedCount = uiState.savedCount,
                        onClick = { showSavedSheet = true },
                        modifier = Modifier.testTag("saved_folder_button"),
                    )

                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("settings_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AccountCircle,
                            contentDescription = stringResource(R.string.cd_account_settings),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }

    if (showSavedSheet) {
        SavedArticlesBottomSheet(
            articles = savedArticles,
            onOpenArticle = { id ->
                viewModel.setReadingQueue(savedArticles)
                onOpenArticle(id)
            },
            onToggleSave = viewModel::toggleSaved,
            onDismiss = { showSavedSheet = false },
        )
    }
}

@Composable
internal fun SwipeableArticleRow(
    article: ArticleEntity,
    isDimmed: Boolean,
    onOpen: () -> Unit,
    onToggleSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnToggleSave by rememberUpdatedState(onToggleSave)

    val offsetX = remember(article.id) { Animatable(0f) }
    var rowWidthPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var displayedIsSaved by remember(article.id) { mutableStateOf(article.isSaved) }

    val minThresholdPx = with(density) { 88.dp.toPx() }
    val thresholdPx = if (rowWidthPx > 0) {
        maxOf(minThresholdPx, rowWidthPx * 0.28f).coerceAtMost(rowWidthPx * 0.45f)
    } else {
        minThresholdPx
    }
    val maxDragPx = thresholdPx * 1.35f

    val isPastThreshold by remember(thresholdPx) {
        derivedStateOf { offsetX.value >= thresholdPx }
    }

    // Freeze background label/icon while swiping or snapping back so it never flashes mid-gesture.
    LaunchedEffect(article.isSaved, isDragging) {
        if (!isDragging && offsetX.value < 1f) {
            displayedIsSaved = article.isSaved
        }
    }

    // Single haptic tick when crossing past the commit threshold while dragging.
    LaunchedEffect(isPastThreshold, isDragging) {
        if (isDragging && isPastThreshold) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val draggableState = rememberDraggableState { delta ->
        scope.launch {
            val current = offsetX.value
            val nextRaw = if (delta > 0f && current >= thresholdPx) {
                // Soft rubber-band resistance beyond the threshold.
                current + delta * 0.28f
            } else {
                current + delta
            }
            offsetX.snapTo(nextRaw.coerceIn(0f, maxDragPx))
        }
    }

    val bgColor by animateColorAsState(
        targetValue = if (isPastThreshold) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "swipe_bg_color",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isPastThreshold) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "swipe_content_color",
    )

    Box(
        modifier = modifier
            .onSizeChanged { rowWidthPx = it.width }
            .testTag("article_card_${article.id}")
            .draggable(
                state = draggableState,
                orientation = Orientation.Horizontal,
                onDragStarted = {
                    isDragging = true
                    displayedIsSaved = article.isSaved
                },
                onDragStopped = {
                    isDragging = false
                    val shouldToggle = offsetX.value >= thresholdPx
                    scope.launch {
                        offsetX.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        )
                        if (shouldToggle) {
                            currentOnToggleSave()
                        }
                        displayedIsSaved = article.isSaved
                    }
                },
            ),
    ) {
        if (offsetX.value > 1f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(bgColor)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (displayedIsSaved) {
                            Icons.Outlined.FolderOff
                        } else {
                            Icons.Outlined.FolderOpen
                        },
                        contentDescription = stringResource(
                            if (displayedIsSaved) R.string.cd_swipe_unpin else R.string.cd_swipe_save
                        ),
                        tint = contentColor,
                    )
                    Text(
                        text = stringResource(
                            if (displayedIsSaved) R.string.feed_action_unpin else R.string.feed_action_save
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = contentColor,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.background),
        ) {
            ArticleCardContent(
                article = article,
                isDimmed = isDimmed,
                onOpen = {
                    if (offsetX.value < 4f) {
                        onOpen()
                    }
                },
            )
        }
    }
}

@Composable
private fun ArticleCardContent(
    article: ArticleEntity,
    isDimmed: Boolean,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    val isTablet = LocalConfiguration.current.screenWidthDp >= TABLET_MIN_WIDTH_DP
    val alpha by animateFloatAsState(
        targetValue = if (isDimmed) 0.65f else 1f,
        label = "article_read_alpha",
    )
    val timeLabel = remember(article.publishedAtMillis, context) {
        DateHeaderFormatter.compactTime(context, article.publishedAtMillis)
    }

    val cardModifier = Modifier
        .fillMaxWidth()
        .clickable(onClick = onOpen)
        .padding(horizontal = 16.dp, vertical = 16.dp)
        .alpha(alpha)

    if (isTablet) {
        Row(
            modifier = cardModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            RemoteArticleImage(
                imageUrl = article.imageUrl,
                contentDescription = stringResource(R.string.cd_article_image),
                modifier = Modifier.width(200.dp),
                cornerRadius = 16.dp,
                aspectRatio = 16f / 10f,
                animateIn = false,
            )
            ArticleCardText(
                article = article,
                timeLabel = timeLabel,
                modifier = Modifier.weight(1f),
            )
        }
    } else {
        Column(modifier = cardModifier) {
            RemoteArticleImage(
                imageUrl = article.imageUrl,
                contentDescription = stringResource(R.string.cd_article_image),
                cornerRadius = 16.dp,
                aspectRatio = 16f / 10f,
                bottomSpacing = 14.dp,
                animateIn = false,
            )
            ArticleCardText(
                article = article,
                timeLabel = timeLabel,
            )
        }
    }
}

@Composable
private fun ArticleCardText(
    article: ArticleEntity,
    timeLabel: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = article.title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (article.isSaved) {
                Icon(
                    imageVector = Icons.Filled.Folder,
                    contentDescription = stringResource(R.string.cd_saved_badge),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
            }
            Text(
                text = article.publisher,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private const val TABLET_MIN_WIDTH_DP = 600

@Composable
private fun EmptyFeedState(
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(
                top = topPadding,
                bottom = bottomPadding,
                start = 32.dp,
                end = 32.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.size(72.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.RssFeed,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(34.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(50),
                modifier = Modifier.testTag("empty_open_settings_button"),
            ) {
                Text(text = actionLabel)
            }
        }
    }
}

@Composable
private fun PullUpToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    navBarBottom: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val currentIsRefreshing by rememberUpdatedState(isRefreshing)
    val currentOnRefresh by rememberUpdatedState(onRefresh)

    val pullOffsetPx = remember { Animatable(0f) }
    val pullThresholdPx = with(density) { 88.dp.toPx() }
    val maxPullPx = pullThresholdPx * 1.45f

    val isPullPastThreshold by remember(pullThresholdPx) {
        derivedStateOf { pullOffsetPx.value >= pullThresholdPx }
    }
    val pullProgress by remember(pullThresholdPx) {
        derivedStateOf { (pullOffsetPx.value / pullThresholdPx).coerceIn(0f, 1f) }
    }

    LaunchedEffect(isPullPastThreshold) {
        if (isPullPastThreshold && !currentIsRefreshing) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val pullUpConnection = remember(pullThresholdPx, maxPullPx) {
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
                if (currentIsRefreshing) return Offset.Zero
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
                val shouldRefresh = pullOffsetPx.value >= pullThresholdPx && !currentIsRefreshing
                if (shouldRefresh) {
                    currentOnRefresh()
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
        modifier = modifier.nestedScroll(pullUpConnection),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = -pullOffsetPx.value * 0.45f
                },
        ) {
            content()
        }

        if (pullOffsetPx.value > 1f) {
            PullUpToRefreshIndicator(
                progress = pullProgress,
                isPastThreshold = isPullPastThreshold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navBarBottom + 20.dp)
                    .graphicsLayer {
                        alpha = (pullProgress * 1.4f).coerceIn(0f, 1f)
                        translationY = (1f - pullProgress) * 28f
                    }
                    .testTag("feed_pull_up_indicator"),
            )
        }
    }
}

@Composable
private fun PullUpToRefreshIndicator(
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
        label = "pull_refresh_container",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isPastThreshold) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        label = "pull_refresh_content",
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

            Text(
                text = stringResource(
                    if (isPastThreshold) R.string.feed_pull_refresh_release else R.string.feed_pull_refresh_keep
                ),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

