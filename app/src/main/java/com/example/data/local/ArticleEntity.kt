package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "articles")
data class ArticleEntity(
    @PrimaryKey val id: String,
    val title: String,
    val url: String,
    val imageUrl: String?,
    val publisher: String,
    val publishedAtMillis: Long,
    val rawContentHtml: String,
    val parsedContentJson: String? = null,
    val parsedPlainText: String? = null,
    val summaryBulletsJson: String? = null,
    val isRead: Boolean = false,
    val isSaved: Boolean = false,
    val pendingReadSync: Boolean = false,
    val pendingSaveSync: Boolean = false,
    val isLocalOnly: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis(),
)
