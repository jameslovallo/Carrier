package com.example

import android.app.Application
import android.content.Context
import com.example.ai.ArticleSummarizer
import com.example.ai.BriefingPlayerController
import com.example.ai.GeminiApiSummarizer
import com.example.ai.ensureFirebaseAppInitialized
import com.example.data.local.CredentialStore
import com.example.data.local.DayfeedDatabase
import com.example.data.local.ReaderPreferences
import com.example.data.parser.ArticleContentParser
import com.example.data.remote.FreshRssClient
import com.example.data.repository.ArticleRepository
import com.example.sync.FreshRssSyncWorker

class AppContainer(context: Context) {
    private val database: DayfeedDatabase = DayfeedDatabase.getInstance(context)
    val credentialStore: CredentialStore = CredentialStore(context)
    val readerPreferences: ReaderPreferences = ReaderPreferences(context)
    val freshRssClient: FreshRssClient = FreshRssClient()
    val contentParser: ArticleContentParser = ArticleContentParser()
    val summarizer: ArticleSummarizer = GeminiApiSummarizer(context.applicationContext)
    val repository: ArticleRepository = ArticleRepository(
        articleDao = database.articleDao(),
        credentialStore = credentialStore,
        freshRssClient = freshRssClient,
        contentParser = contentParser,
    )
    val briefingPlayer: BriefingPlayerController = BriefingPlayerController(
        context = context.applicationContext,
        repository = repository,
        summarizer = summarizer,
        readerPreferences = readerPreferences,
    )
}

class DayfeedApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        ensureFirebaseAppInitialized(this)
        container = AppContainer(this)
        FreshRssSyncWorker.schedulePeriodicSync(this)
    }
}
