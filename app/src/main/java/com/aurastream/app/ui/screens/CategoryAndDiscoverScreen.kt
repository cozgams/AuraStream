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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aurastream.app.R
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.Author
import com.aurastream.app.data.PostItem
import com.aurastream.app.data.TagItem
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
import com.aurastream.app.ui.components.rememberPreservedLazyListState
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
            .testTag("categories_screen_root")
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottomPadding + 140.dp),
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
                            color = auraColors.textMuted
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
                                val cardTitle = remember(post.id, post.title) {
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
                                    post.hot > 0 -> "${post.hot} views"
                                    post.likeCount > 0 -> "${post.likeCount} likes"
                                    post.author.name.isNotBlank() -> "@${post.author.name}"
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

            if (auraColors.isDark) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.62f)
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
                                .aspectRatio(1.92f)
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
            text = "${card.episodeCount.coerceAtLeast(1)} Eps",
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
        if (card.tags.isNotEmpty()) {
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = card.tags.take(3).joinToString(" · "),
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
                    color = auraColors.textMuted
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
    val rows = remember(filtered) { filtered.distinctBy { it.id }.chunked(2) }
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(
            title = title,
            subtitle = if (uiState.isLoadingChannel && filtered.isEmpty()) "Loading series..." else "${filtered.size} titles available",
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
                    )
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
                    )
                )
            }
        }
        HorizontalDivider(
            thickness = 0.6.dp,
            color = auraColors.borderSubtle.copy(alpha = 0.65f)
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
                            key = { row -> if (row.size > 1) "${row[0].id}_${row[1].id}" else "${row[0].id}" }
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
                                if (rowCards.size == 1) {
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
                                endLabel = "All ${filtered.size} titles loaded",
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopicsScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val listState = rememberPreservedLazyListState("sub:topics")
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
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
            if (uiState.topics.isEmpty()) {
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
                                    Text(
                                        text = topic.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = auraColors.textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = topic.intro,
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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(
            title = topic.title,
            subtitle = topic.intro,
            onBack = onBack
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "topics",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        val loadedTopicList = uiState.topicVideos[topic.slug]
        val isLoadingTopic = loadedTopicList == null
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
                    subtitle = "Series for \"${topic.title}\" could not be loaded right now.",
                    ctaLabel = "Retry",
                    onCtaClick = { viewModel.loadTopicVideos(topic.slug, pullRefresh = true) }
                )
            } else {
                val topicRows = remember(topicList) { topicList.distinctBy { it.id }.chunked(2) }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(
                        topicRows,
                        key = { row -> if (row.size > 1) "${row[0].id}_${row[1].id}" else "${row[0].id}" }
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
                            if (rowCards.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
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
            if (uiState.tagGroups.isEmpty()) {
                EmptyStateBox(
                    icon = Icons.Default.LocalOffer,
                    title = "No Genres Loaded",
                    subtitle = "Unable to load genre tags from the current streaming source.",
                    ctaLabel = "Retry",
                    onCtaClick = { viewModel.refreshDiscoveryCatalog() }
                )
            } else {
                val uniqueTagGroups = remember(uiState.tagGroups) { uiState.tagGroups.distinctBy { it.id } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    items(uniqueTagGroups, key = { it.id }) { group ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(auraColors.surface1)
                                .border(1.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                                .padding(14.dp)
                        ) {
                            Text(
                                text = group.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = auraColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                group.tags.forEach { tag ->
                                    AssistChip(
                                        onClick = {
                                            viewModel.pushSubScreen(SubScreen.TagDetail(tag))
                                        },
                                        label = {
                                            Text(
                                                text = if (tag.hotScore >= 1000) {
                                                    "${tag.name} (${tag.hotScore / 1000}K)"
                                                } else if (tag.hotScore > 0) {
                                                    "${tag.name} (${tag.hotScore})"
                                                } else {
                                                    tag.name
                                                }
                                            )
                                        },
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = auraColors.surface2,
                                            labelColor = auraColors.textPrimary
                                        ),
                                        border = AssistChipDefaults.assistChipBorder(
                                            enabled = true,
                                            borderColor = auraColors.borderSubtle
                                        )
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
    val listState = rememberPreservedLazyListState("sub:tag:${tag.slug}")
    val loadedTagList = uiState.tagVideos[tag.slug]
    val isLoading = loadedTagList == null
    // Wait for remote tag response while loading so cards never swap from local fallback to remote list right before a tap
    val matches = remember(tag, loadedTagList, uiState.homeCatalog, uiState.shortDramas, uiState.animeDramas, uiState.knownVideos) {
        when {
            loadedTagList == null -> emptyList()
            loadedTagList.isNotEmpty() -> loadedTagList
            else -> (uiState.homeCatalog + uiState.shortDramas + uiState.animeDramas + uiState.knownVideos.values)
                .distinctBy { it.id }
                .filter { card ->
                    card.tags.any { it.contains(tag.name, ignoreCase = true) || it.equals(tag.slug, ignoreCase = true) }
                }
        }
    }
    val rows = remember(matches) { matches.distinctBy { it.id }.chunked(2) }
    val hasMoreTag = uiState.tagHasMoreBySlug[tag.slug] ?: ((loadedTagList?.size ?: 0) >= 8)
    InfiniteScrollTrigger(
        listState = listState,
        bufferItems = 3,
        enabled = hasMoreTag,
        isLoading = uiState.isLoadingMoreTag,
        itemCount = rows.size,
        onLoadMore = { viewModel.loadMoreTagVideos(tag.slug) }
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(
            title = "#${tag.name}",
            subtitle = if (isLoading && matches.isEmpty()) "Loading dramas..." else "${matches.size} dramas tagged with ${tag.name}",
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
            onRefresh = { viewModel.loadTagVideos(tag.slug, pullRefresh = true) },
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
                    onCtaClick = { viewModel.loadTagVideos(tag.slug, pullRefresh = true) }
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
                        key = { row -> if (row.size > 1) "${row[0].id}_${row[1].id}" else "${row[0].id}" }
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
                            if (rowCards.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    item(key = "tag_load_more_footer") {
                        PaginatedListFooter(
                            keyToken = tag.slug,
                            itemCount = matches.size,
                            hasMore = hasMoreTag,
                            isLoading = uiState.isLoadingMoreTag,
                            loadingLabel = "Loading more series...",
                            loadMoreLabel = "Load More Series",
                            endLabel = "All ${matches.size} tagged titles loaded",
                            buttonTestTag = "tag_load_more_button",
                            onLoadMore = { viewModel.loadMoreTagVideos(tag.slug) },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityPostsScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val listState = rememberPreservedLazyListState("sub:community")
    InfiniteScrollTrigger(
        listState = listState,
        bufferItems = 4,
        enabled = uiState.hasMoreCommunity,
        isLoading = uiState.isLoadingMoreCommunity,
        itemCount = uiState.communityPosts.size,
        onLoadMore = { viewModel.loadMoreCommunityPosts() }
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(
            title = "AuraStream Community",
            subtitle = "Viewer reviews, episode breakdowns & recommendations",
            onBack = onBack
        )
        if (AuraAdsManager.isAdsEnabled) {
            AuraBannerAd(
                placementKey = "community",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingSubScreen,
            onRefresh = { viewModel.refreshCommunityPosts() },
            modifier = Modifier.fillMaxSize()
        ) {
            if (uiState.communityPosts.isEmpty()) {
                EmptyStateBox(
                    icon = Icons.Default.ChatBubbleOutline,
                    title = "No Community Threads",
                    subtitle = "Viewer reviews and discussions are unavailable right now.",
                    ctaLabel = "Retry",
                    onCtaClick = { viewModel.refreshCommunityPosts() }
                )
            } else {
                val uniquePosts = remember(uiState.communityPosts) { uiState.communityPosts.distinctBy { it.id } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(uniquePosts, key = { it.id }) { post ->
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
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        val resolvedId = viewModel.resolveAuthorId(post.author)
                                        val displayName = post.author.name.ifBlank { "AuraStream Studio" }
                                        viewModel.pushSubScreen(
                                            SubScreen.CreatorProfile(
                                                post.author.copy(id = resolvedId, name = displayName)
                                            )
                                        )
                                    }
                                    .padding(vertical = 4.dp, horizontal = 4.dp)
                                    .testTag("community_author_row_${post.id}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(auraColors.accentSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = post.author.name.ifBlank { "AS" }.take(2).uppercase(Locale.ROOT),
                                        fontFamily = JetBrainsMono,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = auraColors.accent
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = post.author.name.ifBlank { "AuraStream Studio" },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = auraColors.textPrimary
                                    )
                                    Text(
                                        text = post.createdAt,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textMuted
                                    )
                                }
                                if (post.hot > 0) {
                                    Text(
                                        text = if (post.hot >= 1000) "${post.hot / 1000}K views" else "${post.hot} views",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.sp,
                                        color = auraColors.accent
                                    )
                                }
                            }
                            val cardTitle = remember(post.id, post.title) {
                                formatCommunityCardTitle(post)
                            }
                            val cardDesc = remember(post.desc) {
                                formatCommunityCardDesc(post.desc)
                            }
                            val galleryCount = post.galleryImages.size
                            if (post.cover.isNotBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = post.cover,
                                        title = cardTitle,
                                        seedId = post.id,
                                        maxDecodeDimensionPx = 640,
                                        contentAlignment = Alignment.TopCenter,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (post.hasVideo) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.Center)
                                                .size(46.dp)
                                                .clip(CircleShape)
                                                .background(auraColors.accent.copy(alpha = 0.90f))
                                                .border(1.2.dp, Color.White.copy(alpha = 0.9f), CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Video thread",
                                                tint = Color.White,
                                                modifier = Modifier.size(26.dp)
                                            )
                                        }
                                    }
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
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = cardTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            if (cardDesc.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = cardDesc,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = auraColors.textSecondary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (post.tags.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    post.tags.forEach { tag ->
                                        Surface(
                                            onClick = {
                                                viewModel.pushSubScreen(SubScreen.TagDetail(TagItem(id = 0, name = tag, slug = tag)))
                                            },
                                            modifier = Modifier.minimumInteractiveComponentSize(),
                                            shape = RoundedCornerShape(6.dp),
                                            color = auraColors.accentSoft
                                        ) {
                                            Text(
                                                text = "#$tag",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = auraColors.accent,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item(key = "community_load_more_footer") {
                        val scope = rememberCoroutineScope()
                        PaginatedListFooter(
                            keyToken = "community",
                            itemCount = uiState.communityPosts.size,
                            hasMore = uiState.hasMoreCommunity && uiState.communityPosts.size >= 10,
                            isLoading = uiState.isLoadingMoreCommunity,
                            loadingLabel = "Loading more threads...",
                            loadMoreLabel = "Load More Threads",
                            endLabel = "All ${uiState.communityPosts.size} threads loaded",
                            buttonTestTag = "community_load_more_button",
                            onLoadMore = { viewModel.loadMoreCommunityPosts() },
                            onBackToTop = {
                                scope.launch { listState.animateScrollToItem(0) }
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PostDetailScreen(
    post: PostItem,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    LaunchedEffect(post.id) {
        viewModel.loadPostDetail(post)
    }
    val resolvedPost = uiState.postDetailCache[post.id] ?: post
    val linkedDrama = if (resolvedPost.videoId > 0) {
        uiState.knownVideos[resolvedPost.videoId] ?: uiState.homeCatalog.firstOrNull { it.id == resolvedPost.videoId }
    } else null
    val authorDisplayName = resolvedPost.author.name.ifBlank { "AuraStream Studio" }
    val followAuthorId = remember(resolvedPost.author.id, authorDisplayName) {
        viewModel.resolveAuthorId(resolvedPost.author.copy(name = authorDisplayName))
    }
    val isFollowingAuthor = uiState.follows.contains(followAuthorId)

    val threadVideoId = viewModel.resolveCommunityPostVideoId(resolvedPost)
    val threadDownloadKey = "$threadVideoId:1"
    val threadActiveDownload = uiState.activeDownloads[threadDownloadKey]
    val isThreadSavedOffline = uiState.verifiedOfflineKeys.contains(threadVideoId to 1)
    val isThreadPaused = threadActiveDownload != null && (threadActiveDownload.paused || uiState.isDownloadQueuePaused)
    val hasPlayableVideo = resolvedPost.videoUrl.isNotBlank() ||
        resolvedPost.videoId > 0 ||
        isThreadSavedOffline ||
        threadActiveDownload != null
    val conciseDate = remember(resolvedPost.createdAt) {
        val raw = resolvedPost.createdAt.trim()
        if (raw.length >= 10 && raw[4] == '-' && raw[7] == '-') raw.substring(0, 10) else raw
    }
    val rawCleanTitle = remember(resolvedPost.title) {
        com.aurastream.app.data.DramaTranslator.stripHtmlToCleanText(resolvedPost.title)
            .ifBlank { resolvedPost.title }
    }
    val rawCleanBody = remember(resolvedPost.content, resolvedPost.desc) {
        val rawBody = resolvedPost.content.ifBlank { resolvedPost.desc }
        com.aurastream.app.data.DramaTranslator.stripHtmlToCleanText(rawBody)
    }
    val isTitlePinyinWall = remember(rawCleanTitle) {
        com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(rawCleanTitle)
    }
    val isBodyPinyinWall = remember(rawCleanBody) {
        com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(rawCleanBody)
    }
    val cleanTitle = remember(rawCleanTitle, isTitlePinyinWall, resolvedPost.id) {
        if (isTitlePinyinWall) {
            "Chinese Article #${(resolvedPost.id and 0xFFFF).toString(16).uppercase(Locale.ROOT).padStart(4, '0')}"
        } else {
            rawCleanTitle
        }
    }
    val cleanBody = remember(rawCleanBody, isBodyPinyinWall) {
        if (isBodyPinyinWall) {
            com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE
        } else {
            rawCleanBody
        }
    }
    val galleryImages = remember(resolvedPost.cover, resolvedPost.images) {
        resolvedPost.galleryImages
    }
    var lightboxInitialIndex by remember(post.id) { mutableStateOf<Int?>(null) }
    val pagerState = rememberPagerState(pageCount = { galleryImages.size.coerceAtLeast(1) })
    val pagerScope = rememberCoroutineScope()

    val isUntranslatedNotice = isTitlePinyinWall ||
        isBodyPinyinWall ||
        cleanBody == com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(
            title = "Community Thread",
            subtitle = "Posted by @$authorDisplayName",
            onBack = onBack
        )
        val postListState = rememberPreservedLazyListState("sub:post:${post.id}")
        LazyColumn(
            state = postListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (galleryImages.isNotEmpty()) {
                item(key = "post_media_gallery") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 10f)
                                .heightIn(min = 180.dp, max = 270.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .border(0.9.dp, auraColors.borderSubtle, RoundedCornerShape(20.dp))
                                .testTag("post_video_preview_card")
                        ) {
                            if (galleryImages.size > 1) {
                                HorizontalPager(
                                    state = pagerState,
                                    modifier = Modifier.fillMaxSize()
                                ) { pageIndex ->
                                    val imgUrl = galleryImages[pageIndex]
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clickable {
                                                if (hasPlayableVideo && pageIndex == 0) {
                                                    viewModel.watchCommunityPostVideo(resolvedPost)
                                                } else {
                                                    lightboxInitialIndex = pageIndex
                                                }
                                            }
                                    ) {
                                        DecryptingCoverImage(
                                            coverUrl = imgUrl,
                                            title = cleanTitle,
                                            seedId = resolvedPost.id + pageIndex,
                                            maxDecodeDimensionPx = 960,
                                            contentAlignment = Alignment.TopCenter,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clickable {
                                            if (hasPlayableVideo) {
                                                viewModel.watchCommunityPostVideo(resolvedPost)
                                            } else {
                                                lightboxInitialIndex = 0
                                            }
                                        }
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = galleryImages.first(),
                                        title = cleanTitle,
                                        seedId = resolvedPost.id,
                                        maxDecodeDimensionPx = 960,
                                        contentAlignment = Alignment.TopCenter,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            val previewScrimBrush = remember(auraColors.isDark) {
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        if (auraColors.isDark) Color(0x66090D16) else Color(0x1E1E293B)
                                    )
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(previewScrimBrush)
                            )
                            if (hasPlayableVideo && (galleryImages.size == 1 || pagerState.currentPage == 0)) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(56.dp)
                                        .clip(CircleShape)
                                        .background(auraColors.accent.copy(alpha = 0.92f))
                                        .border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Play thread video",
                                        tint = Color.White,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                            if (isThreadSavedOffline) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(10.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color(0xFF059669).copy(alpha = 0.92f))
                                        .border(0.8.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(50))
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.OfflinePin,
                                        contentDescription = "Saved offline",
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "OFFLINE",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }
                            if (galleryImages.size > 1) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(10.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color.Black.copy(alpha = 0.68f))
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "${pagerState.currentPage + 1} / ${galleryImages.size}",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }
                            if (!hasPlayableVideo) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(10.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color.Black.copy(alpha = 0.62f))
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.OpenInFull,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "Tap to expand",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White
                                    )
                                }
                            }
                        }

                        if (galleryImages.size > 1) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(galleryImages.size) { index ->
                                    val selected = pagerState.currentPage == index
                                    Box(
                                        modifier = Modifier
                                            .size(62.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .border(
                                                width = if (selected) 2.dp else 0.8.dp,
                                                color = if (selected) auraColors.accent else auraColors.borderSubtle,
                                                shape = RoundedCornerShape(10.dp)
                                            )
                                            .clickable {
                                                pagerScope.launch { pagerState.animateScrollToPage(index) }
                                            }
                                    ) {
                                        DecryptingCoverImage(
                                            coverUrl = galleryImages[index],
                                            title = "$cleanTitle photo ${index + 1}",
                                            seedId = resolvedPost.id + index,
                                            maxDecodeDimensionPx = 220,
                                            contentAlignment = Alignment.TopCenter,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Primary Watch & Download Video Action Bar (only shown when a playable video exists)
            if (hasPlayableVideo) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { viewModel.watchCommunityPostVideo(resolvedPost) },
                            colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("post_watch_video_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isThreadSavedOffline) "Play Offline" else "Watch Video",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        val dlIcon = when {
                            isThreadSavedOffline -> Icons.Default.DownloadDone
                            isThreadPaused -> Icons.Default.PauseCircle
                            threadActiveDownload != null -> Icons.Default.Downloading
                            else -> Icons.Default.Download
                        }
                        val dlText = when {
                            isThreadSavedOffline -> "Saved"
                            isThreadPaused -> "Paused ${threadActiveDownload?.progressPercent ?: 0}%"
                            threadActiveDownload != null -> "${threadActiveDownload.progressPercent}%"
                            else -> "Download"
                        }
                        val dlTint = when {
                            isThreadSavedOffline -> auraColors.success
                            isThreadPaused -> auraColors.warning
                            threadActiveDownload != null -> auraColors.accent
                            else -> auraColors.accent
                        }
                        OutlinedButton(
                            onClick = { viewModel.downloadCommunityPostVideo(resolvedPost) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("post_download_video_button")
                        ) {
                            Icon(
                                imageVector = dlIcon,
                                contentDescription = "Download thread video",
                                tint = dlTint,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = dlText,
                                color = if (isThreadSavedOffline) auraColors.success else auraColors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(auraColors.surface1)
                        .border(1.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                        .clickable {
                            viewModel.pushSubScreen(
                                SubScreen.CreatorProfile(
                                    resolvedPost.author.copy(id = followAuthorId, name = authorDisplayName)
                                )
                            )
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .testTag("open_creator_profile_button"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(auraColors.accentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = authorDisplayName.take(2).uppercase(Locale.ROOT),
                            fontFamily = JetBrainsMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = auraColors.accent
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = authorDisplayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaParts = buildList {
                            if (resolvedPost.author.followers > 0) add("${resolvedPost.author.followers} followers")
                            if (resolvedPost.hot > 0) {
                                add(if (resolvedPost.hot >= 1000) "${resolvedPost.hot / 1000}K views" else "${resolvedPost.hot} views")
                            }
                            if (conciseDate.isNotBlank()) add(conciseDate)
                        }
                        if (metaParts.isNotEmpty()) {
                            Text(
                                text = metaParts.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (isFollowingAuthor) {
                        OutlinedButton(
                            onClick = { viewModel.toggleFollowAuthor(followAuthorId, authorDisplayName) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("post_follow_author_button")
                        ) {
                            Text(stringResource(R.string.action_following))
                        }
                    } else {
                        Button(
                            onClick = { viewModel.toggleFollowAuthor(followAuthorId, authorDisplayName) },
                            colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("post_follow_author_button")
                        ) {
                            Text(stringResource(R.string.action_follow), color = Color.White)
                        }
                    }
                }
            }
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(auraColors.accentSoft)
                            .border(1.dp, auraColors.accent.copy(alpha = 0.25f), RoundedCornerShape(50))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = when {
                                hasPlayableVideo -> "VIDEO THREAD"
                                galleryImages.size > 1 -> "PHOTO GALLERY · ${galleryImages.size}"
                                galleryImages.size == 1 -> "PHOTO THREAD"
                                else -> "ARTICLE THREAD"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.accent
                        )
                    }
                    if (isUntranslatedNotice) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.surface2)
                                .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "CHINESE SOURCE",
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textSecondary
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = cleanTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 30.sp,
                    color = auraColors.textPrimary
                )
                if (cleanBody.isNotBlank()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    if (isUntranslatedNotice) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = auraColors.surface1,
                            border = androidx.compose.foundation.BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Translation unavailable offline",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = cleanBody,
                                    style = MaterialTheme.typography.bodyMedium,
                                    lineHeight = 22.sp,
                                    color = auraColors.textSecondary
                                )
                            }
                        }
                    } else {
                        Text(
                            text = cleanBody,
                            style = MaterialTheme.typography.bodyLarge,
                            lineHeight = 26.sp,
                            color = auraColors.textSecondary
                        )
                    }
                }
                if (resolvedPost.tags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        resolvedPost.tags.forEach { tag ->
                            AssistChip(
                                onClick = {
                                    viewModel.pushSubScreen(SubScreen.TagDetail(TagItem(id = 0, name = tag, slug = tag)))
                                },
                                label = { Text("#$tag") },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = auraColors.surface1,
                                    labelColor = auraColors.accent
                                ),
                                border = AssistChipDefaults.assistChipBorder(
                                    enabled = true,
                                    borderColor = auraColors.borderSubtle
                                )
                            )
                        }
                    }
                }
            }
            if (linkedDrama != null) {
                item {
                    val linkedSaved = uiState.verifiedOfflineKeys.contains(linkedDrama.id to 1)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(auraColors.surface1)
                            .border(1.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "FEATURED SERIES IN THIS THREAD",
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.accent
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DecryptingCoverImage(
                                coverUrl = linkedDrama.cover,
                                title = linkedDrama.title,
                                seedId = linkedDrama.id,
                                modifier = Modifier
                                    .size(58.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = linkedDrama.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = auraColors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (linkedDrama.score > 0.0) {
                                        "${linkedDrama.episodeCount} Episodes · Score ${String.format(java.util.Locale.US, "%.1f", linkedDrama.score)}"
                                    } else {
                                        "${linkedDrama.episodeCount} Episodes"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = auraColors.textMuted
                                )
                            }
                            IconButton(
                                onClick = { viewModel.downloadEpisodeOffline(linkedDrama, epNum = 1) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("post_linked_download_button")
                            ) {
                                Icon(
                                    imageVector = if (linkedSaved) Icons.Default.DownloadDone else Icons.Default.Download,
                                    contentDescription = "Download featured series",
                                    tint = if (linkedSaved) auraColors.success else auraColors.accent
                                )
                            }
                            Button(
                                onClick = {
                                    viewModel.openDramaInFeed(linkedDrama, uiState.homeCatalog)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.action_watch))
                            }
                        }
                    }
                }
            }
        }
    }

    val openLightboxIdx = lightboxInitialIndex
    if (openLightboxIdx != null && galleryImages.isNotEmpty()) {
        CommunityPhotoLightboxDialog(
            images = galleryImages,
            initialIndex = openLightboxIdx.coerceIn(0, galleryImages.lastIndex),
            title = cleanTitle,
            seedId = resolvedPost.id,
            onDismiss = { lightboxInitialIndex = null }
        )
    }
}

internal fun formatCommunityCardTitle(post: PostItem): String {
    val clean = com.aurastream.app.data.DramaTranslator.stripHtmlToCleanText(post.title)
        .ifBlank { post.title }
    return if (com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(clean)) {
        "Chinese Article #${(post.id and 0xFFFF).toString(16).uppercase(Locale.ROOT).padStart(4, '0')}"
    } else {
        clean
    }
}

internal fun formatCommunityCardDesc(desc: String): String {
    val clean = com.aurastream.app.data.DramaTranslator.stripHtmlToCleanText(desc)
    return if (com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(clean)) {
        com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE
    } else {
        clean
    }
}

@Composable
internal fun CommunityMediaBadge(
    isVideo: Boolean,
    photoCount: Int,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.68f))
            .border(0.6.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(50))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Icon(
            imageVector = if (isVideo) Icons.Default.PlayArrow else Icons.Default.PhotoLibrary,
            contentDescription = if (isVideo) "Video" else "Photos",
            tint = Color.White,
            modifier = Modifier.size(11.dp)
        )
        Text(
            text = if (isVideo) "VIDEO" else "$photoCount",
            fontFamily = JetBrainsMono,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1
        )
    }
}

@Composable
private fun CommunityPhotoLightboxDialog(
    images: List<String>,
    initialIndex: Int,
    title: String,
    seedId: Int,
    onDismiss: () -> Unit
) {
    if (images.isEmpty()) return
    val safeInitialIndex = initialIndex.coerceIn(0, images.lastIndex)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val pagerState = rememberPagerState(
            initialPage = safeInitialIndex,
            pageCount = { images.size }
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { pageIndex ->
                var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
                var offsetX by remember(pageIndex) { mutableFloatStateOf(0f) }
                var offsetY by remember(pageIndex) { mutableFloatStateOf(0f) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(pageIndex) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.05f) {
                                        scale = 1f
                                        offsetX = 0f
                                        offsetY = 0f
                                    } else {
                                        scale = 2.2f
                                    }
                                }
                            )
                        }
                        .pointerInput(pageIndex) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                do {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    if (pressedCount >= 2 || scale > 1.01f) {
                                        val nextScale = (scale * zoomChange).coerceIn(1f, 3.5f)
                                        if (nextScale <= 1.01f) {
                                            scale = 1f
                                            offsetX = 0f
                                            offsetY = 0f
                                        } else {
                                            val maxOffsetX = (size.width * (nextScale - 1f)) / 2f
                                            val maxOffsetY = (size.height * (nextScale - 1f)) / 2f
                                            scale = nextScale
                                            offsetX = (offsetX + panChange.x).coerceIn(-maxOffsetX, maxOffsetX)
                                            offsetY = (offsetY + panChange.y).coerceIn(-maxOffsetY, maxOffsetY)
                                        }
                                        event.changes.forEach { change ->
                                            if (change.pressed) change.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    DecryptingCoverImage(
                        coverUrl = images[pageIndex],
                        title = "$title photo ${pageIndex + 1}",
                        seedId = seedId + pageIndex,
                        maxDecodeDimensionPx = 1280,
                        contentScale = ContentScale.Fit,
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offsetX
                                translationY = offsetY
                            }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1} / ${images.size}",
                        fontFamily = JetBrainsMono,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.62f))
                        .testTag("close_photo_lightbox_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close photo viewer",
                        tint = Color.White
                    )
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
    val displayName = author.name.trim().ifBlank { "AuraStream Studio" }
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
    var activeTab by remember(key) { mutableIntStateOf(scrollStore.getString(tabStoreKey, "0").toIntOrNull() ?: 0) }
    val baseFollowers = if (author.followers > 0) author.followers else (120 + (resolvedId % 4800))
    val displayedFollowers = baseFollowers + if (isFollowing) 1 else 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("creator_profile_screen")
    ) {
        SubScreenTopBar(
            title = displayName,
            subtitle = "Creator Studio · ${creatorDramas.size} series · ${creatorPosts.size} threads",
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
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "@${displayName.lowercase(Locale.ROOT).replace(" ", "_")}",
                                fontFamily = JetBrainsMono,
                                fontSize = 12.sp,
                                color = auraColors.textMuted
                            )
                        }
                        if (isFollowing) {
                            OutlinedButton(
                                onClick = { viewModel.toggleFollowAuthor(resolvedId, displayName) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("creator_follow_button")
                            ) {
                                Text(stringResource(R.string.action_following))
                            }
                        } else {
                            Button(
                                onClick = { viewModel.toggleFollowAuthor(resolvedId, displayName) },
                                colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("creator_follow_button")
                            ) {
                                Text(stringResource(R.string.action_follow), color = Color.White)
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
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChip(
                        selected = activeTab == 0,
                        onClick = {
                            activeTab = 0
                            scrollStore.saveString(tabStoreKey, "0")
                        },
                        label = { Text(stringResource(R.string.tab_dramas_count, creatorDramas.size)) },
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
                        label = { Text(stringResource(R.string.tab_community_threads_count, creatorPosts.size)) },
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
                    val rows = creatorDramas.distinctBy { it.id }.chunked(2)
                    items(
                        rows,
                        key = { row -> if (row.size > 1) "${row[0].id}_${row[1].id}" else "${row[0].id}" }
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
                            if (rowCards.size == 1) {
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
                            val creatorPostTitle = remember(post.id, post.title) {
                                formatCommunityCardTitle(post)
                            }
                            val creatorPostDesc = remember(post.desc) {
                                formatCommunityCardDesc(post.desc)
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
