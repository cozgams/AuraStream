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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.R
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.Author
import com.aurastream.app.data.HybridDramaTranslator
import com.aurastream.app.data.PostItem
import com.aurastream.app.data.TagItem
import com.aurastream.app.data.TopicCard
import com.aurastream.app.data.TranslationFieldKind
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
import com.aurastream.app.ui.components.formatEpisodeCountLabel
import com.aurastream.app.ui.components.formatGenreTagLabel
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityPostsScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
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
    val listState = rememberPreservedLazyListState("sub:community")
    InfiniteScrollTrigger(
        listState = listState,
        bufferItems = 4,
        enabled = uiState.hasMoreCommunity,
        isLoading = uiState.isLoadingMoreCommunity,
        itemCount = uiState.communityPosts.size,
        onLoadMore = { viewModel.loadMoreCommunityPosts() }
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
            title = "AuraStream Community",
            subtitle = "Viewer reviews, episode breakdowns & recommendations",
            onBack = onBack
        )
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshingSubScreen,
            onRefresh = { viewModel.refreshCommunityPosts() },
            modifier = Modifier.fillMaxSize()
        ) {
            if (uiState.communityPosts.isEmpty()) {
                if (AuraAdsManager.isAdsEnabled) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        AuraBannerAd(
                            placementKey = "community",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                        if (uiState.isRefreshingSubScreen) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = auraColors.accent)
                            }
                        } else {
                            EmptyStateBox(
                                icon = Icons.Default.ChatBubbleOutline,
                                title = "No Community Threads",
                                subtitle = "Viewer reviews and discussions are unavailable right now.",
                                ctaLabel = "Retry",
                                onCtaClick = { viewModel.refreshCommunityPosts() }
                            )
                        }
                    }
                } else if (uiState.isRefreshingSubScreen) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = auraColors.accent)
                    }
                } else {
                    EmptyStateBox(
                        icon = Icons.Default.ChatBubbleOutline,
                        title = "No Community Threads",
                        subtitle = "Viewer reviews and discussions are unavailable right now.",
                        ctaLabel = "Retry",
                        onCtaClick = { viewModel.refreshCommunityPosts() }
                    )
                }
            } else {
                val uniquePosts = remember(uiState.communityPosts) { uiState.communityPosts.distinctBy { it.id } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (AuraAdsManager.isAdsEnabled) {
                        item(key = "community_banner_ad") {
                            AuraBannerAd(placementKey = "community")
                        }
                    }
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
                            val cardSafeAuthor = remember(post.author.name) {
                                com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(post.author.name)
                            }
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        val resolvedId = viewModel.resolveAuthorId(post.author)
                                        viewModel.pushSubScreen(
                                            SubScreen.CreatorProfile(
                                                post.author.copy(id = resolvedId, name = cardSafeAuthor)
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
                                        text = cardSafeAuthor.take(2).uppercase(Locale.ROOT),
                                        fontFamily = JetBrainsMono,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = auraColors.accent
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cardSafeAuthor,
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
                                        text = if (post.hot >= 1000) "${post.hot / 1000}K views" else formatCountLabel(post.hot, "view"),
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.sp,
                                        color = auraColors.accent
                                    )
                                }
                            }
                            val cardTitle = remember(post.id, post.title, post.rawTitle, translationVersion) {
                                formatCommunityCardTitle(post)
                            }
                            val cardDesc = remember(post.id, post.desc, post.rawDesc, translationVersion) {
                                formatCommunityCardDesc(post.desc, post.rawDesc)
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
                                        val displayTag = remember(tag) { formatGenreTagLabel(tag) }
                                        Surface(
                                            onClick = {
                                                viewModel.pushSubScreen(SubScreen.TagDetail(viewModel.resolveTagItem(tag)))
                                            },
                                            modifier = Modifier.minimumInteractiveComponentSize(),
                                            shape = RoundedCornerShape(6.dp),
                                            color = auraColors.accentSoft
                                        ) {
                                            Text(
                                                text = "#$displayTag",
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
    val authorDisplayName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(resolvedPost.author.name)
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

    val translationVersion by HybridDramaTranslator.translationVersion.collectAsStateWithLifecycle()
    val isTranslatingArticle = remember(
        translationVersion,
        resolvedPost.rawTitle,
        resolvedPost.rawContent,
        resolvedPost.rawDesc
    ) {
        (resolvedPost.rawTitle.isNotBlank() && HybridDramaTranslator.isPendingOrInFlight(TranslationFieldKind.TITLE, resolvedPost.rawTitle)) ||
            (resolvedPost.rawContent.isNotBlank() && HybridDramaTranslator.isPendingOrInFlight(TranslationFieldKind.DESC, resolvedPost.rawContent)) ||
            (resolvedPost.rawDesc.isNotBlank() && HybridDramaTranslator.isPendingOrInFlight(TranslationFieldKind.DESC, resolvedPost.rawDesc))
    }
    val isUntranslatedNotice = isTitlePinyinWall ||
        isBodyPinyinWall ||
        cleanTitle.startsWith("Chinese Article #", ignoreCase = true) ||
        cleanBody.startsWith(com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE)
    val displayBody = remember(cleanBody, isUntranslatedNotice) {
        if (isUntranslatedNotice && cleanBody.startsWith(com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE)) {
            com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE
        } else {
            cleanBody
        }
    }

    val isCompactPostLandscape = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .displayCutoutPadding()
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
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (galleryImages.isNotEmpty()) {
                item(key = "post_media_gallery") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (isCompactPostLandscape) 180.dp else 232.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .border(0.9.dp, auraColors.borderSubtle, RoundedCornerShape(20.dp))
                                .testTag("post_video_preview_card")
                        ) {
                            if (galleryImages.size > 1) {
                                HorizontalPager(
                                    state = pagerState,
                                    modifier = Modifier.fillMaxSize()
                                ) { pageIndex ->
                                    val imgUrl = galleryImages.getOrNull(pageIndex) ?: return@HorizontalPager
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
                                items(count = galleryImages.size, key = { index -> "${galleryImages[index]}#$index" }) { index ->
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
                            if (resolvedPost.author.followers > 0) add(formatCountLabel(resolvedPost.author.followers, "follower"))
                            if (resolvedPost.hot > 0) {
                                add(if (resolvedPost.hot >= 1000) "${resolvedPost.hot / 1000}K views" else formatCountLabel(resolvedPost.hot, "view"))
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
                                text = if (isTranslatingArticle) "TRANSLATING" else "CHINESE SOURCE",
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isTranslatingArticle) auraColors.accent else auraColors.textSecondary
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
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (isTranslatingArticle) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = auraColors.accent
                                        )
                                        Text(
                                            text = "Translating thread to English...",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = auraColors.textPrimary
                                        )
                                    }
                                    Text(
                                        text = "Fetching English translation for this community article.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textSecondary
                                    )
                                } else {
                                    Text(
                                        text = "Translation unavailable",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary
                                    )
                                    Text(
                                        text = displayBody,
                                        style = MaterialTheme.typography.bodyMedium,
                                        lineHeight = 22.sp,
                                        color = auraColors.textSecondary
                                    )
                                    OutlinedButton(
                                        onClick = { viewModel.retryPostTranslation(resolvedPost) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("post_retry_translation_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Retry Translation",
                                            color = auraColors.accent,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = displayBody,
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
                                    viewModel.pushSubScreen(SubScreen.TagDetail(viewModel.resolveTagItem(tag)))
                                },
                                label = { Text(stringResource(R.string.hashtag_label, formatGenreTagLabel(tag))) },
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
                                        "${formatEpisodeCountLabel(linkedDrama.episodeCount)} · Score ${String.format(java.util.Locale.US, "%.1f", linkedDrama.score)}"
                                    } else {
                                        formatEpisodeCountLabel(linkedDrama.episodeCount)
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
    if (openLightboxIdx != null && galleryImages.isNotEmpty() && !com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) {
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
    val rawKey = post.rawTitle.trim()
    if (rawKey.isNotEmpty()) {
        val cached = HybridDramaTranslator.getCached(TranslationFieldKind.TITLE, rawKey)
            ?.let { com.aurastream.app.data.DramaTranslator.stripHtmlToCleanText(it) }
            ?.takeIf {
                it.isNotBlank() &&
                    !com.aurastream.app.data.DramaTranslator.containsCjk(it) &&
                    !com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(it) &&
                    !it.startsWith("Chinese Article #", ignoreCase = true)
            }
        if (!cached.isNullOrBlank()) return cached
    }
    val clean = com.aurastream.app.data.DramaTranslator.stripHtmlToCleanText(post.title)
        .ifBlank { post.title }
    return if (com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(clean)) {
        "Chinese Article #${(post.id and 0xFFFF).toString(16).uppercase(Locale.ROOT).padStart(4, '0')}"
    } else {
        clean
    }
}

internal fun formatCommunityCardDesc(desc: String, rawDesc: String = ""): String {
    val rawKey = rawDesc.trim()
    if (rawKey.isNotEmpty()) {
        val cached = HybridDramaTranslator.getCached(TranslationFieldKind.DESC, rawKey)
            ?.let { com.aurastream.app.data.DramaTranslator.stripHtmlToCleanText(it) }
            ?.takeIf {
                it.isNotBlank() &&
                    !com.aurastream.app.data.DramaTranslator.containsCjk(it) &&
                    !com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(it)
            }
        if (!cached.isNullOrBlank()) return cached
    }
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
        var isCurrentPageZoomed by remember { mutableStateOf(false) }
        LaunchedEffect(pagerState.currentPage) {
            isCurrentPageZoomed = false
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .displayCutoutPadding()
                .navigationBarsPadding()
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !isCurrentPageZoomed,
                modifier = Modifier.fillMaxSize()
            ) { pageIndex ->
                var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
                var offsetX by remember(pageIndex) { mutableFloatStateOf(0f) }
                var offsetY by remember(pageIndex) { mutableFloatStateOf(0f) }
                LaunchedEffect(pagerState.currentPage) {
                    if (pagerState.currentPage != pageIndex && scale > 1f) {
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
                LaunchedEffect(scale, pagerState.currentPage) {
                    if (pagerState.currentPage == pageIndex) {
                        isCurrentPageZoomed = scale > 1.02f
                    }
                }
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
                    val imgUrl = images.getOrNull(pageIndex) ?: return@Box
                    DecryptingCoverImage(
                        coverUrl = imgUrl,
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
