package com.example.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImagePainter
import coil.compose.SubcomposeAsyncImage
import coil.compose.SubcomposeAsyncImageContent
import coil.request.ImageRequest
import com.example.R
import com.example.ai.ReaderVoices
import com.example.data.remote.RemoteFeedSearchResult
import com.example.data.remote.RemoteSubscription
import com.example.data.remote.isGoogleNewsUrl
import com.example.ui.components.VoicePickerSheet
import com.example.ui.util.systemBottomInset
import com.example.ui.util.systemTopInset
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onSyncSuccess: () -> Unit,
    onOpenSearch: () -> Unit = {},
    onPreviewFeed: (RemoteFeedSearchResult) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val systemVoices = viewModel.availableSystemVoices?.collectAsStateWithLifecycle()?.value.orEmpty()
    val voicesLoaded = viewModel.voicesLoaded?.collectAsStateWithLifecycle()?.value ?: false
    val previewingVoiceId = viewModel.previewingVoiceId?.collectAsStateWithLifecycle()?.value
    val previewError = viewModel.previewError?.collectAsStateWithLifecycle()?.value
    val focusManager = LocalFocusManager.current
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var pendingUnsubscribe by remember { mutableStateOf<RemoteSubscription?>(null) }
    val selectedVoiceName = remember(uiState.selectedVoiceId, systemVoices) {
        ReaderVoices.displayNameFor(uiState.selectedVoiceId, systemVoices)
    }

    val statusBarTop = systemTopInset()
    val navBarBottom = systemBottomInset()

    LaunchedEffect(uiState.isAuthenticated) {
        if (uiState.isAuthenticated) {
            viewModel.loadSubscriptions()
        }
    }

    LaunchedEffect(uiState.shouldNavigateBackAfterLogin) {
        if (uiState.shouldNavigateBackAfterLogin) {
            viewModel.consumeLoginNavigation()
            onSyncSuccess()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(top = statusBarTop + 8.dp, bottom = navBarBottom + 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("settings_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                    )
                }
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }

            if (!uiState.isInitialized) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (uiState.isAuthenticated) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    ConnectedServerCard(
                        serverUrl = uiState.connectedServerUrl,
                        username = uiState.connectedUsername,
                        serverIconUrl = uiState.serverIconUrl,
                        isSyncing = uiState.isSyncing,
                        syncSucceeded = uiState.syncSucceeded,
                        errorMessage = uiState.errorMessage,
                        onSync = viewModel::sync,
                        onLogout = { showLogoutDialog = true },
                    )

                    SubscriptionsCard(
                        subscriptions = uiState.subscriptions,
                        isLoading = uiState.isLoadingSubscriptions,
                        errorMessage = uiState.subscriptionsError,
                        removingIds = uiState.removingSubscriptionIds,
                        onAdd = onOpenSearch,
                        onRetry = viewModel::loadSubscriptions,
                        onRemove = { pendingUnsubscribe = it },
                    )

                    ReaderVoiceCard(
                        selectedVoiceName = selectedVoiceName,
                        onClick = {
                            viewModel.clearPreviewError()
                            viewModel.loadSystemVoices()
                            showVoiceSheet = true
                        },
                    )
                }
            } else {
                LoginForm(
                    uiState = uiState,
                    passwordVisible = passwordVisible,
                    onTogglePassword = { passwordVisible = !passwordVisible },
                    onServerUrlChange = viewModel::onServerUrlChange,
                    onUsernameChange = viewModel::onUsernameChange,
                    onApiPasswordChange = viewModel::onApiPasswordChange,
                    onSync = {
                        focusManager.clearFocus()
                        viewModel.sync()
                    },
                )
                Box(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                ) {
                    ReaderVoiceCard(
                        selectedVoiceName = selectedVoiceName,
                        onClick = {
                            viewModel.clearPreviewError()
                            viewModel.loadSystemVoices()
                            showVoiceSheet = true
                        },
                    )
                }
            }
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(stringResource(R.string.settings_logout_dialog_title)) },
            text = { Text(stringResource(R.string.settings_logout_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutDialog = false
                        viewModel.logout()
                    },
                    modifier = Modifier.testTag("settings_confirm_logout_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_logout_button),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }

    val subToRemove = pendingUnsubscribe
    if (subToRemove != null) {
        AlertDialog(
            onDismissRequest = { pendingUnsubscribe = null },
            title = { Text(stringResource(R.string.settings_unsubscribe_dialog_title)) },
            text = {
                Text(stringResource(R.string.settings_unsubscribe_dialog_body, subToRemove.title))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingUnsubscribe = null
                        viewModel.removeSubscription(subToRemove)
                    },
                    modifier = Modifier.testTag("settings_confirm_unsubscribe_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_remove),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnsubscribe = null }) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }

    if (uiState.showAddSubscriptionSheet) {
        val existingFeedUrls = remember(uiState.subscriptions) {
            uiState.subscriptions.map { it.url.trimEnd('/').lowercase() }.toSet()
        }
        AddSubscriptionBottomSheet(
            query = uiState.feedSearchQuery,
            results = uiState.feedSearchResults,
            isSearching = uiState.isSearchingFeeds,
            hasSearched = uiState.hasSearchedFeeds,
            errorMessage = uiState.feedSearchError,
            existingFeedUrls = existingFeedUrls,
            subscribingFeedUrls = uiState.subscribingFeedUrls,
            subscribedFeedUrls = uiState.subscribedFeedUrls,
            onQueryChange = viewModel::onFeedSearchQueryChange,
            onSearch = viewModel::searchFeeds,
            onPreviewFeed = onPreviewFeed,
            onSubscribe = viewModel::subscribeToFeed,
            onDismiss = viewModel::dismissAddSubscriptionSheet,
        )
    }
    if (showVoiceSheet) {
        val sampleText = stringResource(R.string.reader_voice_sample_text)
        VoicePickerSheet(
            selectedVoiceId = uiState.selectedVoiceId,
            systemVoices = systemVoices,
            voicesLoaded = voicesLoaded,
            previewingVoiceId = previewingVoiceId,
            previewError = previewError,
            onSelectVoice = viewModel::selectVoice,
            onPreviewVoice = { voiceId -> viewModel.previewVoice(voiceId, sampleText) },
            onDismiss = {
                viewModel.stopVoicePreview()
                viewModel.clearPreviewError()
                showVoiceSheet = false
            },
        )
    }
}

@Composable
private fun ReaderVoiceCard(
    selectedVoiceName: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .testTag("settings_reader_voice_card"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                Icon(
                    imageVector = Icons.Rounded.RecordVoiceOver,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_reader_voice_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = selectedVoiceName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConnectedServerCard(
    serverUrl: String,
    username: String,
    serverIconUrl: String?,
    isSyncing: Boolean,
    syncSucceeded: Boolean,
    errorMessage: String?,
    onSync: () -> Unit,
    onLogout: () -> Unit,
) {
    val displayHost = remember(serverUrl) {
        val parsed = serverUrl.toHttpUrlOrNull()
        if (parsed != null) {
            val path = parsed.encodedPath.trimEnd('/')
            parsed.host + if (path.isNotBlank() && path != "/") path else ""
        } else {
            serverUrl
        }
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_server_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                RemoteSiteIcon(
                    iconUrl = serverIconUrl,
                    contentDescription = stringResource(R.string.cd_server_icon),
                    size = 48.dp,
                    cornerRadius = 14.dp,
                    fallbackLetter = null,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = displayHost,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (username.isNotBlank()) {
                        Text(
                            text = username,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (syncSucceeded && !isSyncing) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.settings_synced_success),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            val errorText = resolveSettingsErrorText(errorMessage)
            if (errorText != null) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("settings_error_text"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onSync,
                    enabled = !isSyncing,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("settings_sync_button"),
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.settings_sync_button),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                OutlinedButton(
                    onClick = onLogout,
                    enabled = !isSyncing,
                    shape = CircleShape,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("settings_logout_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Logout,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.settings_logout_button),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionsCard(
    subscriptions: List<RemoteSubscription>,
    isLoading: Boolean,
    errorMessage: String?,
    removingIds: Set<String>,
    onAdd: () -> Unit,
    onRetry: () -> Unit,
    onRemove: (RemoteSubscription) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_subscriptions_card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.settings_subscriptions_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                IconButton(
                    onClick = onAdd,
                    modifier = Modifier.testTag("add_subscription_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.cd_add_subscription),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (errorMessage != null && subscriptions.isNotEmpty()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )

            when {
                isLoading && subscriptions.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(26.dp))
                    }
                }

                errorMessage != null && subscriptions.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = onRetry) {
                            Text(stringResource(R.string.settings_subscriptions_retry))
                        }
                    }
                }

                subscriptions.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.settings_subscriptions_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                    )
                }

                else -> {
                    subscriptions.forEachIndexed { index, sub ->
                        SubscriptionRow(
                            subscription = sub,
                            isRemoving = sub.id in removingIds,
                            onRemove = { onRemove(sub) },
                        )
                        if (index < subscriptions.lastIndex) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                modifier = Modifier.padding(start = 66.dp, end = 20.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun SubscriptionRow(
    subscription: RemoteSubscription,
    isRemoving: Boolean,
    onRemove: () -> Unit,
) {
    val unreadCd = stringResource(R.string.cd_unread_count, subscription.unreadCount)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
            .testTag("subscription_row_${subscription.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RemoteSiteIcon(
            iconUrl = subscription.iconUrl,
            contentDescription = stringResource(R.string.cd_subscription_icon, subscription.title),
            size = 32.dp,
            cornerRadius = 8.dp,
            fallbackLetter = subscription.title.firstOrNull()?.uppercase(),
            localIconRes = bundledIconResForFeed(
                subscription.url,
                subscription.htmlUrl,
                subscription.iconUrl,
            ),
        )

        Spacer(modifier = Modifier.width(14.dp))

        Text(
            text = subscription.title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Spacer(modifier = Modifier.width(10.dp))

        if (subscription.unreadCount > 0) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.semantics { contentDescription = unreadCd },
            ) {
                Text(
                    text = subscription.unreadCount.toString(),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
        } else {
            Text(
                text = "0",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 6.dp)
                    .semantics { contentDescription = unreadCd },
            )
        }

        IconButton(
            onClick = onRemove,
            enabled = !isRemoving,
            modifier = Modifier.testTag("remove_subscription_${subscription.id}"),
        ) {
            if (isRemoving) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(
                        R.string.cd_remove_subscription,
                        subscription.title,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@DrawableRes
internal fun bundledIconResForFeed(vararg urls: String?): Int? {
    return if (urls.any { isGoogleNewsUrl(it) }) {
        R.drawable.img_google_news_1797800708767
    } else {
        null
    }
}

@Composable
internal fun RemoteSiteIcon(
    iconUrl: String?,
    contentDescription: String,
    size: Dp,
    cornerRadius: Dp,
    fallbackLetter: String?,
    @DrawableRes localIconRes: Int? = null,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (localIconRes != null) {
            Image(
                painter = painterResource(id = localIconRes),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (!iconUrl.isNullOrBlank()) {
            SubcomposeAsyncImage(
                model = remember(iconUrl, context) {
                    ImageRequest.Builder(context)
                        .data(iconUrl)
                        .crossfade(true)
                        .build()
                },
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            ) {
                if (painter.state is AsyncImagePainter.State.Success) {
                    SubcomposeAsyncImageContent()
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        SiteIconFallback(fallbackLetter = fallbackLetter, iconSize = size * 0.55f)
                    }
                }
            }
        } else {
            SiteIconFallback(fallbackLetter = fallbackLetter, iconSize = size * 0.55f)
        }
    }
}

@Composable
private fun SiteIconFallback(
    fallbackLetter: String?,
    iconSize: Dp,
) {
    if (!fallbackLetter.isNullOrBlank()) {
        Text(
            text = fallbackLetter,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Icon(
            imageVector = Icons.Outlined.RssFeed,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun LoginForm(
    uiState: SettingsUiState,
    passwordVisible: Boolean,
    onTogglePassword: () -> Unit,
    onServerUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onApiPasswordChange: (String) -> Unit,
    onSync: () -> Unit,
) {
    Column(
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        OutlinedTextField(
            value = uiState.serverUrl,
            onValueChange = onServerUrlChange,
            label = { Text(stringResource(R.string.settings_server_url)) },
            placeholder = { Text(stringResource(R.string.settings_server_url_hint)) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_server_url_input"),
        )

        OutlinedTextField(
            value = uiState.username,
            onValueChange = onUsernameChange,
            label = { Text(stringResource(R.string.settings_username)) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_username_input"),
        )

        OutlinedTextField(
            value = uiState.apiPassword,
            onValueChange = onApiPasswordChange,
            label = { Text(stringResource(R.string.settings_api_password)) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            visualTransformation = if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                IconButton(onClick = onTogglePassword) {
                    Icon(
                        imageVector = if (passwordVisible) {
                            Icons.Filled.VisibilityOff
                        } else {
                            Icons.Filled.Visibility
                        },
                        contentDescription = stringResource(R.string.cd_toggle_password),
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSync() }),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_password_input"),
        )

        val errorText = resolveSettingsErrorText(uiState.errorMessage)
        if (errorText != null) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("settings_error_text"),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Button(
            onClick = onSync,
            enabled = !uiState.isSyncing,
            shape = RoundedCornerShape(50),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .testTag("settings_sync_button"),
        ) {
            if (uiState.isSyncing) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Text(
                    text = stringResource(R.string.settings_sync_button),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun resolveSettingsErrorText(errorMessage: String?): String? {
    return when (errorMessage) {
        null -> null
        "missing_fields" -> stringResource(R.string.settings_error_missing_fields)
        "invalid_url" -> stringResource(R.string.settings_error_invalid_url)
        "auth_error" -> stringResource(R.string.settings_error_auth)
        else -> stringResource(R.string.settings_error_network, errorMessage)
    }
}
