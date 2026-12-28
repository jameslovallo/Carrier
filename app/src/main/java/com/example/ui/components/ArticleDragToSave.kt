package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.local.ArticleEntity
import com.example.data.parser.ArticleContentParser
import kotlin.math.roundToInt

@Stable
class ArticleDragController(
    private val dropSlopPx: Float,
) {
    var draggingArticle by mutableStateOf<ArticleEntity?>(null)
        private set
    var pointerInRoot by mutableStateOf(Offset.Zero)
        private set
    var isOverDropTarget by mutableStateOf(false)
        private set
    var dropPulseTick by mutableIntStateOf(0)
        private set

    var rootOriginInRoot: Offset = Offset.Zero
    var dropTargetBoundsInRoot: Rect = Rect.Zero

    val isDragging: Boolean
        get() = draggingArticle != null

    fun startDrag(article: ArticleEntity, startPointerInRoot: Offset) {
        draggingArticle = article
        pointerInRoot = startPointerInRoot
        isOverDropTarget = isInsideDropZone(startPointerInRoot)
    }

    /** Returns true when transitioning from outside to inside the drop target zone. */
    fun updateDrag(currentPointerInRoot: Offset): Boolean {
        pointerInRoot = currentPointerInRoot
        val nowInside = isInsideDropZone(currentPointerInRoot)
        val entered = !isOverDropTarget && nowInside
        isOverDropTarget = nowInside
        return entered
    }

    fun endDrag(): ArticleEntity? {
        val dropped = if (isOverDropTarget) draggingArticle else null
        if (dropped != null) {
            dropPulseTick++
        }
        draggingArticle = null
        isOverDropTarget = false
        return dropped
    }

    fun cancelDrag() {
        draggingArticle = null
        isOverDropTarget = false
    }

    private fun isInsideDropZone(point: Offset): Boolean {
        if (dropTargetBoundsInRoot.isEmpty) return false
        return dropTargetBoundsInRoot.inflate(dropSlopPx).contains(point)
    }
}

@Composable
fun rememberArticleDragController(): ArticleDragController {
    val dropSlopPx = with(LocalDensity.current) { 32.dp.toPx() }
    return remember(dropSlopPx) { ArticleDragController(dropSlopPx) }
}

@Composable
fun Modifier.dragToSaveSource(
    article: ArticleEntity,
    controller: ArticleDragController?,
    onDropArticle: ((ArticleEntity) -> Unit)?,
): Modifier {
    if (controller == null || onDropArticle == null) return this

    val haptic = LocalHapticFeedback.current
    val currentArticle by rememberUpdatedState(article)
    val currentOnDrop by rememberUpdatedState(onDropArticle)
    var rowOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    return this
        .onGloballyPositioned { coordinates ->
            rowOriginInRoot = coordinates.positionInRoot()
        }
        .pointerInput(article.id, controller) {
            var currentPointer = Offset.Zero
            detectDragGesturesAfterLongPress(
                onDragStart = { localOffset ->
                    currentPointer = rowOriginInRoot + localOffset
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    controller.startDrag(currentArticle, currentPointer)
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    currentPointer += dragAmount
                    if (controller.updateDrag(currentPointer)) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                },
                onDragEnd = {
                    val dropped = controller.endDrag()
                    if (dropped != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentOnDrop(dropped)
                    }
                },
                onDragCancel = {
                    controller.cancelDrag()
                },
            )
        }
}

