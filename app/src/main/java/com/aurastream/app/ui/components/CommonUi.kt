package com.aurastream.app.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.RankItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.WatchProgress
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import java.util.Locale
import kotlin.math.abs

private val POSTER_GRADIENTS_LIGHT = listOf(
    listOf(Color(0xFFE8F1FF), Color(0xFFD6E6FF), Color(0xFFC2DCFF)),
    listOf(Color(0xFFEEEBFF), Color(0xFFE0DAFF), Color(0xFFD0C7FF)),
    listOf(Color(0xFFE3F9F1), Color(0xFFC9F2E3), Color(0xFFB0E8D4)),
    listOf(Color(0xFFFFF0E5), Color(0xFFFFE2CC), Color(0xFFFFD1B3)),
    listOf(Color(0xFFFFEBF3), Color(0xFFFFD6E7), Color(0xFFFFC2DB)),
    listOf(Color(0xFFE5F6FF), Color(0xFFCCEBFD), Color(0xFFB3DFF9))
)

private val POSTER_GRADIENTS_DARK = listOf(
    listOf(Color(0xFF1A2A3A), Color(0xFF243B55), Color(0xFF16222E)),
    listOf(Color(0xFF231F3D), Color(0xFF352D63), Color(0xFF1C1830)),
    listOf(Color(0xFF19352B), Color(0xFF244C3D), Color(0xFF132620)),
    listOf(Color(0xFF381E2B), Color(0xFF54283E), Color(0xFF26141D))
)

private val POSTER_TOP_SCRIM_DARK = Brush.verticalGradient(listOf(Color(0x75000000), Color.Transparent))
private val POSTER_TOP_SCRIM_LIGHT = Brush.verticalGradient(listOf(Color(0x18000000), Color.Transparent))
private val POSTER_BOTTOM_SCRIM_DARK = Brush.verticalGradient(listOf(Color.Transparent, Color(0xA3000000)))
private val POSTER_BOTTOM_SCRIM_LIGHT = Brush.verticalGradient(listOf(Color.Transparent, Color(0x28000000)))

val LocalSuppressModalOverlays = staticCompositionLocalOf { false }
val LocalOfflineOnlyMode = staticCompositionLocalOf { false }

internal fun safeSeedIndex(seedId: Int, poolSize: Int): Int {
    if (poolSize <= 1) return 0
    return ((seedId % poolSize) + poolSize) % poolSize
}

