package com.example.ui.navigation

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.AppContainer
import com.example.ai.ArticleSpeechController
import com.example.data.remote.RemoteFeedSearchResult
import com.example.ui.feed.BriefingNowPlayingOverlay
import com.example.ui.feed.FeedScreen
import com.example.ui.feed.FeedViewModel
import com.example.ui.preview.FeedPreviewScreen
import com.example.ui.preview.FeedPreviewViewModel
import com.example.ui.reader.ArticleReaderScreen
import com.example.ui.reader.ArticleReaderViewModel
import com.example.ui.saved.SavedScreen
import com.example.ui.saved.SavedViewModel
import com.example.ui.search.FeedSearchScreen
import com.example.ui.search.FeedSearchViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel

const val ROUTE_FEED = "feed"
const val ROUTE_SAVED = "saved"
const val ROUTE_SEARCH = "search"
const val ROUTE_SETTINGS = "settings"
const val ROUTE_FEED_PREVIEW = "feed_preview"
const val ROUTE_ARTICLE = "article"
private const val ARG_ARTICLE_ID = "articleId"
private const val ARG_FEED_URL = "feedUrl"
private const val ARG_FEED_TITLE = "feedTitle"
private const val ARG_SITE_URL = "siteUrl"
private const val ARG_ICON_URL = "iconUrl"