@Composable
fun SavedDropFab(
    savedCount: Int,
    dragController: ArticleDragController,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDragging = dragController.isDragging
    val isOverTarget = dragController.isOverDropTarget
    val pulseScale = remember { Animatable(1f) }

    LaunchedEffect(dragController.dropPulseTick) {
        if (dragController.dropPulseTick > 0) {
            pulseScale.snapTo(1.24f)
            pulseScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        }
    }

    val targetScale = when {
        isOverTarget -> 1.2f
        isDragging -> 1.07f
        else -> 1f
    }
    val dragScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "saved_fab_scale",
    )

    val containerColor by animateColorAsState(
        targetValue = if (isOverTarget) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        label = "saved_fab_container",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isOverTarget) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        },
        label = "saved_fab_content",
    )

    val savedContentDescription = if (savedCount > 0) {
        stringResource(R.string.cd_saved_articles_count, savedCount)
    } else {
        stringResource(R.string.cd_saved_articles)
    }

    FloatingActionButton(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        containerColor = containerColor,
        contentColor = contentColor,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = if (isOverTarget) 8.dp else 4.dp,
            pressedElevation = 6.dp,
        ),
        modifier = modifier
            .onGloballyPositioned { coordinates ->
                dragController.dropTargetBoundsInRoot = coordinates.boundsInRoot()
            }
            .graphicsLayer {
                val combinedScale = dragScale * pulseScale.value
                scaleX = combinedScale
                scaleY = combinedScale
            }
            .semantics { contentDescription = savedContentDescription }
            .testTag("saved_folder_fab"),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = if (isOverTarget) {
                    Icons.Outlined.FolderOpen
                } else {
                    Icons.Outlined.Folder
                },
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.fillMaxSize(),
            )
            if (savedCount > 0 && !isOverTarget) {
                val badgeText = if (savedCount > 99) "99+" else savedCount.toString()
                val badgeFontSize = when {
                    savedCount > 99 -> 7.5.sp
                    savedCount >= 10 -> 9.sp
                    else -> 10.5.sp
                }
                Text(
                    text = badgeText,
                    color = contentColor,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = badgeFontSize,
                        lineHeight = badgeFontSize,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = if (savedCount >= 10) (-0.3).sp else 0.sp,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .offset(y = 1.5.dp)
                        .testTag("saved_folder_badge"),
                )
            }
        }
    }
}

@Composable
fun DraggedArticleOverlay(
    controller: ArticleDragController,
    modifier: Modifier = Modifier,
) {
    val article = controller.draggingArticle ?: return
    val density = LocalDensity.current
    val context = LocalContext.current
    val isOverTarget = controller.isOverDropTarget

    val cardScale by animateFloatAsState(
        targetValue = if (isOverTarget) 0.72f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "drag_preview_scale",
    )
    val cardRotation by animateFloatAsState(
        targetValue = if (isOverTarget) -3f else 0f,
        label = "drag_preview_rotation",
    )

    val containerColor by animateColorAsState(
        targetValue = if (isOverTarget) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "drag_preview_bg",
    )

    val localPointer = controller.pointerInRoot - controller.rootOriginInRoot
    val cardWidthPx = with(density) { 260.dp.toPx() }
    val verticalLiftPx = with(density) { 64.dp.toPx() }
    val cleanImageUrl = remember(article.imageUrl) {
        article.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { ArticleContentParser.upgradeThumbnailUrl(it) }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = containerColor,
            shadowElevation = 10.dp,
            tonalElevation = 4.dp,
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = (localPointer.x - cardWidthPx / 2f).roundToInt(),
                        y = (localPointer.y - verticalLiftPx).roundToInt(),
                    )
                }
                .graphicsLayer {
                    scaleX = cardScale
                    scaleY = cardScale
                    rotationZ = cardRotation
                    alpha = if (isOverTarget) 0.92f else 0.97f
                }
                .widthIn(max = 260.dp)
                .testTag("dragged_article_preview"),
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (cleanImageUrl != null) {
                    AsyncImage(
                        model = remember(cleanImageUrl, context) {
                            ImageRequest.Builder(context)
                                .data(cleanImageUrl)
                                .size(256, 256)
                                .build()
                        },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isOverTarget) {
                            stringResource(R.string.drag_drop_to_save)
                        } else {
                            article.title
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isOverTarget) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!isOverTarget) {
                        Text(
                            text = article.publisher,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(2.dp))
            }
        }
    }
}