@Composable
fun DecryptingCoverImage(
    coverUrl: String,
    title: String,
    modifier: Modifier = Modifier,
    seedId: Int = title.hashCode(),
    maxDecodeDimensionPx: Int = 480,
    showPlaceholderOverlay: Boolean = true,
    allowNetwork: Boolean = true,
    contentAlignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Crop
) {
    val effectiveAllowNetwork = allowNetwork && !LocalOfflineOnlyMode.current
    val resolvedUrl = remember(coverUrl, AuraApiClient.currentBase) {
        AuraApiClient.resolveMediaUrl(coverUrl)
    }
    val retryEpoch by AesImageDecryptor.retrySignal.collectAsStateWithLifecycle()
    val isLoadableUrl = resolvedUrl.startsWith("http") ||
        resolvedUrl.startsWith("file://", ignoreCase = true) ||
        resolvedUrl.startsWith("data:image/", ignoreCase = true)
    val cachedInitial = remember(resolvedUrl) {
        AesImageDecryptor.getCachedBitmap(resolvedUrl)?.takeUnless { it.isRecycled }
    }
    var bitmap by remember(resolvedUrl) { mutableStateOf(cachedInitial) }
    var isLoading by remember(resolvedUrl) {
        mutableStateOf(cachedInitial == null && isLoadableUrl)
    }

    LaunchedEffect(resolvedUrl, maxDecodeDimensionPx, retryEpoch, effectiveAllowNetwork) {
        val currentBmp = bitmap
        val needsUpgrade = currentBmp != null &&
            !currentBmp.isRecycled &&
            maxDecodeDimensionPx > 240 &&
            maxOf(currentBmp.width, currentBmp.height) * 2 < maxDecodeDimensionPx
        if ((currentBmp == null || currentBmp.isRecycled || needsUpgrade) && isLoadableUrl) {
            if (currentBmp?.isRecycled == true) {
                bitmap = null
            }
            if (!needsUpgrade) {
                isLoading = true
            }
            var loaded = if (effectiveAllowNetwork) {
                AesImageDecryptor.loadBitmap(resolvedUrl, maxDecodeDimensionPx)
            } else {
                AesImageDecryptor.loadBitmapFromCacheOnly(resolvedUrl, maxDecodeDimensionPx)
            }
            if (loaded == null && !needsUpgrade && effectiveAllowNetwork && resolvedUrl.startsWith("http")) {
                delay(1_800L)
                loaded = AesImageDecryptor.loadBitmap(
                    url = resolvedUrl,
                    requestedMaxDimPx = maxDecodeDimensionPx,
                    bypassCooldown = true
                )
            }
            if (loaded != null && !loaded.isRecycled) {
                bitmap = loaded
            } else if (!needsUpgrade) {
                bitmap = null
            }
            isLoading = false
        } else {
            isLoading = false
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.takeUnless { it.isRecycled }?.asImageBitmap() }
    val imageAlpha by animateFloatAsState(
        targetValue = if (imageBitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = if (cachedInitial != null) 0 else 140),
        label = "cover_fade_in"
    )
    val auraColors = LocalAuraColors.current
    val gradientPool = if (auraColors.isDark) POSTER_GRADIENTS_DARK else POSTER_GRADIENTS_LIGHT
    val palette = gradientPool[safeSeedIndex(seedId, gradientPool.size)]
    val backgroundBrush = remember(palette) { Brush.verticalGradient(palette) }

    Box(
        modifier = modifier.background(backgroundBrush)
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = title,
                contentScale = contentScale,
                alignment = contentAlignment,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlpha }
            )
        } else if (showPlaceholderOverlay) {
            // Lightweight static cinema placeholder (avoids running N concurrent infinite animations during fast scrolling)
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (auraColors.isDark) {
                                Color.White.copy(alpha = if (isLoading) 0.18f else 0.14f)
                            } else {
                                Color.White.copy(alpha = 0.82f)
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = if (auraColors.isDark) Color.White.copy(alpha = 0.85f) else auraColors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = title.take(26),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (auraColors.isDark) Color.White.copy(alpha = 0.88f) else auraColors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun ShimmerPosterSkeletonRow(
    modifier: Modifier = Modifier,
    count: Int = 3
) {
    val auraColors = LocalAuraColors.current
    val transition = rememberInfiniteTransition(label = "skeleton_pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeleton_alpha"
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        repeat(count) {
            Column(modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.72f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.78f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.52f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(auraColors.surface2.copy(alpha = alpha * 0.8f))
                )
            }
        }
    }
}

@Composable
fun ShimmerRankSkeletonList(
    modifier: Modifier = Modifier,
    count: Int = 5
) {
    val auraColors = LocalAuraColors.current
    val transition = rememberInfiniteTransition(label = "rank_skeleton_pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "rank_skeleton_alpha"
    )
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(count) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(auraColors.surface1)
                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .width(54.dp)
                        .height(72.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(13.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(auraColors.surface2.copy(alpha = alpha))
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.50f)
                            .height(10.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(auraColors.surface2.copy(alpha = alpha * 0.85f))
                    )
                }
            }
        }
    }
}

@Composable
fun ShimmerPosterGridSkeleton(
    modifier: Modifier = Modifier,
    rows: Int = 3
) {
    val auraColors = LocalAuraColors.current
    val transition = rememberInfiniteTransition(label = "poster_grid_shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.42f,
        targetValue = 0.88f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 820),
            repeatMode = RepeatMode.Reverse
        ),
        label = "poster_grid_shimmer_alpha"
    )
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        repeat(rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                repeat(2) {
                    Column(modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.72f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(auraColors.surface2.copy(alpha = alpha))
                                .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.76f)
                                .height(13.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(auraColors.surface2.copy(alpha = alpha))
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.52f)
                                .height(10.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(auraColors.surface2.copy(alpha = alpha * 0.82f))
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PaginatedListFooter(
    keyToken: Any,
    itemCount: Int,
    hasMore: Boolean,
    isLoading: Boolean,
    loadingLabel: String = "Loading more series...",
    loadMoreLabel: String = "Load More Series",
    endLabel: String = "All ${formatCountLabel(itemCount, "title")} loaded",
    buttonTestTag: String? = null,
    onLoadMore: () -> Unit,
    onBackToTop: (() -> Unit)? = null
) {
    val auraColors = LocalAuraColors.current
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    var lastAutoTriggeredCount by remember(keyToken) { mutableIntStateOf(-1) }
    if (hasMore) {
        LaunchedEffect(keyToken, itemCount, isLoading) {
            if (!isLoading && lastAutoTriggeredCount != itemCount) {
                // Short settle delay so newly appended rows push this footer off-screen before re-triggering
                delay(280L)
                lastAutoTriggeredCount = itemCount
                latestOnLoadMore()
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isLoading) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(auraColors.surface1)
                        .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        color = auraColors.accent,
                        strokeWidth = 2.2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = loadingLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textSecondary
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onLoadMore,
                    shape = RoundedCornerShape(50),
                    modifier = if (buttonTestTag != null) Modifier.testTag(buttonTestTag) else Modifier
                ) {
                    Text(loadMoreLabel)
                }
            }
        }
    } else if (itemCount > 0) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(auraColors.surface1)
                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                    .let { base ->
                        if (onBackToTop != null) base.heightIn(min = 48.dp).clickable(onClick = onBackToTop) else base
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = endLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = auraColors.textMuted
                )
                if (onBackToTop != null) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.labelMedium,
                        color = auraColors.textMuted
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = "Back to top",
                        tint = auraColors.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Top",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.accent
                    )
                }
            }
        }
    }
}

