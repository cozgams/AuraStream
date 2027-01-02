package com.aurastream.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.R
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.Author
import com.aurastream.app.data.BlContentMode
import com.aurastream.app.data.FeedContentFilter
import com.aurastream.app.data.FeedContentPreferences
import com.aurastream.app.data.HybridDramaTranslator
import com.aurastream.app.data.PostItem
import com.aurastream.app.data.TagGroup
import com.aurastream.app.data.TagItem
import com.aurastream.app.data.scrollKey
import com.aurastream.app.data.TopicCard
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import com.aurastream.app.ui.components.AuraBannerAd
import com.aurastream.app.ui.components.ContinueWatchingBar
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.DramaPosterCard
import com.aurastream.app.ui.components.EmptyStateBox
import com.aurastream.app.ui.components.InfiniteScrollTrigger
import com.aurastream.app.ui.components.LocalAuraScrollStates
import com.aurastream.app.ui.components.PaginatedListFooter
import com.aurastream.app.ui.components.ShimmerPosterGridSkeleton
import com.aurastream.app.ui.components.ShimmerPosterSkeletonRow
import com.aurastream.app.ui.components.formatCountLabel
import com.aurastream.app.ui.components.formatGenreTagLabel
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.components.videoEpisodeCountBadge
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel
) {
    val auraColors = LocalAuraColors.current
    val translationVersion by HybridDramaTranslator.translationVersion.collectAsStateWithLifecycle()
    val communityIdsKey = remember(uiState.communityPosts) {
        uiState.communityPosts.joinToString(",") { it.id.toString() }
    }
    LaunchedEffect(communityIdsKey) {
        if (uiState.communityPosts.isNotEmpty()) {
            viewModel.ensureCommunityPostsTranslated(uiState.communityPosts)
        }
    }
    val shortDramas = remember(uiState.shortDramas, uiState.homeCatalog, uiState.isLoadingShortDramas) {
        if (uiState.shortDramas.isNotEmpty()) {
            uiState.shortDramas.distinctBy { it.id }
        } else if (uiState.isLoadingShortDramas) {
            emptyList()
        } else {
            uiState.homeCatalog.filter { it.cate == "ai-duanju" }.distinctBy { it.id }
        }
    }
    val animeDramas = remember(uiState.animeDramas, uiState.homeCatalog, uiState.isLoadingAnimeDramas) {
        if (uiState.animeDramas.isNotEmpty()) {
            uiState.animeDramas.distinctBy { it.id }
        } else if (uiState.isLoadingAnimeDramas) {
            emptyList()
        } else {
            uiState.homeCatalog.filter { it.cate == "ai-manju" }.distinctBy { it.id }
        }
    }
    val featuredHero = remember(uiState.homeCatalog, shortDramas) {
        (uiState.homeCatalog.ifEmpty { shortDramas })
            .distinctBy { it.id }
            .take(5)
    }

    val bgBrush = remember(auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }

    val listState = rememberPreservedLazyListState("tab:categories")
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    PullToRefreshBox(
        isRefreshing = uiState.isRefreshingCatalog,
        onRefresh = { viewModel.refreshDiscoveryCatalog() },
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
            .displayCutoutPadding()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .testTag("categories_screen_root")
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
        val isCompactCatLandscape = LocalConfiguration.current.screenHeightDp < 500
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottomPadding + if (isCompactCatLandscape) 20.dp else 140.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Large Editorial Header ("Categories" + "Updated weekly with new series")
            item {
                Row(
                    modifier = Modifier.padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 3.dp,
                        border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.28f)),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.aura_logo),
                            contentDescription = "AuraStream Official Logo",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Column {
                        Text(
                            text = "Categories",
                            style = MaterialTheme.typography.headlineLarge,
                            color = auraColors.textPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Curated dramas & anime · Updated weekly",
                            style = MaterialTheme.typography.bodyMedium,
                            color = auraColors.textSecondary
                        )
                    }
                }
            }

            // Cinematic Featured Hero Carousel (real top series from live catalog)
            if (featuredHero.isNotEmpty()) {
                item {
                    FeaturedHeroCarousel(
                        items = featuredHero,
                        favIds = uiState.favs,
                        onWatch = { card -> viewModel.openDramaInFeed(card, featuredHero) },
                        onToggleSave = { card -> viewModel.toggleFavorite(card) }
                    )
                }
            }

            // Continue Watching Quick Resume Bar (only shown when user has real watch history)
            if (uiState.history.isNotEmpty()) {
                item {
                    ContinueWatchingBar(
                        history = uiState.history,
                        onResume = { progress ->
                            val card = uiState.knownVideos[progress.id]
                                ?: uiState.homeCatalog.firstOrNull { it.id == progress.id }
                                ?: VideoCard(
                                    id = progress.id,
                                    title = progress.title,
                                    cover = progress.cover,
                                    tags = progress.tags,
                                    episodeCount = progress.episodeCount.coerceAtLeast(progress.ep),
                                    totalEpisodes = progress.episodeCount.coerceAtLeast(progress.ep),
                                    isFinished = progress.isFinished
                                )
                            val feed = if (uiState.homeCatalog.any { it.id == card.id }) {
                                uiState.homeCatalog
                            } else {
                                listOf(card) + uiState.homeCatalog
                            }
                            viewModel.openDramaInFeed(card, feed, progress.ep)
                        }
                    )
                }
            }

            // Top Rankings Full-Width Card + 2-Column Topics & Genres Cards
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Rankings Banner Card
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(auraColors.surface1)
                            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(22.dp))
                            .clickable { viewModel.pushSubScreen(SubScreen.Rankings("hot")) }
                            .padding(horizontal = 16.dp, vertical = 16.dp)
                            .testTag("hub_rankings_card"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.EmojiEvents,
                                contentDescription = "Rankings",
                                tint = auraColors.accent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Rankings",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Top Charts · Trending · Staff Picks",
                                style = MaterialTheme.typography.bodyMedium,
                                color = auraColors.textSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = auraColors.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // 2-Column Topics & Genres Cards
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        QuickCategoryCard(
                            icon = Icons.Default.CollectionsBookmark,
                            title = "Topics",
                            subtitle = "Curated series",
                            onClick = { viewModel.pushSubScreen(SubScreen.Topics) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("hub_topics_card")
                        )
                        QuickCategoryCard(
                            icon = Icons.Default.LocalOffer,
                            title = "Genres",
                            subtitle = "Browse by tags",
                            onClick = { viewModel.pushSubScreen(SubScreen.Tags) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("hub_tags_card")
                        )
                    }
                }
            }

            if (AuraAdsManager.isAdsEnabled) {
                item(key = "categories_banner_ad") {
                    AuraBannerAd(placementKey = "categories")
                }
            }

            // Channel 1: Short Dramas
            item {
                ChannelCarouselSection(
                    icon = Icons.Default.Movie,
                    title = "Short Dramas",
                    subtitle = "Fast-paced & viral short series",
                    items = shortDramas,
                    isLoading = uiState.isLoadingShortDramas || uiState.isLoadingFeed || uiState.isRefreshingCatalog,
                    favIds = uiState.favs,
                    onViewAll = {
                        viewModel.pushSubScreen(SubScreen.Channel("ai-duanju", "Short Dramas"))
                    },
                    onRetry = { viewModel.refreshDiscoveryCatalog() },
                    onSelectCard = { card ->
                        viewModel.openDramaInFeed(card, shortDramas)
                    },
                    onToggleSave = { card -> viewModel.toggleFavorite(card) }
                )
            }

            // Channel 2: Anime Dramas
            item {
                ChannelCarouselSection(
                    icon = Icons.Default.AutoAwesome,
                    title = "Anime Dramas",
                    subtitle = "Animated comic dramas · Weekly updates",
                    items = animeDramas,
                    isLoading = uiState.isLoadingAnimeDramas || uiState.isLoadingFeed || uiState.isRefreshingCatalog,
                    favIds = uiState.favs,
                    onViewAll = {
                        viewModel.pushSubScreen(SubScreen.Channel("ai-manju", "Anime Dramas"))
                    },
                    onRetry = { viewModel.refreshDiscoveryCatalog() },
                    onSelectCard = { card ->
                        viewModel.openDramaInFeed(card, animeDramas)
                    },
                    onToggleSave = { card -> viewModel.toggleFavorite(card) }
                )
            }

        // Channel 3: Community Discussions (Clean SFW Horizontal Posters)
        item {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Community",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Hot topics, discussions & reviews",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .widthIn(min = 48.dp)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { viewModel.pushSubScreen(SubScreen.CommunityPosts) }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("hub_community_card")
                    ) {
                        Text(
                            text = "All",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = auraColors.textSecondary
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = auraColors.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (uiState.communityPosts.isEmpty() && (uiState.isLoadingFeed || uiState.isRefreshingCatalog)) {
                    ShimmerPosterSkeletonRow(count = 3)
                } else if (uiState.communityPosts.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(auraColors.surface1)
                            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Community threads unavailable right now.",
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textMuted,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .widthIn(min = 48.dp)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { viewModel.refreshDiscoveryCatalog() }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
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
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(uiState.communityPosts.distinctBy { it.id }, key = { it.id }) { post ->
                            Column(
                                modifier = Modifier
                                    .width(142.dp)
                                    .clickable {
                                        viewModel.pushSubScreen(SubScreen.PostDetail(post))
                                    }
                            ) {
                                val cardTitle = remember(post.id, post.title, post.rawTitle, translationVersion) {
                                    formatCommunityCardTitle(post)
                                }
                                val galleryCount = post.galleryImages.size
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(0.75f)
                                        .clip(RoundedCornerShape(18.dp))
                                        .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = post.cover,
                                        title = cardTitle,
                                        seedId = post.id,
                                        contentAlignment = Alignment.TopCenter,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (post.hasVideo || galleryCount > 1) {
                                        CommunityMediaBadge(
                                            isVideo = post.hasVideo,
                                            photoCount = galleryCount,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(8.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = cardTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                val metaText = when {
                                    post.hot >= 1000 -> String.format(java.util.Locale.US, "%.1fK views", post.hot / 1000.0)
                                    post.hot > 0 -> formatCountLabel(post.hot, "view")
                                    post.likeCount > 0 -> formatCountLabel(post.likeCount, "like")
                                    post.author.name.isNotBlank() -> "@${com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(post.author.name)}"
                                    else -> ""
                                }
                                if (metaText.isNotEmpty()) {
                                    Text(
                                        text = metaText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textMuted,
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

            // Quiet Footer
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "— All Channels Displayed —",
                        style = MaterialTheme.typography.bodyMedium,
                        color = auraColors.textMuted
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun FeaturedHeroCarousel(
    items: List<VideoCard>,
    favIds: Set<Int>,
    onWatch: (VideoCard) -> Unit,
    onToggleSave: (VideoCard) -> Unit
) {
    val auraColors = LocalAuraColors.current
    val pagerState = rememberPagerState(pageCount = { items.size })
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(pagerState, items.size) {
        if (items.size <= 1) return@LaunchedEffect
        while (true) {
            delay(5500L)
            if (!pagerState.isScrollInProgress && items.size > 1) {
                val nextPage = (pagerState.currentPage + 1) % items.size
                runCatching { pagerState.animateScrollToPage(nextPage) }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("featured_hero_carousel"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HorizontalPager(
            state = pagerState,
            key = { idx -> "${items.getOrNull(idx)?.id ?: "hero"}_$idx" },
            pageSpacing = 12.dp,
            modifier = Modifier.fillMaxWidth()
        ) { idx ->
            val card = items.getOrNull(idx) ?: return@HorizontalPager
            val isSaved = favIds.contains(card.id)
            val heroBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.14f) else auraColors.borderSubtle
            val pillBg = if (auraColors.isDark) Color(0xA6090C12) else Color(0xF5FFFFFF)
            val pillBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.22f) else auraColors.borderSubtle
            val pillFg = if (auraColors.isDark) Color.White else auraColors.textPrimary

            val isCompactHeroLandscape = LocalConfiguration.current.screenHeightDp < 500
            if (auraColors.isDark) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isCompactHeroLandscape) Modifier.height(210.dp) else Modifier.aspectRatio(1.62f))
                        .clip(RoundedCornerShape(22.dp))
                        .background(auraColors.surface1)
                        .border(0.9.dp, heroBorder, RoundedCornerShape(22.dp))
                        .clickable { onWatch(card) }
                        .testTag("hero_card_${card.id}")
                ) {
                    DecryptingCoverImage(
                        coverUrl = card.cover,
                        title = card.title,
                        seedId = card.id,
                        modifier = Modifier.fillMaxSize()
                    )
                    val heroScrimBrush = remember {
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.50f),
                                Color.Black.copy(alpha = 0.88f)
                            )
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .fillMaxHeight(0.62f)
                            .background(heroScrimBrush)
                    )
                    HeroBadgesRow(
                        card = card,
                        pillBg = pillBg,
                        pillBorder = pillBorder,
                        pillFg = pillFg,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                    )
                    HeroInfoBlock(
                        card = card,
                        isSaved = isSaved,
                        titleFg = Color.White,
                        subFg = Color.White.copy(alpha = 0.78f),
                        pillBg = pillBg,
                        pillBorder = pillBorder,
                        pillFg = pillFg,
                        onWatch = { onWatch(card) },
                        onToggleSave = { onToggleSave(card) },
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(14.dp)
                    )
                }
            } else {
                // Split Editorial Hero Card for Light Mode: elevated surface with full clarity artwork above crisp info footer
                Surface(
                    onClick = { onWatch(card) },
                    shape = RoundedCornerShape(22.dp),
                    color = auraColors.surface1,
                    shadowElevation = 6.dp,
                    border = BorderStroke(1.dp, heroBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hero_card_${card.id}")
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (isCompactHeroLandscape) Modifier.height(130.dp) else Modifier.aspectRatio(1.92f))
                        ) {
                            DecryptingCoverImage(
                                coverUrl = card.cover,
                                title = card.title,
                                seedId = card.id,
                                modifier = Modifier.fillMaxSize()
                            )
                            HeroBadgesRow(
                                card = card,
                                pillBg = pillBg,
                                pillBorder = pillBorder,
                                pillFg = pillFg,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(12.dp)
                            )
                        }
                        HeroInfoBlock(
                            card = card,
                            isSaved = isSaved,
                            titleFg = auraColors.textPrimary,
                            subFg = auraColors.textSecondary,
                            pillBg = auraColors.surface2,
                            pillBorder = auraColors.borderSubtle,
                            pillFg = auraColors.textPrimary,
                            onWatch = { onWatch(card) },
                            onToggleSave = { onToggleSave(card) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        )
                    }
                }
            }
        }

        if (items.size > 1) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items.indices.forEach { dotIdx ->
                        val selected = pagerState.currentPage == dotIdx
                        val dotWidth by animateDpAsState(
                            targetValue = if (selected) 22.dp else 7.dp,
                            animationSpec = tween(durationMillis = 220),
                            label = "heroDotWidth"
                        )
                        Box(
                            modifier = Modifier
                                .height(48.dp)
                                .widthIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .semantics {
                                    role = Role.Tab
                                    this.selected = selected
                                    contentDescription = "Slide ${dotIdx + 1} of ${items.size}"
                                }
                                .clickable {
                                    coroutineScope.launch {
                                        runCatching { pagerState.animateScrollToPage(dotIdx) }
                                    }
                                }
                                .padding(horizontal = 4.dp)
                                .testTag("hero_dot_$dotIdx"),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(dotWidth)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (selected) auraColors.accent
                                        else auraColors.textMuted.copy(alpha = 0.35f)
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroBadgesRow(
    card: VideoCard,
    pillBg: Color,
    pillBorder: Color,
    pillFg: Color,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "FEATURED",
            fontFamily = JetBrainsMono,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(auraColors.accent)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
        Text(
            text = videoEpisodeCountBadge(card.episodeCount),
            fontFamily = JetBrainsMono,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = pillFg,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(pillBg)
                .border(0.6.dp, pillBorder, RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
        if (card.score > 0.0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(pillBg)
                    .border(0.6.dp, Color(0x66D97706), RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Star,
                    contentDescription = null,
                    tint = Color(0xFFD97706),
                    modifier = Modifier.size(11.dp)
                )
                Text(
                    text = String.format(java.util.Locale.US, "%.1f", card.score),
                    fontFamily = JetBrainsMono,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = pillFg
                )
            }
        }
    }
}

@Composable
private fun HeroInfoBlock(
    card: VideoCard,
    isSaved: Boolean,
    titleFg: Color,
    subFg: Color,
    pillBg: Color,
    pillBorder: Color,
    pillFg: Color,
    onWatch: () -> Unit,
    onToggleSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(modifier = modifier) {
        Text(
            text = card.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.ExtraBold,
            color = titleFg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val displayTags = remember(card.tags) {
            card.tags
                .map { formatGenreTagLabel(it) }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(3)
        }
        if (displayTags.isNotEmpty()) {
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = displayTags.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = subFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(50))
                    .background(auraColors.accent)
                    .clickable(onClick = onWatch)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Watch now",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Watch Now",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(50))
                    .background(pillBg)
                    .border(0.8.dp, pillBorder, RoundedCornerShape(50))
                    .clickable(onClick = onToggleSave)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = if (isSaved) Icons.Default.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (isSaved) "Saved" else "Save",
                    tint = if (isSaved) Color(0xFFD97706) else pillFg,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = if (isSaved) "Saved" else "Save",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = pillFg
                )
            }
        }
    }
}

@Composable
private fun QuickCategoryCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(auraColors.surface1)
            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(auraColors.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = auraColors.accent,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = auraColors.textPrimary
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = auraColors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ChannelCarouselSection(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    items: List<com.aurastream.app.data.VideoCard>,
    isLoading: Boolean = false,
    favIds: Set<Int>,
    onViewAll: () -> Unit,
    onRetry: () -> Unit,
    onSelectCard: (com.aurastream.app.data.VideoCard) -> Unit,
    onToggleSave: (com.aurastream.app.data.VideoCard) -> Unit
) {
    val auraColors = LocalAuraColors.current
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(auraColors.accentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = auraColors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textSecondary
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .widthIn(min = 48.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onViewAll)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "All",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = auraColors.textSecondary
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = auraColors.textMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (items.isEmpty() && isLoading) {
            ShimmerPosterSkeletonRow(count = 3)
        } else if (items.isEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(auraColors.surface1)
                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Unable to load $title",
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textMuted,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .widthIn(min = 48.dp)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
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
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(items.distinctBy { it.id }, key = { it.id }) { card ->
                    DramaPosterCard(
                        video = card,
                        isSaved = favIds.contains(card.id),
                        onClick = { onSelectCard(card) },
                        onToggleSave = { onToggleSave(card) },
                        modifier = Modifier.width(142.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelDetailScreen(
    cate: String,
    title: String,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val scrollStore = LocalAuraScrollStates.current
    val coroutineScope = rememberCoroutineScope()
    val sortStoreKey = "sub:channel:$cate:sort"
    val statusStoreKey = "sub:channel:$cate:status"
    var sortMode by remember(cate) {
        mutableStateOf(scrollStore.getString(sortStoreKey, uiState.channelSortByCate[cate] ?: "hot"))
    }
    LaunchedEffect(cate, uiState.channelSortByCate[cate]) {
        val activeSort = uiState.channelSortByCate[cate]
        if (!activeSort.isNullOrBlank() && activeSort != sortMode) {
            sortMode = activeSort
            scrollStore.saveString(sortStoreKey, activeSort)
        }
    }
    var statusFilter by remember(cate) { mutableStateOf(scrollStore.getString(statusStoreKey, "all")) }
    val listState = rememberPreservedLazyListState("sub:channel:$cate")

    // Keep strict append-only server order across pages so newly loaded pages ALWAYS append below the viewport
    val filtered = remember(uiState.channelVideos, uiState.homeCatalog, uiState.isLoadingChannel, cate, statusFilter) {
        val channelLoaded = uiState.channelVideos[cate]
        val base = when {
            channelLoaded != null -> channelLoaded
            uiState.isLoadingChannel -> emptyList()
            else -> when (cate) {
                "originals", "original" -> uiState.homeCatalog.filter { it.isOriginal == 1 }
                else -> uiState.homeCatalog.filter { it.cate == cate }
            }
        }
        when (statusFilter) {
            "finished" -> base.filter { it.isFinished }
            "ongoing" -> base.filter { !it.isFinished }
            else -> base
        }
    }
    val gridCols = if (LocalConfiguration.current.screenWidthDp >= 520) 3 else 2
    val rows = remember(filtered, gridCols) { filtered.distinctBy { it.id }.chunked(gridCols) }
    val hasMoreChannel = uiState.channelHasMoreByCate[cate] ?: (filtered.size >= 8)
    val showScrollTop by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex >= 5 }
    }

    InfiniteScrollTrigger(
        listState = listState,
        bufferItems = 3,
        enabled = hasMoreChannel && !uiState.isLoadingChannel,
        isLoading = uiState.isLoadingMoreChannel,
        itemCount = rows.size,
        onLoadMore = { viewModel.loadMoreChannelVideos(cate, sortMode) }
    )
    LaunchedEffect(statusFilter, filtered.size, hasMoreChannel, uiState.isLoadingChannel, uiState.isLoadingMoreChannel) {
        if (statusFilter != "all" && filtered.size < 6 && hasMoreChannel && !uiState.isLoadingChannel && !uiState.isLoadingMoreChannel) {
            viewModel.loadMoreChannelVideos(cate, sortMode)
        }
    }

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
        SubScreenTopBar(
            title = title,
            subtitle = if (uiState.isLoadingChannel && filtered.isEmpty()) "Loading series..." else "${formatCountLabel(filtered.size, "title")} available",
            onBack = onBack
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "hot" to "Most Popular",
                "latest" to "Latest",
                "score" to "Highest Score",
                "episodes" to "Full Length"
            ).forEach { (k, label) ->
                val selected = sortMode == k
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (sortMode != k) {
                            sortMode = k
                            scrollStore.saveString(sortStoreKey, k)
                            scrollStore.save("sub:channel:$cate", 0, 0)
                            coroutineScope.launch { listState.scrollToItem(0) }
                            viewModel.loadChannelVideos(cate, sort = k, forceRefresh = false)
                        }
                    },
                    label = { Text(label, maxLines = 1) },
                    shape = RoundedCornerShape(12.dp),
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
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            listOf("all" to "All Status", "finished" to "Completed", "ongoing" to "Ongoing").forEach { (k, label) ->
                val selected = statusFilter == k
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (statusFilter != k) {
                            statusFilter = k
                            scrollStore.saveString(statusStoreKey, k)
                            scrollStore.save("sub:channel:$cate", 0, 0)
                            coroutineScope.launch { listState.scrollToItem(0) }
                        }
                    },
                    label = { Text(label, maxLines = 1) },
                    shape = RoundedCornerShape(12.dp),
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
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        HorizontalDivider(
            thickness = 0.6.dp,
            color = auraColors.borderAlpha(0.65f)
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "channel",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            PullToRefreshBox(
                isRefreshing = uiState.isRefreshingSubScreen,
                onRefresh = { viewModel.loadChannelVideos(cate, sort = sortMode, forceRefresh = true) },
                modifier = Modifier.fillMaxSize()
            ) {
                if (uiState.isLoadingChannel && filtered.isEmpty()) {
                    ShimmerPosterGridSkeleton(rows = 3)
                } else if (filtered.isEmpty()) {
                    EmptyStateBox(
                        icon = Icons.Default.Movie,
                        title = "No $title Available",
                        subtitle = "No series loaded for this filter or source right now.",
                        ctaLabel = "Retry",
                        onCtaClick = {
                            statusFilter = "all"
                            scrollStore.saveString(statusStoreKey, "all")
                            viewModel.loadChannelVideos(cate, sort = sortMode, forceRefresh = true)
                        }
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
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
                                        onClick = { viewModel.openDramaInFeed(card, filtered) },
                                        onToggleSave = { viewModel.toggleFavorite(card) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat((gridCols - rowCards.size).coerceAtLeast(0)) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                        item(key = "channel_load_more_footer") {
                            PaginatedListFooter(
                                keyToken = "$cate:$sortMode:$statusFilter",
                                itemCount = filtered.size,
                                hasMore = hasMoreChannel,
                                isLoading = uiState.isLoadingMoreChannel,
                                loadingLabel = "Loading more series...",
                                loadMoreLabel = "Load More Series",
                                endLabel = "All ${formatCountLabel(filtered.size, "title")} loaded",
                                buttonTestTag = "channel_load_more_button",
                                onLoadMore = { viewModel.loadMoreChannelVideos(cate, sortMode) },
                                onBackToTop = {
                                    coroutineScope.launch { listState.animateScrollToItem(0) }
                                }
                            )
                        }
                    }
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollTop,
                enter = fadeIn() + scaleIn(initialScale = 0.85f),
                exit = fadeOut() + scaleOut(targetScale = 0.85f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 18.dp)
            ) {
                Surface(
                    onClick = { coroutineScope.launch { listState.animateScrollToItem(0) } },
                    shape = CircleShape,
                    color = auraColors.surface1,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .size(48.dp)
                        .border(0.8.dp, auraColors.borderSubtle, CircleShape)
                        .testTag("channel_back_to_top")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = "Back to top",
                            tint = auraColors.accent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopicsScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val listState = rememberPreservedLazyListState("sub:topics")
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
        SubScreenTopBar(
            title = "Curated Anthologies",
            subtitle = "Handpicked drama collections by theme",
            onBack = onBack
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "topics",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }

        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingCatalog,
            onRefresh = { viewModel.refreshDiscoveryCatalog() },
            modifier = Modifier.fillMaxSize()
        ) {
            if (uiState.topics.isEmpty() && (uiState.isRefreshingCatalog || uiState.isLoadingFeed)) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = auraColors.accent)
                }
            } else if (uiState.topics.isEmpty()) {
                EmptyStateBox(
                    icon = Icons.Default.CollectionsBookmark,
                    title = "No Collections Loaded",
                    subtitle = "Unable to load curated anthologies from the active streaming line.",
                    ctaLabel = "Retry",
                    onCtaClick = { viewModel.refreshDiscoveryCatalog() }
                )
            } else {
                val uniqueTopics = remember(uiState.topics) { uiState.topics.distinctBy { it.id } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(uniqueTopics, key = { it.id }) { topic ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(auraColors.surface1)
                                .border(1.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                                .clickable {
                                    viewModel.pushSubScreen(SubScreen.TopicDetail(topic))
                                }
                                .padding(14.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                DecryptingCoverImage(
                                    coverUrl = topic.cover,
                                    title = topic.title,
                                    seedId = topic.id,
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${topic.videoCount} SERIES COLLECTION",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.accent
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val cleanTopicTitle = remember(topic.title) {
                                        topic.title.replace(Regex("(?i)\\bAIShort\\b"), "AI Short")
                                            .replace(Regex("(?i)AIShort"), "AI Short")
                                    }
                                    Text(
                                        text = cleanTopicTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = auraColors.textPrimary
                                    )
                                    val cleanIntro = remember(topic.intro, topic.videoCount) {
                                        val trimmed = topic.intro.trim()
                                        if (trimmed.isEmpty() ||
                                            trimmed.contains("offline English translation is not yet available", ignoreCase = true) ||
                                            trimmed.contains("Original article text is in Chinese", ignoreCase = true)
                                        ) {
                                            "Tap to browse ${formatCountLabel(topic.videoCount, "curated series", "curated series")}"
                                        } else {
                                            trimmed
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = cleanIntro,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textSecondary,
                                        maxLines = 2,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopicDetailScreen(
    topic: TopicCard,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val listState = rememberPreservedLazyListState("sub:topic:${topic.slug}")
    val cleanTopicTitle = remember(topic.title) {
        topic.title.replace(Regex("(?i)\\bAIShort\\b"), "AI Short")
            .replace(Regex("(?i)AIShort"), "AI Short")
    }
    val cleanTopicSubtitle = remember(topic.intro, topic.videoCount) {
        val trimmed = topic.intro.trim()
        if (trimmed.isEmpty() ||
            trimmed.contains("offline English translation is not yet available", ignoreCase = true) ||
            trimmed.contains("Original article text is in Chinese", ignoreCase = true)
        ) {
            formatCountLabel(topic.videoCount, "curated series", "curated series")
        } else {
            trimmed
        }
    }
    val topicGridCols = if (LocalConfiguration.current.screenWidthDp >= 520) 3 else 2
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
        SubScreenTopBar(
            title = cleanTopicTitle,
            subtitle = cleanTopicSubtitle,
            onBack = onBack
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "topics",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        val loadedTopicList = uiState.topicVideos[topic.slug]
        val canLoadTopicOnline = !uiState.offlineOnlyMode && viewModel.isOnlineRequestsAllowed()
        LaunchedEffect(topic.slug, canLoadTopicOnline, loadedTopicList == null) {
            if (loadedTopicList == null && canLoadTopicOnline) {
                viewModel.loadTopicVideos(topic.slug)
            }
        }
        val isLoadingTopic = loadedTopicList == null && canLoadTopicOnline
        val topicList = loadedTopicList.orEmpty()
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingSubScreen,
            onRefresh = { viewModel.loadTopicVideos(topic.slug, pullRefresh = true) },
            modifier = Modifier.fillMaxSize()
        ) {
            if (isLoadingTopic) {
                ShimmerPosterGridSkeleton(rows = 3)
            } else if (topicList.isEmpty()) {
                EmptyStateBox(
                    icon = Icons.Default.CollectionsBookmark,
                    title = "Collection Empty",
                    subtitle = "Series for \"$cleanTopicTitle\" could not be loaded right now.",
                    ctaLabel = "Retry",
                    onCtaClick = { viewModel.loadTopicVideos(topic.slug, pullRefresh = true) }
                )
            } else {
                val topicRows = remember(topicList, topicGridCols) { topicList.distinctBy { it.id }.chunked(topicGridCols) }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(
                        topicRows,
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
                                    onClick = { viewModel.openDramaInFeed(card, topicList) },
                                    onToggleSave = { viewModel.toggleFavorite(card) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat((topicGridCols - rowCards.size).coerceAtLeast(0)) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TagsDirectoryScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val listState = rememberPreservedLazyListState("sub:tags")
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
        SubScreenTopBar(
            title = "Genre & Trope Matrix",
            subtitle = "Browse series by narrative archetype",
            onBack = onBack
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "tags",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingCatalog,
            onRefresh = { viewModel.refreshDiscoveryCatalog() },
            modifier = Modifier.fillMaxSize()
        ) {
            if (uiState.tagGroups.isEmpty() && (uiState.isRefreshingCatalog || uiState.isLoadingFeed)) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = auraColors.accent)
                }
            } else if (uiState.tagGroups.isEmpty()) {
                EmptyStateBox(
                    icon = Icons.Default.LocalOffer,
                    title = "No Genres Loaded",
                    subtitle = "Unable to load genre tags from the current streaming source.",
                    ctaLabel = "Retry",
                    onCtaClick = { viewModel.refreshDiscoveryCatalog() }
                )
            } else {
                val feedPrefs = remember(uiState.blContentMode, uiState.hiddenTags, uiState.dismissedVideoIds) {
                    FeedContentPreferences(
                        blContentMode = uiState.blContentMode,
                        hiddenTags = uiState.hiddenTags,
                        dismissedVideoIds = uiState.dismissedVideoIds
                    )
                }
                val mergedTagGroups = remember(uiState.tagGroups, feedPrefs) {
                    val visibleGroups = FeedContentFilter.applyToTagGroups(uiState.tagGroups, feedPrefs)
                    val grouped = linkedMapOf<String, Pair<String, MutableList<TagItem>>>()
                    visibleGroups.distinctBy { it.id }.forEach { group ->
                        val groupLabel = formatGenreTagLabel(group.name).ifBlank { "Genres" }
                        val key = groupLabel.lowercase(Locale.ROOT)
                        val entry = grouped.getOrPut(key) { groupLabel to mutableListOf() }
                        entry.second.addAll(group.tags)
                    }
                    grouped.entries.mapIndexed { idx, (_, pair) ->
                        val uniqueTags = pair.second
                            .sortedByDescending { it.hotScore }
                            .distinctBy { formatGenreTagLabel(it.name).lowercase(Locale.ROOT) }
                        TagGroup(
                            id = idx + 1,
                            name = pair.first,
                            tags = uniqueTags
                        )
                    }.filter { it.tags.isNotEmpty() }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(mergedTagGroups, key = { "${it.id}_${it.name}" }) { group ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(auraColors.surface1)
                                .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                                .padding(14.dp)
                        ) {
                            Text(
                                text = group.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                group.tags.forEach { tag ->
                                    val label = remember(tag.name) { formatGenreTagLabel(tag.name) }
                                    Box(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clip(RoundedCornerShape(50))
                                            .clickable {
                                                viewModel.pushSubScreen(SubScreen.TagDetail(tag.copy(name = label)))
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
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagDetailScreen(
    tag: TagItem,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val coroutineScope = rememberCoroutineScope()
    val tagStateKey = remember(tag) { tag.scrollKey() }
    val listState = rememberPreservedLazyListState("sub:tag:$tagStateKey")
    val loadedTagList = uiState.tagVideos[tagStateKey]
    val canLoadTagOnline = !uiState.offlineOnlyMode && viewModel.isOnlineRequestsAllowed()
    LaunchedEffect(tagStateKey, canLoadTagOnline, loadedTagList == null) {
        if (loadedTagList == null && canLoadTagOnline) {
            viewModel.loadTagVideos(
                slug = tag.slug,
                tagName = tag.name,
                tagId = tag.id,
                rawTagName = tag.rawName
            )
        }
    }
    val isLoading = loadedTagList == null && canLoadTagOnline
    val tagFeedPrefs = remember(uiState.blContentMode, uiState.hiddenTags, uiState.dismissedVideoIds) {
        FeedContentPreferences(
            blContentMode = uiState.blContentMode,
            hiddenTags = uiState.hiddenTags,
            dismissedVideoIds = uiState.dismissedVideoIds
        )
    }
    // Wait for remote tag response while loading so cards never swap from local fallback to remote list right before a tap
    val matches = remember(tag, loadedTagList, isLoading, uiState.homeCatalog, uiState.shortDramas, uiState.animeDramas, uiState.knownVideos, tagFeedPrefs) {
        when {
            isLoading -> emptyList()
            !loadedTagList.isNullOrEmpty() -> loadedTagList
            else -> {
                val targetLabel = formatGenreTagLabel(tag.name)
                val reversedTerms = (
                    listOfNotNull(tag.rawName.trim().takeIf { it.isNotEmpty() }) +
                        com.aurastream.app.data.DramaTranslator.reverseTagLookupAll(tag.name) +
                        com.aurastream.app.data.DramaTranslator.reverseTagLookupAll(targetLabel) +
                        com.aurastream.app.data.DramaTranslator.reverseTagLookupAll(tag.slug)
                    ).distinct()
                val rawMatches = (uiState.homeCatalog + uiState.shortDramas + uiState.animeDramas + uiState.knownVideos.values)
                    .distinctBy { it.id }
                    .filter { card ->
                        card.tags.any { t ->
                            t.contains(tag.name, ignoreCase = true) ||
                                formatGenreTagLabel(t).equals(targetLabel, ignoreCase = true) ||
                                t.equals(tag.slug, ignoreCase = true) ||
                                reversedTerms.any { cn -> t.contains(cn, ignoreCase = true) }
                        } || (tag.name.length >= 3 && card.title.contains(tag.name, ignoreCase = true)) ||
                            reversedTerms.any { cn -> card.title.contains(cn, ignoreCase = true) }
                    }
                val tagCanon = FeedContentFilter.canonicalTagKey(tag.rawName.ifBlank { tag.name })
                val allowBlForTag = FeedContentFilter.isBlTag(tag.rawName) ||
                    FeedContentFilter.isBlTag(tag.name) ||
                    FeedContentFilter.isBlTag(tag.slug)
                FeedContentFilter.applyToVideos(
                    videos = rawMatches,
                    prefs = tagFeedPrefs,
                    ignoredHiddenTags = if (tagCanon.isNotEmpty()) setOf(tagCanon) else emptySet(),
                    allowBl = allowBlForTag
                )
            }
        }
    }
    val tagGridCols = if (LocalConfiguration.current.screenWidthDp >= 520) 3 else 2
    val rows = remember(matches, tagGridCols) { matches.distinctBy { it.id }.chunked(tagGridCols) }
    val hasMoreTag = uiState.tagHasMoreBySlug[tagStateKey] ?: ((loadedTagList?.size ?: 0) >= 8)
    InfiniteScrollTrigger(
        listState = listState,
        bufferItems = 3,
        enabled = hasMoreTag && !isLoading && !uiState.isRefreshingSubScreen,
        isLoading = uiState.isLoadingMoreTag,
        itemCount = rows.size,
        onLoadMore = {
            viewModel.loadMoreTagVideos(
                slug = tag.slug,
                tagName = tag.name,
                tagId = tag.id,
                rawTagName = tag.rawName
            )
        }
    )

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
        SubScreenTopBar(
            title = "#${tag.name}",
            subtitle = if (isLoading && matches.isEmpty()) {
                "Loading dramas..."
            } else {
                val unit = if (matches.size == 1) "drama" else "dramas"
                "${matches.size} $unit tagged with ${tag.name}"
            },
            onBack = onBack
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "tags",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingSubScreen,
            onRefresh = {
                viewModel.loadTagVideos(
                    slug = tag.slug,
                    pullRefresh = true,
                    tagName = tag.name,
                    tagId = tag.id,
                    rawTagName = tag.rawName
                )
            },
            modifier = Modifier.fillMaxSize()
        ) {
            if (isLoading && matches.isEmpty()) {
                ShimmerPosterGridSkeleton(rows = 3)
            } else if (matches.isEmpty()) {
                EmptyStateBox(
                    icon = Icons.Default.LocalOffer,
                    title = "No Dramas Found for #${tag.name}",
                    subtitle = "Unable to load series tagged with #${tag.name} right now.",
                    ctaLabel = "Retry",
                    onCtaClick = {
                        viewModel.loadTagVideos(
                            slug = tag.slug,
                            pullRefresh = true,
                            tagName = tag.name,
                            tagId = tag.id,
                            rawTagName = tag.rawName
                        )
                    }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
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
                                    onClick = { viewModel.openDramaInFeed(card, matches) },
                                    onToggleSave = { viewModel.toggleFavorite(card) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat((tagGridCols - rowCards.size).coerceAtLeast(0)) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    item(key = "tag_load_more_footer") {
                        PaginatedListFooter(
                            keyToken = tagStateKey,
                            itemCount = matches.size,
                            hasMore = hasMoreTag,
                            isLoading = uiState.isLoadingMoreTag,
                            loadingLabel = "Loading more series...",
                            loadMoreLabel = "Load More Series",
                            endLabel = "All ${formatCountLabel(matches.size, "tagged title")} loaded",
                            buttonTestTag = "tag_load_more_button",
                            onLoadMore = {
                                viewModel.loadMoreTagVideos(
                                    slug = tag.slug,
                                    tagName = tag.name,
                                    tagId = tag.id,
                                    rawTagName = tag.rawName
                                )
                            },
                            onBackToTop = {
                                coroutineScope.launch { listState.animateScrollToItem(0) }
                            }
                        )
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorProfileScreen(
    author: Author,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val displayName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(author.name)
    val resolvedId = remember(author.id, displayName) {
        viewModel.resolveAuthorId(author.copy(name = displayName))
    }
    val key = remember(author.id, displayName) {
        viewModel.creatorKey(author.copy(name = displayName))
    }
    val scrollStore = LocalAuraScrollStates.current
    val tabStoreKey = "sub:creator:$key:tab"
    val listState = rememberPreservedLazyListState("sub:creator:$key")
    val isFollowing = uiState.follows.contains(resolvedId)
    val creatorDramas = uiState.creatorVideos[key].orEmpty()
    val creatorPosts = uiState.creatorPosts[key].orEmpty()
    val translationVersion by com.aurastream.app.data.HybridDramaTranslator.translationVersion.collectAsStateWithLifecycle()
    LaunchedEffect(creatorPosts) {
        if (creatorPosts.isNotEmpty()) {
            viewModel.ensureCommunityPostsTranslated(creatorPosts)
        }
    }
    var activeTab by remember(key) { mutableIntStateOf(scrollStore.getString(tabStoreKey, "0").toIntOrNull() ?: 0) }
    val baseFollowers = if (author.followers > 0) author.followers else (120 + (resolvedId % 4800))
    val displayedFollowers = baseFollowers + if (isFollowing) 1 else 0

    val creatorGridCols = if (LocalConfiguration.current.screenWidthDp >= 520) 3 else 2
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding()
            .testTag("creator_profile_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
    Column(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize()
    ) {
        SubScreenTopBar(
            title = displayName,
            subtitle = "Creator Studio · ${creatorDramas.size} series · ${formatCountLabel(creatorPosts.size, "thread")}",
            onBack = onBack
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "profile",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }

        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingSubScreen,
            onRefresh = { viewModel.loadCreatorContent(author, pullRefresh = true) },
            modifier = Modifier.fillMaxSize()
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(auraColors.surface1)
                        .border(1.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (author.avatar.isNotBlank()) {
                            DecryptingCoverImage(
                                coverUrl = author.avatar,
                                title = displayName,
                                seedId = resolvedId,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(auraColors.accentSoft)
                                    .border(1.dp, auraColors.accent.copy(alpha = 0.35f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = displayName.take(2).uppercase(Locale.ROOT),
                                    fontFamily = JetBrainsMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = auraColors.accent
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "@${displayName.lowercase(Locale.ROOT).replace(" ", "_")}",
                                fontFamily = JetBrainsMono,
                                fontSize = 12.sp,
                                color = auraColors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        if (isFollowing) {
                            OutlinedButton(
                                onClick = { viewModel.toggleFollowAuthor(resolvedId, displayName) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("creator_follow_button")
                            ) {
                                Text(stringResource(R.string.action_following), maxLines = 1)
                            }
                        } else {
                            Button(
                                onClick = { viewModel.toggleFollowAuthor(resolvedId, displayName) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = auraColors.accent,
                                    contentColor = auraColors.onAccent
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("creator_follow_button")
                            ) {
                                Text(stringResource(R.string.action_follow), color = auraColors.onAccent, maxLines = 1)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(auraColors.surface2)
                            .padding(vertical = 10.dp, horizontal = 12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = displayedFollowers.toString(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Followers",
                                style = MaterialTheme.typography.labelSmall,
                                color = auraColors.textMuted
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = creatorDramas.size.toString(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Dramas",
                                style = MaterialTheme.typography.labelSmall,
                                color = auraColors.textMuted
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = creatorPosts.size.toString(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Threads",
                                style = MaterialTheme.typography.labelSmall,
                                color = auraColors.textMuted
                            )
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChip(
                        selected = activeTab == 0,
                        onClick = {
                            activeTab = 0
                            scrollStore.saveString(tabStoreKey, "0")
                        },
                        label = { Text(stringResource(R.string.tab_dramas_count, creatorDramas.size), maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = auraColors.surface1,
                            labelColor = auraColors.textSecondary,
                            selectedContainerColor = auraColors.accent,
                            selectedLabelColor = auraColors.onAccent
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = activeTab == 0,
                            borderColor = auraColors.borderSubtle,
                            selectedBorderColor = auraColors.accent
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("creator_tab_dramas")
                    )
                    FilterChip(
                        selected = activeTab == 1,
                        onClick = {
                            activeTab = 1
                            scrollStore.saveString(tabStoreKey, "1")
                        },
                        label = { Text(stringResource(R.string.tab_community_threads_count, creatorPosts.size), maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = auraColors.surface1,
                            labelColor = auraColors.textSecondary,
                            selectedContainerColor = auraColors.accent,
                            selectedLabelColor = auraColors.onAccent
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = activeTab == 1,
                            borderColor = auraColors.borderSubtle,
                            selectedBorderColor = auraColors.accent
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("creator_tab_threads")
                    )
                }
            }

            if (activeTab == 0) {
                if (uiState.isLoadingCreator && creatorDramas.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = auraColors.accent)
                        }
                    }
                } else if (creatorDramas.isEmpty()) {
                    item {
                        EmptyStateBox(
                            icon = Icons.Default.Movie,
                            title = "No Series Published Yet",
                            subtitle = "$displayName has not published any drama series yet.",
                            ctaLabel = "Refresh",
                            onCtaClick = { viewModel.loadCreatorContent(author) }
                        )
                    }
                } else {
                    val rows = creatorDramas.distinctBy { it.id }.chunked(creatorGridCols)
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
                                    onClick = { viewModel.openDramaInFeed(card, creatorDramas) },
                                    onToggleSave = { viewModel.toggleFavorite(card) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat((creatorGridCols - rowCards.size).coerceAtLeast(0)) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else {
                if (creatorPosts.isEmpty()) {
                    item {
                        EmptyStateBox(
                            icon = Icons.Default.ChatBubbleOutline,
                            title = "No Community Threads",
                            subtitle = "No community reviews or episode threads found for $displayName.",
                            ctaLabel = "View Dramas",
                            onCtaClick = {
                                activeTab = 0
                                scrollStore.saveString(tabStoreKey, "0")
                            }
                        )
                    }
                } else {
                    items(creatorPosts.distinctBy { it.id }, key = { it.id }) { post ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(auraColors.surface1)
                                .border(1.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                                .clickable {
                                    viewModel.pushSubScreen(SubScreen.PostDetail(post))
                                }
                                .padding(14.dp)
                        ) {
                            val creatorPostTitle = remember(post.id, post.title, post.rawTitle, translationVersion) {
                                formatCommunityCardTitle(post)
                            }
                            val creatorPostDesc = remember(post.id, post.desc, post.rawDesc, translationVersion) {
                                formatCommunityCardDesc(post.desc, post.rawDesc)
                            }
                            val creatorGalleryCount = post.galleryImages.size
                            if (post.cover.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(12.dp))
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = post.cover,
                                        title = creatorPostTitle,
                                        seedId = post.id,
                                        maxDecodeDimensionPx = 560,
                                        contentAlignment = Alignment.TopCenter,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (post.hasVideo || creatorGalleryCount > 1) {
                                        CommunityMediaBadge(
                                            isVideo = post.hasVideo,
                                            photoCount = creatorGalleryCount,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(8.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                            }
                            Text(
                                text = creatorPostTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            if (creatorPostDesc.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = creatorPostDesc,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = auraColors.textSecondary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (post.createdAt.isNotBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = post.createdAt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = auraColors.textSecondary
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

@Composable
fun SubScreenTopBar(
    title: String,
    subtitle: String,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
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
                .border(1.dp, auraColors.borderSubtle, CircleShape)
                .testTag("subscreen_back_button")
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
                text = title,
                style = MaterialTheme.typography.titleLarge,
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
    }
}
