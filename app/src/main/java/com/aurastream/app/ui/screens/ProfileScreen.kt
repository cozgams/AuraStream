package com.aurastream.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.BuildConfig
import com.aurastream.app.R
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.DownloadQuality
import com.aurastream.app.data.EpisodeReminder
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.PrimaryTab
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.AuraBannerAd
import com.aurastream.app.ui.components.AuraProfileAvatar
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.DramaPosterCard
import com.aurastream.app.ui.components.EmptyStateBox
import com.aurastream.app.ui.components.ProfileAvatarColorPreset
import com.aurastream.app.ui.components.ProfileAvatarPreset
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.components.formatCountLabel
import com.aurastream.app.ui.components.pruneUnusedAvatarFiles
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.components.savePickedAvatarToLocalFile
import com.aurastream.app.ui.theme.GoogleBrandColors
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale


private fun isPlaceholderDramaTitle(title: String?): Boolean {
    val l = title.orEmpty().trim().lowercase(Locale.ROOT)
    return l.isEmpty() || l == "short drama" || l == "short dramas" || l == "untitled"
}

private fun resolveProfileKnownCards(uiState: AuraUiState): List<VideoCard> {
    val histCards = uiState.history.map { prog ->
        VideoCard(
            id = prog.id,
            title = prog.title,
            cover = prog.cover,
            tags = prog.tags,
            episodeCount = prog.episodeCount.coerceAtLeast(prog.ep),
            totalEpisodes = prog.episodeCount.coerceAtLeast(prog.ep),
            isFinished = prog.isFinished
        )
    }
    val offlineCards = uiState.offlineEpisodes.groupBy { it.videoId }.mapNotNull { (vid, eps) ->
        val first = eps.firstOrNull() ?: return@mapNotNull null
        val maxEp = eps.maxOf { it.epNum }.coerceAtLeast(1)
        val catalogMatch = uiState.knownVideos[vid]
            ?: uiState.homeCatalog.firstOrNull { it.id == vid }
            ?: uiState.shortDramas.firstOrNull { it.id == vid }
            ?: uiState.animeDramas.firstOrNull { it.id == vid }
        val bestCover = sequenceOf(
            eps.firstOrNull { it.cover.isNotBlank() }?.cover,
            catalogMatch?.cover
        ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
        val bestTitle = sequenceOf(
            catalogMatch?.title,
            eps.firstOrNull { !isPlaceholderDramaTitle(it.title) }?.title,
            first.title
        ).filterNotNull().firstOrNull { !isPlaceholderDramaTitle(it) }
            ?: first.title.ifBlank { "Drama #$vid" }
        VideoCard(
            id = vid,
            title = bestTitle,
            cover = bestCover,
            episodeCount = maxOf(catalogMatch?.episodeCount ?: 0, maxEp),
            totalEpisodes = maxOf(catalogMatch?.totalEpisodes ?: 0, maxEp)
        )
    }
    val reminderCards = uiState.episodeReminders.map { rem ->
        VideoCard(
            id = rem.videoId,
            title = rem.title,
            cover = rem.cover,
            episodeCount = rem.lastKnownEpisodeCount.coerceAtLeast(1),
            totalEpisodes = rem.lastKnownEpisodeCount.coerceAtLeast(1),
            isFinished = rem.isFinished
        )
    }
    val detailCards = uiState.detailCache.values.map { detail ->
        val resolvedEps = maxOf(detail.episodeCount, detail.episodes.size, 1)
        VideoCard(
            id = detail.id,
            title = detail.title.ifBlank { "Drama #${detail.id}" },
            cover = detail.cover,
            description = detail.description,
            score = detail.score,
            episodeCount = resolvedEps,
            totalEpisodes = maxOf(detail.totalEpisodes, resolvedEps),
            isFinished = detail.isFinished,
            tags = detail.tags,
            likeCount = detail.likeCount,
            collectCount = detail.collectCount,
            commentCount = detail.commentCount,
            hot = detail.hotCount
        )
    }
    return (uiState.knownVideos.values + uiState.homeCatalog + uiState.shortDramas + uiState.animeDramas + histCards + offlineCards + reminderCards + detailCards)
        .distinctBy { it.id }
}

private fun findFirstCoverForIds(uiState: AuraUiState, ids: Set<Int>): String? {
    if (ids.isEmpty()) return null
    for (id in ids) {
        uiState.knownVideos[id]?.cover?.takeIf { it.isNotBlank() }?.let { return it }
    }
    uiState.homeCatalog.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.shortDramas.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.animeDramas.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.history.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.offlineEpisodes.firstOrNull { ids.contains(it.videoId) && it.cover.isNotBlank() }?.cover?.let { return it }
    return null
}

enum class ProfileCollectionTab(val label: String) {
    FAVORITES("Favorites"),
    WATCH_LATER("Watch Later"),
    HISTORY("History"),
    DOWNLOADS("Downloads")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    initialTab: ProfileCollectionTab = ProfileCollectionTab.FAVORITES,
    onSheetVisibilityChanged: (Boolean) -> Unit = {},
    onConnectGoogleAccount: () -> Unit = {},
    onSignOutSession: suspend () -> Unit = {}
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAccountSheet by rememberSaveable { mutableStateOf(false) }
    val accountDraftKey = uiState.accountEmail ?: uiState.authMode.name
    var draftAccountSeedKey by rememberSaveable { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf("") }
    var bioText by rememberSaveable { mutableStateOf("") }
    var selectedAvatar by rememberSaveable { mutableStateOf("") }
    var selectedAvatarColor by rememberSaveable { mutableStateOf("") }
    var isPickingPhoto by remember { mutableStateOf(false) }
    var isSigningOut by remember { mutableStateOf(false) }
    var showDeleteCloudDataDialog by rememberSaveable { mutableStateOf(false) }
    var isAccountSheetActive by remember { mutableStateOf(false) }
    val copyUserIdToClipboard: (String, String) -> Unit = { label, value ->
        if (value.isNotBlank()) {
            runCatching {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText(label, value))
            }
            viewModel.showToast("$label copied: $value")
        }
    }
    var onAvatarUriPicked by remember { mutableStateOf<((android.net.Uri) -> Unit)?>(null) }

    val resetAccountDraftsToCurrent: () -> Unit = {
        val currentName = uiState.userProfile?.nickname.orEmpty()
        val initialBio = uiState.userProfile?.desc?.trim()
            ?.takeIf { !it.equals(uiState.accountEmail.orEmpty().trim(), ignoreCase = true) }
            .orEmpty()
        val initialAvatar = uiState.userProfile?.avatar?.trim().orEmpty()
            .ifBlank { ProfileAvatarPreset.STUDIO.id }
        val initialColor = ProfileAvatarColorPreset.fromHex(uiState.userProfile?.avatarColor).hex
        draftAccountSeedKey = accountDraftKey
        nickname = currentName
        bioText = initialBio
        selectedAvatar = initialAvatar
        selectedAvatarColor = initialColor
    }

    LaunchedEffect(showAccountSheet, accountDraftKey) {
        if (showAccountSheet && draftAccountSeedKey != accountDraftKey) {
            resetAccountDraftsToCurrent()
        }
    }

    DisposableEffect(showAccountSheet, accountDraftKey) {
        isAccountSheetActive = showAccountSheet
        if (showAccountSheet) {
            val preserveSpec = uiState.userProfile?.avatar?.trim().orEmpty()
                .ifBlank { ProfileAvatarPreset.STUDIO.id }
            onAvatarUriPicked = { pickedUri ->
                isPickingPhoto = true
                scope.launch {
                    val savedPath = savePickedAvatarToLocalFile(
                        context = context,
                        sourceUri = pickedUri,
                        accountKey = accountDraftKey,
                        preserveAvatarSpec = preserveSpec
                    )
                    if (!isAccountSheetActive) {
                        if (savedPath != null && savedPath != preserveSpec) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                pruneUnusedAvatarFiles(context, accountDraftKey, keepAvatarSpec = preserveSpec)
                            }
                        }
                    } else if (savedPath != null) {
                        selectedAvatar = savedPath
                    } else {
                        viewModel.showToast("Could not load selected photo")
                    }
                    isPickingPhoto = false
                }
            }
        } else {
            onAvatarUriPicked = null
        }
        onDispose {
            isAccountSheetActive = false
            onAvatarUriPicked = null
        }
    }
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { pickedUri ->
        if (pickedUri != null) {
            onAvatarUriPicked?.invoke(pickedUri)
        }
    }

    val latestOnSheetVisibilityChanged by rememberUpdatedState(onSheetVisibilityChanged)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(showAccountSheet) {
        latestOnSheetVisibilityChanged(showAccountSheet)
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshInstallPermissionState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            latestOnSheetVisibilityChanged(false)
        }
    }

    val favoriteCount = uiState.favs.size
    val watchLaterCount = uiState.watchLater.size
    val watchedCount = remember(uiState.history) {
        val seenTitles = HashSet<String>()
        uiState.history.distinctBy { it.id }.count { entry ->
            val norm = entry.title.trim().lowercase(Locale.ROOT)
            norm.isEmpty() || seenTitles.add(norm)
        }
    }
    val downloadsCount = uiState.offlineEpisodes.size
    val downloadedSeriesCount = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.map { it.videoId }.distinct().size
    }
    val totalOfflineBytes = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    }
    val activeList = remember(uiState.activeDownloads) { uiState.activeDownloads.values.toList() }
    val activeWorkers = remember(activeList, uiState.isDownloadQueuePaused) {
        activeList.filter {
            !uiState.isDownloadQueuePaused &&
                it.isActivelyDownloading &&
                it.failedReason == null &&
                !it.paused &&
                (it.waitingReason == null || it.waitingReason.startsWith("Generating", ignoreCase = true))
        }
    }
    val failedQueueCount = remember(activeList) { activeList.count { it.failedReason != null } }

    var deviceStorage by remember { mutableStateOf<AuraRepository.Companion.DeviceStorageInfo?>(null) }
    LaunchedEffect(context, uiState.offlineEpisodes.size) {
        deviceStorage = withContext(Dispatchers.IO) { AuraRepository.queryDeviceStorageInfo(context) }
    }
    val freeDeviceBytes = deviceStorage?.freeBytes ?: 0L
    val totalDeviceBytes = deviceStorage?.totalBytes ?: 0L
    val capacityHevc = remember(freeDeviceBytes, uiState.offlineEpisodes) {
        AuraRepository.calculateDownloadableEpisodeCount(freeDeviceBytes, DownloadQuality.HEVC, uiState.offlineEpisodes)
    }

    val downloadedSeriesPreviews = remember(
        uiState.offlineEpisodes,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas
    ) {
        uiState.offlineEpisodes
            .groupBy { it.videoId }
            .entries
            .sortedByDescending { (_, eps) -> eps.maxOfOrNull { it.downloadedAt } ?: 0L }
            .take(4)
            .map { (vid, eps) ->
                val catalogMatch = uiState.knownVideos[vid]
                    ?: uiState.homeCatalog.firstOrNull { it.id == vid }
                    ?: uiState.shortDramas.firstOrNull { it.id == vid }
                    ?: uiState.animeDramas.firstOrNull { it.id == vid }
                val cover = sequenceOf(
                    eps.firstOrNull { it.cover.isNotBlank() }?.cover,
                    catalogMatch?.cover
                ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
                val title = sequenceOf(
                    catalogMatch?.title,
                    eps.firstOrNull { !isPlaceholderDramaTitle(it.title) }?.title,
                    eps.firstOrNull()?.title
                ).filterNotNull().firstOrNull { !isPlaceholderDramaTitle(it) }
                    ?: "Drama #$vid"
                Triple(vid, title, cover)
            }
    }

    val favPreviewCover = remember(
        uiState.favs,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes
    ) {
        findFirstCoverForIds(uiState, uiState.favs)
    }
    val watchLaterPreviewCover = remember(
        uiState.watchLater,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes
    ) {
        findFirstCoverForIds(uiState, uiState.watchLater)
    }

    val backgroundBrush = remember(auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val profileListState = rememberPreservedLazyListState("tab:profile")
    var showNewCollectionDialog by rememberSaveable { mutableStateOf(false) }

    PullToRefreshBox(
        isRefreshing = uiState.isRefreshingCatalog || uiState.isCheckingEpisodeReminders,
        onRefresh = {
            viewModel.refreshDiscoveryCatalog()
            if (uiState.episodeReminders.isNotEmpty()) {
                viewModel.checkEpisodeReminders(manual = true)
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .displayCutoutPadding()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .testTag("profile_screen_root")
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            val isCompactProfileLandscape = LocalConfiguration.current.screenHeightDp < 500
            LazyColumn(
                state = profileListState,
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxSize()
                    .testTag("profile_lazy_column"),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = navBottomPadding + if (isCompactProfileLandscape) 20.dp else 148.dp
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Minimalist YouTube-Style Top Utility Bar
                item(key = "profile_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.aura_logo),
                                contentDescription = "AuraStream Logo",
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(9.dp))
                            )
                            Text(
                                text = "Profile",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = auraColors.textPrimary
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (activeList.isNotEmpty()) {
                                val badgeColor = when {
                                    failedQueueCount > 0 && activeWorkers.isEmpty() -> auraColors.danger
                                    uiState.isDownloadQueuePaused -> auraColors.warning
                                    else -> auraColors.accent
                                }
                                Surface(
                                    onClick = { viewModel.pushSubScreen(SubScreen.Downloads(1)) },
                                    shape = RoundedCornerShape(50),
                                    color = badgeColor.copy(alpha = 0.13f),
                                    border = BorderStroke(0.8.dp, badgeColor.copy(alpha = 0.34f)),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(badgeColor)
                                        )
                                        Text(
                                            text = if (failedQueueCount > 0 && activeWorkers.isEmpty()) {
                                                "$failedQueueCount Failed"
                                            } else if (uiState.isDownloadQueuePaused) {
                                                "Paused"
                                            } else {
                                                "${activeList.size} Queue"
                                            },
                                            fontFamily = JetBrainsMono,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = badgeColor,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = { viewModel.pushSubScreen(SubScreen.Settings) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(auraColors.surface1)
                                    .border(0.8.dp, auraColors.borderSubtle, CircleShape)
                                    .testTag("open_settings_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Settings",
                                    tint = auraColors.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // 2. Unified Editorial Identity & Vault Stat Hero Card
                item(key = "profile_identity_header") {
                    val profile = uiState.userProfile
                    val memberId = uiState.userId.ifBlank { profile?.userId.orEmpty() }
                    val displayName = profile?.nickname?.ifBlank { null } ?: when (uiState.authMode) {
                        AuthMode.GOOGLE -> "Google Member"
                        AuthMode.EMAIL -> "Email Member"
                        AuthMode.GUEST -> "AuraStream Member"
                    }
                    val avatarSpec = profile?.avatar.orEmpty()
                    val avatarColorHex = profile?.avatarColor?.ifBlank { null } ?: when (uiState.authMode) {
                        AuthMode.GOOGLE -> ProfileAvatarColorPreset.EMERALD.hex
                        AuthMode.EMAIL -> ProfileAvatarColorPreset.EMERALD.hex
                        AuthMode.GUEST -> ProfileAvatarColorPreset.OCEAN.hex
                    }
                    val avatarPalette = remember(avatarColorHex) {
                        ProfileAvatarColorPreset.fromHex(avatarColorHex)
                    }
                    val rawBio = profile?.desc?.trim().orEmpty()
                    val customBio = rawBio.takeIf {
                        it.isNotBlank() && !it.equals(uiState.accountEmail.orEmpty().trim(), ignoreCase = true)
                    }
                    val subtitleText = customBio
                        ?: uiState.accountEmail?.trim()?.ifBlank { null }
                        ?: if (uiState.authMode == AuthMode.GOOGLE) "Google Cloud Sync active" else null
                    val isSignedInBadge = true
                    val statusColor = when (uiState.authMode) {
                        AuthMode.GOOGLE -> if (auraColors.isDark) auraColors.success else Color(0xFF047857)
                        AuthMode.EMAIL -> auraColors.accent
                        AuthMode.GUEST -> auraColors.accent
                    }
                    val statusLabel = when (uiState.authMode) {
                        AuthMode.GOOGLE -> "SYNCED"
                        AuthMode.EMAIL -> "MEMBER"
                        AuthMode.GUEST -> "MEMBER"
                    }

                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .drawWithCache {
                                    val haloColor = avatarPalette.ringColors.getOrElse(1) { auraColors.accent }
                                    val glowRadius = size.width * 0.42f
                                    val centerOffset = Offset(58.dp.toPx(), 54.dp.toPx())
                                    val brush = if (glowRadius > 0f) {
                                        Brush.radialGradient(
                                            colors = listOf(
                                                haloColor.copy(alpha = if (auraColors.isDark) 0.22f else 0.12f),
                                                Color.Transparent
                                            ),
                                            center = centerOffset,
                                            radius = glowRadius
                                        )
                                    } else null
                                    onDrawBehind {
                                        if (brush != null && glowRadius > 0f) {
                                            drawCircle(
                                                brush = brush,
                                                radius = glowRadius,
                                                center = centerOffset
                                            )
                                        }
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        resetAccountDraftsToCurrent()
                                        showAccountSheet = true
                                    }
                                    .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 8.dp)
                                    .testTag("open_login_button"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AuraProfileAvatar(
                                    displayName = displayName,
                                    avatarSpec = avatarSpec,
                                    avatarColorHex = avatarColorHex,
                                    size = 64.dp,
                                    showEditBadge = true,
                                    modifier = Modifier.testTag("profile_user_avatar")
                                )

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = auraColors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(
                                                    if (isSignedInBadge) statusColor.copy(alpha = 0.14f)
                                                    else auraColors.surface2
                                                )
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(5.dp)
                                                    .clip(CircleShape)
                                                    .background(statusColor)
                                            )
                                            Text(
                                                text = statusLabel,
                                                fontFamily = JetBrainsMono,
                                                fontSize = 8.5.sp,
                                                lineHeight = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 0.5.sp,
                                                maxLines = 1,
                                                softWrap = false,
                                                color = if (isSignedInBadge) statusColor else auraColors.textMuted
                                            )
                                        }
                                        if (memberId.isNotBlank()) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier
                                                    .weight(1f, fill = false)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(auraColors.surface2)
                                                    .border(0.65.dp, auraColors.borderSubtle, RoundedCornerShape(6.dp))
                                                    .clickable { copyUserIdToClipboard("User ID", memberId) }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                                    .testTag("profile_user_id_pill")
                                            ) {
                                                Text(
                                                    text = memberId,
                                                    fontFamily = JetBrainsMono,
                                                    fontSize = 9.sp,
                                                    lineHeight = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = auraColors.textSecondary,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                Icon(
                                                    imageVector = Icons.Default.ContentCopy,
                                                    contentDescription = "Copy User ID",
                                                    tint = auraColors.textMuted,
                                                    modifier = Modifier.size(10.dp)
                                                )
                                            }
                                        }
                                    }
                                    if (!subtitleText.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = subtitleText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = auraColors.surface2,
                                    border = BorderStroke(0.7.dp, auraColors.borderSubtle)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Edit,
                                            contentDescription = "Edit profile",
                                            tint = auraColors.textPrimary,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Text(
                                            text = "Edit",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = auraColors.textPrimary
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(
                                thickness = 0.7.dp,
                                color = auraColors.borderSubtle,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ProfileStatCell(
                                    count = watchedCount,
                                    label = "Watched",
                                    onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("history")) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("vault_tab_history")
                                )
                                Box(
                                    modifier = Modifier
                                        .width(0.7.dp)
                                        .height(26.dp)
                                        .background(auraColors.borderSubtle)
                                )
                                ProfileStatCell(
                                    count = favoriteCount,
                                    label = "Favs",
                                    onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("vault_tab_favorites")
                                )
                                Box(
                                    modifier = Modifier
                                        .width(0.7.dp)
                                        .height(26.dp)
                                        .background(auraColors.borderSubtle)
                                )
                                ProfileStatCell(
                                    count = watchLaterCount,
                                    label = "Later",
                                    onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("watch_later")) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("vault_tab_watch_later")
                                )
                                Box(
                                    modifier = Modifier
                                        .width(0.7.dp)
                                        .height(26.dp)
                                        .background(auraColors.borderSubtle)
                                )
                                ProfileStatCell(
                                    count = downloadsCount,
                                    label = "Offline",
                                    onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("vault_tab_downloads")
                                )
                            }
                        }
                    }
                }

                // 3. Optional In-App One-Tap Update Banner
                val updateState = uiState.appUpdateState
                val availableUpdate = updateState.availableUpdate
                if (availableUpdate != null && (!updateState.dismissedBanner || updateState.isDownloading)) {
                    item(key = "profile_update_banner") {
                        val isReadyToInstall = !updateState.downloadedApkPath.isNullOrBlank() && !updateState.isDownloading
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = auraColors.surface1,
                            border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.40f)),
                            shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_update_banner")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(auraColors.accentSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.SystemUpdate,
                                            contentDescription = "Update available",
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Update v${availableUpdate.versionName}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = auraColors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val subtitle = when {
                                            updateState.isDownloading -> {
                                                val downloadedLabel = formatBytes(updateState.downloadedBytes)
                                                val totalLabel = if (updateState.totalBytes > 0L) formatBytes(updateState.totalBytes) else ""
                                                if (totalLabel.isNotBlank()) "Downloading $downloadedLabel / $totalLabel (${updateState.downloadProgressPercent}%)"
                                                else "Downloading update (${updateState.downloadProgressPercent}%)"
                                            }
                                            updateState.needsInstallPermission -> "Allow installs, then tap Install Update"
                                            isReadyToInstall -> "Verified APK ready to install"
                                            availableUpdate.sizeBytes > 0L -> "${formatBytes(availableUpdate.sizeBytes)} · Latest build available"
                                            else -> "New build ready for install"
                                        }
                                        Text(
                                            text = subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textMuted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (!updateState.isDownloading) {
                                        IconButton(
                                            onClick = { viewModel.dismissAppUpdateBanner() },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("profile_update_dismiss_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Dismiss update banner",
                                                tint = auraColors.textMuted,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }

                                if (updateState.isDownloading) {
                                    LinearProgressIndicator(
                                        progress = { (updateState.downloadProgressPercent / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(50)),
                                        color = auraColors.accent,
                                        trackColor = auraColors.surface3
                                    )
                                    OutlinedButton(
                                        onClick = { viewModel.cancelAppUpdateDownload() },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("profile_update_cancel_button")
                                    ) {
                                        Text(stringResource(R.string.action_cancel_download), fontWeight = FontWeight.SemiBold)
                                    }
                                } else {
                                    Button(
                                        onClick = {
                                            if (isReadyToInstall) {
                                                viewModel.retryInstallDownloadedApk(context)
                                            } else {
                                                viewModel.downloadAndInstallAppUpdate(context)
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = auraColors.accent,
                                            contentColor = auraColors.onAccent
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("profile_update_download_button")
                                    ) {
                                        Icon(
                                            imageVector = if (isReadyToInstall) Icons.Default.InstallMobile else Icons.Default.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (isReadyToInstall) "Install Update" else "Download & Install",
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Flagship Download Folder Vault Card (Promoted Up Top Above History)
                item(key = "profile_download_folder_hero") {
                    val activeFirst = activeWorkers.firstOrNull()
                        ?: activeList.firstOrNull { !it.paused && it.failedReason == null }
                        ?: activeList.firstOrNull()
                    val totalSpeed = activeWorkers.sumOf { it.speedBytesPerSec.coerceAtLeast(0L) }
                    val activePercent = if (activeList.isNotEmpty()) {
                        (activeList.sumOf {
                            AuraViewModel.reconcileDownloadProgress(
                                it.downloadedBytes,
                                it.totalBytes,
                                it.progressPercent
                            ).third
                        } / activeList.size).coerceIn(0, 100)
                    } else 0
                    val hasOnlyFailed = activeList.isNotEmpty() && failedQueueCount == activeList.size
                    val vaultAccent = if (hasOnlyFailed) {
                        Color(0xFF9F1239)
                    } else if (auraColors.isDark) {
                        Color(0xFF0F172A)
                    } else {
                        auraColors.accent
                    }
                    val vaultGradientColors = if (hasOnlyFailed) {
                        listOf(Color(0xFF9F1239), Color(0xFF4C0519))
                    } else if (auraColors.isDark) {
                        listOf(
                            androidx.compose.ui.graphics.lerp(auraColors.accent, Color(0xFF0B1220), 0.72f),
                            Color(0xFF0B1220)
                        )
                    } else {
                        listOf(
                            auraColors.accent,
                            androidx.compose.ui.graphics.lerp(auraColors.accent, Color(0xFF38BDF8), 0.36f)
                        )
                    }
                    val vaultBorder = if (hasOnlyFailed) {
                        Color(0xFFFDA4AF).copy(alpha = 0.28f)
                    } else {
                        auraColors.accent.copy(alpha = if (auraColors.isDark) 0.34f else 0.22f)
                    }
                    val vaultSubtitle = when {
                        hasOnlyFailed -> "$failedQueueCount failed · Tap to retry"
                        activeWorkers.isNotEmpty() && totalSpeed > 0L ->
                            "${activeWorkers.size} downloading · ${formatBytes(totalSpeed)}/s"
                        activeList.isNotEmpty() && uiState.isDownloadQueuePaused ->
                            "Queue paused · ${activeList.size} pending"
                        activeList.isNotEmpty() ->
                            "${activeList.size} queued for download"
                        downloadsCount > 0 ->
                            "$downloadsCount ${if (downloadsCount == 1) "episode" else "episodes"} offline · ${formatBytes(totalOfflineBytes)}"
                        else ->
                            "Offline viewing & batch"
                    }
                    val vaultCtaLabel = when {
                        hasOnlyFailed -> "Retry"
                        activeList.isNotEmpty() && downloadsCount == 0 -> "Queue"
                        else -> "Open"
                    }

                    Surface(
                        onClick = {
                            val openQueueTab = hasOnlyFailed || (activeList.isNotEmpty() && downloadsCount == 0)
                            viewModel.pushSubScreen(
                                SubScreen.Downloads(if (openQueueTab) 1 else 0)
                            )
                        },
                        shape = RoundedCornerShape(22.dp),
                        color = Color.Transparent,
                        shadowElevation = if (auraColors.isDark) 0.dp else 6.dp,
                        border = BorderStroke(1.dp, vaultBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("profile_downloads_card")
                    ) {
                        val vaultBgBrush = remember(vaultGradientColors) {
                            Brush.linearGradient(vaultGradientColors)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(vaultBgBrush)
                                .drawWithCache {
                                    val glowRadius = size.width * 0.55f
                                    val centerOffset = Offset(size.width * 0.88f, size.height * 0.15f)
                                    val brush = if (glowRadius > 0f) {
                                        Brush.radialGradient(
                                            colors = listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                                            center = centerOffset,
                                            radius = glowRadius
                                        )
                                    } else null
                                    onDrawBehind {
                                        if (brush != null && glowRadius > 0f) {
                                            drawCircle(
                                                brush = brush,
                                                radius = glowRadius,
                                                center = centerOffset
                                            )
                                        }
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 15.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color.White.copy(alpha = 0.20f))
                                        .border(0.9.dp, Color.White.copy(alpha = 0.42f), RoundedCornerShape(14.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = when {
                                            hasOnlyFailed -> Icons.Default.ErrorOutline
                                            activeWorkers.isNotEmpty() -> Icons.Default.Downloading
                                            else -> Icons.Default.FolderCopy
                                        },
                                        contentDescription = "Download Folder",
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        Text(
                                            text = "Download Folder",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (activeWorkers.isNotEmpty()) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .background(Color.White.copy(alpha = 0.24f))
                                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = "$activePercent%",
                                                    fontFamily = JetBrainsMono,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = vaultSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.90f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(Color.White)
                                        .padding(horizontal = 15.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = vaultCtaLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = vaultAccent
                                    )
                                }
                            }

                            // Compact Live Queue Progress OR Segmented Storage Capacity Bar
                            if (activeFirst != null && !hasOnlyFailed) {
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    LinearProgressIndicator(
                                        progress = { (activePercent / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(50)),
                                        color = Color.White,
                                        trackColor = Color.White.copy(alpha = 0.28f)
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = activeFirst.title.substringBefore(" - EP").ifBlank { "Episode ${activeFirst.epNum}" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White.copy(alpha = 0.92f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "EP ${activeFirst.epNum} · $activePercent%",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            } else if (deviceStorage != null && totalDeviceBytes > 0L) {
                                val safeTotal = totalDeviceBytes.coerceAtLeast(1L).toFloat()
                                val offlineFrac = if (totalOfflineBytes > 0L) {
                                    (totalOfflineBytes.toFloat() / safeTotal).takeIf { it.isFinite() }?.coerceIn(0.03f, 0.70f) ?: 0.03f
                                } else 0f
                                val freeFrac = (freeDeviceBytes.toFloat() / safeTotal).takeIf { it.isFinite() }?.coerceIn(0.06f, 0.88f) ?: 0.50f
                                val systemFrac = (1f - offlineFrac - freeFrac).takeIf { it.isFinite() }?.coerceAtLeast(0.05f) ?: 0.20f
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(Color.White.copy(alpha = 0.24f)),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        if (offlineFrac > 0f) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(offlineFrac)
                                                    .fillMaxHeight()
                                                    .background(Color.White)
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .weight(systemFrac)
                                                .fillMaxHeight()
                                                .background(Color.White.copy(alpha = 0.34f))
                                        )
                                        Box(
                                            modifier = Modifier
                                                .weight(freeFrac)
                                                .fillMaxHeight()
                                                .background(Color(0xFF6EE7B7))
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${formatBytes(freeDeviceBytes)} free · ~$capacityHevc HEVC eps fit",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 10.sp,
                                            color = Color.White.copy(alpha = 0.90f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (downloadedSeriesPreviews.isNotEmpty()) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "$downloadedSeriesCount ${if (downloadedSeriesCount == 1) "folder" else "folders"}",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. YouTube-Style History Shelf (Directly Below Download Folder)
                item(key = "profile_continue_watching") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        YouTubeSectionHeader(
                            title = "History",
                            actionLabel = "View all",
                            onAction = { viewModel.pushSubScreen(SubScreen.ProfileCollection("history")) },
                            actionTestTag = "profile_history_view_all"
                        )

                        if (uiState.history.isEmpty()) {
                            Surface(
                                onClick = { viewModel.selectTab(PrimaryTab.HOME) },
                                shape = RoundedCornerShape(16.dp),
                                color = auraColors.surface1,
                                border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(auraColors.surface2),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.History,
                                            contentDescription = null,
                                            tint = auraColors.textSecondary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Pick up where you left off",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.textPrimary
                                        )
                                        Text(
                                            text = "Watched episodes save here for instant resume.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = auraColors.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else {
                            val distinctHistory = remember(uiState.history) {
                                val seenIds = mutableSetOf<Int>()
                                val seenTitles = mutableSetOf<String>()
                                uiState.history.filter { item ->
                                    val normTitle = item.title.trim().lowercase(java.util.Locale.ROOT)
                                    val freshId = seenIds.add(item.id)
                                    val freshTitle = normTitle.isEmpty() || seenTitles.add(normTitle)
                                    freshId && freshTitle
                                }.take(12)
                            }
                            if (distinctHistory.size == 1) {
                                val item = distinctHistory.first()
                                val progressFraction = if (item.dur > 0) {
                                    (item.t.toFloat() / item.dur.toFloat()).coerceIn(0.05f, 1f)
                                } else 0.14f
                                val progressPct = (progressFraction * 100f).toInt().coerceIn(1, 100)
                                Surface(
                                    onClick = {
                                        val card = uiState.knownVideos[item.id]
                                            ?: uiState.homeCatalog.firstOrNull { it.id == item.id }
                                            ?: VideoCard(
                                                id = item.id,
                                                title = item.title,
                                                cover = item.cover,
                                                tags = item.tags,
                                                episodeCount = item.episodeCount.coerceAtLeast(item.ep),
                                                totalEpisodes = item.episodeCount.coerceAtLeast(item.ep),
                                                isFinished = item.isFinished
                                            )
                                        val feedContext = if (uiState.homeCatalog.any { it.id == card.id }) {
                                            uiState.homeCatalog
                                        } else {
                                            listOf(card) + uiState.homeCatalog
                                        }
                                        viewModel.openDramaInFeed(card, feedContext, item.ep)
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                    color = auraColors.surface1,
                                    shadowElevation = if (auraColors.isDark) 0.dp else 1.2.dp,
                                    border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(128.dp)
                                                .aspectRatio(16f / 9f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(auraColors.surface2)
                                        ) {
                                            DecryptingCoverImage(
                                                coverUrl = item.cover,
                                                title = item.title,
                                                seedId = item.id,
                                                maxDecodeDimensionPx = 320,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .padding(end = 5.dp, bottom = 5.dp)
                                                    .clip(RoundedCornerShape(5.dp))
                                                    .background(auraColors.accent.copy(alpha = 0.92f))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = "EP ${item.ep}",
                                                    fontFamily = JetBrainsMono,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.onAccent
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Text(
                                                text = "CONTINUE WATCHING",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.accent
                                            )
                                            Text(
                                                text = item.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(50))
                                                    .background(auraColors.surface2)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxHeight()
                                                        .fillMaxWidth(progressFraction)
                                                        .clip(RoundedCornerShape(50))
                                                        .background(auraColors.accent)
                                                )
                                            }
                                            Text(
                                                text = "Ep ${item.ep} · $progressPct% watched",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 10.sp,
                                                color = auraColors.textSecondary,
                                                maxLines = 1
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = "Resume watching",
                                            tint = auraColors.textMuted,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            } else {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(distinctHistory, key = { it.id }) { item ->
                                        val progressFraction = if (item.dur > 0) {
                                            (item.t.toFloat() / item.dur.toFloat()).coerceIn(0.05f, 1f)
                                        } else 0.14f
                                        val progressPct = (progressFraction * 100f).toInt().coerceIn(1, 100)

                                        Column(
                                            modifier = Modifier
                                                .width(168.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .clickable {
                                                    val card = uiState.knownVideos[item.id]
                                                        ?: uiState.homeCatalog.firstOrNull { it.id == item.id }
                                                        ?: VideoCard(
                                                            id = item.id,
                                                            title = item.title,
                                                            cover = item.cover,
                                                            tags = item.tags,
                                                            episodeCount = item.episodeCount.coerceAtLeast(item.ep),
                                                            totalEpisodes = item.episodeCount.coerceAtLeast(item.ep),
                                                            isFinished = item.isFinished
                                                        )
                                                    val feedContext = if (uiState.homeCatalog.any { it.id == card.id }) {
                                                        uiState.homeCatalog
                                                    } else {
                                                        listOf(card) + uiState.homeCatalog
                                                    }
                                                    viewModel.openDramaInFeed(card, feedContext, item.ep)
                                                }
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(16f / 9f)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(auraColors.surface2)
                                            ) {
                                                DecryptingCoverImage(
                                                    coverUrl = item.cover,
                                                    title = item.title,
                                                    seedId = item.id,
                                                    maxDecodeDimensionPx = 320,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                val historyCardScrim = remember {
                                                    Brush.verticalGradient(
                                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomCenter)
                                                        .fillMaxWidth()
                                                        .height(38.dp)
                                                        .background(historyCardScrim)
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(end = 6.dp, bottom = 7.dp)
                                                        .clip(RoundedCornerShape(5.dp))
                                                        .background(auraColors.accent.copy(alpha = 0.90f))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                ) {
                                                    Text(
                                                        text = "EP ${item.ep}",
                                                        fontFamily = JetBrainsMono,
                                                        fontSize = 9.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = auraColors.onAccent
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomStart)
                                                        .fillMaxWidth()
                                                        .height(3.dp)
                                                        .background(Color.White.copy(alpha = 0.28f))
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxHeight()
                                                            .fillMaxWidth(progressFraction)
                                                            .background(auraColors.accent)
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = item.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "Ep ${item.ep} · $progressPct% watched",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 10.sp,
                                                color = auraColors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (uiState.authMode != AuthMode.GOOGLE) {
                    item(key = "profile_connect_google_card") {
                        val googleBtnBg = if (auraColors.isDark) GoogleBrandColors.ButtonDarkBg else GoogleBrandColors.ButtonLightBg
                        val googleBtnBorder = if (auraColors.isDark) GoogleBrandColors.ButtonDarkBorder else GoogleBrandColors.ButtonLightBorder
                        val googleBtnText = if (auraColors.isDark) GoogleBrandColors.ButtonDarkText else GoogleBrandColors.ButtonLightText
                        Surface(
                            onClick = onConnectGoogleAccount,
                            shape = RoundedCornerShape(16.dp),
                            color = googleBtnBg,
                            border = BorderStroke(1.dp, googleBtnBorder),
                            shadowElevation = if (auraColors.isDark) 0.dp else 1.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("profile_connect_google_button")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_google_g),
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Column {
                                        Text(
                                            text = "Connect Google Account",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = googleBtnText
                                        )
                                        Text(
                                            text = "Sync API keys, library & watch progress",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = auraColors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Connect Google Account",
                                    tint = GoogleBrandColors.Blue,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // 6. YouTube-Style Structured Library & Alerts Hub (Reminders, Favorites, Watch Later)
                item(key = "profile_library_hub") {
                    val reminders = uiState.episodeReminders
                    val totalNewEps = remember(reminders) { reminders.sumOf { it.newEpisodeCount } }
                    val updatedSeriesCount = remember(reminders) { reminders.count { it.hasNewEpisodes } }

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = auraColors.surface1,
                            shadowElevation = if (auraColors.isDark) 0.dp else 1.dp,
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                // Row 1: Release Reminders (Accent-tinted header row with live badge & Check action)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            if (totalNewEps > 0) auraColors.accentSoft
                                            else Color.Transparent
                                        )
                                        .clickable { viewModel.pushSubScreen(SubScreen.ProfileCollection("reminders")) }
                                        .padding(horizontal = 14.dp, vertical = 12.dp)
                                        .testTag("profile_reminders_see_all"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(auraColors.accentSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.NotificationsActive,
                                            contentDescription = "Release Reminders",
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                                        ) {
                                            Text(
                                                text = "Release Reminders",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (totalNewEps > 0) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(50))
                                                        .background(auraColors.accent)
                                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                                        .testTag("profile_reminders_new_badge")
                                                ) {
                                                    Text(
                                                        text = "+$totalNewEps NEW",
                                                        fontFamily = JetBrainsMono,
                                                        fontSize = 9.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = auraColors.onAccent
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = when {
                                                totalNewEps > 0 -> "$updatedSeriesCount ${if (updatedSeriesCount == 1) "drama" else "dramas"} dropped new episodes"
                                                reminders.isNotEmpty() -> "Tracking ${reminders.size} ${if (reminders.size == 1) "drama" else "dramas"} for releases"
                                                else -> "Tap the bell in Episodes to track new drops"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (totalNewEps > 0) auraColors.accent else auraColors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    if (reminders.isNotEmpty()) {
                                        OutlinedButton(
                                            onClick = { viewModel.checkEpisodeReminders(manual = true) },
                                            enabled = !uiState.isCheckingEpisodeReminders,
                                            shape = RoundedCornerShape(50),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                            border = BorderStroke(0.9.dp, auraColors.borderSubtle),
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .heightIn(min = 36.dp)
                                                .testTag("profile_reminders_check_button")
                                        ) {
                                            Text(
                                                text = if (uiState.isCheckingEpisodeReminders) "..." else "Check",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = auraColors.textMuted,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                if (reminders.isNotEmpty()) {
                                    LazyRow(
                                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        items(reminders.distinctBy { it.videoId }.take(8), key = { it.videoId }) { reminder ->
                                            ProfileReminderCard(
                                                reminder = reminder,
                                                onClick = { viewModel.openRemindedDrama(reminder) }
                                            )
                                        }
                                    }
                                }

                                HorizontalDivider(
                                    color = auraColors.borderSubtle,
                                    thickness = 0.7.dp,
                                    modifier = Modifier.padding(horizontal = 14.dp)
                                )

                                // Row 2: Favorites
                                YouTubeLibraryRow(
                                    icon = Icons.Default.Star,
                                    iconTint = Color(0xFFD97706),
                                    iconBg = Color(0xFFD97706).copy(alpha = 0.14f),
                                    title = "Favorites",
                                    subtitle = if (favoriteCount > 0) "$favoriteCount saved ${if (favoriteCount == 1) "drama" else "dramas"}" else "Starred dramas",
                                    previewCover = favPreviewCover,
                                    onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) },
                                    modifier = Modifier.testTag("profile_favorites_row")
                                )

                                HorizontalDivider(
                                    color = auraColors.borderSubtle,
                                    thickness = 0.7.dp,
                                    modifier = Modifier.padding(horizontal = 14.dp)
                                )

                                // Row 3: Watch Later
                                YouTubeLibraryRow(
                                    icon = Icons.Default.Schedule,
                                    iconTint = auraColors.accent,
                                    iconBg = auraColors.accentSoft,
                                    title = "Watch Later",
                                    subtitle = if (watchLaterCount > 0) "$watchLaterCount queued ${if (watchLaterCount == 1) "drama" else "dramas"}" else "Saved queue",
                                    previewCover = watchLaterPreviewCover,
                                    onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("watch_later")) },
                                    modifier = Modifier.testTag("profile_watch_later_row")
                                )
                            }
                        }

                        // Custom Collections Card
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = auraColors.surface1,
                            shadowElevation = if (auraColors.isDark) 0.dp else 1.dp,
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_custom_collections_card")
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(auraColors.accentSoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CollectionsBookmark,
                                                contentDescription = "Collections",
                                                tint = auraColors.accent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        Column {
                                            Text(
                                                text = "Collections",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary
                                            )
                                            Text(
                                                text = if (uiState.customCollections.isNotEmpty()) {
                                                    "${uiState.customCollections.size} custom ${if (uiState.customCollections.size == 1) "list" else "lists"}"
                                                } else {
                                                    "Group dramas into custom lists"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = auraColors.textSecondary
                                            )
                                        }
                                    }
                                    TextButton(
                                        onClick = { showNewCollectionDialog = true },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("profile_new_collection_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = null,
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "New",
                                            color = auraColors.accent,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                if (uiState.customCollections.isNotEmpty()) {
                                    val profileKnownById = remember(
                                        uiState.knownVideos,
                                        uiState.homeCatalog,
                                        uiState.shortDramas,
                                        uiState.animeDramas,
                                        uiState.detailCache,
                                        uiState.history,
                                        uiState.offlineEpisodes,
                                        uiState.episodeReminders
                                    ) {
                                        resolveProfileKnownCards(uiState).associateBy { it.id }
                                    }
                                    uiState.customCollections.forEachIndexed { idx, col ->
                                        HorizontalDivider(
                                            color = auraColors.borderAlpha(0.7f),
                                            thickness = 0.65.dp,
                                            modifier = Modifier.padding(horizontal = 14.dp)
                                        )
                                        val firstCover = remember(col.videoIds, profileKnownById) {
                                            col.videoIds.firstNotNullOfOrNull { id ->
                                                profileKnownById[id]?.cover?.takeIf { it.isNotBlank() }
                                            }.orEmpty()
                                        }
                                        YouTubeLibraryRow(
                                            icon = Icons.Default.FolderSpecial,
                                            iconTint = auraColors.accent,
                                            iconBg = auraColors.accentSoft,
                                            title = col.name,
                                            subtitle = if (col.videoIds.isNotEmpty()) {
                                                "${col.videoIds.size} ${if (col.videoIds.size == 1) "drama" else "dramas"}"
                                            } else {
                                                "Empty list"
                                            },
                                            previewCover = firstCover,
                                            onClick = {
                                                viewModel.pushSubScreen(SubScreen.ProfileCollection("collection:${col.id}"))
                                            },
                                            modifier = Modifier.testTag("profile_collection_row_${col.id}")
                                        )
                                    }
                                }
                            }
                        }

                        if (showNewCollectionDialog && !com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) {
                            CreateOrRenameCollectionDialog(
                                title = "New Collection",
                                confirmLabel = "Create",
                                onConfirm = { name -> viewModel.createDramaCollection(name) },
                                onDismiss = { showNewCollectionDialog = false }
                            )
                        }
                    }
                }

                // 7. Following Creators Rail
                if (uiState.follows.isNotEmpty()) {
                    item(key = "profile_following_creators") {
                        val followedCreators = remember(
                            uiState.follows,
                            uiState.detailCache,
                            uiState.communityPosts,
                            uiState.knownVideos,
                            uiState.homeCatalog
                        ) {
                            viewModel.resolveFollowedCreators(uiState)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            YouTubeSectionHeader(
                                title = stringResource(R.string.action_following),
                                actionLabel = "Community",
                                onAction = { viewModel.pushSubScreen(SubScreen.CommunityPosts) }
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val uniqueFollowedCreators = followedCreators.distinctBy { viewModel.creatorKey(it) }
                                items(uniqueFollowedCreators, key = { viewModel.creatorKey(it) }) { creator ->
                                    Surface(
                                        onClick = { viewModel.pushSubScreen(SubScreen.CreatorProfile(creator)) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = auraColors.surface1,
                                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                        modifier = Modifier.testTag("profile_followed_creator_${creator.id}")
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(CircleShape)
                                                    .background(auraColors.accentSoft),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = creator.name.take(2).uppercase(Locale.ROOT),
                                                    fontFamily = JetBrainsMono,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.5.sp,
                                                    color = auraColors.accent
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    text = creator.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "Creator Studio",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = auraColors.textMuted
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (AuraAdsManager.isAdsEnabled) {
                    item(key = "profile_banner_ad") {
                        AuraBannerAd(placementKey = "profile")
                    }
                }

                // 8. Clean AAA Footer Branding
                item(key = "profile_footer") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                                "AuraStream v${BuildConfig.VERSION_NAME}"
                            } else {
                                "AuraStream v${BuildConfig.VERSION_NAME} · ${AuraAdsManager.editionShortLabel()}"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textMuted,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = stringResource(R.string.brand_attribution),
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    // Polished Phone-First Account & Profile Bottom Sheet
    if (showAccountSheet && !com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) {
        val currentName = uiState.userProfile?.nickname.orEmpty()
        val initialAvatarSpec = uiState.userProfile?.avatar?.trim().orEmpty()
            .ifBlank { ProfileAvatarPreset.STUDIO.id }
        val accountKey = accountDraftKey
        val dialogDisplayName = nickname.trim().ifBlank {
            currentName.ifBlank { uiState.authMode.label }
        }

        val editProfileSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                if (!isSigningOut) {
                    if (selectedAvatar != initialAvatarSpec) {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            pruneUnusedAvatarFiles(context, accountKey, keepAvatarSpec = initialAvatarSpec)
                        }
                    }
                    draftAccountSeedKey = ""
                    showAccountSheet = false
                }
            },
            sheetState = editProfileSheetState,
            containerColor = auraColors.surface1,
            contentColor = auraColors.textPrimary,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            dragHandle = { BottomSheetDefaults.DragHandle(color = auraColors.borderSubtle) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .displayCutoutPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                val activeColorPreset = remember(selectedAvatarColor) {
                    ProfileAvatarColorPreset.fromHex(selectedAvatarColor)
                }
                val isCustomPhotoSelected = remember(selectedAvatar) {
                    selectedAvatar.isNotBlank() && !selectedAvatar.startsWith("preset:", ignoreCase = true)
                }

                // Sheet Header Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Edit Profile",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = when (uiState.authMode) {
                                AuthMode.GOOGLE -> uiState.accountEmail?.ifBlank { null } ?: "Google Cloud Sync active"
                                AuthMode.EMAIL -> uiState.accountEmail?.ifBlank { null } ?: "Email member account"
                                AuthMode.GUEST -> "Member profile"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    val sheetStatusColor = when (uiState.authMode) {
                        AuthMode.GOOGLE -> auraColors.success
                        AuthMode.EMAIL -> auraColors.accent
                        AuthMode.GUEST -> auraColors.accent
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = sheetStatusColor.copy(alpha = 0.14f),
                        border = BorderStroke(0.7.dp, sheetStatusColor.copy(alpha = 0.30f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(sheetStatusColor)
                            )
                            Text(
                                text = when (uiState.authMode) {
                                    AuthMode.GOOGLE -> "SYNCED"
                                    AuthMode.EMAIL -> "MEMBER"
                                    AuthMode.GUEST -> "MEMBER"
                                },
                                fontFamily = JetBrainsMono,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = sheetStatusColor
                            )
                        }
                    }
                }

                // Account Identity & Cloud Sync Card (Member ID + Sync Status + Sync Now)
                val sheetMemberId = uiState.userId.ifBlank { uiState.userProfile?.userId.orEmpty() }
                if (sheetMemberId.isNotBlank() || uiState.authMode == AuthMode.GOOGLE) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(auraColors.surface2)
                            .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (sheetMemberId.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (uiState.authMode == AuthMode.GOOGLE) {
                                            if (uiState.isCloudSyncActive) "AuraStream User ID · Cloud Sync active"
                                            else "AuraStream User ID · Cloud Sync paused"
                                        } else {
                                            "AuraStream User ID"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = auraColors.textMuted
                                    )
                                    Text(
                                        text = sheetMemberId,
                                        fontFamily = JetBrainsMono,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary
                                    )
                                }
                                TextButton(
                                    onClick = { copyUserIdToClipboard("User ID", sheetMemberId) },
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .testTag("sheet_copy_user_id_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy User ID",
                                        tint = auraColors.accent,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Copy", fontWeight = FontWeight.Bold, color = auraColors.accent)
                                }
                            }
                        }
                        if (uiState.authMode == AuthMode.GOOGLE) {
                            HorizontalDivider(thickness = 0.6.dp, color = auraColors.borderSubtle)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilledTonalButton(
                                    onClick = { viewModel.triggerManualCloudSync() },
                                    enabled = !uiState.isManualCloudSyncing && !uiState.offlineOnlyMode,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = auraColors.accentSoft,
                                        contentColor = auraColors.accent
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 42.dp)
                                        .testTag("sheet_sync_now_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (uiState.isManualCloudSyncing) "Syncing..." else "Sync Now",
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                OutlinedButton(
                                    onClick = { showDeleteCloudDataDialog = true },
                                    enabled = !uiState.isManualCloudSyncing && !uiState.offlineOnlyMode,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    border = BorderStroke(0.8.dp, auraColors.danger.copy(alpha = 0.45f)),
                                    modifier = Modifier
                                        .heightIn(min = 42.dp)
                                        .testTag("sheet_delete_cloud_data_button")
                                ) {
                                    Text(
                                        text = "Delete Cloud",
                                        color = auraColors.danger,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        } else {
                            HorizontalDivider(thickness = 0.6.dp, color = auraColors.borderSubtle)
                            FilledTonalButton(
                                onClick = {
                                    showAccountSheet = false
                                    onConnectGoogleAccount()
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = auraColors.accentSoft,
                                    contentColor = auraColors.accent
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 42.dp)
                                    .testTag("sheet_connect_google_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudUpload,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Link Google for Cloud Sync",
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Centered Studio Avatar Preview + Photo Controls
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(auraColors.surface2)
                        .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(20.dp))
                        .drawWithCache {
                            val halo = activeColorPreset.ringColors.getOrElse(1) { auraColors.accent }
                            val glowRadius = size.width * 0.45f
                            val centerOffset = Offset(size.width / 2f, 62.dp.toPx())
                            val brush = if (glowRadius > 0f) {
                                Brush.radialGradient(
                                    colors = listOf(
                                        halo.copy(alpha = if (auraColors.isDark) 0.24f else 0.14f),
                                        Color.Transparent
                                    ),
                                    center = centerOffset,
                                    radius = glowRadius
                                )
                            } else null
                            onDrawBehind {
                                if (brush != null && glowRadius > 0f) {
                                    drawCircle(
                                        brush = brush,
                                        radius = glowRadius,
                                        center = centerOffset
                                    )
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(enabled = !isPickingPhoto) {
                                com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
                                runCatching {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }.onFailure {
                                    com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                }
                            }
                            .testTag("avatar_sheet_preview"),
                        contentAlignment = Alignment.Center
                    ) {
                        AuraProfileAvatar(
                            displayName = dialogDisplayName,
                            avatarSpec = selectedAvatar,
                            avatarColorHex = selectedAvatarColor,
                            size = 88.dp,
                            showEditBadge = true,
                            useCameraBadgeIcon = true
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalButton(
                            onClick = {
                                com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
                                runCatching {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }.onFailure {
                                    com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                }
                            },
                            enabled = !isPickingPhoto,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = auraColors.accentSoft,
                                contentColor = auraColors.accent
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("pick_avatar_photo_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoLibrary,
                                contentDescription = "Choose photo",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isPickingPhoto) "Loading..." else "Upload Photo",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (isCustomPhotoSelected) {
                            OutlinedButton(
                                onClick = { selectedAvatar = ProfileAvatarPreset.STUDIO.id },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(0.9.dp, auraColors.borderSubtle),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("reset_avatar_photo_button")
                            ) {
                                Text(
                                    text = "Use Studio",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                            }
                        }
                    }
                }

                // Avatar Style & Ring Color Customizer
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(auraColors.surface2)
                        .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Avatar Style",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textSecondary
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(ProfileAvatarPreset.entries, key = { it.id }) { preset ->
                            val isSelected = selectedAvatar.equals(preset.id, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isSelected) auraColors.accentSoft else auraColors.surface1.copy(alpha = 0.5f))
                                    .border(
                                        width = if (isSelected) 1.3.dp else 0.7.dp,
                                        color = if (isSelected) auraColors.accent else auraColors.borderSubtle,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable { selectedAvatar = preset.id }
                                    .padding(horizontal = 11.dp, vertical = 9.dp)
                                    .testTag("avatar_style_${preset.name.lowercase(Locale.ROOT)}")
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    AuraProfileAvatar(
                                        displayName = dialogDisplayName,
                                        avatarSpec = preset.id,
                                        avatarColorHex = selectedAvatarColor,
                                        size = 46.dp
                                    )
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) auraColors.accent else auraColors.textSecondary,
                                        maxLines = 1
                                    )
                                }
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(auraColors.accent),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = auraColors.onAccent,
                                            modifier = Modifier.size(11.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Halo Ring Color",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textSecondary
                        )
                        Text(
                            text = activeColorPreset.label,
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = activeColorPreset.ringColors.getOrElse(1) { auraColors.accent }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ProfileAvatarColorPreset.entries.forEach { preset ->
                            val isSelected = selectedAvatarColor.equals(preset.hex, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(CircleShape)
                                    .semantics {
                                        contentDescription = "${preset.label} avatar ring color${if (isSelected) ", selected" else ""}"
                                    }
                                    .clickable { selectedAvatarColor = preset.hex }
                                    .testTag("avatar_color_${preset.name.lowercase(Locale.ROOT)}"),
                                contentAlignment = Alignment.Center
                            ) {
                                val swatchBrush = remember(preset.ringColors) {
                                    Brush.linearGradient(preset.ringColors.take(2))
                                }
                                Box(
                                    modifier = Modifier
                                        .size(if (isSelected) 36.dp else 30.dp)
                                        .clip(CircleShape)
                                        .background(swatchBrush)
                                        .border(
                                            width = if (isSelected) 2.5.dp else 1.dp,
                                            color = if (isSelected) auraColors.textPrimary else auraColors.borderSubtle,
                                            shape = CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Compact Stats Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(auraColors.surface2)
                        .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    SheetStatMini(watchedCount.toString(), "Watched", auraColors.textPrimary)
                    SheetStatMini(favoriteCount.toString(), "Favs", Color(0xFFD97706))
                    SheetStatMini(watchLaterCount.toString(), "Later", auraColors.accent)
                    SheetStatMini(
                        downloadsCount.toString(),
                        "Offline",
                        auraColors.success
                    )
                }

                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it.take(60) },
                    label = { Text(stringResource(R.string.label_display_name)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
                            tint = auraColors.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    supportingText = {
                        Text(
                            text = "${nickname.length}/60",
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            color = auraColors.textMuted
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_nickname_input")
                )

                OutlinedTextField(
                    value = bioText,
                    onValueChange = { bioText = it.take(80) },
                    label = { Text(stringResource(R.string.label_profile_tagline_optional)) },
                    placeholder = { Text(stringResource(R.string.placeholder_profile_tagline)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.EditNote,
                            contentDescription = null,
                            tint = auraColors.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    supportingText = {
                        Text(
                            text = "${bioText.length}/80",
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            color = auraColors.textMuted
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_bio_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        enabled = !isSigningOut,
                        onClick = {
                            isSigningOut = true
                            scope.launch {
                                onSignOutSession()
                                isSigningOut = false
                                draftAccountSeedKey = ""
                                showAccountSheet = false
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, auraColors.danger.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("sign_out_button")
                    ) {
                        Text(
                            text = stringResource(
                                when {
                                    isSigningOut -> R.string.action_signing_out
                                    uiState.authMode == AuthMode.GUEST -> R.string.action_switch_account
                                    else -> R.string.action_sign_out
                                }
                            ),
                            color = auraColors.danger,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        enabled = !isSigningOut && !isPickingPhoto,
                        onClick = {
                            val committedAvatar = selectedAvatar
                            viewModel.updateUserProfile(
                                nickname = nickname,
                                bio = bioText,
                                avatar = committedAvatar,
                                avatarColor = selectedAvatarColor
                            )
                            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                pruneUnusedAvatarFiles(context, accountKey, keepAvatarSpec = committedAvatar)
                            }
                            draftAccountSeedKey = ""
                            showAccountSheet = false
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = auraColors.accent,
                            contentColor = auraColors.onAccent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("confirm_login_button")
                    ) {
                        Text(stringResource(R.string.action_save), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showDeleteCloudDataDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteCloudDataDialog = false },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = {
                Text(
                    text = "Delete Cloud Sync Data?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "This permanently deletes your synced settings, library, and cloud-backed API keys from Firestore. Local files on this device remain untouched.",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteCloudDataDialog = false
                        viewModel.deleteCloudSyncData()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = auraColors.danger,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Delete Cloud Data", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteCloudDataDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = auraColors.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun SheetStatMini(
    value: String,
    label: String,
    valueColor: Color
) {
    val auraColors = LocalAuraColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            fontFamily = JetBrainsMono,
            fontWeight = FontWeight.Bold,
            fontSize = 12.5.sp,
            color = valueColor,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = auraColors.textMuted
        )
    }
}

@Composable
private fun ProfileStatCell(
    count: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = count.toString(),
            fontFamily = JetBrainsMono,
            fontSize = 16.5.sp,
            fontWeight = FontWeight.ExtraBold,
            color = if (count > 0) auraColors.textPrimary else auraColors.textSecondary,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(1.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = auraColors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun YouTubeSectionHeader(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    actionTestTag: String? = null
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.ExtraBold,
            color = auraColors.textPrimary
        )
        Surface(
            onClick = onAction,
            shape = RoundedCornerShape(50),
            color = Color.Transparent,
            border = BorderStroke(0.9.dp, auraColors.borderSubtle),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = 36.dp)
                .then(if (actionTestTag != null) Modifier.testTag(actionTestTag) else Modifier)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = auraColors.textPrimary
                )
            }
        }
    }
}

@Composable
private fun YouTubeLibraryRow(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
    previewCover: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!previewCover.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(8.dp))
            ) {
                DecryptingCoverImage(
                    coverUrl = previewCover,
                    title = title,
                    seedId = title.hashCode(),
                    maxDecodeDimensionPx = 120,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = auraColors.textMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileCollectionDetailScreen(
    section: String,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val customCollectionId = remember(section) {
        if (section.startsWith("collection:")) section.removePrefix("collection:") else null
    }
    val customCollection = remember(uiState.customCollections, customCollectionId) {
        customCollectionId?.let { id -> uiState.customCollections.firstOrNull { it.id == id } }
    }
    val title = when {
        customCollection != null -> customCollection.name
        customCollectionId != null -> "Collection"
        section == "favorites" -> "Favorites"
        section == "watch_later" -> "Watch Later"
        section == "reminders" -> "Release Reminders"
        else -> "Watch History"
    }

    val allKnownCards = remember(
        section,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes,
        uiState.episodeReminders,
        uiState.detailCache
    ) {
        if (section == "favorites" || section == "watch_later" || customCollectionId != null) {
            resolveProfileKnownCards(uiState)
        } else {
            emptyList()
        }
    }
    val favoriteCards = remember(uiState.favs, allKnownCards) {
        if (section != "favorites") return@remember emptyList()
        val byId = allKnownCards.associateBy { it.id }
        uiState.favs.map { vid -> byId[vid] ?: VideoCard(id = vid, title = "Drama #$vid", cover = "") }
    }
    val watchLaterCards = remember(uiState.watchLater, allKnownCards) {
        if (section != "watch_later") return@remember emptyList()
        val byId = allKnownCards.associateBy { it.id }
        uiState.watchLater.map { vid -> byId[vid] ?: VideoCard(id = vid, title = "Drama #$vid", cover = "") }
    }
    val customCollectionCards = remember(customCollection, allKnownCards) {
        val col = customCollection ?: return@remember emptyList()
        val byId = allKnownCards.associateBy { it.id }
        col.videoIds.distinct().map { vid ->
            byId[vid] ?: VideoCard(id = vid, title = "Drama #$vid", cover = "")
        }
    }
    LaunchedEffect(section, uiState.favs, uiState.watchLater, customCollection?.id, customCollection?.videoIds, uiState.offlineOnlyMode) {
        if (uiState.offlineOnlyMode || !viewModel.isNetworkAvailable()) return@LaunchedEffect
        val targetIds = when {
            customCollection != null -> customCollection.videoIds
            section == "favorites" -> uiState.favs.toList()
            section == "watch_later" -> uiState.watchLater.toList()
            else -> emptyList()
        }
        val knownIds = allKnownCards.mapTo(HashSet()) { it.id }
        targetIds
            .filter { it > 0 && it !in knownIds }
            .take(12)
            .forEach { vid ->
                viewModel.ensureVideoCoverMetadata(vid)
            }
    }
    val totalNewReminderEps = remember(uiState.episodeReminders) {
        uiState.episodeReminders.sumOf { it.newEpisodeCount }
    }
    val dedupedHistoryCount = remember(uiState.history) {
        val seenTitles = HashSet<String>()
        uiState.history.distinctBy { it.id }.count { entry ->
            val norm = entry.title.trim().lowercase(Locale.ROOT)
            norm.isEmpty() || seenTitles.add(norm)
        }
    }
    val sectionCount = when {
        customCollection != null -> customCollectionCards.size
        section == "favorites" -> favoriteCards.size
        section == "watch_later" -> watchLaterCards.size
        section == "reminders" -> uiState.episodeReminders.size
        else -> dedupedHistoryCount
    }

    var confirmClearSection by remember { mutableStateOf<String?>(null) }
    var showRenameDialog by remember { mutableStateOf(false) }

    val gridCols = if (LocalConfiguration.current.screenWidthDp >= 520) 3 else 2
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
    Column(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = auraColors.textPrimary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("$sectionCount ${if (sectionCount == 1) "drama" else "dramas"}")
                        if (section == "reminders" && totalNewReminderEps > 0) {
                            append(" · $totalNewReminderEps new")
                        }
                    },
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    color = if (section == "reminders" && totalNewReminderEps > 0) auraColors.accent else auraColors.textMuted
                )
            }
            when {
                customCollection != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { showRenameDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("collection_rename_button")
                        ) {
                            Text("Rename", color = auraColors.accent, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                        TextButton(
                            onClick = { confirmClearSection = section },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("collection_delete_button")
                        ) {
                            Text("Delete", color = auraColors.danger, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }
                }
                section == "favorites" -> if (favoriteCards.isNotEmpty()) {
                    TextButton(onClick = { confirmClearSection = "favorites" }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text(stringResource(R.string.action_clear), color = auraColors.danger, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                }
                section == "watch_later" -> if (watchLaterCards.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { viewModel.downloadAllWatchLater() }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(stringResource(R.string.action_download_all), color = auraColors.accent, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                        TextButton(onClick = { confirmClearSection = "watch_later" }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(stringResource(R.string.action_clear), color = auraColors.danger, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }
                }
                section == "reminders" -> if (uiState.episodeReminders.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (totalNewReminderEps > 0) {
                            TextButton(
                                onClick = { viewModel.markAllReminderEpisodesSeen() },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.testTag("reminders_mark_all_seen_button")
                            ) {
                                Text(stringResource(R.string.action_mark_seen), color = auraColors.accent, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                            }
                        } else {
                            TextButton(
                                onClick = { viewModel.checkEpisodeReminders(manual = true) },
                                enabled = !uiState.isCheckingEpisodeReminders,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.testTag("reminders_check_now_button")
                            ) {
                                Text(
                                    text = if (uiState.isCheckingEpisodeReminders) "Checking..." else "Check",
                                    color = auraColors.accent,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        TextButton(onClick = { confirmClearSection = "reminders" }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(stringResource(R.string.action_clear), color = auraColors.danger, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }
                }
                else -> if (uiState.history.isNotEmpty()) {
                    TextButton(onClick = { confirmClearSection = "history" }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text(stringResource(R.string.action_clear), color = auraColors.danger, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        HorizontalDivider(color = auraColors.borderSubtle, thickness = 0.7.dp)

        val collectionListState = rememberPreservedLazyListState("sub:collection:$section")
        PullToRefreshBox(
            isRefreshing = if (section == "reminders") uiState.isCheckingEpisodeReminders else uiState.isRefreshingCatalog,
            onRefresh = {
                if (section == "reminders") {
                    viewModel.checkEpisodeReminders(manual = true)
                } else {
                    viewModel.refreshDiscoveryCatalog()
                }
            },
            modifier = Modifier.fillMaxSize()
        ) {
            val favoriteRows = remember(favoriteCards, gridCols) { favoriteCards.distinctBy { it.id }.chunked(gridCols) }
            val watchLaterRows = remember(watchLaterCards, gridCols) { watchLaterCards.distinctBy { it.id }.chunked(gridCols) }
            val customCollectionRows = remember(customCollectionCards, gridCols) { customCollectionCards.distinctBy { it.id }.chunked(gridCols) }
            val dedupedHistory = remember(uiState.history) {
                val seenTitles = HashSet<String>()
                uiState.history.distinctBy { it.id }.filter { entry ->
                    val norm = entry.title.trim().lowercase(Locale.ROOT)
                    norm.isEmpty() || seenTitles.add(norm)
                }
            }
            LazyColumn(
                state = collectionListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (AuraAdsManager.isAdsEnabled) {
                    item(key = "collection_banner_ad") {
                        AuraBannerAd(placementKey = "profile")
                    }
                }
                when {
                    customCollectionId != null -> {
                        if (customCollection == null || customCollectionCards.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.CollectionsBookmark,
                                    title = "Collection Is Empty",
                                    subtitle = "Tap More -> Save to Collection while watching to add dramas here.",
                                    ctaLabel = "Explore Dramas",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.CATEGORIES) }
                                )
                            }
                        } else {
                            items(
                                customCollectionRows,
                                key = { row -> row.joinToString("_") { it.id.toString() } }
                            ) { rowCards ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowCards.forEach { card ->
                                        DramaPosterCard(
                                            video = card,
                                            isSaved = true,
                                            onClick = { viewModel.openDramaInFeed(card, customCollectionCards) },
                                            onToggleSave = { viewModel.removeVideoFromCollection(customCollection.id, card.id) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    repeat((gridCols - rowCards.size).coerceAtLeast(0)) { Spacer(modifier = Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                    section == "favorites" -> {
                        if (favoriteCards.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.StarBorder,
                                    title = "No Favorites Yet",
                                    subtitle = "Star any drama while watching to save it here.",
                                    ctaLabel = "Explore Dramas",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.CATEGORIES) }
                                )
                            }
                        } else {
                            items(
                                favoriteRows,
                                key = { row -> row.joinToString("_") { it.id.toString() } }
                            ) { rowCards ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowCards.forEach { card ->
                                        DramaPosterCard(
                                            video = card,
                                            isSaved = true,
                                            onClick = { viewModel.openDramaInFeed(card, favoriteCards) },
                                            onToggleSave = { viewModel.toggleFavorite(card) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    repeat((gridCols - rowCards.size).coerceAtLeast(0)) { Spacer(modifier = Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                    section == "watch_later" -> {
                        if (watchLaterCards.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.WatchLater,
                                    title = "Watch Later Is Empty",
                                    subtitle = "Add dramas from Playback Options to build your queue.",
                                    ctaLabel = "Explore Dramas",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.CATEGORIES) }
                                )
                            }
                        } else {
                            items(
                                watchLaterRows,
                                key = { row -> row.joinToString("_") { it.id.toString() } }
                            ) { rowCards ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowCards.forEach { card ->
                                        DramaPosterCard(
                                            video = card,
                                            isSaved = uiState.favs.contains(card.id),
                                            onClick = { viewModel.openDramaInFeed(card, watchLaterCards) },
                                            onToggleSave = { viewModel.toggleFavorite(card) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    repeat((gridCols - rowCards.size).coerceAtLeast(0)) { Spacer(modifier = Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                    section == "reminders" -> {
                        if (uiState.episodeReminders.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.NotificationsNone,
                                    title = "No Release Reminders Yet",
                                    subtitle = "Tap the bell in any drama's Episodes sheet or Playback Options to get alerted when new episodes arrive.",
                                    ctaLabel = "Explore Dramas",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.HOME) }
                                )
                            }
                        } else {
                            items(uiState.episodeReminders.distinctBy { it.videoId }, key = { it.videoId }) { reminder ->
                                val nextEp = (reminder.latestSeenEpisodeCount + 1)
                                    .coerceIn(1, reminder.lastKnownEpisodeCount.coerceAtLeast(1))
                                Surface(
                                    onClick = { viewModel.openRemindedDrama(reminder) },
                                    shape = RoundedCornerShape(18.dp),
                                    color = auraColors.surface1,
                                    border = BorderStroke(
                                        width = if (reminder.hasNewEpisodes) 1.dp else 0.8.dp,
                                        color = if (reminder.hasNewEpisodes) auraColors.accent.copy(alpha = 0.55f) else auraColors.borderSubtle
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("reminder_row_${reminder.videoId}")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(68.dp)
                                                .height(86.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                        ) {
                                            DecryptingCoverImage(
                                                coverUrl = reminder.cover,
                                                title = reminder.title,
                                                seedId = reminder.videoId,
                                                maxDecodeDimensionPx = 240,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            if (reminder.hasNewEpisodes) {
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.TopStart)
                                                        .padding(5.dp)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(auraColors.accent)
                                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                                ) {
                                                    Text(
                                                        text = "+${reminder.newEpisodeCount}",
                                                        fontFamily = JetBrainsMono,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = auraColors.onAccent
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = reminder.title,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            val statusLine = when {
                                                reminder.hasNewEpisodes && reminder.newEpisodeCount == 1 ->
                                                    "New: Episode $nextEp ready"
                                                reminder.hasNewEpisodes ->
                                                    "New: Episodes $nextEp-${reminder.lastKnownEpisodeCount} ready"
                                                reminder.isFinished ->
                                                    "Completed · All ${formatCountLabel(reminder.lastKnownEpisodeCount, "episode")}"
                                                else ->
                                                    "Updating · ${formatCountLabel(reminder.lastKnownEpisodeCount, "episode")} tracked"
                                            }
                                            Text(
                                                text = statusLine,
                                                fontFamily = JetBrainsMono,
                                                fontSize = 11.sp,
                                                fontWeight = if (reminder.hasNewEpisodes) FontWeight.Bold else FontWeight.Medium,
                                                color = if (reminder.hasNewEpisodes) auraColors.accent else auraColors.textMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(auraColors.accentSoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Watch drama",
                                                tint = auraColors.accent,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(2.dp))
                                        IconButton(
                                            onClick = { viewModel.removeEpisodeReminder(reminder.videoId) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("remove_reminder_${reminder.videoId}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.NotificationsOff,
                                                contentDescription = "Remove release reminder",
                                                tint = auraColors.textMuted,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        if (uiState.history.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.History,
                                    title = "No Watch History Yet",
                                    subtitle = "Episodes you watch will appear here for quick resume.",
                                    ctaLabel = "Start Watching",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.HOME) }
                                )
                            }
                        } else {
                            items(dedupedHistory, key = { it.id }) { item ->
                                val progress = if (item.dur > 0) {
                                    (item.t.toFloat() / item.dur.toFloat()).coerceIn(0.03f, 1f)
                                } else 0.1f
                                Surface(
                                    onClick = {
                                        val card = uiState.knownVideos[item.id]
                                            ?: uiState.homeCatalog.firstOrNull { it.id == item.id }
                                            ?: VideoCard(
                                                id = item.id,
                                                title = item.title,
                                                cover = item.cover,
                                                tags = item.tags,
                                                episodeCount = item.episodeCount.coerceAtLeast(item.ep),
                                                totalEpisodes = item.episodeCount.coerceAtLeast(item.ep),
                                                isFinished = item.isFinished
                                            )
                                        val feedContext = if (uiState.homeCatalog.any { it.id == card.id }) {
                                            uiState.homeCatalog
                                        } else {
                                            listOf(card) + uiState.homeCatalog
                                        }
                                        viewModel.openDramaInFeed(card, feedContext, item.ep)
                                    },
                                    shape = RoundedCornerShape(18.dp),
                                    color = auraColors.surface1,
                                    border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(84.dp)
                                                .height(56.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        ) {
                                            DecryptingCoverImage(
                                                coverUrl = item.cover,
                                                title = item.title,
                                                seedId = item.id,
                                                maxDecodeDimensionPx = 240,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .fillMaxWidth()
                                                    .height(3.dp)
                                                    .background(Color.White.copy(alpha = 0.28f))
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxHeight()
                                                        .fillMaxWidth(progress)
                                                        .background(auraColors.accent)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.title,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = "Ep ${item.ep} · ${(progress * 100).toInt()}% watched",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 11.sp,
                                                color = auraColors.textMuted
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(auraColors.accentSoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Resume",
                                                tint = auraColors.accent,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(2.dp))
                                        IconButton(
                                            onClick = { viewModel.removeWatchHistoryItem(item.id) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("remove_history_${item.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove from watch history",
                                                tint = auraColors.textMuted,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRenameDialog && customCollection != null && !com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) {
        CreateOrRenameCollectionDialog(
            title = "Rename Collection",
            initialName = customCollection.name,
            confirmLabel = "Rename",
            onConfirm = { newName -> viewModel.renameDramaCollection(customCollection.id, newName) },
            onDismiss = { showRenameDialog = false }
        )
    }

    if (!com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) confirmClearSection?.let { targetSection ->
        val isCustomDelete = targetSection.startsWith("collection:")
        val titleText = when {
            isCustomDelete -> "Delete Collection?"
            targetSection == "favorites" -> "Clear Favorites?"
            targetSection == "watch_later" -> "Clear Watch Later?"
            targetSection == "reminders" -> "Clear Release Reminders?"
            else -> "Clear Watch History?"
        }
        val historyClearCount = remember(uiState.history) {
            val seenTitles = HashSet<String>()
            uiState.history.distinctBy { it.id }.count { entry ->
                val norm = entry.title.trim().lowercase(Locale.ROOT)
                norm.isEmpty() || seenTitles.add(norm)
            }
        }
        val bodyText = when {
            isCustomDelete -> "Delete \"${customCollection?.name ?: "this collection"}\"? Saved dramas will remain in your Favorites and Watch History."
            targetSection == "favorites" -> "Remove all ${formatCountLabel(favoriteCards.size, "saved drama", "saved dramas")} from Favorites?"
            targetSection == "watch_later" -> "Remove all ${formatCountLabel(watchLaterCards.size, "drama")} from Watch Later?"
            targetSection == "reminders" -> "Stop tracking episode releases for all ${formatCountLabel(uiState.episodeReminders.size, "drama")}?"
            else -> "Clear all ${formatCountLabel(historyClearCount, "drama")} from Watch History?"
        }
        AlertDialog(
            onDismissRequest = { confirmClearSection = null },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = { Text(titleText) },
            text = { Text(bodyText) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        when {
                            isCustomDelete -> {
                                val delId = targetSection.removePrefix("collection:")
                                viewModel.deleteDramaCollection(delId)
                                confirmClearSection = null
                                onBack()
                            }
                            targetSection == "favorites" -> {
                                viewModel.clearFavorites()
                                confirmClearSection = null
                            }
                            targetSection == "watch_later" -> {
                                viewModel.clearWatchLater()
                                confirmClearSection = null
                            }
                            targetSection == "reminders" -> {
                                viewModel.clearEpisodeReminders()
                                confirmClearSection = null
                            }
                            else -> {
                                viewModel.clearWatchHistory()
                                confirmClearSection = null
                            }
                        }
                    }
                ) {
                    Text(if (isCustomDelete) "Delete" else stringResource(R.string.action_clear), color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearSection = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
    }
}

@Composable
private fun ProfileReminderCard(
    reminder: EpisodeReminder,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val nextEp = (reminder.latestSeenEpisodeCount + 1)
        .coerceIn(1, reminder.lastKnownEpisodeCount.coerceAtLeast(1))
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = auraColors.surface1,
        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
        border = BorderStroke(
            width = if (reminder.hasNewEpisodes) 1.dp else 0.8.dp,
            color = if (reminder.hasNewEpisodes) auraColors.accent.copy(alpha = 0.6f) else auraColors.borderSubtle
        ),
        modifier = modifier
            .width(156.dp)
            .testTag("profile_reminder_card_${reminder.videoId}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.56f)
            ) {
                DecryptingCoverImage(
                    coverUrl = reminder.cover,
                    title = reminder.title,
                    seedId = reminder.videoId,
                    maxDecodeDimensionPx = 320,
                    modifier = Modifier.fillMaxSize()
                )
                val reminderCardScrim = remember {
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(reminderCardScrim)
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (reminder.hasNewEpisodes) auraColors.accent else Color(0xE62563EB))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = when {
                            reminder.hasNewEpisodes -> "+${reminder.newEpisodeCount} NEW"
                            reminder.isFinished -> "DONE"
                            else -> "EP ${reminder.lastKnownEpisodeCount}"
                        },
                        fontFamily = JetBrainsMono,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 7.dp, bottom = 7.dp)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(auraColors.accent.copy(alpha = 0.90f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (reminder.hasNewEpisodes) Icons.Default.PlayArrow else Icons.Default.NotificationsActive,
                        contentDescription = "Open reminded drama",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = reminder.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = when {
                        reminder.hasNewEpisodes -> "Watch Ep $nextEp now"
                        reminder.isFinished -> "Completed · ${reminder.lastKnownEpisodeCount} eps"
                        else -> "Tracking · ${reminder.lastKnownEpisodeCount} eps"
                    },
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    color = if (reminder.hasNewEpisodes) auraColors.accent else auraColors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