@Composable
fun DayfeedNavHost(appContainer: AppContainer) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val persistedReaderMode by appContainer.readerPreferences.selectedModeFlow.collectAsStateWithLifecycle(
        initialValue = appContainer.readerPreferences.cachedMode,
    )
    val persistedVoiceId by appContainer.readerPreferences.selectedVoiceIdFlow.collectAsStateWithLifecycle(
        initialValue = appContainer.readerPreferences.cachedVoiceId,
    )
    val briefingUiState by appContainer.briefingPlayer.uiState.collectAsStateWithLifecycle()
    val briefingSpeechState by appContainer.briefingPlayer.speechState.collectAsStateWithLifecycle()
    val briefingSystemVoices by appContainer.briefingPlayer.availableSystemVoices.collectAsStateWithLifecycle()
    val briefingPreviewingVoiceId by appContainer.briefingPlayer.previewingVoiceId.collectAsStateWithLifecycle()
    val briefingPreviewError by appContainer.briefingPlayer.previewError.collectAsStateWithLifecycle()
    var useVerticalArticleTransition by remember { mutableStateOf(false) }
    val navigateToFeedPreview: (RemoteFeedSearchResult) -> Unit = { result ->
        useVerticalArticleTransition = false
        val feedUrl = Uri.encode(result.feedUrl)
        val title = Uri.encode(result.title)
        val siteUrl = Uri.encode(result.siteUrl.orEmpty())
        val iconUrl = Uri.encode(result.iconUrl.orEmpty())
        navController.navigate(
            "$ROUTE_FEED_PREVIEW?$ARG_FEED_URL=$feedUrl&$ARG_FEED_TITLE=$title&$ARG_SITE_URL=$siteUrl&$ARG_ICON_URL=$iconUrl"
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = ROUTE_FEED,
            enterTransition = {
                fadeIn(animationSpec = tween(220)) +
                    slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260))
            },
            exitTransition = {
                fadeOut(animationSpec = tween(180))
            },
            popEnterTransition = {
                fadeIn(animationSpec = tween(220))
            },
            popExitTransition = {
                fadeOut(animationSpec = tween(180)) +
                    slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(240))
            },
        ) {
            composable(ROUTE_FEED) {
                val feedViewModel: FeedViewModel = viewModel(
                    factory = FeedViewModel.Factory(appContainer.repository)
                )
                FeedScreen(
                    viewModel = feedViewModel,
                    onOpenArticle = { id ->
                        useVerticalArticleTransition = false
                        navController.navigate("$ROUTE_ARTICLE/${Uri.encode(id)}")
                    },
                    onOpenSaved = {
                        navController.navigate(ROUTE_SAVED)
                    },
                    onOpenSearch = {
                        navController.navigate(ROUTE_SEARCH)
                    },
                    onOpenSettings = {
                        navController.navigate(ROUTE_SETTINGS)
                    },
                    onPreviewFeed = navigateToFeedPreview,
                    briefingUiState = briefingUiState,
                    briefingSpeechState = briefingSpeechState,
                    onOpenBriefing = { articles ->
                        appContainer.briefingPlayer.openOrStart(articles)
                    },
                    onConsumeBriefingScroll = appContainer.briefingPlayer::consumeScrollRequest,
                )
            }

        composable(ROUTE_SEARCH) {
            val searchViewModel: FeedSearchViewModel = viewModel(
                factory = FeedSearchViewModel.Factory(appContainer.repository)
            )
            FeedSearchScreen(
                viewModel = searchViewModel,
                onBack = { navController.popBackStack() },
                onPreviewFeed = navigateToFeedPreview,
            )
        }

        composable(ROUTE_SAVED) {
            val savedViewModel: SavedViewModel = viewModel(
                factory = SavedViewModel.Factory(appContainer.repository)
            )
            SavedScreen(
                viewModel = savedViewModel,
                onBack = { navController.popBackStack() },
                onOpenArticle = { id ->
                    useVerticalArticleTransition = false
                    navController.navigate("$ROUTE_ARTICLE/${Uri.encode(id)}")
                },
            )
        }

        composable(ROUTE_SETTINGS) {
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.Factory(
                    repository = appContainer.repository,
                    readerPreferences = appContainer.readerPreferences,
                    speechControllerFactory = {
                        ArticleSpeechController(
                            context = context.applicationContext,
                            initialVoiceId = appContainer.readerPreferences.cachedVoiceId,
                        )
                    },
                )
            )
            SettingsScreen(
                viewModel = settingsViewModel,
                onBack = { navController.popBackStack() },
                onSyncSuccess = {
                    navController.popBackStack()
                },
                onOpenSearch = {
                    navController.navigate(ROUTE_SEARCH)
                },
                onPreviewFeed = navigateToFeedPreview,
            )
        }

        composable(
            route = "$ROUTE_FEED_PREVIEW?$ARG_FEED_URL={$ARG_FEED_URL}&$ARG_FEED_TITLE={$ARG_FEED_TITLE}&$ARG_SITE_URL={$ARG_SITE_URL}&$ARG_ICON_URL={$ARG_ICON_URL}",
            arguments = listOf(
                navArgument(ARG_FEED_URL) { type = NavType.StringType; defaultValue = "" },
                navArgument(ARG_FEED_TITLE) { type = NavType.StringType; defaultValue = "" },
                navArgument(ARG_SITE_URL) { type = NavType.StringType; defaultValue = "" },
                navArgument(ARG_ICON_URL) { type = NavType.StringType; defaultValue = "" },
            ),
        ) { backStackEntry ->
            val feedUrl = remember(backStackEntry) {
                decodeNavArg(backStackEntry.arguments?.getString(ARG_FEED_URL).orEmpty())
            }
            val feedTitle = remember(backStackEntry) {
                backStackEntry.arguments?.getString(ARG_FEED_TITLE).orEmpty()
            }
            val siteUrl = remember(backStackEntry) {
                decodeNavArg(backStackEntry.arguments?.getString(ARG_SITE_URL).orEmpty())
                    .takeIf { it.isNotBlank() }
            }
            val iconUrl = remember(backStackEntry) {
                decodeNavArg(backStackEntry.arguments?.getString(ARG_ICON_URL).orEmpty())
                    .takeIf { it.isNotBlank() }
            }
            val previewViewModel: FeedPreviewViewModel = viewModel(
                key = feedUrl,
                factory = FeedPreviewViewModel.Factory(
                    feedUrl = feedUrl,
                    feedTitle = feedTitle,
                    siteUrl = siteUrl,
                    iconUrl = iconUrl,
                    repository = appContainer.repository,
                ),
            )
            FeedPreviewScreen(
                viewModel = previewViewModel,
                onBack = { navController.popBackStack() },
                onOpenArticle = { id ->
                    useVerticalArticleTransition = false
                    navController.navigate("$ROUTE_ARTICLE/${Uri.encode(id)}")
                },
            )
        }

        composable(
            route = "$ROUTE_ARTICLE/{$ARG_ARTICLE_ID}",
            arguments = listOf(navArgument(ARG_ARTICLE_ID) { type = NavType.StringType }),
            enterTransition = {
                if (useVerticalArticleTransition) {
                    fadeIn(animationSpec = tween(220)) +
                        slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Up, tween(280))
                } else {
                    fadeIn(animationSpec = tween(220)) +
                        slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260))
                }
            },
            exitTransition = {
                if (useVerticalArticleTransition) {
                    fadeOut(animationSpec = tween(180)) +
                        slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Up, tween(260))
                } else {
                    fadeOut(animationSpec = tween(180))
                }
            },
        ) { backStackEntry ->
            val rawId = backStackEntry.arguments?.getString(ARG_ARTICLE_ID).orEmpty()
            val articleId = remember(rawId) { Uri.decode(rawId) }
            val readerViewModel: ArticleReaderViewModel = viewModel(
                key = articleId,
                factory = ArticleReaderViewModel.Factory(
                    articleId = articleId,
                    repository = appContainer.repository,
                    summarizer = appContainer.summarizer,
                    speechControllerFactory = {
                        ArticleSpeechController(
                            context = context.applicationContext,
                            initialVoiceId = appContainer.readerPreferences.cachedVoiceId,
                        )
                    },
                    readerPreferences = appContainer.readerPreferences,
                    initialMode = persistedReaderMode,
                    initialVoiceId = persistedVoiceId,
                ),
            )
            ArticleReaderScreen(
                viewModel = readerViewModel,
                onBack = {
                    useVerticalArticleTransition = false
                    navController.popBackStack()
                },
                onOpenNextArticle = { nextId ->
                    useVerticalArticleTransition = true
                    navController.navigate("$ROUTE_ARTICLE/${Uri.encode(nextId)}") {
                        popUpTo("$ROUTE_ARTICLE/{$ARG_ARTICLE_ID}") { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onBeforePlayAudio = {
                    appContainer.briefingPlayer.pause()
                },
            )
        }
        }

        BriefingNowPlayingOverlay(
            uiState = briefingUiState,
            speechState = briefingSpeechState,
            systemVoices = briefingSystemVoices,
            previewingVoiceId = briefingPreviewingVoiceId,
            previewError = briefingPreviewError,
            onTogglePlayPause = appContainer.briefingPlayer::togglePlayPause,
            onSkipPrevious = appContainer.briefingPlayer::skipPrevious,
            onSkipNext = appContainer.briefingPlayer::skipNext,
            onRetry = appContainer.briefingPlayer::retryCurrent,
            onSelectVoice = appContainer.briefingPlayer::selectVoice,
            onLoadSystemVoices = appContainer.briefingPlayer::loadSystemVoices,
            onPreviewVoice = appContainer.briefingPlayer::previewVoice,
            onStopVoicePreview = appContainer.briefingPlayer::stopVoicePreview,
            onClearPreviewError = appContainer.briefingPlayer::clearPreviewError,
            onDismiss = appContainer.briefingPlayer::dismissSheet,
            onStopAndClose = appContainer.briefingPlayer::stopAndClose,
        )
    }
}

private fun decodeNavArg(raw: String): String {
    if (raw.startsWith("http://", ignoreCase = true) ||
        raw.startsWith("https://", ignoreCase = true)
    ) {
        return raw
    }
    return if (raw.startsWith("http%3A", ignoreCase = true) ||
        raw.startsWith("https%3A", ignoreCase = true)
    ) {
        Uri.decode(raw)
    } else {
        raw
    }
}
