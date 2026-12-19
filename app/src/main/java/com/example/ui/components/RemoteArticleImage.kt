package com.example.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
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

/**
 * Loads a remote article image without ever reserving an empty placeholder box if the image
 * fails to load, times out, or resolves to a tiny tracking pixel.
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
) {
    val cleanUrl = imageUrl?.trim().orEmpty()
    if (cleanUrl.isEmpty()) return

    val context = LocalContext.current
    var isLoaded by remember(cleanUrl) { mutableStateOf(false) }
    var isFailed by remember(cleanUrl) { mutableStateOf(false) }

    if (isFailed) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(),
    ) {
        val imageModifier = if (isLoaded) {
            Modifier
                .fillMaxWidth()
                .then(if (fillNaturalHeight) Modifier else Modifier.aspectRatio(aspectRatio))
                .clip(RoundedCornerShape(cornerRadius))
        } else {
            // Keep a minimal measurable height with explicit Coil request size so Coil starts
            // fetching without rendering an empty placeholder card on screen.
            Modifier
                .fillMaxWidth()
                .height(0.dp)
        }

        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(cleanUrl)
                .size(1200, 750)
                .crossfade(true)
                .build(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            onSuccess = { state ->
                val drawable = state.result.drawable
                val w = drawable.intrinsicWidth
                val h = drawable.intrinsicHeight
                if (w in 1..79 || h in 1..79) {
                    isFailed = true
                } else {
                    isLoaded = true
                }
            },
            onError = {
                isFailed = true
            },
            modifier = imageModifier,
        )

        if (isLoaded && bottomSpacing > 0.dp) {
            Spacer(modifier = Modifier.height(bottomSpacing))
        }
    }
}
