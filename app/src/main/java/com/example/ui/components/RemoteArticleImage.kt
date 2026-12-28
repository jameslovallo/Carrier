package com.example.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.parser.ArticleContentParser
import java.util.concurrent.ConcurrentHashMap

private val failedArticleImageUrls: MutableSet<String> = ConcurrentHashMap.newKeySet()

/**
 * Loads a remote article image without ever leaving a broken placeholder when an image fails
 * to load, times out, or resolves to a tiny tracking pixel.
 *
 * When [animateIn] is `true` (article reader views), the container animates smoothly from 0 height
 * with a crossfade once decoded. When `false` (feed lists), the final aspect-ratio bounds are
 * reserved immediately with no size animation or crossfade to prevent layout shift and keep scroll
 * positions stable across navigation.
 */
@Composable
fun RemoteArticleImage(
    imageUrl: String?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    aspectRatio: Float = 16f / 10f,
    bottomSpacing: Dp = 0.dp,
    fillNaturalHeight: Boolean = false,
    animateIn: Boolean = true,
) {
    val cleanUrl = remember(imageUrl) {
        imageUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
            .orEmpty()
    }
    if (cleanUrl.isEmpty()) return

    val context = LocalContext.current
    var isLoaded by remember(cleanUrl) { mutableStateOf(false) }
    var isFailed by remember(cleanUrl) { mutableStateOf(cleanUrl in failedArticleImageUrls) }

    if (isFailed) return

    val reserveSpaceImmediately = !animateIn && !fillNaturalHeight

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (animateIn) Modifier.animateContentSize() else Modifier),
    ) {
        val imageModifier = if (isLoaded || reserveSpaceImmediately) {
            Modifier
                .fillMaxWidth()
                .then(if (fillNaturalHeight) Modifier else Modifier.aspectRatio(aspectRatio))
                .clip(RoundedCornerShape(cornerRadius))
                .then(
                    if (reserveSpaceImmediately && !isLoaded) {
                        Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)
                    } else {
                        Modifier
                    }
                )
        } else {
            // Keep a minimal measurable height with explicit Coil request size so Coil starts
            // fetching without rendering an empty placeholder card on screen.
            Modifier
                .fillMaxWidth()
                .height(0.dp)
        }

        AsyncImage(
            model = remember(cleanUrl, animateIn, context) {
                ImageRequest.Builder(context)
                    .data(cleanUrl)
                    .size(1920, 1200)
                    .crossfade(animateIn)
                    .build()
            },
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            onSuccess = { state ->
                val drawable = state.result.drawable
                val w = drawable.intrinsicWidth
                val h = drawable.intrinsicHeight
                if (w in 1..79 || h in 1..79) {
                    failedArticleImageUrls.add(cleanUrl)
                    isFailed = true
                } else {
                    isLoaded = true
                }
            },
            onError = {
                failedArticleImageUrls.add(cleanUrl)
                isFailed = true
            },
            modifier = imageModifier,
        )

        if ((isLoaded || reserveSpaceImmediately) && bottomSpacing > 0.dp) {
            Spacer(modifier = Modifier.height(bottomSpacing))
        }
    }
}
