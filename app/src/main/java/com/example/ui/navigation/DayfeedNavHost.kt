package com.example.ui.navigation

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.AppContainer
import com.example.ai.ArticleSpeechController
import com.example.ai.GeminiNanoSummarizer
import com.example.ui.feed.FeedScreen
import com.example.ui.feed.FeedViewModel
import com.example.ui.reader.ArticleReaderScreen
import com.example.ui.reader.ArticleReaderViewModel
import com.example.ui.saved.SavedScreen
import com.example.ui.saved.SavedViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel

const val ROUTE_FEED = "feed"
const val ROUTE_SAVED = "saved"
const val ROUTE_SETTINGS = "settings"
const val ROUTE_ARTICLE = "article"
private const val ARG_ARTICLE_ID = "articleId"

@Composable
fun DayfeedNavHost(appContainer: AppContainer) {
    val navController = rememberNavController()
    val context = LocalContext.current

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
                    navController.navigate("$ROUTE_ARTICLE/${Uri.encode(id)}")
                },
                onOpenSaved = {
                    navController.navigate(ROUTE_SAVED)
                },
                onOpenSettings = {
                    navController.navigate(ROUTE_SETTINGS)
                },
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
                    navController.navigate("$ROUTE_ARTICLE/${Uri.encode(id)}")
                },
            )
        }

        composable(ROUTE_SETTINGS) {
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.Factory(appContainer.repository)
            )
            SettingsScreen(
                viewModel = settingsViewModel,
                onBack = { navController.popBackStack() },
                onSyncSuccess = {
                    navController.popBackStack()
                },
            )
        }

        composable(
            route = "$ROUTE_ARTICLE/{$ARG_ARTICLE_ID}",
            arguments = listOf(navArgument(ARG_ARTICLE_ID) { type = NavType.StringType }),
        ) { backStackEntry ->
            val rawId = backStackEntry.arguments?.getString(ARG_ARTICLE_ID).orEmpty()
            val articleId = remember(rawId) { Uri.decode(rawId) }
            val readerViewModel: ArticleReaderViewModel = viewModel(
                key = articleId,
                factory = ArticleReaderViewModel.Factory(
                    articleId = articleId,
                    repository = appContainer.repository,
                    summarizer = GeminiNanoSummarizer(context.applicationContext),
                    speechController = ArticleSpeechController(context.applicationContext),
                ),
            )
            ArticleReaderScreen(
                viewModel = readerViewModel,
                onBack = { navController.popBackStack() },
            )
        }
    }
}