fun videoEpisodeCountBadge(episodeCount: Int): String {
    val safe = episodeCount.coerceAtLeast(1)
    return if (safe == 1) "1 Ep" else "$safe Eps"
}

fun formatCountLabel(count: Int, singular: String, plural: String = "${singular}s"): String {
    val safe = count.coerceAtLeast(0)
    return if (safe == 1) "1 $singular" else "$safe $plural"
}

fun formatEpisodeCountLabel(episodeCount: Int): String =
    formatCountLabel(episodeCount.coerceAtLeast(1), "Episode")

private val PINYIN_GENRE_TAG_LABELS = mapOf(
    "yu le quan" to "Entertainment",
    "sang shi" to "Zombie",
    "du shi" to "Urban",
    "xian xia" to "Fantasy",
    "xuan huan" to "Mythic",
    "yan qing" to "Romance",
    "gu zhuang" to "Costume",
    "re xue" to "Action",
    "hou gong" to "Harem",
    "chuan yue" to "Time Travel",
    "xi tong" to "System",
    "zhong sheng" to "Rebirth",
    "ni xi" to "Comeback",
    "gao xiao" to "Comedy",
    "kong bu" to "Horror",
    "xuan yi" to "Mystery",
    "ke huan" to "Sci-Fi",
    "xiao yuan" to "Campus",
    "mao xian" to "Adventure",
    "jie fang" to "Action",
    "zhi bo lu dian" to "Live Stream",
    "lu dian" to "Highlight",
    "doctor courtyard" to "Medical",
    "great lord master" to "Male Lead",
    "strong female lead" to "Female Lead",
    "ntr" to "NTR",
    "bl" to "Boys' Love",
    "gl" to "Girls' Love"
)

fun formatGenreTagLabel(raw: String): String {
    val cleaned = raw.trim().replace(Regex("\\s+"), " ")
    if (cleaned.isEmpty()) return ""
    return PINYIN_GENRE_TAG_LABELS[cleaned.lowercase(Locale.ROOT)] ?: cleaned
}

