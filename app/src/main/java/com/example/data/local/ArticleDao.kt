package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ArticleDao {

    @Query(
        """
        SELECT * FROM articles
        WHERE isLocalOnly = 0 AND isSaved = 0 AND (isRead = 0 OR id IN (:keepIds))
        ORDER BY publishedAtMillis DESC
        """
    )
    fun observeFeed(keepIds: List<String>): Flow<List<ArticleEntity>>

    @Query(
        """
        SELECT * FROM articles
        WHERE isLocalOnly = 0 AND isSaved = 0 AND isRead = 0
        ORDER BY publishedAtMillis DESC
        """
    )
    fun observeUnreadAndSaved(): Flow<List<ArticleEntity>>

    @Query(
        """
        SELECT * FROM articles
        WHERE isSaved = 1
        ORDER BY publishedAtMillis DESC
        """
    )
    fun observeSavedArticles(): Flow<List<ArticleEntity>>

    @Query("SELECT COUNT(*) FROM articles WHERE isSaved = 1")
    fun observeSavedCount(): Flow<Int>

    @Query("SELECT id FROM articles WHERE isSaved = 1")
    fun observeSavedIds(): Flow<List<String>>

    @Query("SELECT * FROM articles WHERE id = :id LIMIT 1")
    fun observeArticle(id: String): Flow<ArticleEntity?>

    @Query("SELECT * FROM articles WHERE id = :id LIMIT 1")
    suspend fun getArticle(id: String): ArticleEntity?

    @Query("SELECT * FROM articles WHERE id IN (:ids)")
    suspend fun getArticlesByIds(ids: List<String>): List<ArticleEntity>

    @Query("SELECT * FROM articles WHERE isLocalOnly = 0 AND (pendingReadSync = 1 OR pendingSaveSync = 1)")
    suspend fun getPendingSyncArticles(): List<ArticleEntity>

    @Query(
        """
        SELECT * FROM articles
        WHERE (imageUrl IS NULL OR imageUrl = '' OR imageUrl LIKE '%resize=%' OR imageUrl LIKE '%?w=%' OR imageUrl LIKE '%&w=%' OR imageUrl LIKE '%fit=%')
          AND (url != '' OR rawContentHtml != '')
        ORDER BY publishedAtMillis DESC
        LIMIT :limit
        """
    )
    suspend fun getArticlesMissingImages(limit: Int = 30): List<ArticleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArticles(articles: List<ArticleEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertArticleIfMissing(article: ArticleEntity): Long

    @Query("UPDATE articles SET isRead = 1, pendingReadSync = :pendingSync, updatedAtMillis = :now WHERE id = :id")
    suspend fun markRead(id: String, pendingSync: Boolean, now: Long = System.currentTimeMillis())

    @Query("UPDATE articles SET isSaved = :isSaved, pendingSaveSync = :pendingSync, updatedAtMillis = :now WHERE id = :id")
    suspend fun setSaved(id: String, isSaved: Boolean, pendingSync: Boolean, now: Long = System.currentTimeMillis())

    @Query("UPDATE articles SET pendingReadSync = 0 WHERE id = :id")
    suspend fun clearPendingReadSync(id: String)

    @Query("UPDATE articles SET pendingSaveSync = 0 WHERE id = :id")
    suspend fun clearPendingSaveSync(id: String)

    @Query("UPDATE articles SET imageUrl = :imageUrl, updatedAtMillis = :now WHERE id = :id AND (imageUrl IS NULL OR imageUrl = '')")
    suspend fun updateImageUrl(
        id: String,
        imageUrl: String,
        now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE articles SET imageUrl = :imageUrl, updatedAtMillis = :now WHERE id = :id")
    suspend fun upgradeImageUrl(
        id: String,
        imageUrl: String,
        now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE articles SET parsedContentJson = :json, parsedPlainText = :plainText, updatedAtMillis = :now WHERE id = :id")
    suspend fun saveParsedContent(
        id: String,
        json: String,
        plainText: String,
        now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE articles SET summaryBulletsJson = :summaryJson, updatedAtMillis = :now WHERE id = :id")
    suspend fun saveSummary(
        id: String,
        summaryJson: String,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        """
        DELETE FROM articles
        WHERE isLocalOnly = 0
          AND isRead = 1
          AND isSaved = 0
          AND pendingReadSync = 0
          AND pendingSaveSync = 0
          AND id NOT IN (:activeIds)
        """
    )
    suspend fun pruneOldReadArticles(activeIds: List<String>)

    @Query(
        """
        DELETE FROM articles
        WHERE isLocalOnly = 0
          AND isRead = 1
          AND isSaved = 0
          AND pendingReadSync = 0
          AND pendingSaveSync = 0
        """
    )
    suspend fun pruneAllUnpinnedReadArticles()

    @Query(
        """
        DELETE FROM articles
        WHERE isLocalOnly = 0
          AND isSaved = 0
          AND pendingReadSync = 0
          AND pendingSaveSync = 0
          AND id NOT IN (:activeIds)
        """
    )
    suspend fun pruneRemovedArticles(activeIds: List<String>)

    @Query(
        """
        DELETE FROM articles
        WHERE isLocalOnly = 0
          AND isSaved = 0
          AND pendingReadSync = 0
          AND pendingSaveSync = 0
        """
    )
    suspend fun pruneAllUnpinnedArticles()

    @Query("DELETE FROM articles")
    suspend fun deleteAll()
}
