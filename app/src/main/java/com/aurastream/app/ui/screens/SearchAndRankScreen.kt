package com.aurastream.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.R
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.BlContentMode
import com.aurastream.app.data.FeedContentFilter
import com.aurastream.app.data.FeedContentPreferences
import com.aurastream.app.data.RankItem
import com.aurastream.app.data.VideoCard
import java.util.Locale
import com.aurastream.app.ui.AuraUiState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.AuraBannerAd
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.DramaPosterCard
import com.aurastream.app.ui.components.EmptyStateBox
import com.aurastream.app.ui.components.formatCountLabel
import com.aurastream.app.ui.components.formatGenreTagLabel
import com.aurastream.app.ui.components.InfiniteScrollTrigger
import com.aurastream.app.ui.components.PaginatedListFooter
import com.aurastream.app.ui.components.RankRowItem
import com.aurastream.app.ui.components.ShimmerPosterGridSkeleton
import com.aurastream.app.ui.components.ShimmerRankSkeletonList
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel
) {
    val auraColors = LocalAuraColors.current
    val translationVersion by com.aurastream.app.data.HybridDramaTranslator.translationVersion.collectAsStateWithLifecycle()
    LaunchedEffect(uiState.searchPostResults) {
        if (uiState.searchPostResults.isNotEmpty()) {
            viewModel.ensureCommunityPostsTranslated(uiState.searchPostResults)
        }
    }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var searchTab by remember { mutableStateOf("dramas") }

    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    BackHandler(enabled = uiState.searchQuery.isNotBlank()) {
        focusManager.clearFocus()
        keyboardController?.hide()
        searchTab = "dramas"
        viewModel.updateSearchQuery("")
    }

    LaunchedEffect(Unit) {
        if (uiState.hotSearches.isEmpty() && uiState.tagGroups.isEmpty() && !uiState.isRefreshingCatalog) {
            viewModel.refreshTrendingSearches(silent = true)
        }
    }

    val bgBrush = remember(auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }

    val screenConfig = LocalConfiguration.current
    val isCompactLandscape = screenConfig.screenHeightDp < 500
    val gridCols = if (screenConfig.screenWidthDp >= 520) 3 else 2

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
            .displayCutoutPadding()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .testTag("search_screen_root"),
        contentAlignment = Alignment.TopCenter
    ) {
    Column(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize()
            .imePadding()
    ) {
        // Large editorial header ("Search")
        Column(
            modifier = Modifier.padding(
                start = 18.dp,
                end = 18.dp,
                top = if (isCompactLandscape) 6.dp else 10.dp,
                bottom = if (isCompactLandscape) 4.dp else 8.dp
            )
        ) {
            Text(
                text = "Search",
                style = if (isCompactLandscape) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.ExtraBold,
                color = auraColors.textPrimary
            )
            if (!isCompactLandscape) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Dramas, genres, creators, and charts",
                    style = MaterialTheme.typography.bodyMedium,
                    color = auraColors.textSecondary
                )
            }
        }

        // Elevated Pill Search Bar + Circular Trophy Button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(50),
                color = auraColors.surface1,
                shadowElevation = if (auraColors.isDark) 0.dp else 3.dp,
                border = BorderStroke(
                    width = if (uiState.searchQuery.isNotBlank()) 1.1.dp else 0.85.dp,
                    color = if (uiState.searchQuery.isNotBlank()) {
                        auraColors.accent.copy(alpha = 0.45f)
                    } else {
                        auraColors.borderSubtle
                    }
                )
            ) {
                TextField(
                    value = uiState.searchQuery,
                    onValueChange = { viewModel.updateSearchQuery(it) },
                    placeholder = {
                        Text(
                            text = "Search dramas or tags",
                            style = MaterialTheme.typography.bodyLarge,
                            color = auraColors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = if (uiState.searchQuery.isNotBlank()) auraColors.accent else auraColors.textMuted,
                            modifier = Modifier.size(21.dp)
                        )
                    },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    searchTab = "dramas"
                                    viewModel.updateSearchQuery("")
                                },
                                modifier = Modifier.testTag("clear_search_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = "Clear search",
                                    tint = auraColors.textMuted
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            viewModel.submitSearch()
                        }
                    ),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedTextColor = auraColors.textPrimary,
                        unfocusedTextColor = auraColors.textPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search_input")
                )
            }

            val hasQuery = uiState.searchQuery.isNotBlank()
            val actionBtnBg = when {
                hasQuery -> auraColors.accent
                auraColors.isDark -> auraColors.surface1
                else -> Color(0xFFFFFBEB)
            }
            val actionBtnBorder = when {
                hasQuery -> auraColors.accent
                auraColors.isDark -> auraColors.borderSubtle
                else -> Color(0xFFFDE68A)
            }
            val actionBtnTint = when {
                hasQuery -> auraColors.onAccent
                auraColors.isDark -> Color(0xFFFBBF24)
                else -> Color(0xFFD97706)
            }
            Surface(
                onClick = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    if (hasQuery) {
                        viewModel.submitSearch()
                    } else {
                        viewModel.pushSubScreen(SubScreen.Rankings("hot"))
                    }
                },
                shape = CircleShape,
                color = actionBtnBg,
                shadowElevation = if (hasQuery) 4.dp else 2.dp,
                modifier = Modifier
                    .size(50.dp)
                    .border(0.9.dp, actionBtnBorder, CircleShape)
                    .testTag("open_rankings_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (hasQuery) Icons.Default.Search else Icons.Default.EmojiEvents,
                        contentDescription = if (hasQuery) "Search" else "Rankings",
                        tint = actionBtnTint,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        if (uiState.searchQuery.isBlank()) {
            val exploreListState = rememberPreservedLazyListState("tab:search:explore")
            PullToRefreshBox(
                isRefreshing = uiState.isRefreshingCatalog,
                onRefresh = { viewModel.refreshDiscoveryCatalog() },
                modifier = Modifier.fillMaxSize()
            ) {
                LazyColumn(
                    state = exploreListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottomPadding + if (isCompactLandscape) 20.dp else 140.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                // Recent Searches (shown only when non-empty)
                if (uiState.searchHist.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(auraColors.surface1)
                                .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(24.dp))
                                .padding(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recent Searches",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = "Clear",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = auraColors.accent,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { viewModel.clearSearchHistory() }
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                        .testTag("clear_search_history_button")
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                uiState.searchHist.forEach { term ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(auraColors.surface2)
                                            .clickable {
                                                focusManager.clearFocus()
                                                keyboardController?.hide()
                                                searchTab = "dramas"
                                                viewModel.submitSearch(term)
                                            }
                                            .padding(start = 14.dp, end = 2.dp)
                                    ) {
                                        Text(
                                            text = term,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = auraColors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(CircleShape)
                                                .clickable { viewModel.removeSearchHistoryItem(term) }
                                                .testTag("remove_search_hist_$term"),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(auraColors.surface3.copy(alpha = 0.5f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Remove $term",
                                                    tint = auraColors.textMuted,
                                                    modifier = Modifier.size(13.dp)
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
                    item(key = "search_banner_ad") {
                        AuraBannerAd(placementKey = "search")
                    }
                }

                // Trending Searches Unified Card with Clean Hairline-Divided Rows (01..06)
                item {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(auraColors.accentSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.LocalFireDepartment,
                                            contentDescription = null,
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Trending Searches",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.refreshTrendingSearches() },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("refresh_trending_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Refresh trending",
                                        tint = auraColors.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            val hotItems = remember(
                                uiState.hotSearches,
                                uiState.rankingItems,
                                uiState.homeCatalog,
                                uiState.blContentMode,
                                uiState.hiddenTags,
                                uiState.dismissedVideoIds,
                                uiState.knownVideos
                            ) {
                                val prefs = FeedContentPreferences(
                                    blContentMode = uiState.blContentMode,
                                    hiddenTags = uiState.hiddenTags,
                                    dismissedVideoIds = uiState.dismissedVideoIds
                                )
                                val filteredHot = uiState.hotSearches.filterNot { h ->
                                    h.videoId in prefs.dismissedVideoIds ||
                                        (prefs.blContentMode == BlContentMode.HIDE && FeedContentFilter.isBlText(title = h.title)) ||
                                        (h.videoId > 0 && uiState.knownVideos[h.videoId]?.let { card ->
                                            FeedContentFilter.isHidden(card, prefs)
                                        } == true)
                                }
                                when {
                                    filteredHot.isNotEmpty() -> filteredHot.take(6)
                                    uiState.rankingItems.isNotEmpty() -> uiState.rankingItems.take(6).map { r ->
                                        com.aurastream.app.data.HotSearchVideo(
                                            videoId = r.videoId,
                                            title = r.title,
                                            plays = if (r.playCount > 0) "${r.playCount}" else ""
                                        )
                                    }
                                    else -> uiState.homeCatalog.take(6).map { c ->
                                        com.aurastream.app.data.HotSearchVideo(
                                            videoId = c.id,
                                            title = c.title,
                                            plays = if (c.hot > 0) "${c.hot}" else ""
                                        )
                                    }
                                }
                            }
                            if (hotItems.isEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "No trending titles loaded yet.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textSecondary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    TextButton(
                                        onClick = { viewModel.refreshTrendingSearches() },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("retry_trending_button")
                                    ) {
                                        Text(
                                            text = "Retry",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.accent
                                        )
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp)
                                ) {
                                    hotItems.forEachIndexed { idx, hot ->
                                        val rank = idx + 1
                                        val rankLabel = String.format(java.util.Locale.US, "%02d", rank)
                                        val badgeBg = when (rank) {
                                            1 -> Color(0x28F59E0B)
                                            2 -> Color(0x2264748B)
                                            3 -> Color(0x22D97706)
                                            else -> Color.Transparent
                                        }
                                        val rankColor = when (rank) {
                                            1 -> if (auraColors.isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
                                            2 -> if (auraColors.isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
                                            3 -> if (auraColors.isDark) Color(0xFFF59E0B) else Color(0xFF92400E)
                                            else -> auraColors.textMuted
                                        }
                                        val cleanPlays = hot.plays.trim()

                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 52.dp)
                                                .clickable {
                                                    focusManager.clearFocus()
                                                    keyboardController?.hide()
                                                    val rankMatch = uiState.rankingItems.firstOrNull { it.videoId == hot.videoId }
                                                    val card = uiState.knownVideos[hot.videoId]
                                                        ?: uiState.homeCatalog.firstOrNull { it.id == hot.videoId }
                                                        ?: uiState.shortDramas.firstOrNull { it.id == hot.videoId }
                                                        ?: uiState.animeDramas.firstOrNull { it.id == hot.videoId }
                                                        ?: rankMatch?.let { r ->
                                                            VideoCard(
                                                                id = r.videoId,
                                                                title = r.title,
                                                                cover = r.cover,
                                                                score = r.score,
                                                                hot = r.playCount,
                                                                tags = r.tags,
                                                                episodeCount = r.episodeCount,
                                                                totalEpisodes = r.episodeCount,
                                                                isFinished = r.isFinished
                                                            )
                                                        }
                                                        ?: if (hot.videoId > 0) {
                                                            VideoCard(
                                                                id = hot.videoId,
                                                                title = hot.title,
                                                                cover = ""
                                                            )
                                                        } else null
                                                    if (card != null) {
                                                        val feed = if (uiState.homeCatalog.any { it.id == card.id }) {
                                                            uiState.homeCatalog
                                                        } else {
                                                            listOf(card) + uiState.homeCatalog
                                                        }
                                                        viewModel.openDramaInFeed(card, feed)
                                                    } else {
                                                        searchTab = "dramas"
                                                        viewModel.submitSearch(hot.title)
                                                    }
                                                }
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(30.dp)
                                                    .height(24.dp)
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(badgeBg),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = rankLabel,
                                                    fontFamily = JetBrainsMono,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = if (rank <= 3) FontWeight.ExtraBold else FontWeight.Bold,
                                                    color = rankColor
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = hot.title,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.SemiBold,
                                                    color = auraColors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (cleanPlays.isNotEmpty()) {
                                                    Spacer(modifier = Modifier.height(1.dp))
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Icon(
                                                            imageVector = Icons.Default.PlayArrow,
                                                            contentDescription = null,
                                                            tint = auraColors.textMuted,
                                                            modifier = Modifier.size(12.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(2.dp))
                                                        Text(
                                                            text = "$cleanPlays plays",
                                                            fontFamily = JetBrainsMono,
                                                            fontSize = 10.5.sp,
                                                            color = auraColors.textSecondary
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                contentDescription = null,
                                                tint = auraColors.textMuted,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        if (idx < hotItems.lastIndex) {
                                            androidx.compose.material3.HorizontalDivider(
                                                modifier = Modifier.padding(start = 58.dp, end = 16.dp),
                                                thickness = 0.6.dp,
                                                color = auraColors.borderAlpha(0.72f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Trending Genres Card with "All Genres >" link & pill chips
                item {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(auraColors.accentSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Style,
                                        contentDescription = null,
                                        tint = auraColors.accent,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Trending Genres",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.textPrimary
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        viewModel.pushSubScreen(SubScreen.Tags)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "All Genres",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.accent
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        val feedPrefs = remember(uiState.blContentMode, uiState.hiddenTags, uiState.dismissedVideoIds) {
                            FeedContentPreferences(
                                blContentMode = uiState.blContentMode,
                                hiddenTags = uiState.hiddenTags,
                                dismissedVideoIds = uiState.dismissedVideoIds
                            )
                        }
                        val flatTags = remember(uiState.tagGroups, feedPrefs) {
                            FeedContentFilter.applyToTagGroups(uiState.tagGroups, feedPrefs).flatMap { it.tags }
                        }
                        val displayKeywords = remember(
                            uiState.searchKeywords,
                            flatTags,
                            uiState.homeCatalog,
                            uiState.shortDramas,
                            uiState.animeDramas,
                            feedPrefs
                        ) {
                            val rawList = when {
                                uiState.searchKeywords.isNotEmpty() -> uiState.searchKeywords
                                flatTags.isNotEmpty() -> flatTags.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct().take(16)
                                else -> (uiState.homeCatalog + uiState.shortDramas + uiState.animeDramas)
                                    .flatMap { it.tags }
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .take(16)
                            }
                            val mutedCanon = feedPrefs.hiddenTags.map { FeedContentFilter.canonicalTagKey(it) }.toSet()
                            rawList
                                .filterNot { kw ->
                                    (feedPrefs.blContentMode == BlContentMode.HIDE && FeedContentFilter.isBlTag(kw)) ||
                                        FeedContentFilter.canonicalTagKey(kw) in mutedCanon
                                }
                                .distinctBy { formatGenreTagLabel(it).lowercase(Locale.ROOT) }
                                .take(12)
                        }
                        if (displayKeywords.isEmpty()) {
                            Text(
                                text = "Popular genres will appear here once catalog tags finish loading.",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                displayKeywords.forEach { kw ->
                                    val label = remember(kw) { formatGenreTagLabel(kw) }
                                    Box(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clip(RoundedCornerShape(50))
                                            .clickable {
                                                focusManager.clearFocus()
                                                keyboardController?.hide()
                                                val matchedTag = flatTags.firstOrNull {
                                                    it.name.equals(kw, ignoreCase = true) ||
                                                        it.slug.equals(kw, ignoreCase = true) ||
                                                        it.name.equals(label, ignoreCase = true)
                                                }
                                                if (matchedTag != null) {
                                                    viewModel.pushSubScreen(SubScreen.TagDetail(matchedTag.copy(name = label)))
                                                } else {
                                                    searchTab = "dramas"
                                                    viewModel.submitSearch(kw)
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = if (auraColors.isDark) auraColors.surface2 else auraColors.accentSoft,
                                            border = BorderStroke(
                                                0.75.dp,
                                                if (auraColors.isDark) auraColors.borderSubtle else auraColors.accent.copy(alpha = 0.20f)
                                            )
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                            ) {
                                                Text(
                                                    text = "#",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.accent
                                                )
                                                Text(
                                                    text = label,
                                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                                                    fontWeight = FontWeight.Medium,
                                                    color = auraColors.textPrimary,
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
                    }
                }
            }
            }
        } else {
            // Active Search Results View
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChip(
                        selected = searchTab == "dramas",
                        onClick = { searchTab = "dramas" },
                        label = { Text(stringResource(R.string.tab_dramas_count, uiState.searchResults.size)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = auraColors.surface1,
                            labelColor = auraColors.textSecondary,
                            selectedContainerColor = auraColors.accent,
                            selectedLabelColor = auraColors.onAccent
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = searchTab == "dramas",
                            borderColor = auraColors.borderSubtle,
                            selectedBorderColor = auraColors.accent
                        )
                    )
                    FilterChip(
                        selected = searchTab == "posts",
                        onClick = { searchTab = "posts" },
                        label = { Text(stringResource(R.string.tab_community_posts_count, uiState.searchPostResults.size)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = auraColors.surface1,
                            labelColor = auraColors.textSecondary,
                            selectedContainerColor = auraColors.accent,
                            selectedLabelColor = auraColors.onAccent
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = searchTab == "posts",
                            borderColor = auraColors.borderSubtle,
                            selectedBorderColor = auraColors.accent
                        )
                    )
                }

                if (searchTab == "dramas") {
                    PullToRefreshBox(
                        isRefreshing = uiState.isSearching && uiState.searchResults.isNotEmpty(),
                        onRefresh = { viewModel.submitSearch(uiState.searchQuery, forceRefresh = true) },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (uiState.isSearching && uiState.searchResults.isEmpty()) {
                            ShimmerPosterGridSkeleton(rows = 3)
                        } else if (uiState.searchResults.isEmpty()) {
                            val isOnline = viewModel.isOnlineRequestsAllowed()
                            EmptyStateBox(
                                icon = Icons.Default.SearchOff,
                                title = "No Dramas Found",
                                subtitle = if (isOnline) {
                                    "No live catalog dramas matched \"${uiState.searchQuery}\". Try another title or genre."
                                } else {
                                    "You are offline and no downloaded or recent titles matched \"${uiState.searchQuery}\"."
                                },
                                ctaLabel = "Retry Search",
                                onCtaClick = { viewModel.submitSearch(uiState.searchQuery, forceRefresh = true) }
                            )
                        } else {
                            val rows = remember(uiState.searchResults, gridCols) {
                                uiState.searchResults.distinctBy { it.id }.chunked(gridCols)
                            }
                            val resultListState = rememberPreservedLazyListState("tab:search:dramas:${uiState.searchQuery.trim()}")
                            InfiniteScrollTrigger(
                                listState = resultListState,
                                bufferItems = 3,
                                enabled = uiState.hasMoreSearchVideos && !uiState.isSearching,
                                isLoading = uiState.isLoadingMoreSearchVideos,
                                itemCount = rows.size,
                                onLoadMore = { viewModel.loadMoreSearchVideos() }
                            )
                            LazyColumn(
                                state = resultListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottomPadding + if (isCompactLandscape) 20.dp else 140.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(
                                    rows,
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
                                                onClick = {
                                                    focusManager.clearFocus()
                                                    keyboardController?.hide()
                                                    viewModel.openDramaInFeed(card, uiState.searchResults)
                                                },
                                                onToggleSave = { viewModel.toggleFavorite(card) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                        repeat((gridCols - rowCards.size).coerceAtLeast(0)) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                                item(key = "search_videos_load_more_footer") {
                                    val scope = rememberCoroutineScope()
                                    PaginatedListFooter(
                                        keyToken = "search_v:${uiState.searchQuery}",
                                        itemCount = uiState.searchResults.size,
                                        hasMore = uiState.hasMoreSearchVideos && !uiState.isSearching,
                                        isLoading = uiState.isLoadingMoreSearchVideos,
                                        loadingLabel = "Loading more matches...",
                                        loadMoreLabel = "Load More Results",
                                        endLabel = "All ${formatCountLabel(uiState.searchResults.size, "match", "matches")} shown",
                                        onLoadMore = { viewModel.loadMoreSearchVideos() },
                                        onBackToTop = {
                                            scope.launch { resultListState.animateScrollToItem(0) }
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    PullToRefreshBox(
                        isRefreshing = uiState.isSearching && uiState.searchPostResults.isNotEmpty(),
                        onRefresh = { viewModel.submitSearch(uiState.searchQuery, forceRefresh = true) },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (uiState.isSearching && uiState.searchPostResults.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    color = auraColors.accent,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        } else if (uiState.searchPostResults.isEmpty()) {
                            val isOnline = viewModel.isOnlineRequestsAllowed()
                            EmptyStateBox(
                                icon = Icons.Default.Forum,
                                title = "No Community Posts Found",
                                subtitle = if (isOnline) {
                                    "No community discussions matched \"${uiState.searchQuery}\"."
                                } else {
                                    "You are offline. Reconnect to search community posts."
                                },
                                ctaLabel = "Retry Search",
                                onCtaClick = { viewModel.submitSearch(uiState.searchQuery, forceRefresh = true) }
                            )
                        } else {
                            val postListState = rememberPreservedLazyListState("tab:search:posts:${uiState.searchQuery.trim()}")
                            InfiniteScrollTrigger(
                                listState = postListState,
                                bufferItems = 4,
                                enabled = uiState.hasMoreSearchPosts && !uiState.isSearching,
                                isLoading = uiState.isLoadingMoreSearchPosts,
                                itemCount = uiState.searchPostResults.size,
                                onLoadMore = { viewModel.loadMoreSearchPosts() }
                            )
                            val uniqueSearchPosts = remember(uiState.searchPostResults) {
                                uiState.searchPostResults.distinctBy { it.id }
                            }
                            LazyColumn(
                                state = postListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottomPadding + if (isCompactLandscape) 20.dp else 140.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(uniqueSearchPosts, key = { it.id }) { post ->
                                    val postAuthorName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(post.author.name)
                                    val galleryCount = post.galleryImages.size
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(auraColors.surface1)
                                            .border(1.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                                            .clickable {
                                                focusManager.clearFocus()
                                                keyboardController?.hide()
                                                viewModel.pushSubScreen(SubScreen.PostDetail(post))
                                            }
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(64.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        ) {
                                            DecryptingCoverImage(
                                                coverUrl = post.cover,
                                                title = post.title,
                                                seedId = post.id,
                                                maxDecodeDimensionPx = 280,
                                                contentAlignment = Alignment.TopCenter,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            if (post.hasVideo || galleryCount > 1) {
                                                CommunityMediaBadge(
                                                    isVideo = post.hasVideo,
                                                    photoCount = galleryCount,
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(3.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = "@$postAuthorName",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = auraColors.accent,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier
                                                        .weight(1f, fill = false)
                                                        .minimumInteractiveComponentSize()
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .clickable {
                                                            focusManager.clearFocus()
                                                            keyboardController?.hide()
                                                            val resolvedId = viewModel.resolveAuthorId(post.author)
                                                            viewModel.pushSubScreen(
                                                                SubScreen.CreatorProfile(
                                                                    post.author.copy(id = resolvedId, name = postAuthorName)
                                                                )
                                                            )
                                                        }
                                                        .padding(vertical = 2.dp, horizontal = 4.dp)
                                                )
                                                if (post.hot > 0) {
                                                    Text(
                                                        text = if (post.hot >= 1000) "· ${post.hot / 1000}K views" else "· ${formatCountLabel(post.hot, "view")}",
                                                        fontFamily = JetBrainsMono,
                                                        fontSize = 10.sp,
                                                        color = auraColors.textMuted
                                                    )
                                                }
                                            }
                                            val safePostTitle = remember(post.id, post.title, post.rawTitle, translationVersion) {
                                                formatCommunityCardTitle(post)
                                            }
                                            val safePostDesc = remember(post.desc, post.rawDesc, translationVersion) {
                                                formatCommunityCardDesc(post.desc, post.rawDesc)
                                            }
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = safePostTitle,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = safePostDesc,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = auraColors.textSecondary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                item(key = "search_posts_load_more_footer") {
                                    val scope = rememberCoroutineScope()
                                    PaginatedListFooter(
                                        keyToken = "search_p:${uiState.searchQuery}",
                                        itemCount = uiState.searchPostResults.size,
                                        hasMore = uiState.hasMoreSearchPosts && !uiState.isSearching,
                                        isLoading = uiState.isLoadingMoreSearchPosts,
                                        loadingLabel = "Loading more posts...",
                                        loadMoreLabel = "Load More Posts",
                                        endLabel = "All ${formatCountLabel(uiState.searchPostResults.size, "post")} shown",
                                        onLoadMore = { viewModel.loadMoreSearchPosts() },
                                        onBackToTop = {
                                            scope.launch { postListState.animateScrollToItem(0) }
                                        }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RankingsScreen(
    initialType: String,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current

    LaunchedEffect(initialType) {
        val targetType = initialType.ifBlank { uiState.rankingType.ifBlank { "hot" } }
        if (!uiState.isLoadingRankings && (uiState.rankingItems.isEmpty() || uiState.rankingType != targetType)) {
            viewModel.setRankingType(targetType)
        }
    }

    val bgBrush = remember(auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding()
            .testTag("rankings_screen_root"),
        contentAlignment = Alignment.TopCenter
    ) {
    Column(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize()
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(auraColors.surface1)
                    .border(0.8.dp, auraColors.borderSubtle, CircleShape)
                    .testTag("rankings_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = auraColors.textPrimary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "AuraStream Official Charts",
                    style = MaterialTheme.typography.titleLarge,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Real-time popular short dramas & originals",
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Ranking category tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "hot" to "Hot Chart",
                "recommend" to "Top Rated",
                "potential" to "Rising Gems"
            ).forEach { (key, label) ->
                val selected = uiState.rankingType == key
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.setRankingType(key) },
                    label = { Text(label) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = auraColors.surface1,
                        labelColor = auraColors.textSecondary,
                        selectedContainerColor = auraColors.accent,
                        selectedLabelColor = auraColors.onAccent
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = auraColors.borderSubtle,
                        selectedBorderColor = auraColors.accent
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("rank_tab_$key")
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingCatalog || uiState.isLoadingRankings,
            onRefresh = {
                viewModel.setRankingType(uiState.rankingType)
                viewModel.refreshDiscoveryCatalog()
            },
            modifier = Modifier.fillMaxSize()
        ) {
            if (uiState.rankingItems.isEmpty()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (AuraAdsManager.isAdsEnabled) {
                        AuraBannerAd(
                            placementKey = "rankings",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                    if (uiState.isLoadingRankings || uiState.isLoadingFeed || uiState.isRefreshingCatalog) {
                        ShimmerRankSkeletonList(
                            count = 6,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    } else {
                        EmptyStateBox(
                            icon = Icons.Default.EmojiEvents,
                            title = "Charts Unavailable",
                            subtitle = "Unable to load live rankings from the current streaming source.",
                            ctaLabel = "Retry",
                            onCtaClick = { viewModel.setRankingType(uiState.rankingType) }
                        )
                    }
                }
            } else {
                val rankingCards = remember(uiState.rankingItems, uiState.knownVideos) {
                    uiState.rankingItems.map { rankItem ->
                        uiState.knownVideos[rankItem.videoId] ?: VideoCard(
                            id = rankItem.videoId,
                            title = rankItem.title,
                            cover = rankItem.cover,
                            score = rankItem.score,
                            hot = rankItem.playCount,
                            tags = rankItem.tags,
                            episodeCount = rankItem.episodeCount,
                            totalEpisodes = rankItem.episodeCount,
                            isFinished = rankItem.isFinished
                        )
                    }
                }
                val uniqueRankItems = remember(uiState.rankingItems) {
                    uiState.rankingItems.distinctBy { it.videoId }
                }
                val hasPodium = uniqueRankItems.size >= 3
                val podiumItems = remember(uniqueRankItems, hasPodium) {
                    if (hasPodium) uniqueRankItems.take(3) else emptyList()
                }
                val remainingRankItems = remember(uniqueRankItems, hasPodium) {
                    if (hasPodium) uniqueRankItems.drop(3) else uniqueRankItems
                }
                val rankListState = rememberPreservedLazyListState("sub:rankings:${uiState.rankingType}")
                LazyColumn(
                    state = rankListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (AuraAdsManager.isAdsEnabled) {
                        item(key = "rankings_banner_ad") {
                            AuraBannerAd(placementKey = "rankings")
                        }
                    }
                    if (podiumItems.size == 3) {
                        item(key = "rank_podium_${uiState.rankingType}") {
                            RankPodiumShowcase(
                                first = podiumItems[0],
                                second = podiumItems[1],
                                third = podiumItems[2],
                                onSelect = { rankItem ->
                                    val card = rankingCards.firstOrNull { it.id == rankItem.videoId }
                                    if (card != null) {
                                        viewModel.openDramaInFeed(card, rankingCards)
                                    }
                                }
                            )
                        }
                    }
                    items(remainingRankItems, key = { it.videoId }) { rankItem ->
                        RankRowItem(
                            item = rankItem,
                            onClick = {
                                val card = rankingCards.firstOrNull { it.id == rankItem.videoId }
                                if (card != null) {
                                    viewModel.openDramaInFeed(card, rankingCards)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun RankPodiumShowcase(
    first: RankItem,
    second: RankItem,
    third: RankItem,
    onSelect: (RankItem) -> Unit
) {
    val auraColors = LocalAuraColors.current
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = auraColors.surface1,
        shadowElevation = if (auraColors.isDark) 0.dp else 4.dp,
        border = BorderStroke(0.9.dp, auraColors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp)
            .testTag("rankings_podium_showcase")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.EmojiEvents,
                    contentDescription = null,
                    tint = Color(0xFFD97706),
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "TOP 3 PODIUM",
                    fontFamily = JetBrainsMono,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = auraColors.textSecondary
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                RankPodiumCard(
                    item = second,
                    medalLabel = "#2",
                    medalColor = Color(0xFF64748B),
                    isCenterLeader = false,
                    onClick = { onSelect(second) },
                    modifier = Modifier.weight(1f)
                )
                RankPodiumCard(
                    item = first,
                    medalLabel = "#1",
                    medalColor = Color(0xFFB45309),
                    isCenterLeader = true,
                    onClick = { onSelect(first) },
                    modifier = Modifier.weight(1.12f)
                )
                RankPodiumCard(
                    item = third,
                    medalLabel = "#3",
                    medalColor = Color(0xFFB45309),
                    isCenterLeader = false,
                    onClick = { onSelect(third) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun RankPodiumCard(
    item: RankItem,
    medalLabel: String,
    medalColor: Color,
    isCenterLeader: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (isCenterLeader) medalColor.copy(alpha = if (auraColors.isDark) 0.14f else 0.09f)
                else auraColors.surface2.copy(alpha = 0.55f)
            )
            .border(
                width = if (isCenterLeader) 1.2.dp else 0.7.dp,
                color = if (isCenterLeader) medalColor.copy(alpha = 0.55f) else auraColors.borderSubtle,
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(onClick = onClick)
            .padding(8.dp)
            .testTag("rank_podium_${item.videoId}"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val isCompactPodiumLandscape = LocalConfiguration.current.screenHeightDp < 500
        Box(
            modifier = Modifier
                .widthIn(max = if (isCompactPodiumLandscape) 108.dp else 188.dp)
                .fillMaxWidth()
                .aspectRatio(if (isCenterLeader) 0.72f else 0.78f)
                .clip(RoundedCornerShape(12.dp))
        ) {
            DecryptingCoverImage(
                coverUrl = item.cover,
                title = item.title,
                seedId = item.videoId,
                maxDecodeDimensionPx = 320,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(medalColor)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = medalLabel,
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
            }
            if (item.score > 0.0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xCC090C12))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = String.format(Locale.US, "%.1f", item.score),
                        fontFamily = JetBrainsMono,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFBBF24)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isCenterLeader) FontWeight.ExtraBold else FontWeight.Bold,
            color = auraColors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            lineHeight = 14.sp,
            modifier = Modifier.heightIn(min = 28.dp)
        )
    }
}