@Composable
fun DramaPosterCard(
    video: VideoCard,
    isSaved: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onToggleSave: (() -> Unit)? = null
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .testTag("poster_card_${video.id}")
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = auraColors.surface1,
            shadowElevation = if (auraColors.isDark) 0.dp else 2.5.dp,
            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
            DecryptingCoverImage(
                coverUrl = video.cover,
                title = video.title,
                seedId = video.id,
                modifier = Modifier.fillMaxSize()
            )

            // Subtle protective edge scrims so episode, rating, and play badges remain legible on any artwork
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(44.dp)
                    .background(if (auraColors.isDark) POSTER_TOP_SCRIM_DARK else POSTER_TOP_SCRIM_LIGHT)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(58.dp)
                    .background(if (auraColors.isDark) POSTER_BOTTOM_SCRIM_DARK else POSTER_BOTTOM_SCRIM_LIGHT)
            )

            val badgeBg = if (auraColors.isDark) Color(0xB8090C12) else Color(0xF2FFFFFF)
            val badgeBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.18f) else auraColors.borderSubtle
            val badgeFg = if (auraColors.isDark) Color.White else auraColors.textPrimary

            // Top-left frosted pill: Episode count
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(badgeBg)
                    .border(0.6.dp, badgeBorder, RoundedCornerShape(50))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = videoEpisodeCountBadge(video.episodeCount),
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    color = badgeFg
                )
            }

            // Top-right frosted pill inside a minimum 48dp accessible touch hitbox that grows for score text
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = onToggleSave != null) { onToggleSave?.invoke() }
                    .testTag("save_poster_${video.id}"),
                contentAlignment = Alignment.TopEnd
            ) {
                val savePillBg by animateColorAsState(
                    targetValue = if (isSaved) auraColors.accent else badgeBg,
                    animationSpec = tween(180),
                    label = "poster_save_pill_bg"
                )
                val savePillBorder by animateColorAsState(
                    targetValue = if (isSaved) auraColors.accent else badgeBorder,
                    animationSpec = tween(180),
                    label = "poster_save_pill_border"
                )
                Row(
                    modifier = Modifier
                        .padding(7.dp)
                        .clip(RoundedCornerShape(50))
                        .background(savePillBg)
                        .border(
                            0.6.dp,
                            savePillBorder,
                            RoundedCornerShape(50)
                        )
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = if (isSaved) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                        contentDescription = if (isSaved) "Saved" else "Save",
                        tint = if (isSaved) Color(0xFFFFE57F) else Color(0xFFD97706),
                        modifier = Modifier.size(13.dp)
                    )
                    if (video.score > 0.0) {
                        Text(
                            text = String.format(Locale.US, "%.1f", video.score),
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            color = if (isSaved) Color.White else badgeFg
                        )
                    }
                }
            }

            // Crisp bottom-right circular play accent badge
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (auraColors.isDark) Color(0xB8090C12) else Color(0xF5FFFFFF))
                    .border(
                        0.85.dp,
                        if (auraColors.isDark) Color.White.copy(alpha = 0.28f) else auraColors.accent.copy(alpha = 0.24f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = if (auraColors.isDark) Color.White else auraColors.accent,
                    modifier = Modifier.size(17.dp)
                )
            }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = video.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = auraColors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        val cleanTags = remember(video.tags) {
            video.tags
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(2)
        }
        Text(
            text = cleanTags.joinToString(" · ").ifBlank { "Short Drama" },
            style = MaterialTheme.typography.bodySmall,
            color = auraColors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun RankRowItem(
    item: RankItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val badgeBg = when (item.rank) {
        1 -> Color(0x28F59E0B)
        2 -> Color(0x2464748B)
        3 -> Color(0x24D97706)
        else -> auraColors.surface2
    }
    val badgeFg = when (item.rank) {
        1 -> Color(0xFFD97706)
        2 -> if (auraColors.isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
        3 -> Color(0xFFB45309)
        else -> auraColors.textSecondary
    }

    val cardBorder = when (item.rank) {
        1 -> Color(0x55F59E0B)
        2 -> Color(0x4594A3B8)
        3 -> Color(0x48D97706)
        else -> auraColors.borderSubtle
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = auraColors.surface1,
        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
        border = BorderStroke(if (item.rank in 1..3) 1.dp else 0.8.dp, cardBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("rank_row_${item.videoId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(badgeBg),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = item.rank.toString(),
                fontFamily = JetBrainsMono,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = badgeFg
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        DecryptingCoverImage(
            coverUrl = item.cover,
            title = item.title,
            seedId = item.videoId,
            maxDecodeDimensionPx = 240,
            modifier = Modifier
                .width(54.dp)
                .height(72.dp)
                .clip(RoundedCornerShape(9.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "${item.cateName} · ${formatEpisodeCountLabel(item.episodeCount)}",
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(5.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    item.tags.take(2).forEach { tag ->
                        val label = formatGenreTagLabel(tag)
                        if (label.isNotBlank()) {
                            Text(
                                text = "#$label",
                                style = MaterialTheme.typography.labelSmall,
                                color = auraColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(auraColors.surface2)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (item.score > 0.0) {
                    Text(
                        text = String.format(Locale.US, "%.1f", item.score),
                        fontFamily = JetBrainsMono,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(auraColors.accent)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
        val metricCount = if (item.metricValue > 0) item.metricValue else item.playCount
        if (metricCount > 0) {
            Spacer(modifier = Modifier.width(8.dp))
            val metricLabel = when {
                metricCount >= 1_000_000 -> String.format(Locale.US, "%.1fM", metricCount / 1_000_000.0)
                metricCount >= 1_000 -> "${metricCount / 1_000}K"
                else -> metricCount.toString()
            }
            Text(
                text = metricLabel,
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                color = auraColors.textMuted
            )
        }
        }
    }
}

@Composable
fun ContinueWatchingBar(
    history: List<WatchProgress>,
    onResume: (WatchProgress) -> Unit,
    modifier: Modifier = Modifier
) {
    if (history.isEmpty()) return
    val latest = history.first()
    val auraColors = LocalAuraColors.current
    val pct = ((latest.t.toFloat() / latest.dur.coerceAtLeast(1).toFloat()) * 100f).toInt().coerceIn(5, 98)

    Surface(
        onClick = { onResume(latest) },
        shape = RoundedCornerShape(14.dp),
        color = auraColors.surface1,
        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
        modifier = modifier
            .fillMaxWidth()
            .testTag("continue_watching_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
        DecryptingCoverImage(
            coverUrl = latest.cover,
            title = latest.title,
            seedId = latest.id,
            maxDecodeDimensionPx = 180,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(9.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Continue Watching · Ep ${latest.ep}",
                style = MaterialTheme.typography.labelMedium,
                color = auraColors.accent
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = latest.title,
                style = MaterialTheme.typography.titleSmall,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(5.dp))
            LinearProgressIndicator(
                progress = { pct / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = auraColors.accent,
                trackColor = auraColors.surface3
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(auraColors.accent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "Resume",
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
        }
    }
}

@Composable
fun EmptyStateBox(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    ctaLabel: String? = null,
    onCtaClick: (() -> Unit)? = null,
    compactVerticalPadding: Boolean = false
) {
    val auraColors = LocalAuraColors.current
    val isCompactLandscape = LocalConfiguration.current.screenHeightDp < 500
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = if (isCompactLandscape || compactVerticalPadding) 16.dp else 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(if (isCompactLandscape) 48.dp else 62.dp)
                .clip(CircleShape)
                .background(auraColors.accentSoft)
                .border(1.dp, auraColors.accent.copy(alpha = 0.22f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = auraColors.accent,
                modifier = Modifier.size(if (isCompactLandscape) 24.dp else 28.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = auraColors.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = auraColors.textMuted,
            textAlign = TextAlign.Center
        )
        if (ctaLabel != null && onCtaClick != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onCtaClick,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 11.dp)
            ) {
                Text(ctaLabel, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun ToastOverlay(
    message: String?,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(tween(150)) + slideInVertically(tween(170)) { it / 3 } + scaleIn(tween(150), initialScale = 0.94f),
        exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 4 },
        modifier = modifier
    ) {
        val toastBg = if (auraColors.isDark) Color(0xF210141E) else Color(0xFCFFFFFF)
        val toastBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.18f) else auraColors.accent.copy(alpha = 0.28f)
        val toastFg = if (auraColors.isDark) Color.White else auraColors.textPrimary
        Surface(
            shape = RoundedCornerShape(50),
            color = toastBg,
            shadowElevation = if (auraColors.isDark) 4.dp else 8.dp,
            border = BorderStroke(0.9.dp, toastBorder),
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)
        ) {
            Text(
                text = message.orEmpty(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = toastFg,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
            )
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb.coerceAtLeast(0.1))
    }
}

fun formatDurationSec(seconds: Int): String {
    val clean = seconds.coerceAtLeast(0)
    val hrs = clean / 3600
    val mins = (clean % 3600) / 60
    val secs = clean % 60
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

@Stable
class AuraScrollStateStore {
    private val offsets = HashMap<String, Pair<Int, Int>>()
    private val stringValues = HashMap<String, String>()

    fun get(key: String): Pair<Int, Int> = offsets[key] ?: (0 to 0)

    fun save(key: String, index: Int, scrollOffset: Int) {
        offsets[key] = index.coerceAtLeast(0) to scrollOffset.coerceAtLeast(0)
    }

    fun getString(key: String, default: String): String = stringValues[key] ?: default

    fun saveString(key: String, value: String) {
        stringValues[key] = value
    }

    fun clear(key: String) {
        offsets.remove(key)
    }

    fun clearPrefix(prefix: String) {
        val it = offsets.keys.iterator()
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) {
                it.remove()
            }
        }
        val sit = stringValues.keys.iterator()
        while (sit.hasNext()) {
            if (sit.next().startsWith(prefix)) {
                sit.remove()
            }
        }
    }

    fun retainSubKeys(activeKeys: Set<String>) {
        val it = offsets.keys.iterator()
        while (it.hasNext()) {
            val k = it.next()
            if (k.startsWith("sub:") && activeKeys.none { ak -> k == ak || k.startsWith("$ak:") }) {
                it.remove()
            }
        }
        val sit = stringValues.keys.iterator()
        while (sit.hasNext()) {
            val k = sit.next()
            if (k.startsWith("sub:") && activeKeys.none { ak -> k == ak || k.startsWith("$ak:") }) {
                sit.remove()
            }
        }
    }

    internal fun clearAll() {
        offsets.clear()
        stringValues.clear()
    }
}

internal val DefaultAuraScrollStateStore = AuraScrollStateStore()

val LocalAuraScrollStates = staticCompositionLocalOf { DefaultAuraScrollStateStore }

@Composable
fun rememberPreservedLazyListState(key: String): LazyListState {
    val store = LocalAuraScrollStates.current
    val initialSaved = remember(key) { store.get(key) }
    val initialIndex = initialSaved.first
    val initialOffset = initialSaved.second
    val state = key(key) {
        rememberLazyListState(
            initialFirstVisibleItemIndex = initialIndex,
            initialFirstVisibleItemScrollOffset = initialOffset
        )
    }
    var restorationComplete by remember(key, state) {
        mutableStateOf(initialIndex == 0 && initialOffset == 0)
    }

    // Restore saved position at most ONCE when items populate (never yank user back on later pagination)
    LaunchedEffect(key, state) {
        if (restorationComplete) return@LaunchedEffect
        val (total, userScrolling, alreadyAtTarget) = snapshotFlow {
            if (restorationComplete) {
                Triple(-1, true, true)
            } else {
                Triple(
                    state.layoutInfo.totalItemsCount,
                    state.isScrollInProgress,
                    state.layoutInfo.totalItemsCount > initialIndex &&
                        state.firstVisibleItemIndex == initialIndex &&
                        state.firstVisibleItemScrollOffset == initialOffset
                )
            }
        }.first { (total, userScrolling, alreadyAtTarget) ->
            restorationComplete || userScrolling || alreadyAtTarget || total > initialIndex
        }
        if (!restorationComplete && !userScrolling && !alreadyAtTarget && total > initialIndex) {
            state.scrollToItem(initialIndex, initialOffset)
        }
        restorationComplete = true
    }

    // If the list populates with fewer items than the stale saved index (e.g. after filter or delete),
    // finalize restoration after a brief settle window so new scroll positions save and later pagination never yanks.
    LaunchedEffect(key, state, restorationComplete) {
        if (restorationComplete) return@LaunchedEffect
        snapshotFlow { state.layoutInfo.totalItemsCount }
            .distinctUntilChanged()
            .collectLatest { total ->
                if (total in 1..initialIndex) {
                    kotlinx.coroutines.delay(1_200L)
                    if (!restorationComplete && state.layoutInfo.totalItemsCount <= initialIndex) {
                        restorationComplete = true
                    }
                }
            }
    }

    // Persist scroll offsets only AFTER initial restoration completes and list has items
    LaunchedEffect(key, state) {
        snapshotFlow {
            if (!restorationComplete) {
                null
            } else {
                val count = state.layoutInfo.totalItemsCount
                if (count > 0) {
                    state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
                } else {
                    null
                }
            }
        }.filterNotNull()
            .distinctUntilChanged()
            .collect { (idx, off) ->
                store.save(key, idx, off)
            }
    }
    return state
}

@Composable
fun InfiniteScrollTrigger(
    listState: LazyListState,
    bufferItems: Int = 4,
    enabled: Boolean,
    isLoading: Boolean,
    itemCount: Int,
    onLoadMore: () -> Unit
) {
    val latestEnabled by rememberUpdatedState(enabled)
    val latestLoading by rememberUpdatedState(isLoading)
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    var lastTriggerMs by remember(listState) { mutableLongStateOf(0L) }

    LaunchedEffect(listState, enabled, isLoading, itemCount) {
        if (!enabled || isLoading) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            total > 0 && lastVisible >= (total - 1 - bufferItems).coerceAtLeast(0)
        }
            .distinctUntilChanged()
            .collect { nearEnd ->
                if (nearEnd && latestEnabled && !latestLoading) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (lastTriggerMs == 0L || (now - lastTriggerMs) >= 350L) {
                        lastTriggerMs = now
                        latestOnLoadMore()
                    }
                }
            }
    }
}


